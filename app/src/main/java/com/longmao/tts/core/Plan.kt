package com.longmao.tts.core

import android.os.Build
import com.longmao.tts.BuildConfig

/**
 * 芯片方案：本 App 仅提供骁龙方案（ZipVoice + Qwen3 双引擎）。
 */
object Plan {
    const val SNAPDRAGON = "snapdragon"

    val id: String get() = BuildConfig.PLAN

    val displayName: String get() = "骁龙方案"

    val shortName: String get() = "骁龙"

    val defaultThreads: Int get() = BuildConfig.DEFAULT_THREADS

    /**
     * 极速档可选线程档位：骁龙平板实测 8 线程慢于 4 线程，改用 2/3/4/6 方便对比。
     */
    val threadOptions: List<Int> = listOf(2, 3, 4, 6)

    /** 历史版本可能保存过已不提供的档位（如骁龙 8 线程），统一回落到默认档。 */
    fun normalizeThreads(n: Int): Int = if (n in threadOptions) n else defaultThreads

    val threadHint: String = "骁龙默认 4 线程（实测快于 8 线程）；如需权衡发热，可试 2 / 3 / 6 线程。"

    /** 骁龙方案一个统一离线包含双引擎。 */
    val packFileName: String get() = "longmao-tts-snapdragon-pack-v5.zip"

    val backendSummary: String = "极速档 ZipVoice：ONNX Runtime CPU 多线程；高质量档 Qwen3：Talker 走 CPU，编解码优先 Vulkan，检测到可用 Hexagon 时叠加 HTP 加速，失败自动回退"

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