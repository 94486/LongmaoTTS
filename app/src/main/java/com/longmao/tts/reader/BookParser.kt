package com.longmao.tts.reader

import com.longmao.tts.tts.SpeechBoundary
import com.longmao.tts.tts.SpeechPauses
import com.longmao.tts.tts.SynthService
import com.longmao.tts.tts.TextChunker
import com.longmao.tts.voice.VoiceCompat

data class ReaderParagraph(val text: String, val startOffset: Int)

data class ReaderChapter(
    val title: String,
    val paragraphs: List<ReaderParagraph>
) {
    /** 段落拼接后的纯文本（各段之间用换行分隔），偏移量与段落 startOffset 对齐。 */
    val text: String by lazy(LazyThreadSafetyMode.NONE) {
        paragraphs.joinToString("\n") { it.text }
    }
}

data class ReaderBook(
    val title: String,
    val chapters: List<ReaderChapter>,
    val author: String = "",
    val format: String = "TXT"
) {
    val totalChars: Int get() = chapters.sumOf { it.text.length }
}

/** 阅读单元内的一个原始段落片段：textStart/textEnd 是该片段在 unit.text 中的范围。 */
data class ReadingUnitSegment(
    val paragraphIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val textStart: Int,
    val textEnd: Int
)

/**
 * 一个朗读单元。VoxCPM 仍是单段落内 64 字打包；Qwen3 可以把相邻短段落合并到同一单元
 * （segments 记录各原始段落与偏移，供进度高亮和点击段落精确起播使用）。
 */
data class ReadingUnit(
    val text: String,
    val paragraphIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val boundaryBefore: SpeechBoundary,
    val segments: List<ReadingUnitSegment> = listOf(
        ReadingUnitSegment(paragraphIndex, startOffset, endOffset, 0, text.length)
    )
) {
    /** 从单元内某个章节字符偏移起截取后半段，用于点击短段落时从该段精确开始而非从打包单元开头开始。 */
    fun sliceFrom(offset: Int): ReadingUnit {
        if (offset <= startOffset || offset >= endOffset || segments.isEmpty()) return this
        val segIndex = segments.indexOfFirst { offset < it.endOffset }.let { if (it < 0) segments.lastIndex else it }
        val seg = segments.getOrNull(segIndex) ?: return this
        val delta = (offset - seg.startOffset).coerceAtLeast(0)
        val rawStart = (seg.textStart + delta).coerceIn(0, text.length)
        val rawTail = text.substring(rawStart)
        val trimmed = rawTail.trimStart()
        if (trimmed.isEmpty()) return this
        val shift = rawStart + (rawTail.length - trimmed.length)
        val newSegments = ArrayList<ReadingUnitSegment>()
        for (i in segIndex until segments.size) {
            val s = segments[i]
            val ts = (s.textStart - shift).coerceAtLeast(0)
            val te = (s.textEnd - shift).coerceAtMost(trimmed.length)
            if (te <= ts) continue
            val newStart = if (i == segIndex) offset else s.startOffset
            val newEnd = if (i == segIndex) {
                (offset + (te - ts)).coerceAtMost(s.endOffset)
            } else {
                s.endOffset
            }
            if (newEnd > newStart) {
                newSegments.add(
                    ReadingUnitSegment(
                        paragraphIndex = s.paragraphIndex,
                        startOffset = newStart,
                        endOffset = newEnd,
                        textStart = if (newSegments.isEmpty()) 0 else ts,
                        textEnd = te
                    )
                )
            }
        }
        val firstSeg = newSegments.firstOrNull() ?: return this
        return ReadingUnit(
            text = trimmed,
            paragraphIndex = firstSeg.paragraphIndex,
            startOffset = offset,
            endOffset = newSegments.last().endOffset,
            boundaryBefore = SpeechBoundary.NONE,
            segments = newSegments
        )
    }
}

/**
 * 纯 TXT 阅读解析：识别常见中文章节标题，缺标题时按长度分节；朗读分块与合成页一致——
 * VoxCPM 1.5 段落内 64 字打包，Qwen3 章节内跨短段落均衡打包到 96 字，保证停顿策略一致且避免 Qwen 多短块退化。
 */
object BookParser {
    private const val MAX_TITLE_LEN = 40
    private const val NO_HEADING_SECTION_CHARS = 3500
    private const val MAX_PARAGRAPH_CHARS = 600

    private val headingRegex = Regex(
        "^\\s*(?:" +
            "第[0-9一二三四五六七八九十百千万零两〇]+[章节回卷部篇](?:\\s+.*|[：:·、].*)?" +
            "|(?:序章|楔子|引子|前言|后记|尾声|番外)(?:\\s*[：:·、\\-—].*)?" +
            "|(?:Chapter|CHAPTER|Part|PART)\\s+[0-9IVXLC]+(?:\\s*[：:.\\-—].*)?" +
            ")\\s*$"
    )

    fun normalizeText(raw: String): String =
        raw.replace("\uFEFF", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()

    fun parse(raw: String, fallbackTitle: String = "未命名"): ReaderBook {
        val text = normalizeText(raw)
        if (text.isBlank()) return ReaderBook(fallbackTitle, emptyList())
        val rawLines = text.split('\n')
        val headings = ArrayList<Int>()
        for ((i, line) in rawLines.withIndex()) {
            val t = line.trim()
            if (t.isEmpty() || t.length > MAX_TITLE_LEN) continue
            if (headingRegex.matches(t)) headings.add(i)
        }

        val chapters = ArrayList<ReaderChapter>()
        if (headings.isEmpty()) {
            val paragraphs = buildParagraphs(rawLines)
            if (paragraphs.isEmpty()) return ReaderBook(fallbackTitle, emptyList())
            // 无章节标题的长文按段落累积成约 3500 字一节，避免整本书只有一个巨型章节
            var section = 0
            var start = 0
            while (start < paragraphs.size) {
                var end = start
                var chars = 0
                while (end < paragraphs.size) {
                    val len = paragraphs[end].text.length
                    if (end > start && chars + len > NO_HEADING_SECTION_CHARS) break
                    chars += len
                    end++
                }
                section++
                val title = if (end - start == paragraphs.size) fallbackTitle else "第 $section 节"
                chapters.add(ReaderChapter(title, paragraphs.subList(start, end).toList()))
                start = end
            }
            return ReaderBook(fallbackTitle, chapters)
        }

        // 标题前的内容：很短的书名/作者署名行不单独成章，较长的简介/前言才保留“开篇”
        if (headings.first() > 0) {
            val preambleLines = rawLines.subList(0, headings.first())
            val paras = buildParagraphs(preambleLines)
            val totalLen = paras.sumOf { it.text.length }
            if (paras.isNotEmpty() && (paras.size > 2 || totalLen > 60)) {
                chapters.add(ReaderChapter("开篇", paras))
            }
        }
        for ((idx, headingLine) in headings.withIndex()) {
            val title = rawLines[headingLine].trim()
            val next = if (idx + 1 < headings.size) headings[idx + 1] else rawLines.size
            val bodyLines = rawLines.subList(headingLine + 1, next)
            var paras = buildParagraphs(bodyLines)
            if (paras.isEmpty()) {
                // 只有标题没有正文（例如 TXT 里一行章名后直接空行再接正文被误认）时给一个占位，避免空章节崩溃
                paras = listOf(ReaderParagraph("", 0))
            }
            chapters.add(ReaderChapter(title, paras))
        }
        return ReaderBook(fallbackTitle, chapters)
    }

    /** 每行一个段落；过长的单行按句号/句末标点拆成不超过 300 字的段落，便于排版和点击定位。 */
    fun paragraphsFromLines(lines: List<String>): List<ReaderParagraph> = buildParagraphs(lines)

    /** 每行一个段落；过长的单行按句号/句末标点拆成不超过 300 字的段落，便于排版和点击定位。 */
    private fun buildParagraphs(lines: List<String>): List<ReaderParagraph> {
        val texts = ArrayList<String>()
        for (line in lines) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val pieces = if (t.length <= MAX_PARAGRAPH_CHARS) listOf(t) else splitLongParagraph(t)
            for (piece in pieces) {
                val p = piece.trim()
                if (p.isNotEmpty()) texts.add(p)
            }
        }
        // 偏移量按最终段落用单个换行拼接的章节文本计算，保证点击段落/恢复进度时偏移一致
        val out = ArrayList<ReaderParagraph>(texts.size)
        var offset = 0
        for (p in texts) {
            out.add(ReaderParagraph(p, offset))
            offset += p.length + 1
        }
        return out
    }

    private fun splitLongParagraph(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (c in text) {
            sb.append(c)
            if (sb.length >= 280 && c in "。！？!?；;…") {
                out.add(sb.toString())
                sb.setLength(0)
            }
        }
        while (sb.length > 300) {
            var cut = 300
            for (i in 299 downTo 200) {
                if (sb[i] in "，,、：:。！？!?；; ") {
                    cut = i + 1
                    break
                }
            }
            out.add(sb.substring(0, cut))
            sb.delete(0, cut)
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    /** 把一章拆成朗读单元；偏移量相对章节 text（段落之间以单个换行衔接）。 */
    fun buildUnits(chapter: ReaderChapter, engineId: String): List<ReadingUnit> {
        if (engineId == VoiceCompat.ENGINE_QWEN3) return buildQwenUnits(chapter)
        val maxChars = 64
        val out = ArrayList<ReadingUnit>()
        for ((pIndex, para) in chapter.paragraphs.withIndex()) {
            val raw = para.text.trim()
            if (raw.isEmpty()) continue
            val chunks = TextChunker.splitPackedDetailed(raw, maxChars)
            var cursor = 0
            for ((cIndex, chunk) in chunks.withIndex()) {
                val chunkText = chunk.text.trim()
                if (chunkText.isEmpty()) continue
                var local = raw.indexOf(chunkText, cursor)
                if (local < 0) local = cursor.coerceAtMost(raw.length)
                val start = para.startOffset + local
                val end = chunkStartEnd(chapter.text, start, chunkText.length)
                cursor = (local + chunkText.length).coerceAtMost(raw.length)
                val boundary = when {
                    cIndex == 0 && pIndex == 0 -> SpeechBoundary.NONE
                    cIndex == 0 -> SpeechBoundary.PARAGRAPH
                    chunk.boundaryBefore == SpeechBoundary.NONE -> SpeechBoundary.SENTENCE
                    else -> chunk.boundaryBefore
                }
                out.add(ReadingUnit(chunkText, pIndex, start, end, boundary))
            }
        }
        return out
    }

    /**
     * Qwen3 阅读单元：跨相邻短段落均衡打包到 96 字。
     * 之前每段独立切块，对话体/短段每段都要触发一次 Qwen CPU Talker 预填充和 Codec 流式 ramp；
     * 改成章节级均衡打包后，每个单元接近 96 字，短段落也能合并成整块，同时用 segments 保留原始段落偏移。
     */
    private fun buildQwenUnits(chapter: ReaderChapter): List<ReadingUnit> {
        val pieces = ArrayList<TextChunker.QwenPiece>()
        for ((pIndex, para) in chapter.paragraphs.withIndex()) {
            val sub = TextChunker.splitQwenPieces(
                paragraph = para.text,
                paragraphIndex = pIndex,
                maxChars = SynthService.QWEN_MAX_CHARS
            )
            if (sub.isEmpty()) continue
            for (piece in sub) {
                pieces.add(
                    piece.copy(
                        start = para.startOffset + piece.start,
                        end = para.startOffset + piece.end
                    )
                )
            }
        }
        val packed = TextChunker.packQwenPieces(pieces, SynthService.QWEN_MAX_CHARS)
        val out = ArrayList<ReadingUnit>(packed.size)
        for ((index, chunk) in packed.withIndex()) {
            val first = chunk.pieces.first()
            val segments = chunk.pieces.map {
                ReadingUnitSegment(
                    paragraphIndex = it.paragraphIndex,
                    startOffset = it.start,
                    endOffset = it.end,
                    textStart = it.textStart,
                    textEnd = it.textEnd
                )
            }
            val boundary = if (index == 0) SpeechBoundary.NONE else chunk.boundaryBefore
            out.add(
                ReadingUnit(
                    text = chunk.text,
                    paragraphIndex = first.paragraphIndex,
                    startOffset = first.start,
                    endOffset = chunk.pieces.last().end,
                    boundaryBefore = boundary,
                    segments = segments
                )
            )
        }
        return out
    }

    private fun chunkStartEnd(chapterText: String, start: Int, len: Int): Int {
        val s = start.coerceIn(0, chapterText.length)
        return (s + len).coerceAtMost(chapterText.length)
    }

    fun gapMs(unit: ReadingUnit): Int = SpeechPauses.gapMs(unit.boundaryBefore)
}