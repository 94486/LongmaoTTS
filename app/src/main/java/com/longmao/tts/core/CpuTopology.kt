package com.longmao.tts.core

import com.longmao.tts.BuildConfig
import java.io.File

/**
 * 当前设备的 CPU 拓扑摘要。
 *
 * [adaptiveThreads] 是默认 CPU 推理线程数（性能核数 − 1）；
 * 无拓扑信息时由 [CpuTopologyDetector] 回退到默认档。
 */
data class CpuTopology(
    val totalCores: Int,
    val performanceCores: Int,
    val adaptiveThreads: Int,
    val source: String
) {
    val hasTopology: Boolean get() = source == "cpu_capacity" || source == "cpuinfo_max_freq"

    val summary: String
        get() = if (hasTopology) {
            "$totalCores 核（性能核 $performanceCores 个）"
        } else {
            "$totalCores 核（未读到频率信息，沿用默认 $adaptiveThreads 线程）"
        }
}

object ThreadPolicy {
    const val MIN_THREADS = 2
    const val MAX_THREADS = 6

    /** 性能核判定阈值：频率/算力达到最高档的 75%。 */
    private const val PERF_RATIO_NUM = 3
    private const val PERF_RATIO_DEN = 4

    /**
     * 自动线程数：性能核数 − 1，把 1 个性能核留给界面、音频写入与系统后台；
     * 例如 6 核（5 性能核）→ 4 线程，8 Gen 3 满血 8 核（6 性能核）→ 5 线程，
     * 8 Elite 全大核 / 读不到小核时按 6 线程封顶。
     */
    fun adaptiveThreads(totalCores: Int, performanceCores: Int): Int {
        if (totalCores <= 1) return totalCores.coerceAtLeast(1)
        val perf = performanceCores.coerceIn(1, totalCores)
        val hi = minOf(MAX_THREADS, totalCores)
        val lo = minOf(MIN_THREADS, hi)
        return (perf - 1).coerceIn(lo, hi)
    }

    /** 由每核 cpu_capacity 或 cpuinfo_max_freq 推导拓扑；异常输入返回 null。 */
    fun topologyFromValues(values: List<Long>, source: String): CpuTopology? {
        if (values.isEmpty() || values.any { it <= 0L }) return null
        val max = values.maxOrNull() ?: return null
        val threshold = max * PERF_RATIO_NUM / PERF_RATIO_DEN
        val perf = values.count { it >= threshold }.coerceAtLeast(1)
        return CpuTopology(values.size, perf, adaptiveThreads(values.size, perf), source)
    }
}

object CpuTopologyDetector {
    private val CPU_DIR = Regex("cpu\\d+")

    /**
     * 读取 `/sys/devices/system/cpu/cpuN/cpu_capacity`（首选，按算力分档）或
     * `cpufreq/cpuinfo_max_freq`（次选，按最高频分档）。两者都不可读时回退默认线程数。
     */
    fun detect(
        root: File = File("/sys/devices/system/cpu"),
        fallbackThreads: Int = BuildConfig.DEFAULT_THREADS,
        availableCores: Int = Runtime.getRuntime().availableProcessors()
    ): CpuTopology {
        val cpuDirs = root.listFiles { f -> f.isDirectory && CPU_DIR.matches(f.name) }
            ?.sortedBy { it.name.removePrefix("cpu").toIntOrNull() ?: Int.MAX_VALUE }
            .orEmpty()
        if (cpuDirs.isNotEmpty()) {
            val caps = cpuDirs.map { readPositiveLong(File(it, "cpu_capacity")) }
            if (caps.all { it != null }) {
                ThreadPolicy.topologyFromValues(caps.map { it!! }, "cpu_capacity")?.let { return it }
            }
            val freqs = cpuDirs.map { readPositiveLong(File(it, "cpufreq/cpuinfo_max_freq")) }
            if (freqs.all { it != null }) {
                ThreadPolicy.topologyFromValues(freqs.map { it!! }, "cpuinfo_max_freq")?.let { return it }
            }
        }
        val fallback = fallbackThreads.coerceIn(ThreadPolicy.MIN_THREADS, ThreadPolicy.MAX_THREADS)
        return CpuTopology(
            totalCores = availableCores.coerceAtLeast(1),
            performanceCores = availableCores.coerceAtLeast(1),
            adaptiveThreads = fallback,
            source = "fallback"
        )
    }

    private fun readPositiveLong(file: File): Long? = try {
        if (!file.isFile) null else file.readText().trim().toLongOrNull()?.takeIf { it > 0L }
    } catch (_: Throwable) {
        null
    }
}