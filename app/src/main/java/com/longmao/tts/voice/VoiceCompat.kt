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
    const val ENGINE_VOXCPM = "voxcpm"
    const val ENGINE_QWEN3 = "qwen3"
    const val ENGINE_NAME_VOX = "VoxCPM 1.5"
    const val ENGINE_NAME_QWEN = "Qwen3-TTS-0.6B"
    const val MIN_AUDIO_MS = 1200

    /** 持久化/参数的引擎值归一化：默认主引擎为 VoxCPM 1.5；旧版 cosyvoice 迁移为 voxcpm。 */
    fun normalizeEngine(engineId: String?): String = when (engineId) {
        ENGINE_QWEN3 -> ENGINE_QWEN3
        ENGINE_VOXCPM, "cosyvoice" -> ENGINE_VOXCPM
        else -> ENGINE_VOXCPM
    }

    /** 建议的参考音频时长下限：达到它克隆更稳定，低于它仍可用但会在状态文案里提示。 */
    const val RECOMMENDED_MIN_MS = 3000

    /** VoxCPM 1.5：零样本克隆，参考音频与对应原文都必填（原文是 prompt 的一部分）。 */
    fun voxStatus(hasAudio: Boolean, durationMs: Int, promptText: String): EngineStatus.Status {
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
        if (engineId == ENGINE_QWEN3) qwenStatus(hasAudio, durationMs) else voxStatus(hasAudio, durationMs, promptText)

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
        val vox = when (voxStatus(hasAudio, durationMs, promptText)) {
            EngineStatus.Status.READY -> {
                val base = "可用 · 参考音频与原文都已就绪"
                val shortHint = if (durationMs in 1 until RECOMMENDED_MIN_MS) " · 音频偏短，建议 3–10 秒" else ""
                EngineStatus(ENGINE_VOXCPM, ENGINE_NAME_VOX, EngineStatus.Status.READY, base + shortHint)
            }
            EngineStatus.Status.NEED_TEXT -> EngineStatus(
                ENGINE_VOXCPM, ENGINE_NAME_VOX, EngineStatus.Status.NEED_TEXT, "缺少参考原文 · VoxCPM 需要这段音频的逐字原文"
            )
            EngineStatus.Status.AUDIO_TOO_SHORT -> EngineStatus(
                ENGINE_VOXCPM, ENGINE_NAME_VOX, EngineStatus.Status.AUDIO_TOO_SHORT, "音频不足 1.2 秒 · 请换一段 3–10 秒的朗读"
            )
            EngineStatus.Status.NO_AUDIO -> EngineStatus(
                ENGINE_VOXCPM, ENGINE_NAME_VOX, EngineStatus.Status.NO_AUDIO, "缺少参考音频"
            )
            else -> EngineStatus(ENGINE_VOXCPM, ENGINE_NAME_VOX, EngineStatus.Status.NO_AUDIO, "缺少参考音频")
        }
        val qwen = when (qwenStatus(hasAudio, durationMs)) {
            EngineStatus.Status.READY -> {
                val base = if (promptText.isBlank()) "可用 · 原文选填（未填原文时只提取音色特征）" else "可用 · 参考音频与原文已就绪"
                val shortHint = if (durationMs in 1 until RECOMMENDED_MIN_MS) " · 音频偏短，建议 3–10 秒" else ""
                EngineStatus(ENGINE_QWEN3, ENGINE_NAME_QWEN, EngineStatus.Status.READY, base + shortHint)
            }
            EngineStatus.Status.AUDIO_TOO_SHORT -> EngineStatus(
                ENGINE_QWEN3, ENGINE_NAME_QWEN, EngineStatus.Status.AUDIO_TOO_SHORT, "音频不足 1.2 秒 · 请换一段 3–10 秒的朗读"
            )
            else -> EngineStatus(
                ENGINE_QWEN3, ENGINE_NAME_QWEN, EngineStatus.Status.NO_AUDIO, "缺少参考音频 · Qwen3 需要至少 1.2 秒人声"
            )
        }
        return listOf(vox, qwen)
    }

    /** 任一引擎可用：有合格音频即 Qwen3 可用；VoxCPM 还需要原文。 */
    fun isUsableAny(hasAudio: Boolean, durationMs: Int, promptText: String): Boolean =
        voxStatus(hasAudio, durationMs, promptText) == EngineStatus.Status.READY ||
            qwenStatus(hasAudio, durationMs) == EngineStatus.Status.READY

    /**
     * 按“当前离线包里实际装了哪些引擎”判断音色是否可用。
     * 还没导入离线包（两个都为 false）时退回通用判断，音色页仍能正常展示状态。
     */
    fun isUsableForInstalled(
        voxInstalled: Boolean,
        qwenInstalled: Boolean,
        hasAudio: Boolean,
        durationMs: Int,
        promptText: String
    ): Boolean {
        if (!voxInstalled && !qwenInstalled) return isUsableAny(hasAudio, durationMs, promptText)
        return (voxInstalled && voxStatus(hasAudio, durationMs, promptText) == EngineStatus.Status.READY) ||
            (qwenInstalled && qwenStatus(hasAudio, durationMs) == EngineStatus.Status.READY)
    }
}