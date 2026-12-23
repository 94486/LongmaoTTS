package com.longmao.tts.core

import android.os.Build
import com.longmao.tts.BuildConfig

/**
 * 芯片方案：同一套代码打成骁龙版 / 天玑版两个 APK，各自只能导入对应方案的离线包。
 * 骁龙版：ZipVoice + Qwen3 双引擎；天玑版：仅 ZipVoice（Qwen3 在天玑上实测不可用）。
 */
object Plan {
    const val SNAPDRAGON = "snapdragon"
    const val DIMENSITY = "dimensity"

    val id: String get() = BuildConfig.PLAN

    val displayName: String
        get() = if (id == SNAPDRAGON) "骁龙方案" else "天玑方案"

    val shortName: String
        get() = if (id == SNAPDRAGON) "骁龙" else "天玑"

    val defaultThreads: Int get() = BuildConfig.DEFAULT_THREADS

    /**
     * 极速档可选线程档位：骁龙平板实测 8 线程慢于 4 线程，改用 2/3/4/6 方便对比；
     * 天玑 9400+ 为全大核，提供 4/5/6/8 但不建议盲目拉满。
     */
    val threadOptions: List<Int>
        get() = if (id == SNAPDRAGON) listOf(2, 3, 4, 6) else listOf(4, 5, 6, 8)

    /** 历史版本可能保存过当前方案已不提供的档位（如骁龙 8 线程），统一回落到默认档。 */
    fun normalizeThreads(n: Int): Int = if (n in threadOptions) n else defaultThreads

    val threadHint: String
        get() = if (id == SNAPDRAGON) {
            "骁龙默认 4 线程（实测快于 8 线程）；如需权衡发热，可试 2 / 3 / 6 线程。"
        } else {
            "天玑默认 6 线程；4 / 5 / 8 线程可自行对比，线程越多不一定越快。"
        }

    /** 骁龙方案支持 ZipVoice + Qwen3 双引擎；天玑方案 Qwen3 实测不可用，只保留 ZipVoice。 */
    val supportsQwen: Boolean get() = id == SNAPDRAGON

    /** 骁龙方案一个统一离线包含双引擎；天玑方案为 ZipVoice 专用离线包。 */
    val packFileName: String
        get() = if (id == SNAPDRAGON) "longmao-tts-snapdragon-pack-v3.zip" else "longmao-tts-dimensity-pack-v4.zip"

    val backendSummary: String
        get() = if (id == SNAPDRAGON) {
            "极速档 ZipVoice：ONNX Runtime CPU 多线程；高质量档 Qwen3：Talker 走 CPU，编解码优先 Vulkan，检测到可用 Hexagon 时叠加 HTP 加速，失败自动回退"
        } else {
            "ZipVoice：ONNX Runtime CPU 多线程（天玑版只使用 ZipVoice，不启用 Qwen3）"
        }

    fun labelOf(planId: String): String = when (planId) {
        SNAPDRAGON -> "骁龙方案"
        DIMENSITY -> "天玑方案"
        else -> planId
    }

    /** 如果物理芯片与当前安装的方案对不上，返回提醒文案；无法判断时返回 null。 */
    fun socMismatchWarning(): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        val soc = (Build.SOC_MANUFACTURER ?: "").lowercase()
        return when {
            id == SNAPDRAGON && (soc.contains("mediatek") || soc.contains("mtk")) ->
                "检测到联发科芯片，但当前安装的是骁龙方案。建议换用「天玑版」App 并导入天玑方案离线包。"
            id == DIMENSITY && (soc.contains("qualcomm") || soc.contains("qcom")) ->
                "检测到高通芯片，但当前安装的是天玑方案。建议换用「骁龙版」App 并导入骁龙方案离线包。"
            else -> null
        }
    }
}