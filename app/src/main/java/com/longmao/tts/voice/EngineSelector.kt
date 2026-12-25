package com.longmao.tts.voice

/** 引擎选择结果：engineId 为本次实际使用的引擎；fallbackReason 非空表示已从首选引擎自动回退。 */
data class EngineChoice(val engineId: String, val fallbackReason: String? = null) {
    val fellBack: Boolean get() = fallbackReason != null
}

/**
 * 默认主引擎为 VoxCPM 1.5（实测热态 RTF 与首音均优于 Qwen3）；以下情况自动回退到 Qwen3-TTS-0.6B：
 * - 设备/离线包不具备 VoxCPM（非 arm64、Android < 12、缺包）；
 * - 当前音色缺少参考原文或音频不足 1.2 秒（VoxCPM 原文必填）；
 * - 目标文本含中英文以外的文字（假名、谚文、西里尔等，VoxCPM 1.5 仅支持中/英文）。
 */
object EngineSelector {
    const val DEFAULT_ENGINE = VoiceCompat.ENGINE_VOXCPM

    /** 把持久化值规范成两个已知引擎之一，未知值回落到默认主引擎。 */
    fun normalize(engineId: String?): String = VoiceCompat.normalizeEngine(engineId)

    /** VoxCPM 1.5 端侧仅支持中文与英文：出现拉丁、汉字以外的文字字母时判为不支持。 */
    fun isVoxTextSupported(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (!Character.isLetter(cp)) continue
            val latin = cp < 0x0250 || cp in 0x1E00..0x1EFF || cp in 0x2C60..0x2C7F || cp in 0xA720..0xA7FF
            val cjk = cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF || cp in 0xF900..0xFAFF || cp in 0x20000..0x2A6DF
            if (!latin && !cjk) return false
        }
        return true
    }

    /** VoxCPM 不可用于本次请求的具体原因；可用于则返回 null。voxReady=false 时只报缺包。 */
    fun voxUnavailableReason(voxReady: Boolean, voice: VoiceProfile?, text: String): String? {
        if (!voxReady) return "当前离线包不含 VoxCPM 1.5"
        if (voice != null && !VoiceCompat.isUsableFor(VoiceCompat.ENGINE_VOXCPM, true, voice.durationMs, voice.promptText)) {
            return when (VoiceCompat.voxStatus(true, voice.durationMs, voice.promptText)) {
                EngineStatus.Status.NEED_TEXT -> "音色「${voice.name}」缺少参考原文，VoxCPM 需要原文"
                EngineStatus.Status.AUDIO_TOO_SHORT -> "音色「${voice.name}」参考音频不足 1.2 秒"
                EngineStatus.Status.NO_AUDIO -> "音色「${voice.name}」缺少参考音频"
                else -> "音色「${voice.name}」不适用于 VoxCPM"
            }
        }
        if (text.isNotBlank() && !isVoxTextSupported(text)) return "文本包含中英文以外的文字"
        return null
    }

    private fun qwenUsable(qwenReady: Boolean, voice: VoiceProfile?): Boolean =
        qwenReady && (voice == null || VoiceCompat.isUsableFor(VoiceCompat.ENGINE_QWEN3, true, voice.durationMs, voice.promptText))

    /**
     * 解析本次合成应使用的引擎。两者都不可用时返回首选引擎（由调用方给出缺包 / 补原文等既有错误提示）。
     */
    fun resolve(
        preferred: String,
        voxReady: Boolean,
        qwenReady: Boolean,
        voice: VoiceProfile?,
        text: String
    ): EngineChoice {
        val pref = normalize(preferred)
        if (pref == VoiceCompat.ENGINE_VOXCPM) {
            val voxReason = voxUnavailableReason(voxReady, voice, text)
            if (voxReason == null) return EngineChoice(VoiceCompat.ENGINE_VOXCPM)
            if (qwenUsable(qwenReady, voice)) return EngineChoice(VoiceCompat.ENGINE_QWEN3, voxReason)
            return EngineChoice(VoiceCompat.ENGINE_VOXCPM, null)
        }
        // 首选 Qwen3：仅在缺包时尝试用 VoxCPM 顶上
        if (qwenReady && qwenUsable(qwenReady, voice)) return EngineChoice(VoiceCompat.ENGINE_QWEN3)
        if (voxUnavailableReason(voxReady, voice, text) == null) {
            return EngineChoice(VoiceCompat.ENGINE_VOXCPM, "当前离线包不含 Qwen3-TTS-0.6B")
        }
        return EngineChoice(VoiceCompat.ENGINE_QWEN3, null)
    }
}