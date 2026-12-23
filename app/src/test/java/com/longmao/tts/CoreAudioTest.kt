package com.longmao.tts

import com.longmao.tts.core.AudioAnalyzer
import com.longmao.tts.core.AudioMath
import com.longmao.tts.core.QualityLevel
import com.longmao.tts.core.WavIo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class CoreAudioTest {

    private fun tone(seconds: Float, rate: Int, freq: Double = 220.0, amp: Float = 0.4f): FloatArray {
        val n = (seconds * rate).toInt()
        return FloatArray(n) { i -> (amp * sin(2.0 * PI * freq * i / rate)).toFloat() }
    }

    @Test
    fun wavRoundTripKeepsSamples() {
        val samples = tone(0.5f, 24000)
        val f = File.createTempFile("longmao_wav", ".wav")
        try {
            WavIo.writeMono16(f, samples, 24000)
            val pcm = WavIo.read(f)
            assertEquals(24000, pcm.sampleRate)
            assertEquals(samples.size, pcm.samples.size)
            var maxDiff = 0f
            for (i in samples.indices) maxDiff = maxOf(maxDiff, abs(samples[i] - pcm.samples[i]))
            assertTrue("max diff=$maxDiff", maxDiff < 0.001f)
        } finally {
            f.delete()
        }
    }

    @Test
    fun resampleHalfRateHalvesLength() {
        val src = tone(1.0f, 48000)
        val out = AudioMath.resample(src, 48000, 24000)
        assertEquals(24000, out.size)
        val up = AudioMath.resample(out, 24000, 48000)
        assertEquals(48000, up.size)
    }

    @Test
    fun trimSilenceRemovesLeadingAndTrailing() {
        val rate = 24000
        val body = tone(1.0f, rate)
        val silence = FloatArray(rate)
        val merged = silence + body + silence
        val trimmed = AudioMath.trimSilence(merged, rate, -45f, 100)
        assertTrue("trimmed=${trimmed.size}", trimmed.size in (rate + 1) until (rate + rate / 2))
    }

    @Test
    fun concatWithSilenceInsertsGap() {
        val a = FloatArray(100) { 0.1f }
        val b = FloatArray(50) { 0.2f }
        val out = AudioMath.concatWithSilence(listOf(a, b), 10)
        assertEquals(160, out.size)
        assertEquals(0f, out[100], 0f)
        assertEquals(0.2f, out[110], 0.0001f)
    }

    @Test
    fun concatWithSilenceUsesVariableGaps() {
        val a = FloatArray(3) { 1f }
        val b = FloatArray(2) { 2f }
        val c = FloatArray(4) { 3f }
        val out = AudioMath.concatWithSilence(listOf(a, b, c), listOf(2, 5))
        assertEquals(16, out.size)
        assertEquals(1f, out[2], 0f)
        assertEquals(0f, out[3], 0f)
        assertEquals(0f, out[4], 0f)
        assertEquals(2f, out[5], 0f)
        assertEquals(2f, out[6], 0f)
        for (i in 7..11) assertEquals(0f, out[i], 0f)
        assertEquals(3f, out[12], 0f)
        assertEquals(3f, out[15], 0f)
    }

    @Test
    fun goodVoicePassesQualityCheck() {
        val rate = 24000
        val stats = AudioAnalyzer.analyze(tone(4.0f, rate), rate)
        assertEquals(4000, stats.durationMs)
        assertTrue(stats.envelope.size == 96)
        val q = AudioAnalyzer.evaluate(stats)
        assertEquals(QualityLevel.GOOD, q.level)
    }

    @Test
    fun tooShortVoiceIsBad() {
        val rate = 24000
        val stats = AudioAnalyzer.analyze(tone(0.5f, rate), rate)
        val q = AudioAnalyzer.evaluate(stats)
        assertEquals(QualityLevel.BAD, q.level)
    }

    @Test
    fun silenceIsBad() {
        val rate = 24000
        val stats = AudioAnalyzer.analyze(FloatArray(rate * 2), rate)
        val q = AudioAnalyzer.evaluate(stats)
        assertEquals(QualityLevel.BAD, q.level)
    }

    @Test
    fun longVoiceOnlyWarns() {
        val rate = 24000
        val stats = AudioAnalyzer.analyze(tone(18.0f, rate), rate)
        val q = AudioAnalyzer.evaluate(stats)
        assertEquals(QualityLevel.WARN, q.level)
        assertTrue(q.hints.any { it.contains("15 秒") })
    }

    @Test
    fun promptTextChecks() {
        assertTrue(AudioAnalyzer.checkPromptText("", 4000).isNotEmpty())
        assertTrue(AudioAnalyzer.checkPromptText("今天天气不错，我们出去走走吧。", 4000).isEmpty())
        assertTrue(AudioAnalyzer.checkPromptText("嗯", 4000).isNotEmpty())
    }
}