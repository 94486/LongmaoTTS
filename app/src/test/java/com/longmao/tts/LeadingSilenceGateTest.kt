package com.longmao.tts

import com.longmao.tts.tts.LeadingSilenceGate
import org.junit.Assert.assertEquals
import org.junit.Test

class LeadingSilenceGateTest {

    private val sr = 44100

    private fun sine(count: Int, amp: Float = 0.1f): FloatArray =
        FloatArray(count) { i -> (amp * kotlin.math.sin(2 * Math.PI * 220 * i / sr)).toFloat() }

    private fun assertSamples(expected: FloatArray, actual: FloatArray) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("sample[$i]", expected[i].toDouble(), actual[i].toDouble(), 1e-7)
        }
    }

    @Test
    fun dropsLeadingSilenceAcrossChunksAndKeepsPreRoll() {
        val gate = LeadingSilenceGate(sr)
        val silence = FloatArray(7056 * 3)
        assertEquals(0, gate.feed(silence).size)
        assertEquals(silence.size, gate.droppedSamples)

        val speech = sine(7056)
        val out = gate.feed(speech)
        // 首片即起音：保留 10ms 预卷 + 整片语音
        assertEquals(441 + speech.size, out.size)
        assertEquals(silence.size - 441, gate.droppedSamples)
        assertSamples(speech, out.copyOfRange(441, out.size))
    }

    @Test
    fun stripsSilentPrefixInsideFirstAudibleChunk() {
        val gate = LeadingSilenceGate(sr)
        val audio = FloatArray(7056)
        val speech = sine(3976)
        // 放在 5ms 检窗边界上（220 * 14 = 3080），起音点可被精确找到
        System.arraycopy(speech, 0, audio, 3080, speech.size)
        val out = gate.feed(audio)
        // 从起音前 10ms 开始输出，因此长度为 3976 + 441
        assertEquals(3976 + 441, out.size)
        assertEquals(3080 - 441, gate.droppedSamples)
        assertSamples(speech, out.copyOfRange(441, out.size))
    }

    @Test
    fun passesSubsequentChunksThroughUnchanged() {
        val gate = LeadingSilenceGate(sr)
        val first = FloatArray(7056).also { it[0] = 0.05f }
        gate.feed(first)
        val next = sine(7056)
        assertSamples(next, gate.feed(next))
        assertEquals(0, gate.droppedSamples)
    }
}