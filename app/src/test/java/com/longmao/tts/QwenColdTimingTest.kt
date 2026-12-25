package com.longmao.tts

import com.longmao.tts.tts.QwenColdTiming
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QwenColdTimingTest {

    @Test
    fun coldFlagAndLogFieldsCoverAllSegments() {
        val cold = QwenColdTiming(
            loadMs = 1450, libsMs = 180, openMs = 1180, openAttempts = 1,
            switchMs = 60, prepMs = 70, firstCallMs = 420, firstChunkMs = 900,
            firstPcmMs = 420, firstPcmTotalMs = 1600
        )
        assertTrue(cold.cold)
        val line = cold.logFields()
        for (field in listOf(
            "cold=true", "loadMs=1450", "libsMs=180", "openMs=1180", "openAttempts=1",
            "switchMs=60", "prepMs=70", "firstCallMs=420", "firstChunkMs=900",
            "firstPcmMs=420", "firstPcmTotalMs=1600"
        )) {
            assertTrue("缺少字段 $field: $line", line.contains(field))
        }

        val warm = cold.copy(loadMs = 0, libsMs = 0, openMs = 0, openAttempts = 0)
        assertFalse(warm.cold)
        assertTrue(warm.logFields().startsWith("cold=false loadMs=0"))
    }
}