package com.longmao.tts

import com.longmao.tts.core.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanTest {

    @Test
    fun threadOptionsIncludeDefaultAndFallbackToDefault() {
        val opts = Plan.threadOptions
        assertEquals(4, opts.size)
        assertTrue(opts.contains(Plan.defaultThreads))
        assertTrue(opts.all { it in 1..8 })
        assertEquals(Plan.defaultThreads, Plan.normalizeThreads(0))
        assertEquals(Plan.defaultThreads, Plan.normalizeThreads(99))
        assertEquals(opts.first(), Plan.normalizeThreads(opts.first()))
    }

    @Test
    fun eachPlanOffersFocusedThreadOptions() {
        if (Plan.id == Plan.SNAPDRAGON) {
            assertEquals(listOf(2, 3, 4, 6), Plan.threadOptions)
            assertEquals(4, Plan.defaultThreads)
            assertEquals(4, Plan.normalizeThreads(8))
            assertTrue(Plan.supportsQwen)
        } else {
            assertEquals(listOf(4, 5, 6, 8), Plan.threadOptions)
            assertEquals(6, Plan.defaultThreads)
            assertEquals(6, Plan.normalizeThreads(2))
            assertTrue(!Plan.supportsQwen)
        }
    }
}