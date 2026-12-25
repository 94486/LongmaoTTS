package com.longmao.tts.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AudioSpanTimelineTest {
    private fun span(i: Int, start: Int, end: Int): AudioSpan = AudioSpan(
        chapterIndex = i / 100,
        chapterTitle = "ch${i / 100}",
        chapterUnitCount = 100,
        unitIndex = i,
        paragraphIndex = i,
        startMs = start,
        endMs = end,
        startOffset = i * 64,
        endOffset = i * 64 + 64
    )

    @Test
    fun locateMatchesLinearReferenceAndPrunesOldSpans() {
        val timeline = AudioSpanTimeline()
        val all = ArrayList<AudioSpan>()
        // 1000 个 span，每个 1000ms，切换点前后各留 2ms 边界，并带随机间隔。
        var t = 0
        for (i in 0 until 1000) {
            val gap = if (i % 7 == 0) 120 else 0
            val s = span(i, t + gap, t + gap + 1000)
            all.add(s)
            t = s.endMs
        }

        fun linearReference(pos: Int): AudioSpan {
            for ((idx, sp) in all.withIndex()) {
                if (pos < sp.endMs || idx == all.lastIndex) return sp
            }
            error("unreachable")
        }

        val rnd = Random(20261224)
        val probes = ArrayList<Int>()
        for (i in 0 until 3000) probes.add(rnd.nextInt(0, t + 5000))
        for (i in 0 until 1000) {
            probes.add(all[i].endMs - 1)
            probes.add(all[i].endMs)
            probes.add(all[i].startMs)
        }
        probes.sort()

        var nextToAppend = 0
        var maxRetained = 0
        for (pos in probes) {
            // 模拟真实预合成窗口：最多只把播放位置之后约 5 秒的 span 追加进时间线。
            while (nextToAppend < all.size &&
                (timeline.last() == null || timeline.last()!!.endMs <= pos + 5000)
            ) {
                timeline.add(all[nextToAppend++])
            }
            val got = timeline.locate(pos)!!
            val expected = linearReference(pos)
            assertEquals("pos=$pos", expected.unitIndex, got.unitIndex)
            val retained = timeline.retainedSize
            maxRetained = maxOf(maxRetained, retained)
            // 当前 span 前 1 个边界 + 当前 span + 5 秒预合成窗口（最多约 6 个 span）+ 余量。
            assertTrue("pos=$pos retained=$retained", retained <= 9)
        }
        assertTrue("expected maxRetained <= 9 but was $maxRetained", maxRetained <= 9)
        assertTrue("expected pruning to drop old spans", timeline.retainedSize < 10)
    }

    @Test
    fun locateOnEmptyAndBeyondEndMatchesOldBehavior() {
        val timeline = AudioSpanTimeline()
        assertNull(timeline.locate(0))
        timeline.add(span(0, 0, 500))
        timeline.add(span(1, 500, 1000))
        assertEquals(0, timeline.locate(0)?.unitIndex)
        assertEquals(0, timeline.locate(499)?.unitIndex)
        assertEquals(1, timeline.locate(500)?.unitIndex)
        assertEquals(1, timeline.locate(6000)?.unitIndex)
        assertEquals(1, timeline.last()?.unitIndex)
    }

    @Test
    fun replaceLastExtendsCurrentSpanAndClearResets() {
        val timeline = AudioSpanTimeline()
        val first = span(0, 0, 300)
        timeline.add(first)
        assertEquals(1, timeline.retainedSize)
        val extended = first.copy(endMs = 600, endOffset = 96)
        timeline.replaceLast(extended)
        assertEquals(1, timeline.retainedSize)
        assertEquals(0, timeline.locate(550)?.unitIndex)
        assertEquals(96, timeline.locate(550)?.endOffset)
        assertEquals(600, timeline.last()?.endMs)

        timeline.clear()
        assertTrue(timeline.isEmpty)
        assertNull(timeline.locate(0))
        assertNull(timeline.last())
        timeline.add(span(9, 0, 100))
        assertEquals(9, timeline.locate(50)?.unitIndex)
    }
}