package com.longmao.tts

import com.longmao.tts.core.PlaybackTuning
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackTuningTest {
    @Test
    fun qwenPrebufferCoversStartupJitterAcrossAllPlaybackPaths() {
        assertEquals(1500, PlaybackTuning.QWEN_STUDIO_PREBUFFER_MS)
        assertEquals(2000, PlaybackTuning.QWEN_READER_PREBUFFER_MS)
        assertEquals(1000, PlaybackTuning.QWEN_SYSTEM_TTS_PREBUFFER_MS)
    }

    @Test
    fun voxPrebufferMatchesFragmentCadence() {
        assertEquals(1200, PlaybackTuning.VOX_STUDIO_PREBUFFER_MS)
        assertEquals(1500, PlaybackTuning.VOX_READER_PREBUFFER_MS)
        assertEquals(600, PlaybackTuning.VOX_SYSTEM_TTS_PREBUFFER_MS)
    }

    @Test
    fun streamBufferUsesPerEngineSizing() {
        assertEquals(1500, PlaybackTuning.QWEN_STREAM_BUFFER_MS)
        assertEquals(1000, PlaybackTuning.VOX_STREAM_BUFFER_MS)
    }
}