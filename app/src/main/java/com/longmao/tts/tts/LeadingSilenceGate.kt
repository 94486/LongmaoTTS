package com.longmao.tts.tts

/**
 * 丢弃引擎在每段开头输出的纯静音（来自参考音频末尾补的静音边界），
 * 避免首音前出现数百毫秒空等；保留 10ms 预卷，防止削掉气声起音。
 */
internal class LeadingSilenceGate(
    private val sampleRate: Int = VoxEngine.SAMPLE_RATE
) {
    private val onsetWindow = sampleRate / 200 // 5ms
    private val preRollSamples = sampleRate / 100 // 10ms
    private val onsetRms = 0.0012f // 约 -58 dBFS
    private var started = false
    private val preRoll = FloatArray(preRollSamples)
    private var preRollLen = 0

    /** 已被裁掉的原始样本数（用于和引擎报告的总采样数对账）。 */
    var droppedSamples = 0
        private set

    fun feed(pcm: FloatArray): FloatArray {
        if (pcm.isEmpty()) return pcm
        if (started) return pcm
        val onset = findOnset(pcm)
        if (onset < 0) {
            droppedSamples += pcm.size
            val keep = minOf(pcm.size, preRollSamples)
            System.arraycopy(pcm, pcm.size - keep, preRoll, 0, keep)
            preRollLen = keep
            return EMPTY
        }
        val from = (onset - preRollSamples).coerceAtLeast(0)
        val prefix = if (from == 0) preRollLen else 0
        droppedSamples += from
        droppedSamples -= prefix
        val out = FloatArray(prefix + pcm.size - from)
        if (prefix > 0) System.arraycopy(preRoll, 0, out, 0, prefix)
        System.arraycopy(pcm, from, out, prefix, pcm.size - from)
        started = true
        preRollLen = 0
        return out
    }

    private fun findOnset(pcm: FloatArray): Int {
        var i = 0
        while (i + onsetWindow <= pcm.size) {
            var acc = 0.0
            for (j in i until i + onsetWindow) {
                val v = pcm[j].toDouble()
                acc += v * v
            }
            if (kotlin.math.sqrt(acc / onsetWindow) >= onsetRms) return i
            i += onsetWindow
        }
        return -1
    }

    private companion object {
        val EMPTY = FloatArray(0)
    }
}