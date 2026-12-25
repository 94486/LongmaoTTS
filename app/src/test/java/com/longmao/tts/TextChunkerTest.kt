package com.longmao.tts

import com.longmao.tts.tts.SpeechBoundary
import com.longmao.tts.tts.SpeechPauses
import com.longmao.tts.tts.TextChunker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextChunkerTest {

    @Test
    fun packedChunkerBalancesAcrossSentencesForCosyVoice() {
        val text = "清晨的阳光照进窗户，屋里亮了起来。傍晚的时候我们沿着湖边慢慢散步，看见天边的云被晚霞染成了橘红色，远处的山也慢慢暗了下来，湖面上泛起层层波纹，大家都在开心地拍照。夜里我们回到家里，还在回味今天的风景。"
        val chunks = TextChunker.splitPackedDetailed(text, 64)
        assertEquals(listOf(61, 39), chunks.map { it.text.length })
        assertEquals(text, chunks.joinToString("") { it.text })
    }

    @Test
    fun packedChunkerKeepsParagraphsSeparate() {
        val chunks = TextChunker.splitPackedDetailed("第一段。\n第二段。", 64)
        assertEquals(listOf("第一段。", "第二段。"), chunks.map { it.text })
        assertEquals(SpeechBoundary.PARAGRAPH, chunks[1].boundaryBefore)
    }

    @Test
    fun qwenChunkerMergesTinyParagraphsAcrossLines() {
        val text = "第一段。\n第二段。\n第三段。"
        val chunks = TextChunker.splitQwenDetailed(text, 96)
        assertEquals(listOf("第一段。第二段。第三段。"), chunks.map { it.text })
        assertEquals(SpeechBoundary.NONE, chunks.first().boundaryBefore)
    }

    @Test
    fun qwenChunkerBalances105CharsIntoTwoEvenBlocks() {
        val text = "春风吹过田野，带来花草的清香。".repeat(7) // 105 字
        val chunks = TextChunker.splitQwenDetailed(text, 96)
        assertEquals(2, chunks.size)
        val lens = chunks.map { it.text.length }
        assertTrue("lens=$lens", lens.all { it in 40..70 })
        assertTrue("lens=$lens", lens.max() - lens.min() <= 24)
        assertEquals(text, chunks.joinToString("") { it.text })
    }

    @Test
    fun qwenChunkerBalances270CharsIntoThreeBlocksBelowLimit() {
        val text = "春风吹过田野，带来花草的清香。".repeat(18) // 270 字
        val chunks = TextChunker.splitQwenDetailed(text, 96)
        assertEquals(3, chunks.size)
        val lens = chunks.map { it.text.length }
        assertTrue("lens=$lens", lens.all { it in 80..96 })
        assertTrue("lens=$lens", lens.max() - lens.min() <= 16)
        assertEquals(text, chunks.joinToString("") { it.text })
    }

    @Test
    fun qwenChunkerAvoids96Plus4TinyTailOn100Chars() {
        val text = "山".repeat(96) + "水。"
        val chunks = TextChunker.splitQwenDetailed(text, 96)
        assertEquals(2, chunks.size)
        assertTrue("lens=${chunks.map { it.text.length }}", chunks.all { it.text.length in 40..60 })
        assertEquals(text, chunks.joinToString("") { it.text })
    }

    @Test
    fun qwenChunkerInsertsPauseBetweenUnpunctuatedShortParagraphs() {
        val pieces = TextChunker.splitQwenPieces("你好", 0) + TextChunker.splitQwenPieces("再见", 1)
        val packed = TextChunker.packQwenPieces(pieces, 96)
        assertEquals(listOf("你好，再见"), packed.map { it.text })
        assertEquals(2, packed.first().pieces.size)
        assertEquals("你好", packed.first().text.substring(
            packed.first().pieces[0].textStart, packed.first().pieces[0].textEnd
        ))
        assertEquals("再见", packed.first().text.substring(
            packed.first().pieces[1].textStart, packed.first().pieces[1].textEnd
        ))
    }

    @Test
    fun blankTextGivesNoChunks() {
        assertTrue(TextChunker.split("   \n\t ").isEmpty())
    }

    @Test
    fun shortTextStaysInOneChunk() {
        val text = "你好，欢迎使用龙猫TTS。"
        val chunks = TextChunker.split(text)
        assertEquals(listOf(text), chunks)
    }

    @Test
    fun longChineseTextSplitsWithinLimitAndKeepsAllChars() {
        val sentence = "傍晚的风从窗边吹进来，屋里一下子安静了。"
        val text = (1..12).joinToString("") { sentence }
        val chunks = TextChunker.split(text, 72)
        assertTrue("chunks=${chunks.size}", chunks.size > 1)
        for (c in chunks) {
            assertTrue("len=${c.length} :: $c", c.length <= 72)
            assertTrue(c.isNotEmpty())
        }
        val joined = chunks.joinToString("")
        assertEquals(text.replace("\n", ""), joined.replace("\n", ""))
    }

    @Test
    fun longSentenceWithoutPunctuationIsHardSplit() {
        val text = "测".repeat(200)
        val chunks = TextChunker.split(text, 60)
        assertTrue(chunks.size >= 4)
        for (c in chunks) assertTrue(c.length <= 60)
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun englishTextSplitsAtSpaces() {
        val text = "The quick brown fox jumps over the lazy dog and keeps running through the quiet forest until the sun goes down behind the mountains."
        val chunks = TextChunker.split(text, 48)
        for (c in chunks) {
            assertTrue(c.length <= 48)
            assertTrue("should not start with space: '$c'", !c.startsWith(" "))
        }
        assertEquals(text.replace(Regex("\\s+"), ""), chunks.joinToString("").replace(Regex("\\s+"), ""))
    }

    @Test
    fun normalizeCollapsesWhitespaceAndZeroWidth() {
        val text = "  第一行\u200B 内容  \r\n\r\n\r\n  第二行  "
        assertEquals("第一行 内容\n第二行", TextChunker.normalize(text))
    }

    @Test
    fun estimateSpeechSecondsGrowsWithLength() {
        val short = TextChunker.estimateSpeechSeconds("你好。")
        val long = TextChunker.estimateSpeechSeconds("你好。".repeat(20))
        assertTrue(short >= 1)
        assertTrue(long > short * 5)
    }

    @Test
    fun streamingSplitShortensOnlyTheFirstChunkOfLongText() {
        val sentence = "傍晚的风从窗边吹进来，屋里一下子安静了。"
        val text = (1..12).joinToString("") { sentence }
        val normal = TextChunker.split(text, 72)
        val stream = TextChunker.splitStreaming(text)
        assertTrue(normal.size > 1)
        assertTrue("stream=${stream.size}", stream.size > 1)
        assertTrue("first=${stream.first().length}", stream.first().length <= TextChunker.FIRST_CHUNK_CHARS)
        assertTrue(stream.first().isNotEmpty())
        for (c in stream) {
            assertTrue("len=${c.length} :: $c", c.length <= 72)
            assertTrue(c.isNotEmpty())
        }
        assertEquals(text, normal.joinToString(""))
        assertEquals(text, stream.joinToString(""))
    }

    @Test
    fun streamingSplitKeepsSingleChunkUntouched() {
        val text = "你好，欢迎使用龙猫TTS。"
        assertEquals(listOf(text), TextChunker.splitStreaming(text))
    }

    @Test
    fun streamingSplitShortensSingleChunkWithMultipleSentences() {
        val text = "傍晚的风从窗边吹进来，屋里一下子安静了。你好，我是你的离线声音助手，很高兴在这里和你聊天。"
        val normal = TextChunker.split(text, 72)
        assertEquals(listOf(text), normal)
        val detailed = TextChunker.splitStreamingDetailed(text)
        assertEquals(2, detailed.size)
        assertEquals("傍晚的风从窗边吹进来，屋里一下子安静了。", detailed[0].text)
        assertEquals("你好，我是你的离线声音助手，很高兴在这里和你聊天。", detailed[1].text)
        assertEquals(SpeechBoundary.SENTENCE, detailed[1].boundaryBefore)
        assertEquals(text, detailed.joinToString("") { it.text })
    }

    @Test
    fun streamingSplitKeepsSingleSentenceUntouched() {
        val text = "傍晚的风从窗边轻轻吹进来，把桌上的书页翻得沙沙作响，我放下手里的茶杯，抬头看见天边的云慢慢染成了橘红色。"
        assertEquals(1, TextChunker.splitStreamingDetailed(text).size)
    }

    @Test
    fun streamingSplitEnglishKeepsWordsAndCharOrder() {
        val text = "The quick brown fox jumps over the lazy dog. " +
            "It keeps running through the quiet forest until the sun goes down behind the mountains. " +
            "Everyone watching from the valley wonders where such a small animal finds so much energy."
        val normal = TextChunker.split(text, 72)
        val stream = TextChunker.splitStreaming(text)
        assertTrue(normal.size > 1)
        assertTrue(stream.first().length <= 72)
        // 首句完整保留，不能在句中/单词中间硬切
        assertTrue("first=${stream.first()}", stream.first().endsWith("."))
        for (c in stream) {
            assertTrue(c.length <= 72)
            assertTrue(!c.startsWith(" ") && !c.endsWith(" "))
        }
        assertEquals(
            text.replace(Regex("\\s+"), ""),
            stream.joinToString("").replace(Regex("\\s+"), "")
        )
        // 英文分词处需要保留空格，不能把相邻单词粘在一起
        assertTrue(stream.none { Regex("[a-zA-Z][a-z]?[A-Z]").containsMatchIn(it) })
    }

    @Test
    fun streamingSplitDoesNotCutInsideLongFirstSentence() {
        val text = "测".repeat(150)
        val normal = TextChunker.split(text, 72)
        val stream = TextChunker.splitStreaming(text)
        assertEquals(normal, stream)
        assertEquals(72, stream.first().length)
        for (c in stream) assertTrue(c.length <= 72)
        assertEquals(text, stream.joinToString(""))
    }

    @Test
    fun englishSentencesKeepSpacesWhenMergedOrSeparated() {
        val text = "Hello world. This is fine! Nice to meet you."
        assertEquals(listOf(text), TextChunker.split(text, 72))
        assertEquals(
            listOf("Hello world.", "This is fine!", "Nice to meet you."),
            TextChunker.split(text, 22)
        )
    }

    @Test
    fun englishPeriodRespectsAbbreviationsDecimalsAndDomains() {
        val text = "Dr. Smith paid 3.14 dollars at example.com today. He left."
        val chunks = TextChunker.split(text, 30)
        assertTrue(chunks.all { it.length <= 30 })
        assertTrue("Dr. 不应被拆开: $chunks", chunks.none { it == "Dr." || it.startsWith("Smith") })
        assertTrue("小数不应被拆开: $chunks", chunks.any { it.contains("3.14") })
        assertTrue("域名不应被拆开: $chunks", chunks.any { it.contains("example.com") })
        assertEquals("He left.", chunks.last())
        assertEquals(
            text.replace(Regex("\\s+"), ""),
            chunks.joinToString("").replace(Regex("\\s+"), "")
        )
    }

    @Test
    fun paragraphsAreNotMergedIntoOneChunk() {
        val text = "第一段。\n第二段。"
        assertEquals(listOf("第一段。", "第二段。"), TextChunker.split(text, 72))
    }

    @Test
    fun sentenceClosersAndEllipsisStayWithPreviousSentence() {
        val text = "他说：“你好。”她回答：“再见！”"
        assertEquals(
            listOf("他说：“你好。”", "她回答：“再见！”"),
            TextChunker.split(text, 10)
        )
        assertEquals(
            listOf("我们在这里等一等……", "然后再一起出发吧。"),
            TextChunker.split("我们在这里等一等……然后再一起出发吧。", 16)
        )
    }

    @Test
    fun longSentenceBreaksAtClausePunctuationBeforeHardSplit() {
        val text = "第一段话很长很长，需要按逗号切开，然后再继续说完这一句话。"
        val chunks = TextChunker.split(text, 16)
        assertEquals(
            listOf("第一段话很长很长，", "需要按逗号切开，", "然后再继续说完这一句话。"),
            chunks
        )
    }

    @Test
    fun hardSplitKeepsTrailingPunctuationInPreviousChunk() {
        val text = "测".repeat(72) + "。" + "好".repeat(5)
        val chunks = TextChunker.split(text, 72)
        assertEquals(2, chunks.size)
        assertTrue(chunks[0].endsWith("。"))
        assertTrue("下一块不应以标点开头: ${chunks[1]}", !chunks[1].startsWith("。"))
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun punctuationOnlyParagraphIsDropped() {
        val chunks = TextChunker.split("……\n" + "测".repeat(80), 72)
        assertEquals(2, chunks.size)
        assertTrue(chunks.all { chunk -> chunk.any { it.isLetterOrDigit() } })
    }

    @Test
    fun detailedSplitLabelsParagraphAndSentenceBoundaries() {
        val first = "第一段内容。"
        val secondStart = "甲".repeat(40) + "。"
        val secondEnd = "乙".repeat(40) + "。"
        val chunks = TextChunker.splitDetailed("$first\n$secondStart$secondEnd", 72)
        assertEquals(listOf(first, secondStart, secondEnd), chunks.map { it.text })
        assertEquals(
            listOf(SpeechBoundary.NONE, SpeechBoundary.PARAGRAPH, SpeechBoundary.SENTENCE),
            chunks.map { it.boundaryBefore }
        )
    }

    @Test
    fun detailedSplitLabelsClauseAndHardBoundaries() {
        val clauses = TextChunker.splitDetailed("第一段话很长很长，需要按逗号切开，然后再继续说完这一句话。", 16)
        assertEquals(
            listOf(SpeechBoundary.NONE, SpeechBoundary.CLAUSE, SpeechBoundary.CLAUSE),
            clauses.map { it.boundaryBefore }
        )
        val hard = TextChunker.splitDetailed("测".repeat(150), 72)
        assertEquals(
            listOf(SpeechBoundary.NONE, SpeechBoundary.HARD, SpeechBoundary.HARD),
            hard.map { it.boundaryBefore }
        )
    }

    @Test
    fun streamingDetailedPreservesParagraphBoundary() {
        val text = "甲".repeat(40) + "。\n第二段。"
        val chunks = TextChunker.splitStreamingDetailed(text, 72, 16)
        assertEquals(2, chunks.size)
        assertEquals("甲".repeat(40) + "。", chunks.first().text)
        assertEquals("第二段。", chunks.last().text)
        assertEquals(
            listOf(SpeechBoundary.NONE, SpeechBoundary.PARAGRAPH),
            chunks.map { it.boundaryBefore }
        )
    }

    @Test
    fun documentedPauseSamplesMatchExpectedGaps() {
        fun gaps(chunks: List<com.longmao.tts.tts.SpeechChunk>): List<Int> =
            chunks.drop(1).map { SpeechPauses.gapMs(it.boundaryBefore) }

        val paragraph = "第一段朗读测试。\n第二段朗读测试。"
        assertEquals(listOf(360), gaps(TextChunker.splitStreamingDetailed(paragraph)))

        val sentence = "清晨的阳光照进窗户，屋里亮了起来。" +
            "傍晚的时候我们沿着湖边慢慢散步，看见天边的云被晚霞染成了橘红色，远处的山也慢慢暗了下来，" +
            "湖面上泛起层层波纹，大家都在开心地拍照。夜里我们回到家里，还在回味今天的风景。"
        assertEquals(listOf(220, 220), gaps(TextChunker.splitStreamingDetailed(sentence)))
        assertEquals(listOf(220), gaps(TextChunker.splitDetailed(sentence, 96)))

        val clause = "今天早上我起得很早，洗漱完以后先去楼下买了一份热腾腾的早饭，然后沿着河边慢慢走到公园，" +
            "坐在长椅上看着来来往往的人群和湖面上游来游去的水鸟，听着树叶沙沙作响，" +
            "喝着温热的豆浆慢慢发呆，心里觉得特别平静。"
        assertEquals(listOf(90), gaps(TextChunker.splitStreamingDetailed(clause)))
        assertEquals(listOf(90), gaps(TextChunker.splitDetailed(clause, 72)))
        assertEquals(listOf(90), gaps(TextChunker.splitDetailed(clause, 96)))

        val hard = "测".repeat(120)
        assertEquals(listOf(60), gaps(TextChunker.splitStreamingDetailed(hard)))
        assertEquals(listOf(60), gaps(TextChunker.splitDetailed(hard, 96)))
    }

    @Test
    fun speechPausesOrderByBoundaryStrength() {
        assertEquals(0, SpeechPauses.gapMs(SpeechBoundary.NONE))
        assertEquals(60, SpeechPauses.gapMs(SpeechBoundary.HARD))
        assertEquals(90, SpeechPauses.gapMs(SpeechBoundary.CLAUSE))
        assertEquals(220, SpeechPauses.gapMs(SpeechBoundary.SENTENCE))
        assertEquals(360, SpeechPauses.gapMs(SpeechBoundary.PARAGRAPH))
        assertTrue(
            SpeechPauses.gapMs(SpeechBoundary.PARAGRAPH) >
                SpeechPauses.gapMs(SpeechBoundary.SENTENCE)
        )
        assertTrue(
            SpeechPauses.gapMs(SpeechBoundary.SENTENCE) >
                SpeechPauses.gapMs(SpeechBoundary.CLAUSE)
        )
        assertTrue(
            SpeechPauses.gapMs(SpeechBoundary.CLAUSE) >
                SpeechPauses.gapMs(SpeechBoundary.HARD)
        )
    }
}