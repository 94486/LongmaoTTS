package com.longmao.tts.core

import android.os.Build
import com.longmao.tts.BuildConfig

/**
 * 芯片方案：本 App 仅提供骁龙方案（VoxCPM 1.5 + Qwen3-TTS-0.6B 双引擎）。
 */
object Plan {
    const val SNAPDRAGON = "snapdragon"

    val id: String get() = BuildConfig.PLAN

    val displayName: String get() = "骁龙方案"

    val shortName: String get() = "骁龙"

    /** 读取不到 CPU 拓扑时的保守回退档（BuildConfig.DEFAULT_THREADS = 4）。 */
    val fallbackThreads: Int get() = BuildConfig.DEFAULT_THREADS

    /** 启动后按 CPU 拓扑推导的默认线程：性能核数 − 1（Clamp 2..6）。 */
    val cpuTopology: CpuTopology by lazy { CpuTopologyDetector.detect(fallbackThreads = BuildConfig.DEFAULT_THREADS) }

    val defaultThreads: Int get() = cpuTopology.adaptiveThreads

    /** 历史遗留的线程档位定义（VoxCPM 不提供手动线程档，仅保留供旧设置迁移与单测使用）。 */
    val threadOptions: List<Int> = listOf(2, 3, 4, 6)

    /** 历史版本可能保存过已不提供的档位，统一回落到当前自动档。 */
    fun normalizeThreads(n: Int): Int =
        if (n in ThreadPolicy.MIN_THREADS..ThreadPolicy.MAX_THREADS) n else defaultThreads

    /** 骁龙方案一个统一离线包含双引擎（当前包 v8：VoxCPM 1.5 主引擎 + Qwen3-TTS-0.6B）。 */
    val packFileName: String get() = "longmao-tts-snapdragon-pack-v8.zip"

    val backendSummary: String =
        "VoxCPM 1.5（Q8_0，默认主引擎）：CPU 主干 + OpenCL 声码器；可用时启用 Hexagon HTP，失败自动回退 OpenCL / CPU。\n" +
            "Qwen3-TTS-0.6B（兜底引擎）：Talker 走 CPU，编解码优先 Vulkan；可用时叠加 Hexagon HTP，失败自动回退。"

    fun labelOf(planId: String): String = if (planId == SNAPDRAGON) "骁龙方案" else planId

    /** 如果物理芯片不是骁龙，返回提醒文案；无法判断时返回 null。 */
    fun socMismatchWarning(): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        val soc = (Build.SOC_MANUFACTURER ?: "").lowercase()
        return if (soc.contains("mediatek") || soc.contains("mtk")) {
            "检测到联发科芯片：龙猫TTS 仅提供骁龙方案，非骁龙设备可能无法正常使用。"
        } else {
            null
        }
    }
}