package com.longmao.tts.core

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

data class AudioStats(
    val durationMs: Int,
    val peak: Float,
    val rmsDbfs: Float,
    val clippingPct: Float,
    val silencePct: Float,
    val envelope: FloatArray
)

enum class QualityLevel { GOOD, WARN, BAD }

data class VoiceQuality(val level: QualityLevel, val title: String, val hints: List<String>)

/** 参考音频质量分析：时长、音量、削波、静音占比，并给出可操作的改进建议。 */
object AudioAnalyzer {
    const val HARD_MIN_MS = 1200
    const val RECOMMEND_MIN_MS = 2500
    const val RECOMMEND_MAX_MS = 10000
    const val WARN_MAX_MS = 15000

    fun analyze(samples: FloatArray, sampleRate: Int): AudioStats {
        val sr = sampleRate.coerceAtLeast(1)
        val durationMs = if (samples.isEmpty()) 0 else (samples.size.toLong() * 1000L / sr).toInt()
        if (samples.isEmpty()) return AudioStats(0, 0f, -120f, 0f, 100f, FloatArray(0))
        var peak = 0f
        var sum = 0.0
        var clip = 0
        for (s in samples) {
            val a = abs(s)
            if (a > peak) peak = a
            sum += s * s.toDouble()
            if (a >= 0.985f) clip++
        }
        val rms = sqrt(sum / samples.size)
        val rmsDb = if (rms <= 1e-7) -120f else (20.0 * log10(rms)).toFloat()
        val clippingPct = clip * 100f / samples.size
        val frame = (sr / 50).coerceAtLeast(1)
        val frames = (samples.size + frame - 1) / frame
        var silent = 0
        for (f in 0 until frames) {
            val s = f * frame
            val e = minOf(samples.size, s + frame)
            var fs = 0.0
            for (i in s until e) fs += samples[i] * samples[i].toDouble()
            val frms = sqrt(fs / (e - s))
            val db = if (frms <= 1e-7) -120.0 else 20.0 * log10(frms)
            if (db < -42.0) silent++
        }
        val silencePct = if (frames == 0) 100f else silent * 100f / frames
        return AudioStats(durationMs, peak, rmsDb, clippingPct, silencePct, envelope(samples, 96))
    }

    /** 生成归一化到 0..1 的波形包络（每个桶取最大值）。 */
    fun envelope(samples: FloatArray, bars: Int): FloatArray {
        if (samples.isEmpty() || bars <= 0) return FloatArray(0)
        val out = FloatArray(bars)
        var max = 0f
        for (b in 0 until bars) {
            val from = (b.toLong() * samples.size / bars).toInt()
            val to = (((b + 1).toLong() * samples.size) / bars).toInt().coerceAtLeast(from + 1).coerceAtMost(samples.size)
            var m = 0f
            for (i in from until to) {
                val a = abs(samples[i])
                if (a > m) m = a
            }
            out[b] = m
            if (m > max) max = m
        }
        if (max > 1e-5f) for (i in out.indices) out[i] = (out[i] / max).coerceIn(0f, 1f)
        return out
    }

    fun evaluate(stats: AudioStats): VoiceQuality {
        val sec = stats.durationMs / 1000f
        if (stats.durationMs == 0 || stats.rmsDbfs < -55f) {
            return VoiceQuality(QualityLevel.BAD, "几乎没有声音", listOf("音频里检测不到清晰人声，换一段朗读或靠近麦克风重录。"))
        }
        if (stats.durationMs < HARD_MIN_MS) {
            return VoiceQuality(
                QualityLevel.BAD, "音频太短",
                listOf("当前只有 %.1f 秒，至少需要 1.2 秒；建议 3–10 秒的清晰朗读。".format(sec))
            )
        }
        val hints = ArrayList<String>()
        if (stats.durationMs < RECOMMEND_MIN_MS) hints.add("时长 %.1f 秒偏短，3–10 秒的语气会更稳定。".format(sec))
        if (stats.durationMs > WARN_MAX_MS) hints.add("超过 15 秒，合成时只会使用前 15 秒；建议裁剪到 3–10 秒。".format())
        if (stats.rmsDbfs < -32f) hints.add("整体音量偏小（%.0f dB），可靠近麦克风或调大音量。".format(stats.rmsDbfs))
        if (stats.rmsDbfs > -9f) hints.add("音量偏大，注意不要贴近麦克风喊话。")
        if (stats.clippingPct > 0.5f) hints.add("检测到破音/削波（%.1f%%），建议降低录音音量。".format(stats.clippingPct))
        if (stats.silencePct > 45f) hints.add("静音或停顿占 %.0f%%，建议用一段连续、自然的朗读。".format(stats.silencePct))
        return if (hints.isEmpty()) {
            VoiceQuality(QualityLevel.GOOD, "干净清晰，可以直接使用", listOf("时长 %.1f 秒，音量与稳定性都不错。".format(sec)))
        } else {
            VoiceQuality(QualityLevel.WARN, "可以用，但还能更好", hints)
        }
    }

    /** 参考原文的辅助检查（返回问题列表，空表示没问题）。 */
    fun checkPromptText(text: String, durationMs: Int): List<String> {
        val t = text.trim()
        if (t.isEmpty()) return listOf("还没有填写参考原文")
        val issues = ArrayList<String>()
        val chars = t.count { !it.isWhitespace() }
        if (chars < 4) issues.add("原文太短，请写出这段音频里完整的逐字内容")
        val sec = durationMs / 1000f
        if (sec > 0.5f) {
            val expected = sec * 4.2f
            if (chars < expected * 0.45f) issues.add("原文明显少于音频时长，可能有漏字")
            if (chars > expected * 2.2f) issues.add("原文明显多于音频时长，可能有多余文字")
        }
        return issues
    }
}