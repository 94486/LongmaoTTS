package com.longmao.tts.client

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import com.longmao.tts.share.ShareClient
import com.longmao.tts.share.ShareProtocol
import com.longmao.tts.tts.SystemTts
import com.longmao.tts.tts.TextChunker
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 客户端（B 设备）系统 TTS 引擎：把系统/其它应用的朗读请求通过局域网发给 A 设备合成，PCM16 流式回传给系统播放。
 * 暴露的 Voice 固定为「服务端上次连接时的当前音色 × 服务端支持的语种」；未连接或服务端忙时返回错误。
 */
class ClientTtsService : TextToSpeechService() {

    @Volatile
    private var activeStop: AtomicBoolean? = null

    @Volatile
    private var activeThread: Thread? = null

    @Volatile
    private var activeInSynth = false

    private data class VoiceEntry(val voice: Voice, val lang: SystemTts.VoiceLang)

    private class CallbackBroken : Exception()

    private fun prefs(): ClientPrefs = ClientPrefs(applicationContext)

    private fun serverInfo(): ShareClient.ServerInfo? = prefs().loadServerInfo()

    private fun includeQwen(info: ShareClient.ServerInfo?): Boolean {
        if (info == null) return false
        if (info.engineId == "qwen3") return true
        return info.languages.any { it in ShareProtocol.EXTRA_LANGUAGES }
    }

    private fun supportedLangs(info: ShareClient.ServerInfo?): List<SystemTts.VoiceLang> {
        if (info == null || info.voice.isBlank() || info.languages.isEmpty()) return emptyList()
        val wanted = info.languages.mapNotNull { SystemTts.canonicalLanguage(it) }.toSet()
        return SystemTts.LANGUAGES.filter { it.locale.language in wanted }
    }

    private fun buildVoiceEntries(): List<VoiceEntry> {
        val info = serverInfo() ?: return emptyList()
        if (info.voice.isBlank()) return emptyList()
        val engineId = if (info.engineId == "qwen3") SystemTts.ENGINE_QWEN3 else SystemTts.ENGINE_VOXCPM
        val out = ArrayList<VoiceEntry>()
        for (lang in supportedLangs(info)) {
            val name = "共享 · " + SystemTts.voiceLabel(info.voice, engineId, lang)
            val voice = Voice(name, lang.locale, Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, emptySet())
            out.add(VoiceEntry(voice, lang))
        }
        return out
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Client system TTS created; voices=${buildVoiceEntries().size}")
    }

    override fun onDestroy() {
        activeStop?.set(true)
        if (activeInSynth) runCatching { ClientSession.cancel() }
        super.onDestroy()
    }

    override fun onGetLanguage(): Array<String> {
        val info = serverInfo()
        return SystemTts.languageTriples(includeQwen(info))
    }

    override fun onIsLanguageAvailable(language: String?, country: String?, variant: String?): Int {
        val info = serverInfo() ?: return TextToSpeech.LANG_NOT_SUPPORTED
        val langs = supportedLangs(info)
        if (langs.isEmpty()) return TextToSpeech.LANG_NOT_SUPPORTED
        val match = SystemTts.matchLanguage(language, country, includeQwen(info))
            ?: SystemTts.matchLanguage(language, country, false)
            ?: return TextToSpeech.LANG_NOT_SUPPORTED
        val c = country?.trim().orEmpty()
        return if (c.isNotEmpty()) TextToSpeech.LANG_COUNTRY_AVAILABLE else TextToSpeech.LANG_AVAILABLE
    }

    override fun onLoadLanguage(language: String?, country: String?, variant: String?): Int =
        onIsLanguageAvailable(language, country, variant)

    @Suppress("DEPRECATION")
    override fun onGetFeaturesForLanguage(language: String?, country: String?, variant: String?): Set<String> {
        if (onIsLanguageAvailable(language, country, variant) < 0) return emptySet()
        return setOf(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS)
    }

    override fun onGetVoices(): List<Voice> = buildVoiceEntries().map { it.voice }

    override fun onGetDefaultVoiceNameFor(language: String?, country: String?, variant: String?): String? {
        val entries = buildVoiceEntries()
        val info = serverInfo() ?: return entries.firstOrNull()?.voice?.name
        val target = SystemTts.matchOrDefault(language, country, includeQwen(info)) ?: return entries.firstOrNull()?.voice?.name
        return entries.firstOrNull { it.lang.locale.language == target.locale.language && it.lang.locale.country == target.locale.country }
            ?.voice?.name
            ?: entries.firstOrNull { it.lang.locale.language == target.locale.language }?.voice?.name
            ?: entries.firstOrNull()?.voice?.name
    }

    override fun onIsValidVoiceName(voiceName: String?): Int {
        if (voiceName.isNullOrBlank()) return TextToSpeech.ERROR
        return if (buildVoiceEntries().any { it.voice.name == voiceName }) TextToSpeech.SUCCESS else TextToSpeech.ERROR
    }

    override fun onLoadVoice(voiceName: String?): Int = onIsValidVoiceName(voiceName)

    override fun onStop() {
        activeStop?.set(true)
        if (activeInSynth) runCatching { ClientSession.cancel() }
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
            Log.w(TAG, "no shared voice yet: connect to server first")
            safeError(callback)
            return
        }
        val requestedName = request.voiceName
        var entry = requestedName?.takeIf { it.isNotBlank() }?.let { name -> entries.firstOrNull { it.voice.name == name } }
        if (entry == null) {
            val defName = onGetDefaultVoiceNameFor(request.language, request.country, request.variant)
            entry = entries.firstOrNull { it.voice.name == defName } ?: entries.first()
        }
        val stop = AtomicBoolean(false)
        activeStop = stop
        activeInSynth = false
        val thread = Thread({ runRemote(text, callback, stop) }, "LongmaoClientTts")
        thread.isDaemon = true
        activeThread = thread
        thread.start()
    }

    private fun runRemote(text: String, callback: SynthesisCallback, stop: AtomicBoolean) {
        var started = false
        var wroteAudio = false
        var callbackBroken = false
        var activeRate = 24000

        fun emit(samples: FloatArray, sampleRate: Int, gapMs: Int) {
            if (stop.get()) throw java.util.concurrent.CancellationException("stopped")
            if (samples.isEmpty() && gapMs <= 0) return
            if (!started) {
                val rate = if (sampleRate > 0) sampleRate else 24000
                val status = callback.start(rate, AudioFormat.ENCODING_PCM_16BIT, 1)
                if (status != TextToSpeech.SUCCESS) throw CallbackBroken()
                started = true
                activeRate = rate
            }
            if (gapMs > 0 && wroteAudio) {
                if (!writeSilence(callback, activeRate, gapMs, stop)) throw CallbackBroken()
            }
            if (samples.isNotEmpty()) {
                if (!writePcm16(callback, samples, stop)) throw CallbackBroken()
                wroteAudio = true
            }
        }

        try {
            val segments = TextChunker.splitDetailed(text, MAX_SEGMENT_CHARS)
            for ((index, segment) in segments.withIndex()) {
                if (stop.get()) return
                if (index > 0 && started) {
                    if (!writeSilence(callback, activeRate, SEGMENT_GAP_MS, stop)) {
                        callbackBroken = true
                        throw CallbackBroken()
                    }
                }
                activeInSynth = true
                try {
                    ClientSession.synth(applicationContext, segment.text, object : ShareClient.Listener {
                        override fun onAudio(samples: FloatArray, sampleRate: Int, gapMs: Int) {
                            emit(samples, sampleRate, gapMs)
                        }
                    })
                } finally {
                    activeInSynth = false
                }
            }
            if (stop.get() || callbackBroken) return
            if (!started || !wroteAudio) {
                Log.w(TAG, "remote synthesis produced no audio")
                safeError(callback)
                return
            }
            callback.done()
        } catch (_: CallbackBroken) {
            Log.w(TAG, "system callback unavailable")
        } catch (_: java.util.concurrent.CancellationException) {
            if (!stop.get() && !callbackBroken && started) safeEndError(callback)
        } catch (e: ShareClient.ShareException) {
            Log.w(TAG, "remote synthesis failed: ${e.code} ${e.message}")
            if (!stop.get() && !callbackBroken) {
                if (!started) safeError(callback) else safeEndError(callback)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "remote synthesis failed: ${e.message}")
            if (!stop.get() && !callbackBroken) {
                if (!started) safeError(callback) else safeEndError(callback)
            }
        } finally {
            activeInSynth = false
            if (activeStop === stop) activeStop = null
        }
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
            if (callback.audioAvailable(buffer, 0, bytes) != TextToSpeech.SUCCESS) return false
            offset += n
        }
        return true
    }

    private fun writeSilence(callback: SynthesisCallback, sampleRate: Int, gapMs: Int, stop: AtomicBoolean): Boolean {
        val totalFrames = (gapMs.toLong() * sampleRate.coerceAtLeast(1) / 1000L).toInt()
        if (totalFrames <= 0) return true
        val maxBytes = callback.maxBufferSize.coerceAtLeast(2)
        val chunkFrames = (maxBytes / 2).coerceAtLeast(1)
        val buffer = ByteArray(chunkFrames * 2)
        var left = totalFrames
        while (left > 0) {
            if (stop.get()) return false
            val n = minOf(left, chunkFrames)
            if (callback.audioAvailable(buffer, 0, n * 2) != TextToSpeech.SUCCESS) return false
            left -= n
        }
        return true
    }

    private fun safeError(callback: SynthesisCallback) = failCallback(callback)

    private fun safeEndError(callback: SynthesisCallback) = failCallback(callback)

    /**
     * 通知系统本次合成失败。Android 的 PlaybackSynthesisCallback.error() 只记录错误码，不会自己派发 onError：
     * 未 start 时要靠 done() 走 mItem == null 分支派发错误；已 start 时要靠 done() 停掉队列项才能回调调用方。
     * 只调 error() 不调 done()，调用方的 UtteranceProgressListener 会一直收不到失败直到超时。
     */
    private fun failCallback(callback: SynthesisCallback) {
        try {
            if (callback.hasFinished()) return
            callback.error()
            if (!callback.hasFinished()) callback.done()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "LongmaoClientTts"
        private const val MAX_SEGMENT_CHARS = 1500
        private const val SEGMENT_GAP_MS = 180
    }
}