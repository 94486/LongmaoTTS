package com.longmao.tts.tts

import java.io.File

/** Qwen3 骁龙加速运行时的纯逻辑辅助：HTP 库版本解析与设备摘要，便于单测和日志排查。 */
object QwenAccel {
    private val HTP_LIB = Regex("""libggml-htp-v(\d+)\.so""")

    fun htpVersions(names: Iterable<String>): List<Int> =
        names.mapNotNull { HTP_LIB.matchEntire(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
            .distinct()
            .sorted()

    fun htpVersionsIn(files: Iterable<File>): List<Int> = htpVersions(files.map { it.name })

    fun platformSummary(
        sdk: Int,
        manufacturer: String?,
        brand: String?,
        model: String?,
        socModel: String?,
        hardware: String?
    ): String {
        fun clean(v: String?) = v?.trim()?.takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }
        return listOfNotNull(
            "sdk=$sdk",
            clean(manufacturer)?.let { "manufacturer=$it" },
            clean(brand)?.let { "brand=$it" },
            clean(model)?.let { "model=$it" },
            clean(socModel)?.let { "soc=$it" },
            clean(hardware)?.let { "hw=$it" }
        ).joinToString(" ")
    }
}