package com.longmao.tts.tts

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import com.longmao.tts.App
import com.longmao.tts.core.PlaybackTuning
import com.longmao.tts.voice.EngineSelector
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
 * - VoxCPM 1.5（默认主引擎）：仅中文/英文（中国、美国、英国），需要参考原文，44.1 kHz 流式分片输出；
 * - Qwen3-TTS-0.6B：中英日韩德法意葡西俄 10 种语言，原文选填；
 *   中/英文默认语音优先 VoxCPM（音色缺少参考原文时自动只有 Qwen3 条目），其它语种与显式指定 Qwen3 音色时走 Qwen3。
 * 两个引擎都来自同一个完整离线包；音色缺少参考原文时只有 Qwen3 可用。二者均不支持系统语速调节。
 *
 * 合成通过 SynthService 的流式回调把 PCM16 直接交给系统，边生成边播；onStop 会取消当前任务。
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
        // 调用方显式选了 VoxCPM 音色、但文本含中英文以外的文字时，回退到同一音色/语种的 Qwen3 条目
        if (entry.engineId == VoiceCompat.ENGINE_VOXCPM && !EngineSelector.isVoxTextSupported(text)) {
            val langCode = entry.lang.locale.language
            val alt = entries.firstOrNull {
                it.engineId == VoiceCompat.ENGINE_QWEN3 && it.profile.id == entry.profile.id && it.lang.locale.language == langCode
            } ?: entries.firstOrNull { it.engineId == VoiceCompat.ENGINE_QWEN3 && it.lang.locale.language == langCode }
            if (alt != null) {
                Log.i(TAG, "system TTS text has non zh/en letters; fallback VoxCPM -> Qwen3")
                entry = alt
            }
        }

        val engineId = entry.engineId
        val profile = entry.profile
        // VoxCPM 与 Qwen3 均不支持语速调节，系统语速统一按 1.0× 处理
        val speed = 1.0f
        val stop = AtomicBoolean(false)
        currentStop = stop
        var started = false
        var wroteAudio = false
        var callbackBroken = false
        var activeSampleRate = SAMPLE_RATE
        var runningJob: Job? = null

        // 首次回调前先攒一小段 PCM，避免客户端在引擎启动抖动期断粮：
        // Qwen3 原生约 80 ms/帧 → 攒 1 秒；VoxCPM 原生分片约 0.6 秒 → 攒 0.6 秒（首片到达即冲刷）。
        // 若整段音频不足预缓冲目标，则在该段合成结束时立刻冲刷，不额外等待。
        val prebuffer = PcmPrebuffer(
            if (engineId == VoiceCompat.ENGINE_QWEN3) PlaybackTuning.QWEN_SYSTEM_TTS_PREBUFFER_MS
            else PlaybackTuning.VOX_SYSTEM_TTS_PREBUFFER_MS
        )

        fun emitPacket(packet: SynthAudioPacket) {
            if (stop.get()) throw CancellationException("stopped")
            val sampleRate = packet.sampleRate.takeIf { it > 0 } ?: SAMPLE_RATE
            if (!started) {
                val status = callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1)
                if (status != TextToSpeech.SUCCESS) {
                    callbackBroken = true
                    throw CallbackUnavailableException()
                }
                started = true
                activeSampleRate = sampleRate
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

        fun flushPrebuffer() {
            for (packet in prebuffer.drain()) emitPacket(packet)
        }

        try {
            // 阅读器常把整段/整页（可能上千字）一次性交给系统 TTS：这里按句切成 ≤1500 字的分段顺序合成，
            // 避免触发应用内单次 2000 字上限，也控制每段的 PCM 峰值内存；段间与同一 callback 内衔接，朗读不中断。
            val segments = TextChunker.splitDetailed(text, MAX_SEGMENT_CHARS)
            runBlocking {
                val job = coroutineContext[Job]
                runningJob = job
                activeJob = job
                for ((index, segment) in segments.withIndex()) {
                    if (stop.get()) throw CancellationException("stopped")
                    if (index > 0 && started) {
                        if (!writeSilence(callback, activeSampleRate, SEGMENT_GAP_MS, stop)) {
                            callbackBroken = true
                            throw CallbackUnavailableException()
                        }
                    }
                    graph.synth.synthesize(
                        text = segment.text,
                        voice = profile,
                        speed = speed,
                        engineId = engineId,
                        onUpdate = {},
                        stream = true,
                        onAudio = { packet ->
                            if (stop.get()) throw CancellationException("stopped")
                            if (!started) {
                                if (prebuffer.add(packet)) flushPrebuffer()
                            } else {
                                emitPacket(packet)
                            }
                        }
                    )
                    // 短句总音频不足预缓冲目标时，段内合成已结束，立即冲刷给系统，避免等待下一段或拖到 done
                    if (!started && !prebuffer.isEmpty) flushPrebuffer()
                }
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
            prebuffer.clear()
            if (currentStop === stop) currentStop = null
            if (runningJob != null && activeJob === runningJob) activeJob = null
        }
    }

    private fun hasQwenPack(): Boolean = graph.packManager.hasQwen()

    private fun buildVoiceEntries(): List<VoiceEntry> {
        val pack = graph.packManager.installed()
        val voxOk = pack?.hasVox == true && VoxEngine.isRuntimeSupported()
        val qwenOk = pack?.hasQwen == true
        if (!voxOk && !qwenOk) return emptyList()
        val activeId = graph.prefs.activeVoiceId
        val profiles = graph.voiceStore.list()
            .filter { graph.voiceStore.hasAudio(it) }
            .sortedByDescending { it.id == activeId }
        if (profiles.isEmpty()) return emptyList()

        val entries = ArrayList<VoiceEntry>()
        val usedNames = HashSet<String>()
        for (profile in profiles) {
            val voxUsable = voxOk && VoiceCompat.isUsableFor(
                VoiceCompat.ENGINE_VOXCPM, true, profile.durationMs, profile.promptText
            )
            val qwenUsable = qwenOk && VoiceCompat.isUsableFor(
                VoiceCompat.ENGINE_QWEN3, true, profile.durationMs, profile.promptText
            )
            if (!voxUsable && !qwenUsable) continue
            for (lang in SystemTts.LANGUAGES) {
                if (voxUsable && lang.voxCpm) {
                    entries.add(makeEntry(profile, VoiceCompat.ENGINE_VOXCPM, lang, usedNames))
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
        val quality = Voice.QUALITY_HIGH
        val latency = Voice.LATENCY_NORMAL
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
        // 同一音色两个引擎都可用时，系统 TTS 默认优先 VoxCPM 1.5（默认主引擎，热态 RTF/首音更优）；
        // 缺少参考原文的音色只有 Qwen3 条目，非中英语种也只有 Qwen3 条目。
        return pool.firstOrNull { it.engineId == VoiceCompat.ENGINE_VOXCPM }
            ?: pool.firstOrNull { it.engineId == VoiceCompat.ENGINE_QWEN3 }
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
        private const val MAX_SEGMENT_CHARS = 1500
        private const val SEGMENT_GAP_MS = 180
    }
}