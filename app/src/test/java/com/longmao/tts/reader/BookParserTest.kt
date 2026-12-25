package com.longmao.tts.reader

import com.longmao.tts.tts.SpeechBoundary
import com.longmao.tts.voice.VoiceCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class BookParserTest {
    @Test
    fun parsesChineseChapterHeadingsAndParagraphs() {
        val txt = """
            书名：测试书

            第一章 清晨
            清晨的阳光照进窗户。
            他伸了个懒腰。

            第二章 出发
            背包已经收拾好了。
        """.trimIndent()
        val book = BookParser.parse(txt, "测试书")
        assertEquals(2, book.chapters.size)
        assertEquals("第一章 清晨", book.chapters[0].title)
        assertEquals(listOf("清晨的阳光照进窗户。", "他伸了个懒腰。"), book.chapters[0].paragraphs.map { it.text })
        assertEquals("第二章 出发", book.chapters[1].title)
        // 第二段偏移需与章节拼接文本一致
        val ch = book.chapters[0]
        assertEquals("清晨的阳光照进窗户。\n他伸了个懒腰。", ch.text)
        assertEquals(ch.text.indexOf("他伸"), ch.paragraphs[1].startOffset)
    }

    @Test
    fun splitsLongTextWithoutHeadingsIntoSections() {
        val paras = (0 until 30).joinToString("\n") { "这是第${it + 1}段内容，" + "用来测试无章节标题时的自动分节。".repeat(8) }
        val book = BookParser.parse(paras, "无题书")
        assertTrue(book.chapters.size > 1)
        assertEquals("无题书", book.title)
        assertTrue(book.chapters.all { it.paragraphs.isNotEmpty() })
    }

    @Test
    fun buildsUnitsWithEngineChunkLimitAndParagraphBoundaries() {
        val longPara = "春风吹过田野，带来花草的清香。".repeat(8)
        val chapter = ReaderChapter(
            title = "第一章",
            paragraphs = listOf(
                ReaderParagraph(longPara, 0),
                ReaderParagraph("第二段很短。", longPara.length + 1)
            )
        )
        val voxUnits = BookParser.buildUnits(chapter, VoiceCompat.ENGINE_VOXCPM)
        assertTrue(voxUnits.isNotEmpty())
        assertTrue(voxUnits.all { it.text.length <= 64 })
        assertEquals(SpeechBoundary.NONE, voxUnits.first().boundaryBefore)
        assertTrue(voxUnits.any { it.boundaryBefore == SpeechBoundary.PARAGRAPH })
        assertTrue(voxUnits.all { it.startOffset >= 0 && it.endOffset >= it.startOffset })
        assertTrue(voxUnits.all { chapter.text.substring(it.startOffset, it.endOffset).isNotBlank() })

        val qwenUnits = BookParser.buildUnits(chapter, VoiceCompat.ENGINE_QWEN3)
        assertTrue(qwenUnits.isNotEmpty())
        assertTrue(qwenUnits.all { it.text.length <= 96 })
        assertTrue(qwenUnits.size <= voxUnits.size)
    }

    @Test
    fun qwenReadingUnitsPackShortDialogueParagraphsAndKeepSegmentMapping() {
        val paragraphs = (0 until 12).map { i ->
            "第${i + 1}句话。"
        }
        val chapter = ReaderChapter(
            title = "对话",
            paragraphs = paragraphs.mapIndexed { i, text ->
                // 12 段各 5–6 字，总长约 70 字，Qwen 应打包成 1–2 个单元而不是 12 个短单元
                ReaderParagraph(text, paragraphs.take(i).sumOf { it.length + 1 })
            }
        )
        val qwen = BookParser.buildUnits(chapter, VoiceCompat.ENGINE_QWEN3)
        val vox = BookParser.buildUnits(chapter, VoiceCompat.ENGINE_VOXCPM)
        assertEquals(12, vox.size)
        assertTrue("qwen=${qwen.map { it.text.length }}", qwen.size <= 2)
        assertTrue(qwen.all { it.text.length <= 96 })
        val segments = qwen.flatMap { it.segments }
        assertEquals(12, segments.size)
        for (seg in segments) {
            val p = chapter.paragraphs[seg.paragraphIndex]
            assertEquals(p.text, chapter.text.substring(seg.startOffset, seg.endOffset))
            val owner = qwen.first { seg in it.segments }
            assertEquals(
                p.text,
                owner.text.substring(seg.textStart, seg.textEnd)
            )
        }
        // 只有多段合并后的第一个单元需要验证 sliceFrom：从第 6 段起播应落在该段且不带前面的段落
        val multi = qwen.firstOrNull { it.segments.size > 3 }
        assertTrue("expected a multi-paragraph packed unit", multi != null)
        val target = multi!!.segments[3]
        val sliced = multi.sliceFrom(target.startOffset)
        assertEquals(target.paragraphIndex, sliced.paragraphIndex)
        assertEquals(target.startOffset, sliced.startOffset)
        assertTrue(sliced.text.startsWith(chapter.paragraphs[target.paragraphIndex].text))
        assertTrue(sliced.text.length <= multi.text.length)
        assertTrue(multi.segments.all { it.endOffset > it.startOffset })
    }

    @Test
    fun qwenReadingUnitsBalanceLongParagraphIntoEvenBlocks() {
        val longPara = "春风吹过田野，带来花草的清香。".repeat(18) // 270 字
        val chapter = ReaderChapter(
            title = "长段",
            paragraphs = listOf(ReaderParagraph(longPara, 0))
        )
        val units = BookParser.buildUnits(chapter, VoiceCompat.ENGINE_QWEN3)
        assertEquals(3, units.size)
        assertTrue("lens=${units.map { it.text.length }}", units.all { it.text.length in 80..96 })
        assertTrue(units.all { it.segments.isNotEmpty() && it.segments.all { seg -> seg.textEnd > seg.textStart } })
    }

    @Test
    fun decodesUtf8AndGb18030() {
        val text = "清晨的阳光照进窗户。"
        assertEquals(text, TxtImporter.decode(text.toByteArray(Charsets.UTF_8)))
        assertEquals(text, TxtImporter.decode(text.toByteArray(Charset.forName("GB18030"))))
        assertFalse(TxtImporter.decode(byteArrayOf()).isNotEmpty())
    }
}