package com.longmao.tts.tts

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import com.longmao.tts.App
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * 把龙猫 TTS 注册为安卓系统 TTS 引擎（android.intent.action.TTS_SERVICE）。
 *
 * 系统「文字转语音输出」、TalkBack/读屏以及任何使用 android.speech.tts.TextToSpeech 的应用
 * 都可以绑定本服务；每个可用音色 × 语种 × 引擎会暴露为一个系统 Voice：
 * - 极速档 ZipVoice：中文、英语；延迟低，作为系统默认语音；
 * - 高质量档 Qwen3（仅骁龙版且导入了含 Qwen3 的离线包）：沿用 Qwen3 支持的多语种。
 *
 * 合成通过 SynthService 的真流式回调把 PCM16 直接交给系统，边生成边播；onStop 会取消当前任务。
 */
class LongmaoTextToSpeechService : TextToSpeechService() {
    private val graph: com.longmao.tts.AppGraph
        get() = (application as App).graph

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var currentStop: AtomicBoolean? = null

    private data class VoiceEntry(
        val voice: Voice,
        val engineId: String,
        val profile: VoiceProfile,
        val lang: SystemTts.VoiceLang
    )

    private class CallbackUnavailableException : Exception()

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Longmao system TTS service created; voices=${buildVoiceEntries().size}")
    }

    override fun onDestroy() {
        currentStop?.set(true)
        activeJob?.cancel()
        super.onDestroy()
    }

    override fun onGetLanguage(): Array<String> {
        return SystemTts.languageTriples(hasQwenPack())
    }

    override fun onIsLanguageAvailable(language: String?, country: String?, variant: String?): Int {
        val match = SystemTts.matchLanguage(language, country, hasQwenPack())
            ?: SystemTts.matchLanguage(language, country, false)
            ?: return TextToSpeech.LANG_NOT_SUPPORTED
        val c = country?.trim().orEmpty()
        return if (c.isNotEmpty()) TextToSpeech.LANG_COUNTRY_AVAILABLE else TextToSpeech.LANG_AVAILABLE
    }

    override fun onLoadLanguage(language: String?, country: String?, variant: String?): Int =
        onIsLanguageAvailable(language, country, variant)

    @Suppress("DEPRECATION")
    override fun onGetFeaturesForLanguage(
        language: String?,
        country: String?,
        variant: String?
    ): Set<String> {
        if (onIsLanguageAvailable(language, country, variant) < 0) return emptySet()
        return setOf(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS)
    }

    override fun onGetVoices(): List<Voice> = buildVoiceEntries().map { it.voice }

    override fun onGetDefaultVoiceNameFor(language: String?, country: String?, variant: String?): String? {
        val entries = buildVoiceEntries()
        return pickDefaultEntry(entries, language, country)?.voice?.name
    }

    override fun onIsValidVoiceName(voiceName: String?): Int {
        if (voiceName.isNullOrBlank()) return TextToSpeech.ERROR
        val exists = buildVoiceEntries().any { it.voice.name == voiceName }
        return if (exists) TextToSpeech.SUCCESS else TextToSpeech.ERROR
    }

    override fun onLoadVoice(voiceName: String?): Int = onIsValidVoiceName(voiceName)

    override fun onStop() {
        currentStop?.set(true)
        activeJob?.cancel()
    }

    @Suppress("DEPRECATION")
    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val text = (request.charSequenceText ?: request.text ?: "").toString().trim()
        if (text.isEmpty()) {
            safeError(callback)
            return
        }
        val entries = buildVoiceEntries()
        if (entries.isEmpty()) {
            Log.w(TAG, "no usable voice: import offline pack and create a usable voice first")
            safeError(callback)
            return
        }
        val requestedName = request.voiceName
        var entry = requestedName?.takeIf { it.isNotBlank() }
            ?.let { name -> entries.firstOrNull { it.voice.name == name } }
        if (entry == null) {
            if (!requestedName.isNullOrBlank()) {
                Log.w(TAG, "voice '$requestedName' not available, fallback to default")
            }
            entry = pickDefaultEntry(entries, request.language, request.country)
        }
        if (entry == null) {
            safeError(callback)
            return
        }

        val engineId = entry.engineId
        val profile = entry.profile
        val speed = if (engineId == VoiceCompat.ENGINE_ZIPVOICE) {
            SystemTts.speechRateFactor(request.speechRate)
        } else {
            // Qwen3 暂不支持语速调节
            1.0f
        }
        val stop = AtomicBoolean(false)
        currentStop = stop
        var started = false
        var wroteAudio = false
        var callbackBroken = false
        var runningJob: Job? = null

        try {
            runBlocking {
                val job = coroutineContext[Job]
                runningJob = job
                activeJob = job
                if (stop.get()) throw CancellationException("stopped")
                graph.synth.synthesize(
                    text = text,
                    voice = profile,
                    speed = speed,
                    engineId = engineId,
                    onUpdate = {},
                    stream = true,
                    onAudio = { packet ->
                        if (stop.get()) throw CancellationException("stopped")
                        val sampleRate = packet.sampleRate.takeIf { it > 0 } ?: SAMPLE_RATE
                        if (!started) {
                            val status = callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1)
                            if (status != TextToSpeech.SUCCESS) {
                                callbackBroken = true
                                throw CallbackUnavailableException()
                            }
                            started = true
                        }
                        if (packet.gapBeforeMs > 0 && !writeSilence(callback, sampleRate, packet.gapBeforeMs, stop)) {
                            callbackBroken = true
                            throw CallbackUnavailableException()
                        }
                        if (!writePcm16(callback, packet.samples, stop)) {
                            callbackBroken = true
                            throw CallbackUnavailableException()
                        }
                        wroteAudio = true
                    }
                )
            }
            if (stop.get() || callbackBroken) return
            if (!started || !wroteAudio) {
                Log.w(TAG, "synthesis produced no audio")
                safeError(callback)
                return
            }
            callback.done()
        } catch (e: CallbackUnavailableException) {
            Log.w(TAG, "system callback unavailable (stopped or write failed)")
        } catch (e: CancellationException) {
            Log.i(TAG, "synthesis cancelled")
            // 一般是系统 onStop 主动停止；如果并非主动停止且已经输出了一半，通知系统本次失败
            if (!stop.get() && !callbackBroken && started) {
                try {
                    if (!callback.hasFinished()) callback.error()
                } catch (_: Throwable) {
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "synthesis failed: ${e.message}")
            if (!stop.get() && !callbackBroken) {
                if (!started) {
                    safeError(callback)
                } else {
                    try {
                        if (!callback.hasFinished()) callback.error()
                    } catch (_: Throwable) {
                    }
                }
            }
        } finally {
            if (currentStop === stop) currentStop = null
            if (runningJob != null && activeJob === runningJob) activeJob = null
        }
    }

    private fun hasQwenPack(): Boolean = graph.packManager.hasQwen()

    private fun buildVoiceEntries(): List<VoiceEntry> {
        val pack = graph.packManager.installed()
        val zipOk = pack?.hasZipVoice == true
        val qwenOk = pack?.hasQwen == true
        if (!zipOk && !qwenOk) return emptyList()
        val activeId = graph.prefs.activeVoiceId
        val profiles = graph.voiceStore.list()
            .filter { graph.voiceStore.hasAudio(it) }
            .sortedByDescending { it.id == activeId }
        if (profiles.isEmpty()) return emptyList()

        val entries = ArrayList<VoiceEntry>()
        val usedNames = HashSet<String>()
        for (profile in profiles) {
            val zipUsable = zipOk && VoiceCompat.isUsableFor(
                VoiceCompat.ENGINE_ZIPVOICE, true, profile.durationMs, profile.promptText
            )
            val qwenUsable = qwenOk && VoiceCompat.isUsableFor(
                VoiceCompat.ENGINE_QWEN3, true, profile.durationMs, profile.promptText
            )
            if (!zipUsable && !qwenUsable) continue
            for (lang in SystemTts.LANGUAGES) {
                if (zipUsable && lang.zipVoice) {
                    entries.add(makeEntry(profile, VoiceCompat.ENGINE_ZIPVOICE, lang, usedNames))
                }
                if (qwenUsable && lang.qwen3) {
                    entries.add(makeEntry(profile, VoiceCompat.ENGINE_QWEN3, lang, usedNames))
                }
            }
        }
        return entries
    }

    private fun makeEntry(
        profile: VoiceProfile,
        engineId: String,
        lang: SystemTts.VoiceLang,
        usedNames: MutableSet<String>
    ): VoiceEntry {
        val base = SystemTts.voiceLabel(profile.name, engineId, lang)
        val displayName = SystemTts.uniqueLabel(base, profile.id.take(4), usedNames)
        val quality = if (engineId == VoiceCompat.ENGINE_QWEN3) Voice.QUALITY_HIGH else Voice.QUALITY_NORMAL
        val latency = if (engineId == VoiceCompat.ENGINE_QWEN3) Voice.LATENCY_NORMAL else Voice.LATENCY_LOW
        val voice = Voice(displayName, lang.locale, quality, latency, false, emptySet())
        return VoiceEntry(voice, engineId, profile, lang)
    }

    private fun pickDefaultEntry(entries: List<VoiceEntry>, language: String?, country: String?): VoiceEntry? {
        if (entries.isEmpty()) return null
        val includeQwen = entries.any { it.engineId == VoiceCompat.ENGINE_QWEN3 }
        val target = SystemTts.matchOrDefault(language, country, includeQwen) ?: return entries.first()
        val canon = target.locale.language
        val candidates = entries.filter { it.lang.locale.language == canon }
        val exact = candidates.filter {
            it.lang.locale.country.equals(target.locale.country, ignoreCase = true)
        }
        val pool = exact.ifEmpty { candidates }
        // 同一音色同时支持两档时，系统 TTS 默认优先高质量档 Qwen3：热态更快、朗读更自然；
        // 未填参考原文的音色本来就只有 Qwen3 可用，行为一致。
        return pool.firstOrNull { it.engineId == VoiceCompat.ENGINE_QWEN3 }
            ?: pool.firstOrNull()
            ?: entries.first()
    }

    private fun writePcm16(callback: SynthesisCallback, samples: FloatArray, stop: AtomicBoolean): Boolean {
        if (samples.isEmpty()) return true
        val maxBytes = callback.maxBufferSize.coerceAtLeast(2)
        val chunkSamples = (maxBytes / 2).coerceAtLeast(1)
        val buffer = ByteArray(chunkSamples * 2)
        var offset = 0
        while (offset < samples.size) {
            if (stop.get()) return false
            val n = minOf(chunkSamples, samples.size - offset)
            val bytes = SystemTts.encodePcm16(samples, offset, n, buffer)
            val status = callback.audioAvailable(buffer, 0, bytes)
            if (status != TextToSpeech.SUCCESS) return false
            offset += n
        }
        return true
    }

    private fun writeSilence(
        callback: SynthesisCallback,
        sampleRate: Int,
        gapMs: Int,
        stop: AtomicBoolean
    ): Boolean {
        val totalFrames = (gapMs.toLong() * sampleRate.coerceAtLeast(1) / 1000L).toInt()
        if (totalFrames <= 0) return true
        val maxBytes = callback.maxBufferSize.coerceAtLeast(2)
        val chunkFrames = (maxBytes / 2).coerceAtLeast(1)
        val buffer = ByteArray(chunkFrames * 2)
        var left = totalFrames
        while (left > 0) {
            if (stop.get()) return false
            val n = minOf(left, chunkFrames)
            val status = callback.audioAvailable(buffer, 0, n * 2)
            if (status != TextToSpeech.SUCCESS) return false
            left -= n
        }
        return true
    }

    private fun safeError(callback: SynthesisCallback) {
        try {
            if (!callback.hasFinished()) callback.error()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "LongmaoSystemTts"
        private const val SAMPLE_RATE = 24000
    }
}