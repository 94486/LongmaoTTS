package com.longmao.tts

import com.longmao.tts.core.CpuTopologyDetector
import com.longmao.tts.core.ThreadPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CpuTopologyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun adaptiveThreadsFollowsPerformanceCores() {
        // 本机 6 核 5 性能核 → 4；满血 8 Gen 3（6 性能核）→ 5；全大核 → 6
        assertEquals(4, ThreadPolicy.adaptiveThreads(6, 5))
        assertEquals(5, ThreadPolicy.adaptiveThreads(8, 6))
        assertEquals(6, ThreadPolicy.adaptiveThreads(8, 8))
        assertEquals(6, ThreadPolicy.adaptiveThreads(10, 8))
        assertEquals(2, ThreadPolicy.adaptiveThreads(4, 3))
        assertEquals(2, ThreadPolicy.adaptiveThreads(2, 2))
        assertEquals(1, ThreadPolicy.adaptiveThreads(1, 1))
        // 异常输入不能崩也不能算出 0/负数
        assertEquals(2, ThreadPolicy.adaptiveThreads(4, 0))
        // 超过总核数时按总核数封顶：4 核 → 3 线程
        assertEquals(3, ThreadPolicy.adaptiveThreads(4, 99))
    }

    @Test
    fun topologyFromValuesUses75PercentThreshold() {
        val topo = ThreadPolicy.topologyFromValues(listOf(300, 300, 300, 900, 900, 900), "cpu_capacity")!!
        assertEquals(6, topo.totalCores)
        assertEquals(3, topo.performanceCores)
        assertEquals(2, topo.adaptiveThreads)
        assertTrue(topo.hasTopology)
        assertTrue(topo.summary.contains("性能核 3 个"))

        assertNull(ThreadPolicy.topologyFromValues(emptyList(), "cpu_capacity"))
        assertNull(ThreadPolicy.topologyFromValues(listOf(0, 100), "cpu_capacity"))
    }

    @Test
    fun detectorReadsCapacityAndFallsBackToFrequency() {
        val root = tmp.newFolder("cpus")
        val caps = listOf(320, 320, 320, 960, 960, 960, 960, 960)
        val freqs = listOf(1_800_000L, 1_800_000L, 1_800_000L, 2_800_000L, 2_800_000L, 2_800_000L, 2_800_000L, 2_800_000L)
        for (i in caps.indices) {
            val dir = File(root, "cpu$i/cpufreq")
            dir.mkdirs()
            File(root, "cpu$i/cpu_capacity").writeText(caps[i].toString())
            File(dir, "cpuinfo_max_freq").writeText(freqs[i].toString())
        }
        val byCap = CpuTopologyDetector.detect(root, fallbackThreads = 4, availableCores = 8)
        assertEquals("cpu_capacity", byCap.source)
        assertEquals(8, byCap.totalCores)
        assertEquals(5, byCap.performanceCores)
        assertEquals(4, byCap.adaptiveThreads)

        // 删掉一个 cpu_capacity 后应改用频率分档
        File(root, "cpu0/cpu_capacity").delete()
        val byFreq = CpuTopologyDetector.detect(root, fallbackThreads = 4, availableCores = 8)
        assertEquals("cpuinfo_max_freq", byFreq.source)
        assertEquals(5, byFreq.performanceCores)
        assertEquals(4, byFreq.adaptiveThreads)
    }

    @Test
    fun detectorFallsBackWhenSysfsUnavailable() {
        val root = tmp.newFolder("empty")
        val topo = CpuTopologyDetector.detect(root, fallbackThreads = 4, availableCores = 6)
        assertEquals("fallback", topo.source)
        assertFalse(topo.hasTopology)
        assertEquals(4, topo.adaptiveThreads)
        assertTrue(topo.summary.contains("6 核"))
        assertTrue(topo.summary.contains("4 线程"))
    }
}