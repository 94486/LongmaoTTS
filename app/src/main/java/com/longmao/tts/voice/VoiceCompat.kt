package com.longmao.tts.voice

/** 每个引擎对音色素材的要求不同，这里统一成「适配状态」，界面直接展示。 */
data class EngineStatus(
    val engineId: String,
    val engineName: String,
    val status: Status,
    val detail: String
) {
    enum class Status { READY, NEED_TEXT, AUDIO_TOO_SHORT, NO_AUDIO, PLANNED }
}

object VoiceCompat {
    const val ENGINE_ZIPVOICE = "zipvoice"
    const val ENGINE_QWEN3 = "qwen3"
    const val MIN_AUDIO_MS = 1200

    /** 建议的参考音频时长下限：达到它克隆更稳定，低于它仍可用但会在状态文案里提示。 */
    const val RECOMMENDED_MIN_MS = 3000

    fun zipVoiceStatus(hasAudio: Boolean, durationMs: Int, promptText: String): EngineStatus.Status {
        if (!hasAudio || durationMs <= 0) return EngineStatus.Status.NO_AUDIO
        if (durationMs < MIN_AUDIO_MS) return EngineStatus.Status.AUDIO_TOO_SHORT
        if (promptText.isBlank()) return EngineStatus.Status.NEED_TEXT
        return EngineStatus.Status.READY
    }

    /** Qwen3-TTS-0.6B：参考音频必填，原文选填（原文为空时只提取音色特征）。 */
    fun qwenStatus(hasAudio: Boolean, durationMs: Int): EngineStatus.Status {
        if (!hasAudio || durationMs <= 0) return EngineStatus.Status.NO_AUDIO
        if (durationMs < MIN_AUDIO_MS) return EngineStatus.Status.AUDIO_TOO_SHORT
        return EngineStatus.Status.READY
    }

    fun statusFor(engineId: String, hasAudio: Boolean, durationMs: Int, promptText: String): EngineStatus.Status =
        if (engineId == ENGINE_QWEN3) qwenStatus(hasAudio, durationMs) else zipVoiceStatus(hasAudio, durationMs, promptText)

    fun isUsableFor(engineId: String, hasAudio: Boolean, durationMs: Int, promptText: String): Boolean =
        statusFor(engineId, hasAudio, durationMs, promptText) == EngineStatus.Status.READY

    fun badgeTextFor(engineId: String, hasAudio: Boolean, durationMs: Int, promptText: String): String {
        return when (statusFor(engineId, hasAudio, durationMs, promptText)) {
            EngineStatus.Status.READY -> if (engineId == ENGINE_QWEN3 && promptText.isBlank()) "可用 · 免原文" else "可用"
            EngineStatus.Status.NEED_TEXT -> "待补原文"
            EngineStatus.Status.AUDIO_TOO_SHORT -> "音频太短"
            EngineStatus.Status.NO_AUDIO -> "缺音频"
            else -> "不可用"
        }
    }

    fun check(hasAudio: Boolean, durationMs: Int, promptText: String): List<EngineStatus> {
        val zip = when (zipVoiceStatus(hasAudio, durationMs, promptText)) {
            EngineStatus.Status.READY -> EngineStatus(
                ENGINE_ZIPVOICE, "ZipVoice-Distill", EngineStatus.Status.READY, "可用 · 参考音频与原文都已就绪"
            )
            EngineStatus.Status.NEED_TEXT -> EngineStatus(
                ENGINE_ZIPVOICE, "ZipVoice-Distill", EngineStatus.Status.NEED_TEXT, "缺少参考原文 · ZipVoice 需要这段音频的逐字原文"
            )
            EngineStatus.Status.AUDIO_TOO_SHORT -> EngineStatus(
                ENGINE_ZIPVOICE, "ZipVoice-Distill", EngineStatus.Status.AUDIO_TOO_SHORT, "音频不足 1.2 秒 · 请换一段 3–10 秒的朗读"
            )
            EngineStatus.Status.NO_AUDIO -> EngineStatus(
                ENGINE_ZIPVOICE, "ZipVoice-Distill", EngineStatus.Status.NO_AUDIO, "缺少参考音频"
            )
            else -> EngineStatus(ENGINE_ZIPVOICE, "ZipVoice-Distill", EngineStatus.Status.NO_AUDIO, "缺少参考音频")
        }
        val qwen = when (qwenStatus(hasAudio, durationMs)) {
            EngineStatus.Status.READY -> {
                val base = if (promptText.isBlank()) "可用 · 原文选填（未填原文时只提取音色特征）" else "可用 · 参考音频与原文已就绪，克隆更贴近原声"
                val shortHint = if (durationMs in 1 until RECOMMENDED_MIN_MS) " · 音频偏短，建议 3–10 秒更稳" else ""
                EngineStatus(ENGINE_QWEN3, "Qwen3-TTS-0.6B", EngineStatus.Status.READY, base + shortHint)
            }
            EngineStatus.Status.AUDIO_TOO_SHORT -> EngineStatus(
                ENGINE_QWEN3, "Qwen3-TTS-0.6B", EngineStatus.Status.AUDIO_TOO_SHORT, "音频不足 1.2 秒 · 请换一段 3–10 秒的朗读"
            )
            else -> EngineStatus(
                ENGINE_QWEN3, "Qwen3-TTS-0.6B", EngineStatus.Status.NO_AUDIO, "缺少参考音频 · Qwen3 需要至少 1.2 秒人声"
            )
        }
        return listOf(zip, qwen)
    }

    /** ZipVoice 维度的可用性（极速档）。 */
    fun badgeText(hasAudio: Boolean, durationMs: Int, promptText: String): String {
        return when (zipVoiceStatus(hasAudio, durationMs, promptText)) {
            EngineStatus.Status.READY -> "可用"
            EngineStatus.Status.NEED_TEXT -> "待补原文"
            EngineStatus.Status.AUDIO_TOO_SHORT -> "音频太短"
            EngineStatus.Status.NO_AUDIO -> "缺音频"
            else -> "不可用"
        }
    }

    /** ZipVoice 维度是否可用。 */
    fun isUsable(hasAudio: Boolean, durationMs: Int, promptText: String): Boolean =
        zipVoiceStatus(hasAudio, durationMs, promptText) == EngineStatus.Status.READY

    /** 任一引擎可用（有合格音频即可用高质量档；ZipVoice 则还需要原文）。 */
    fun isUsableAny(hasAudio: Boolean, durationMs: Int, promptText: String): Boolean =
        isUsable(hasAudio, durationMs, promptText) || qwenStatus(hasAudio, durationMs) == EngineStatus.Status.READY

    /**
     * 按“当前离线包里实际装了哪些引擎”判断音色是否可用。
     * 还没导入离线包（两个都为 false）时退回通用判断，音色页仍能正常展示状态。
     */
    fun isUsableForInstalled(
        zipInstalled: Boolean,
        qwenInstalled: Boolean,
        hasAudio: Boolean,
        durationMs: Int,
        promptText: String
    ): Boolean {
        if (!zipInstalled && !qwenInstalled) return isUsableAny(hasAudio, durationMs, promptText)
        return (zipInstalled && isUsable(hasAudio, durationMs, promptText)) ||
            (qwenInstalled && qwenStatus(hasAudio, durationMs) == EngineStatus.Status.READY)
    }
}