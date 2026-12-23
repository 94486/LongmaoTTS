package com.longmao.tts.core

import kotlin.math.pow
import kotlin.math.roundToInt

/** 纯 Kotlin 音频数学工具：重采样、静音裁剪、拼接。 */
object AudioMath {
    fun dbToLinear(db: Float): Float = 10f.pow(db / 20f)

    /** 线性插值重采样；降采样时先做简单盒式低通，减少混叠。 */
    fun resample(samples: FloatArray, inRate: Int, outRate: Int): FloatArray {
        if (samples.isEmpty() || inRate <= 0 || outRate <= 0) return samples
        if (inRate == outRate) return samples
        val src = if (inRate > outRate) {
            val factor = (inRate + outRate - 1) / outRate
            if (factor >= 2) boxFilter(samples, factor) else samples
        } else samples
        val effRate = if (src === samples) inRate else inRate / ((inRate + outRate - 1) / outRate)
        val outLen = ((src.size.toLong() * outRate) / effRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val step = effRate.toDouble() / outRate
        for (i in 0 until outLen) {
            val pos = i * step
            val i0 = pos.toInt().coerceIn(0, src.size - 1)
            val i1 = (i0 + 1).coerceAtMost(src.size - 1)
            val frac = (pos - i0).toFloat()
            out[i] = src[i0] * (1f - frac) + src[i1] * frac
        }
        return out
    }

    private fun boxFilter(samples: FloatArray, factor: Int): FloatArray {
        val n = samples.size / factor
        if (n <= 0) return samples
        val out = FloatArray(n)
        for (i in 0 until n) {
            var acc = 0f
            val base = i * factor
            for (k in 0 until factor) acc += samples[base + k]
            out[i] = acc / factor
        }
        return out
    }

    /** 去掉首尾低于阈值的静音，保留 padMs 的缓冲。全部低于阈值时原样返回。 */
    fun trimSilence(samples: FloatArray, sampleRate: Int, thresholdDb: Float = -45f, keepPadMs: Int = 120): FloatArray {
        if (samples.isEmpty() || sampleRate <= 0) return samples
        val frame = (sampleRate / 50).coerceAtLeast(1) // 20ms
        val thr = dbToLinear(thresholdDb)
        val frames = (samples.size + frame - 1) / frame
        var first = -1
        var last = -1
        for (f in 0 until frames) {
            val s = f * frame
            val e = minOf(samples.size, s + frame)
            var sum = 0.0
            for (i in s until e) sum += samples[i] * samples[i].toDouble()
            val rms = kotlin.math.sqrt(sum / (e - s))
            if (rms >= thr) {
                if (first < 0) first = f
                last = f
            }
        }
        if (first < 0 || last < first) return samples
        val padFrames = (sampleRate.toLong() * keepPadMs / 1000L).toInt()
        val from = (first * frame - padFrames).coerceAtLeast(0)
        val to = ((last + 1) * frame + padFrames).coerceAtMost(samples.size)
        if (to - from < samples.size * 0.98) return samples.copyOfRange(from, to)
        return samples
    }

    fun concatWithSilence(parts: List<FloatArray>, silenceFrames: Int): FloatArray {
        if (parts.isEmpty()) return FloatArray(0)
        var total = 0
        parts.forEachIndexed { i, p -> total += p.size + if (i > 0) silenceFrames else 0 }
        val out = FloatArray(total)
        var pos = 0
        parts.forEachIndexed { i, p ->
            if (i > 0 && silenceFrames > 0) {
                pos += silenceFrames
            }
            System.arraycopy(p, 0, out, pos, p.size)
            pos += p.size
        }
        return out
    }

    /** 按每个分片前的独立静音帧数拼接；列表长度为 parts.size - 1，不足按 0 处理。 */
    fun concatWithSilence(parts: List<FloatArray>, silenceFramesBefore: List<Int>): FloatArray {
        if (parts.isEmpty()) return FloatArray(0)
        val gaps = IntArray(parts.size) { i ->
            if (i == 0) 0 else silenceFramesBefore.getOrElse(i - 1) { 0 }.coerceAtLeast(0)
        }
        var total = 0
        parts.forEachIndexed { i, p -> total += p.size + gaps[i] }
        val out = FloatArray(total)
        var pos = 0
        parts.forEachIndexed { i, p ->
            pos += gaps[i]
            System.arraycopy(p, 0, out, pos, p.size)
            pos += p.size
        }
        return out
    }

    fun peak(samples: FloatArray): Float {
        var m = 0f
        for (s in samples) {
            val a = kotlin.math.abs(s)
            if (a > m) m = a
        }
        return m
    }

    fun framesForMs(ms: Int, sampleRate: Int): Int = ((ms.toLong() * sampleRate) / 1000L).toInt()

    fun msForSamples(count: Int, sampleRate: Int): Int = if (sampleRate <= 0) 0 else (((count.toLong() * 1000L) / sampleRate).toDouble()).roundToInt()
}