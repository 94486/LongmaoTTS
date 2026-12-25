package com.longmao.tts.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmPrebufferTest {
    private fun packet(frames: Int, gapBeforeMs: Int = 0): SynthAudioPacket =
        SynthAudioPacket(FloatArray(frames), 24000, gapBeforeMs)

    @Test
    fun buffersUntilTargetMsAndPreservesOrder() {
        val prebuffer = PcmPrebuffer(1000)
        assertFalse(prebuffer.add(packet(12000, gapBeforeMs = 0)))
        assertFalse(prebuffer.isEmpty)

        assertTrue(prebuffer.add(packet(12000, gapBeforeMs = 80)))
        val drained = prebuffer.drain()
        assertEquals(2, drained.size)
        assertEquals(12000, drained[0].samples.size)
        assertEquals(0, drained[0].gapBeforeMs)
        assertEquals(12000, drained[1].samples.size)
        assertEquals(80, drained[1].gapBeforeMs)
        assertTrue(prebuffer.isEmpty)
        assertTrue(prebuffer.drain().isEmpty())
    }

    @Test
    fun shortUtteranceCanBeDrainedAtEnd() {
        val prebuffer = PcmPrebuffer(1000)
        assertFalse(prebuffer.add(packet(6000)))
        val drained = prebuffer.drain()
        assertEquals(1, drained.size)
        assertEquals(6000, drained[0].samples.size)
        assertTrue(prebuffer.isEmpty)
    }

    @Test
    fun zeroTargetIsImmediatelyReady() {
        val prebuffer = PcmPrebuffer(0)
        assertTrue(prebuffer.add(packet(240)))
        assertEquals(1, prebuffer.drain().size)
    }

    @Test
    fun clearDropsPendingPackets() {
        val prebuffer = PcmPrebuffer(1000)
        assertFalse(prebuffer.add(packet(4800)))
        prebuffer.clear()
        assertTrue(prebuffer.isEmpty)
        assertTrue(prebuffer.drain().isEmpty())
    }
}