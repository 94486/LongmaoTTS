package com.longmao.tts.tts

/** 分段切点的类型，用于在合成结果中插入不同长度的自然停顿。 */
enum class SpeechBoundary {
    NONE,
    PARAGRAPH,
    SENTENCE,
    CLAUSE,
    HARD
}

/** 带前置切点类型的朗读分块：boundaryBefore 描述本块与上一块之间的分隔。 */
data class SpeechChunk(val text: String, val boundaryBefore: SpeechBoundary = SpeechBoundary.NONE)

/** 不同边界类型对应的静音时长（毫秒）；模型本身已带句尾收束，这里只补足块与块之间的节奏差。 */
object SpeechPauses {
    const val PARAGRAPH_MS = 360
    const val SENTENCE_MS = 220
    const val CLAUSE_MS = 90
    const val HARD_MS = 60

    fun gapMs(boundary: SpeechBoundary): Int = when (boundary) {
        SpeechBoundary.PARAGRAPH -> PARAGRAPH_MS
        SpeechBoundary.SENTENCE -> SENTENCE_MS
        SpeechBoundary.CLAUSE -> CLAUSE_MS
        SpeechBoundary.HARD -> HARD_MS
        SpeechBoundary.NONE -> 0
    }
}

/**
 * 朗读文本分段：
 * - 先按段落（换行）分开，段落之间不合并，保留自然停顿；
 * - 段内优先按句末标点（。！？!?；;……和英文句号）切句，句末标点与右引号/右括号始终跟随前一句；
 * - 单句超长时再按次级标点（，,、：:、破折号等）切分，最后才按长度硬切，硬切时尽量避开英文单词并把标点留在前一块；
 * - 只有标点/符号的片段不单独成块，会附到相邻文本上，避免模型朗读孤立的“。”或“……”；
 * - 合并片段时按需补一个空格（英文标点后接下一句、英文逗号后接单词等），不会把英文粘在一起。
 */
object TextChunker {
    const val MAX_CHARS = 72

    /** 流式模式下第一段尽量短一些，让首段音频更快开始播放。 */
    const val FIRST_CHUNK_CHARS = 32

    private const val PRIMARY = "。！？!?；;…．"
    private const val SECONDARY = "，,、：:—–～"
    private const val CLOSERS = "”’」』）)】]》\"'〕〉"

    /** 英文句末/右引号后接下一句时需要补空格。 */
    private const val ASCII_TRAILING = ".!?,;:\"')]}"

    private val ABBREVIATIONS = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc",
        "inc", "ltd", "co", "corp", "dept", "fig", "no", "vol", "pp", "approx", "est",
        "eg", "ie", "al", "ca", "cf", "ed", "eds", "rev", "gen", "col", "lt", "sgt", "capt",
        "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec",
        "mon", "tue", "tues", "wed", "thu", "thur", "thurs", "fri", "sat", "sun"
    )

    private val ZERO_WIDTH = Regex("[\\u200B-\\u200D\\uFEFF]")
    private val SPACES = Regex("[ \\t\\u00A0]+")
    private val MULTI_NL = Regex("\\n{2,}")

    fun normalize(text: String): String {
        return text.replace("\r\n", "\n").replace('\r', '\n')
            .replace(ZERO_WIDTH, "")
            .replace(SPACES, " ")
            .replace(MULTI_NL, "\n")
            .lines().joinToString("\n") { it.trim() }
            .trim()
    }

    fun split(text: String, maxChars: Int = MAX_CHARS): List<String> =
        splitDetailed(text, maxChars).map { it.text }

    /** 与 [split] 相同，但保留每块的前置切点类型，供合成时按段落/句末/逗号/硬切插入不同停顿。 */
    fun splitDetailed(text: String, maxChars: Int = MAX_CHARS): List<SpeechChunk> {
        val norm = normalize(text)
        if (norm.isEmpty()) return emptyList()
        val limit = maxChars.coerceAtLeast(16)
        val out = ArrayList<SpeechChunk>()
        var first = true
        // 段落（换行）是硬边界：段与段之间不合并，保留自然停顿
        for (paragraph in norm.split('\n')) {
            val p = paragraph.trim()
            if (p.isEmpty()) continue
            val parts = splitParagraph(p, limit)
            parts.forEachIndexed { index, piece ->
                val boundary = when {
                    first -> SpeechBoundary.NONE
                    index == 0 -> SpeechBoundary.PARAGRAPH
                    else -> boundaryAfter(parts[index - 1])
                }
                out.add(SpeechChunk(piece, boundary))
                first = false
            }
        }
        return out
    }

    /**
     * 边生成边播时的分块：
     * - 文本本来就会分成多块时，如果首块包含多个完整句子，只把第一句作为首块，其余句子在 maxChars 内重新合并
     *   （不跨原块边界，段落不会被粘回同一块），以缩短首音等待；
     * - 整段能放进一个 maxChars 块但包含多个完整句子、且长度超过 firstMaxChars 时，同样在第一句后断开
     *   （例如默认示例 45 字两句），让短文本也能边生成边播；停顿按句末处理；
     * - 不在句子内部（逗号或无标点硬切处）拆首块——VoxCPM / Qwen3 等克隆模型按块独立合成，句中硬切会破坏韵律和音质。
     * 单句或首句超长时保持 splitDetailed(maxChars) 的分段。
     */
    fun splitStreaming(
        text: String,
        maxChars: Int = MAX_CHARS,
        firstMaxChars: Int = FIRST_CHUNK_CHARS
    ): List<String> = splitStreamingDetailed(text, maxChars, firstMaxChars).map { it.text }

    /** 与 [splitStreaming] 相同，并保留每块的前置切点类型。 */
    fun splitStreamingDetailed(
        text: String,
        maxChars: Int = MAX_CHARS,
        firstMaxChars: Int = FIRST_CHUNK_CHARS
    ): List<SpeechChunk> {
        val normal = splitDetailed(text, maxChars)
        if (normal.isEmpty()) return normal
        val limit = maxChars.coerceAtLeast(16)
        val firstLimit = firstMaxChars.coerceAtLeast(16)
        if (firstLimit >= limit) return normal
        val firstText = normal.first().text
        if (normal.size == 1 && firstText.length <= firstLimit) return normal
        val sentences = splitSentences(firstText).map { it.trim() }.filter { it.isNotEmpty() }
        if (sentences.size <= 1) return normal
        val first = sentences.first()
        if (first.length > limit) return normal
        val out = ArrayList<SpeechChunk>(normal.size + sentences.size)
        out.add(SpeechChunk(first, SpeechBoundary.NONE))
        val rest = mergePieces(sentences.drop(1), limit)
        for (piece in rest) {
            out.add(SpeechChunk(piece, boundaryAfter(out.last().text)))
        }
        out.addAll(normal.drop(1))
        return out
    }

    /**
     * VoxCPM 专用分块：按「短句 / 逗号级子句」碎片在整个段落内贪心打包到 maxChars。
     * 与 [splitDetailed] 的差别：不会因为某一句放不下就把前面只装了一句的块提前封口，
     * 也不会把超长句拆出的子块单独成块——每个块都尽量装满，减少原生侧每个分段都要重复的
     * prompt 预填充与 Flow 前缀计算（固定开销约数秒/段），同时块内仍保持语义完整、在标点处断开。
     * 段落（换行）仍是硬边界，不跨段合并。
     */
    fun splitPackedDetailed(text: String, maxChars: Int = 64): List<SpeechChunk> {
        val norm = normalize(text)
        if (norm.isEmpty()) return emptyList()
        val limit = maxChars.coerceAtLeast(16)
        val out = ArrayList<SpeechChunk>()
        var first = true
        for (paragraph in norm.split('\n')) {
            val p = paragraph.trim()
            if (p.isEmpty()) continue
            val fragments = ArrayList<String>()
            for (sentence in splitSentences(p)) {
                val s = sentence.trim()
                if (s.isEmpty()) continue
                // 即使整句能装下也先拆到逗号级子句，才能在「整句 + 下句前半」之间重新配平，避免 17+64+19 这种原生三段
                val clauses = splitClauses(s)
                if (clauses.size <= 1 && s.length > limit) {
                    fragments.addAll(hardSplit(s, limit))
                } else {
                    for (clause in clauses) {
                        val c = clause.trim()
                        if (c.isEmpty()) continue
                        if (c.length <= limit) fragments.add(c) else fragments.addAll(hardSplit(c, limit))
                    }
                }
            }
            val packed = mergePieces(fragments, limit).toMutableList()
            // 末尾过短（<= 12 字且并后不超过 72 字）时并回上一块，避免超短尾块单独触发一次昂贵的原生分段
            if (packed.size >= 2) {
                val tail = packed.last()
                val prev = packed[packed.size - 2]
                if (tail.length <= 12 && prev.length + tail.length <= 72) {
                    packed[packed.size - 2] = prev + separator(prev.last(), tail.first()) + tail
                    packed.removeAt(packed.size - 1)
                }
            }
            for (i in packed.indices) {
                val boundary = when {
                    first -> SpeechBoundary.NONE
                    i == 0 -> SpeechBoundary.PARAGRAPH
                    else -> boundaryAfter(packed[i - 1])
                }
                out.add(SpeechChunk(packed[i], boundary))
                first = false
            }
        }
        return out
    }
    /**
     * Qwen3 专用均衡打包：
     * - 允许把相邻短段落/短句拼进同一块，避免对话体、多段长文产生大量 5–15 字的超短块；
     * - 先确定最少块数 n = ceil(总字数 / maxChars)，再把语义片段按近似均分的目标长度 target = ceil(总字数 / n)
     *   贪心打包；相同块数下让每块尽量等长，降低 Qwen3 CPU Talker 块内自回归尾段成本与短尾块开销；
     * - 块内按句/逗号片段边界断句，段落之间即使没有标点也会补一个停顿分隔，不改变可朗读内容。
     */
    fun splitQwenDetailed(text: String, maxChars: Int = 96): List<SpeechChunk> {
        val norm = normalize(text)
        if (norm.isEmpty()) return emptyList()
        val limit = maxChars.coerceAtLeast(16)
        val pieces = ArrayList<QwenPiece>()
        var paragraphIndex = 0
        for (paragraph in norm.split('\n')) {
            val p = paragraph.trim()
            if (p.isEmpty()) continue
            val sub = splitQwenPieces(p, paragraphIndex, limit)
            if (sub.isNotEmpty()) {
                pieces.addAll(sub)
                paragraphIndex++
            }
        }
        return packQwenPieces(pieces, limit).map { SpeechChunk(it.text, it.boundaryBefore) }
    }

    /** Qwen3 打包前的语义片段，start/end 为输入文本内偏移；pack 后 textStart/textEnd 指向打包块内偏移。 */
    data class QwenPiece(
        val text: String,
        val start: Int,
        val end: Int,
        val paragraphIndex: Int = 0,
        val paragraphStart: Boolean = false,
        val textStart: Int = 0,
        val textEnd: Int = 0
    )

    data class QwenPackedChunk(
        val text: String,
        val boundaryBefore: SpeechBoundary,
        val pieces: List<QwenPiece>
    )

    /**
     * 把一段文本拆成 Qwen3 可重排的语义片段（句→逗号子句→硬切），并保留每个片段在 paragraph 内的原始偏移。
     * 纯标点/无发音内容片段会跳过，不单独占一个合成块。
     */
    fun splitQwenPieces(paragraph: String, paragraphIndex: Int = 0, maxChars: Int = 96): List<QwenPiece> {
        val raw = paragraph
        val text = raw.trim()
        if (text.isEmpty()) return emptyList()
        val base = raw.indexOf(text).coerceAtLeast(0)
        val limit = maxChars.coerceAtLeast(16)
        val out = ArrayList<QwenPiece>()
        var sentenceCursor = 0
        for (sentence in splitSentences(text)) {
            val s = sentence.trim()
            if (s.isEmpty()) continue
            val sStart = findPieceStart(text, s, sentenceCursor)
            val sEnd = (sStart + s.length).coerceAtMost(text.length)
            sentenceCursor = sEnd
            val clauses = splitClauses(s)
            val parts = ArrayList<String>()
            if (clauses.size <= 1 && s.length > limit) {
                parts.addAll(hardSplit(s, limit))
            } else {
                for (clause in clauses) {
                    val c = clause.trim()
                    if (c.isEmpty()) continue
                    if (c.length <= limit) parts.add(c) else parts.addAll(hardSplit(c, limit))
                }
            }
            var partCursor = 0
            for (part in parts) {
                val t = part.trim()
                if (t.isEmpty() || !hasSpeakable(t)) continue
                val local = findPieceStart(s, t, partCursor)
                val localEnd = (local + t.length).coerceAtMost(s.length)
                partCursor = localEnd
                out.add(
                    QwenPiece(
                        text = t,
                        start = base + sStart + local,
                        end = base + sStart + localEnd,
                        paragraphIndex = paragraphIndex,
                        paragraphStart = out.isEmpty()
                    )
                )
            }
        }
        return out
    }

    /** 按最少块数均衡打包 [splitQwenPieces] 的片段；允许跨段落合并短片段。 */
    fun packQwenPieces(pieces: List<QwenPiece>, maxChars: Int = 96): List<QwenPackedChunk> {
        if (pieces.isEmpty()) return emptyList()
        val limit = maxChars.coerceAtLeast(16)
        val total = pieces.sumOf { it.text.length }.coerceAtLeast(1)
        val count = ((total + limit - 1) / limit).coerceAtLeast(1)
        val target = ((total + count - 1) / count).coerceIn(1, limit)
        // 极长且没有标点的片段（拆到 limit 后仍远大于均衡目标）再按 target 均衡拆开，
        // 避免 96+2 这类“大块 + 超短尾块”无法配平。
        val balancedPieces = ArrayList<QwenPiece>(pieces.size)
        for (piece in pieces) {
            if (piece.text.length <= target) {
                balancedPieces.add(piece)
                continue
            }
            val parts = hardSplit(piece.text, target)
            var cursor = 0
            for ((index, part) in parts.withIndex()) {
                val local = findPieceStart(piece.text, part, cursor)
                cursor = (local + part.length).coerceAtMost(piece.text.length)
                balancedPieces.add(
                    piece.copy(
                        text = part,
                        start = piece.start + local,
                        end = piece.start + local + part.length,
                        paragraphStart = piece.paragraphStart && index == 0
                    )
                )
            }
        }
        val packed = ArrayList<PackedBuilder>()
        var current: PackedBuilder? = null
        for (piece in balancedPieces) {
            val cur = current
            if (cur == null) {
                current = PackedBuilder(piece)
                continue
            }
            val sep = separatorFor(cur.lastPiece, piece)
            if (cur.text.length + sep.length + piece.text.length > target) {
                packed.add(cur)
                current = PackedBuilder(piece)
            } else {
                cur.append(sep, piece)
            }
        }
        current?.let { packed.add(it) }

        // 末尾碎片过短且并回上一块仍不超过 maxChars 时合并，避免 96+4 这类超短尾块触发一次完整合成。
        if (packed.size >= 2) {
            val tail = packed.last()
            val prev = packed[packed.size - 2]
            val sep = separatorFor(prev.lastPiece, tail.firstPiece)
            val mergeThreshold = maxOf(12, target / 2)
            if (tail.text.length <= mergeThreshold && prev.text.length + sep.length + tail.text.length <= limit) {
                prev.appendChunk(sep, tail)
                packed.removeAt(packed.size - 1)
            }
        }

        val out = ArrayList<QwenPackedChunk>(packed.size)
        for (i in packed.indices) {
            val chunk = packed[i]
            val first = chunk.firstPiece
            val boundary = when {
                i == 0 -> SpeechBoundary.NONE
                first.paragraphStart -> SpeechBoundary.PARAGRAPH
                else -> boundaryAfter(packed[i - 1].text.toString())
            }
            out.add(QwenPackedChunk(chunk.text.toString(), boundary, chunk.pieces.toList()))
        }
        return out
    }

    private class PackedBuilder(first: QwenPiece) {
        val text = StringBuilder(first.text)
        val pieces = ArrayList<QwenPiece>()
        val firstPiece get() = pieces.first()
        val lastPiece get() = pieces.last()

        init {
            pieces.add(first.copy(textStart = 0, textEnd = text.length))
        }

        fun append(sep: String, piece: QwenPiece) {
            if (sep.isNotEmpty()) text.append(sep)
            val textStart = text.length
            text.append(piece.text)
            pieces.add(piece.copy(textStart = textStart, textEnd = text.length))
        }

        fun appendChunk(sep: String, other: PackedBuilder) {
            if (sep.isNotEmpty()) text.append(sep)
            val otherOffset = text.length
            text.append(other.text)
            for (piece in other.pieces) {
                pieces.add(piece.copy(
                    textStart = otherOffset + piece.textStart,
                    textEnd = otherOffset + piece.textEnd
                ))
            }
        }
    }

    private fun separatorFor(prev: QwenPiece, next: QwenPiece): String {
        val last = prev.text.lastOrNull() ?: return ""
        val first = next.text.firstOrNull() ?: return ""
        val base = separator(last, first)
        if (!next.paragraphStart || base.isNotEmpty()) return base
        if (last.isWhitespace() || first.isWhitespace()) return ""
        if (endsWithPause(last) || first in CLOSERS) return ""
        // 段落末尾没有标点且下一段直接以正文开头时补一个逗号，保证合并后仍有可闻停顿。
        return "，"
    }

    private fun endsWithPause(c: Char): Boolean =
        c == '.' || PRIMARY.contains(c) || SECONDARY.contains(c) || CLOSERS.contains(c)

    private fun findPieceStart(text: String, piece: String, from: Int): Int {
        val idx = text.indexOf(piece, from.coerceIn(0, text.length))
        if (idx >= 0) return idx
        val first = piece.firstOrNull() ?: return from.coerceIn(0, text.length)
        val fallback = text.indexOf(first, from.coerceIn(0, text.length))
        return if (fallback >= 0) fallback else from.coerceIn(0, text.length)
    }

    /** 根据前一块末尾的标点判断下一块的停顿类型（段落边界由调用方单独标记）。 */
    private fun boundaryAfter(prev: String): SpeechBoundary {
        var end = prev.length - 1
        while (end >= 0 && (prev[end].isWhitespace() || CLOSERS.contains(prev[end]))) end--
        if (end < 0) return SpeechBoundary.HARD
        val c = prev[end]
        return when {
            c == '.' || PRIMARY.contains(c) -> SpeechBoundary.SENTENCE
            SECONDARY.contains(c) -> SpeechBoundary.CLAUSE
            else -> SpeechBoundary.HARD
        }
    }

    private fun splitParagraph(text: String, limit: Int): List<String> {
        val sentences = splitSentences(text)
        val chunks = ArrayList<String>()
        val sb = StringBuilder()
        fun flush() {
            val s = sb.toString().trim()
            if (s.isNotEmpty() && hasSpeakable(s)) chunks.add(s)
            sb.setLength(0)
        }
        for (sentence in sentences) {
            val s = sentence.trim()
            if (s.isEmpty()) continue
            if (!hasSpeakable(s)) {
                // 纯标点/符号片段（如独立一行的“……”）不单独成块，附到相邻文本上
                sb.append(s)
                continue
            }
            if (s.length > limit) {
                if (sb.isNotEmpty()) {
                    if (hasSpeakable(sb)) {
                        flush()
                    } else {
                        val prefix = sb.toString()
                        sb.setLength(0)
                        val parts = splitLong(s, limit)
                        if (parts.isNotEmpty()) {
                            chunks.add(prefix + parts.first())
                            chunks.addAll(parts.drop(1))
                        }
                        continue
                    }
                }
                chunks.addAll(splitLong(s, limit))
                continue
            }
            if (sb.isEmpty()) {
                sb.append(s)
            } else {
                val sep = separator(sb.last(), s.first())
                if (sb.length + sep.length + s.length > limit) {
                    // 当前块如果只有悬空的纯标点，不能单独 flush 成一段
                    if (!hasSpeakable(sb)) {
                        val prefix = sb.toString()
                        sb.setLength(0)
                        sb.append(prefix).append(s)
                    } else {
                        flush()
                        sb.append(s)
                    }
                } else {
                    sb.append(sep).append(s)
                }
            }
        }
        flush()
        return chunks
    }

    private fun mergePieces(parts: List<String>, limit: Int): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        fun flush() {
            val s = sb.toString().trim()
            if (s.isNotEmpty()) out.add(s)
            sb.setLength(0)
        }
        for (p in parts) {
            val s = p.trim()
            if (s.isEmpty()) continue
            if (sb.isEmpty()) {
                sb.append(s)
            } else {
                val sep = separator(sb.last(), s.first())
                if (sb.length + sep.length + s.length <= limit) {
                    sb.append(sep).append(s)
                } else {
                    flush()
                    sb.append(s)
                }
            }
        }
        flush()
        return out
    }

    private fun hasSpeakable(s: CharSequence): Boolean = s.any { it.isLetterOrDigit() }

    private fun separator(prev: Char, next: Char): String {
        if (prev.isWhitespace() || next.isWhitespace()) return ""
        val prevEndsWord = isAsciiWord(prev) || prev in ASCII_TRAILING
        return if (prevEndsWord && next.isLetterOrDigit()) " " else ""
    }

    private fun isAsciiWord(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

    private fun splitSentences(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            sb.append(c)
            var consumeTo = -1
            if (c == '.') {
                var j = i
                while (j < text.length && text[j] == '.') j++
                if (isPeriodBoundary(text, i, j)) {
                    // 英文句号/省略号：把同一串点与右引号/右括号一起并入本句
                    while (j < text.length && (text[j] == '.' || CLOSERS.contains(text[j]))) {
                        sb.append(text[j])
                        j++
                    }
                    consumeTo = j
                }
            } else if (PRIMARY.contains(c)) {
                var j = i + 1
                while (j < text.length && (PRIMARY.contains(text[j]) || CLOSERS.contains(text[j]))) {
                    sb.append(text[j])
                    j++
                }
                consumeTo = j
            }
            if (consumeTo > i) {
                val s = sb.toString().trim()
                if (s.isNotEmpty()) out.add(s)
                sb.setLength(0)
                i = consumeTo
                continue
            }
            i++
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }

    /**
     * 判断从 start 到 end（不含）的连续点号是否构成英文句末边界。
     * 保护小数（3.14）、域名/版本号（example.com、v1.2）、缩写（Mr. / Dr. / e.g. / U.S. / 姓名首字母）。
     */
    private fun isPeriodBoundary(text: String, start: Int, end: Int): Boolean {
        val dots = end - start
        var j = end
        while (j < text.length && CLOSERS.contains(text[j])) j++
        if (dots >= 3) return true
        if (j >= text.length) return tokenAllowsBoundary(text, start)
        val after = text[j]
        if (after != ' ' && after != '\t' && after != '\n') return false
        if (dots >= 2) return true
        return tokenAllowsBoundary(text, start)
    }

    private fun tokenAllowsBoundary(text: String, dotIndex: Int): Boolean {
        var s = dotIndex - 1
        while (s >= 0 && (text[s].isLetterOrDigit() || text[s] == '.')) s--
        val token = text.substring(s + 1, dotIndex)
        if (token.isEmpty()) return false
        // e.g / i.e / U.S 这类内含点号的缩写不拆
        if (token.contains('.')) return false
        val lower = token.lowercase()
        if (lower in ABBREVIATIONS) return false
        // 单字母首字母（如 J. K. Rowling）不拆
        if (token.length == 1 && token[0].isUpperCase()) return false
        return true
    }

    private fun splitLong(text: String, limit: Int): List<String> {
        val clauses = splitClauses(text)
        if (clauses.size <= 1 && text.length > limit) return hardSplit(text, limit)
        val out = ArrayList<String>()
        val sb = StringBuilder()
        fun flush() {
            val s = sb.toString().trim()
            if (s.isNotEmpty()) out.add(s)
            sb.setLength(0)
        }
        for (clause in clauses) {
            val c = clause.trim()
            if (c.isEmpty()) continue
            if (!hasSpeakable(c)) {
                sb.append(c)
                continue
            }
            if (c.length > limit) {
                if (sb.isNotEmpty()) {
                    if (hasSpeakable(sb)) {
                        flush()
                    } else {
                        val prefix = sb.toString()
                        sb.setLength(0)
                        val parts = hardSplit(c, limit)
                        if (parts.isNotEmpty()) {
                            out.add(prefix + parts.first())
                            out.addAll(parts.drop(1))
                        }
                        continue
                    }
                }
                out.addAll(hardSplit(c, limit))
                continue
            }
            if (sb.isEmpty()) {
                sb.append(c)
            } else {
                val sep = separator(sb.last(), c.first())
                if (sb.length + sep.length + c.length > limit) {
                    if (!hasSpeakable(sb)) {
                        val prefix = sb.toString()
                        sb.setLength(0)
                        sb.append(prefix).append(c)
                    } else {
                        flush()
                        sb.append(c)
                    }
                } else {
                    sb.append(sep).append(c)
                }
            }
        }
        flush()
        return out
    }

    private fun splitClauses(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            sb.append(c)
            if (SECONDARY.contains(c)) {
                var j = i + 1
                while (j < text.length && (SECONDARY.contains(text[j]) || CLOSERS.contains(text[j]) || PRIMARY.contains(text[j]))) {
                    sb.append(text[j])
                    j++
                }
                val s = sb.toString().trim()
                if (s.isNotEmpty()) out.add(s)
                sb.setLength(0)
                i = j
                continue
            }
            i++
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }

    private fun hardSplit(text: String, limit: Int): List<String> {
        val out = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(text.length, start + limit)
            if (end < text.length) {
                // 切点后紧跟标点/右引号时并入当前块，避免下一块以“。”、“，”或右引号开头
                var attach = end
                while (attach < text.length && isTrailingPunctuation(text, attach)) attach++
                if (attach > end) {
                    end = attach
                } else {
                    // 英文尽量在空格处断开，避免把单词或域名劈成两半
                    val space = text.lastIndexOf(' ', end - 1)
                    if (space > start && isAsciiWord(text[space - 1]) &&
                        space + 1 < text.length && isAsciiWord(text[space + 1])
                    ) {
                        end = space
                    }
                }
            }
            val part = text.substring(start, end).trim()
            if (part.isNotEmpty()) out.add(part)
            start = end
        }
        return out
    }

    private fun isTrailingPunctuation(text: String, index: Int): Boolean {
        val c = text[index]
        if (c == '.') {
            // 避开域名/小数点内部：只有句点后面不是字母数字时才归入前一块
            return index + 1 >= text.length || !text[index + 1].isLetterOrDigit()
        }
        return PRIMARY.contains(c) || SECONDARY.contains(c) || CLOSERS.contains(c)
    }

    /** 粗略估算中文朗读时长（秒），用于界面提示。 */
    fun estimateSpeechSeconds(text: String): Int {
        val norm = normalize(text)
        if (norm.isEmpty()) return 0
        var cjk = 0
        var words = 0
        var inWord = false
        for (c in norm) {
            when {
                c.code in 0x4E00..0x9FFF -> {
                    cjk++
                    inWord = false
                }
                c.isLetterOrDigit() -> {
                    if (!inWord) {
                        words++
                        inWord = true
                    }
                }
                else -> inWord = false
            }
        }
        val sec = cjk / 4.4f + words / 2.7f
        return kotlin.math.ceil(sec.toDouble()).toInt().coerceAtLeast(if (norm.isEmpty()) 0 else 1)
    }
}