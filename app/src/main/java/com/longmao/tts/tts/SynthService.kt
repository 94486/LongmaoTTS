package com.longmao.tts.tts

import android.util.Log
import com.longmao.tts.core.AudioMath
import com.longmao.tts.core.Plan
import com.longmao.tts.core.Prefs
import com.longmao.tts.core.WavIo
import com.longmao.tts.pack.PackManager
import com.longmao.tts.voice.EngineStatus
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceProfile
import com.longmao.tts.voice.VoiceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.coroutineContext

class SynthException(
    message: String,
    val needVoiceText: Boolean = false,
    val needQwenPack: Boolean = false,
    val needZipPack: Boolean = false
) : Exception(message)

data class SynthUpdate(val stage: String, val detail: String, val fraction: Float)

/** 流式音频分片：按生成顺序交给播放器；gapBeforeMs 表示该片前需要补的段间静音（毫秒）。 */
data class SynthAudioPacket(
    val samples: FloatArray,
    val sampleRate: Int,
    val gapBeforeMs: Int = 0
)

data class SynthOutput(
    val samples: FloatArray,
    val sampleRate: Int,
    val elapsedMs: Long,
    val audioMs: Int,
    val loadMs: Long,
    val chunkCount: Int,
    val engineTag: String = "ZipVoice",
    val firstPcmMs: Long = 0L,
    val backend: String = ""
) {
    val rtf: Float get() = if (audioMs <= 0) 0f else elapsedMs.toFloat() / audioMs
}

/** 两种引擎共用的文本辅助：分块、语种判断与跨语种时决定是否携带参考原文。 */
object QwenText {
    private val LANG_TAGS = mapOf(
        "auto" to "auto",
        "zh" to "chinese",
        "en" to "english",
        "ja" to "japanese",
        "ko" to "korean",
        "de" to "german",
        "fr" to "french",
        "ru" to "russian",
        "pt" to "portuguese",
        "es" to "spanish",
        "it" to "italian",
        "chinese" to "chinese",
        "english" to "english",
        "japanese" to "japanese",
        "korean" to "korean",
        "german" to "german",
        "french" to "french",
        "russian" to "russian",
        "portuguese" to "portuguese",
        "spanish" to "spanish",
        "italian" to "italian"
    )

    /** 判断文本主导书写系统：1=汉字，2=拉丁字母，0=混合/其它（数字、标点等）。 */
    fun scriptClass(text: String): Int {
        var han = 0
        var latin = 0
        for (c in text) {
            when {
                c in '\u4e00'..'\u9fff' -> han++
                c in 'a'..'z' || c in 'A'..'Z' -> latin++
            }
        }
        return when {
            han > latin -> 1
            latin > han -> 2
            else -> 0
        }
    }

    /** 把 BCP-47 标签（zh-CN、en-US、ja 等）或 Qwen 语种名统一成运行时接受的语种名。 */
    fun normalizeLanguage(tag: String?): String? {
        val t = tag?.trim()?.lowercase()?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return null
        return LANG_TAGS[t] ?: LANG_TAGS[t.substringBefore('-')]
    }

    /**
     * 系统 TextClassifier 不可用或置信度不足时的书写系统兜底：
     * 假名→日语、谚文→韩语、西里尔→俄语，汉字/拉丁按主导字符判断。
     */
    fun detectByScript(text: String): String? {
        var kana = 0
        var hangul = 0
        var cyrillic = 0
        for (c in text) {
            when (c.code) {
                in 0x3040..0x30FF -> kana++
                in 0xAC00..0xD7AF, in 0x1100..0x11FF, in 0x3130..0x318F -> hangul++
                in 0x0400..0x04FF -> cyrillic++
            }
        }
        return when {
            kana > 0 -> "japanese"
            hangul > 0 -> "korean"
            cyrillic > 0 -> "russian"
            else -> when (scriptClass(text)) {
                1 -> "chinese"
                2 -> "english"
                else -> null
            }
        }
    }

    /**
     * Qwen3 参考原文选择：同语种时带上原文走完整上下文克隆（ICL）；目标文本与原文语种不同则返回空串，
     * 让模型只提取音色特征（x_vector_only），避免把参考语言带进目标语音。
     * refLanguage / targetLanguage 可传入系统语种识别结果；为空或 "auto" 时退回书写系统判断。
     */
    fun transcriptFor(
        refText: String,
        targetChunk: String,
        refLanguage: String? = null,
        targetLanguage: String? = null
    ): String {
        val ref = refText.trim()
        if (ref.isEmpty()) return ""
        val a = normalizeLanguage(refLanguage)?.takeIf { it != "auto" } ?: detectByScript(ref)
        val b = normalizeLanguage(targetLanguage)?.takeIf { it != "auto" } ?: detectByScript(targetChunk)
        return if (a != null && b != null && a != b) "" else ref
    }

    /** 给运行时的目标语种：优先书写系统判断，无法判断时交给 auto。 */
    fun languageFor(targetChunk: String): String = detectByScript(targetChunk) ?: "auto"
}

/** 合成流水线：校验素材 → 懒加载模型 → 长文本分块 → 流式音频回调 / 拼接 → 返回统计。支持 ZipVoice 与 Qwen3。 */
class SynthService(
    private val engine: TtsEngine,
    private val qwenEngine: QwenEngine,
    private val packManager: PackManager,
    private val voiceStore: VoiceStore,
    private val prefs: Prefs,
    private val languageDetector: QwenLanguageDetector
) {
    /** 原生合成不可重入：同一时间只允许一个合成任务（取消后也要等当前分块跑完）。 */
    private val synthMutex = Mutex()

    /**
     * @param stream true 时边生成边通过 [onAudio] 输出分片：Qwen3 为原生回调分片级真流式，ZipVoice 为文本块级流式
     *               （多块文本会把首块缩短到 32 字以内，单块短文本不变）。
     * @param onFirstAudio 首个非空音频分片产生时回调一次，值为从开始合成到首音的毫秒数
     */
    suspend fun synthesize(
        text: String,
        voice: VoiceProfile,
        speed: Float,
        engineId: String,
        onUpdate: (SynthUpdate) -> Unit,
        stream: Boolean = false,
        onAudio: ((SynthAudioPacket) -> Unit)? = null,
        onFirstAudio: ((Long) -> Unit)? = null
    ): SynthOutput {
        // 单次文本上限：避免超长文本的整段 PCM 与拼接收尾两份缓冲同时驻留导致内存峰值过高
        val chars = text.trim().length
        if (chars > MAX_TEXT_CHARS) {
            throw SynthException("文本过长（$chars 字），单次最多 $MAX_TEXT_CHARS 字，请分段合成。")
        }
        return withContext(Dispatchers.Default) {
            synthMutex.withLock {
                if (engineId == VoiceCompat.ENGINE_QWEN3) {
                    doQwenSynthesize(text, voice, onUpdate, stream, onAudio, onFirstAudio)
                } else {
                    doZipVoiceSynthesize(text, voice, speed, onUpdate, stream, onAudio, onFirstAudio)
                }
            }
        }
    }

    private suspend fun doZipVoiceSynthesize(
        text: String,
        voice: VoiceProfile,
        speed: Float,
        onUpdate: (SynthUpdate) -> Unit,
        stream: Boolean,
        onAudio: ((SynthAudioPacket) -> Unit)?,
        onFirstAudio: ((Long) -> Unit)?
    ): SynthOutput {
        val pack = packManager.installed()?.takeIf { it.hasZipVoice } ?: throw SynthException(
            "当前没有可用的极速档引擎，先去「离线包」页导入离线包 ${Plan.packFileName}。", needZipPack = true
        )
        val refFile = voiceStore.audioFile(voice)
        if (!refFile.isFile) throw SynthException("音色「${voice.name}」的参考音频不见了，请重新导入或重录。")
        when (VoiceCompat.zipVoiceStatus(true, voice.durationMs, voice.promptText)) {
            EngineStatus.Status.NEED_TEXT -> throw SynthException(
                "音色「${voice.name}」还没有填写参考原文。ZipVoice 需要这段音频对应的文字才能克隆。", needVoiceText = true
            )
            EngineStatus.Status.AUDIO_TOO_SHORT -> throw SynthException("音色「${voice.name}」的参考音频太短，请换一段 3–10 秒的音频。")
            EngineStatus.Status.NO_AUDIO -> throw SynthException("音色「${voice.name}」缺少参考音频。")
            else -> Unit
        }
        val chunks = if (stream) TextChunker.splitStreamingDetailed(text) else TextChunker.splitDetailed(text)
        if (chunks.isEmpty()) throw SynthException("先输入要合成的文字。")

        // 两套模型同时常驻内存峰值过高（Qwen3 约 1.3 GB + ZipVoice），切换引擎前先释放另一方
        if (qwenEngine.isLoaded) {
            onUpdate(SynthUpdate("load", "切换引擎，正在释放 Qwen3 内存…", 0f))
            qwenEngine.release()
        }

        val threads = Plan.normalizeThreads(prefs.threadCount(Plan.defaultThreads))
        val key = TtsEngine.keyOf(pack.rootDir, threads)
        if (engine.loadedKeyOrNull != key) {
            onUpdate(SynthUpdate("load", "正在加载极速档 ZipVoice（$threads 线程）…", 0f))
            try {
                engine.ensureLoaded(pack.rootDir, threads)
            } catch (e: TtsException) {
                throw SynthException(e.message ?: "ZipVoice 模型加载失败")
            }
        }

        onUpdate(SynthUpdate("prepare", "正在准备参考音频…", 0f))
        val pcm = WavIo.read(refFile)
        val refSamples = if (pcm.sampleRate == 24000) pcm.samples else AudioMath.resample(pcm.samples, pcm.sampleRate, 24000)
        val refText = voice.promptText.trim()

        val start = System.currentTimeMillis()
        var firstPcmMs = -1L
        val parts = ArrayList<FloatArray>(chunks.size)
        val gapsMs = ArrayList<Int>(chunks.size)
        var outRate = 24000
        chunks.forEachIndexed { i, chunk ->
            coroutineContext.ensureActive()
            onUpdate(SynthUpdate("synth", "正在合成第 ${i + 1}/${chunks.size} 段…", i.toFloat() / chunks.size))
            val audio = try {
                engine.synthesize(chunk.text, refSamples, 24000, refText, speed)
            } catch (e: TtsException) {
                throw SynthException(e.message ?: "ZipVoice 合成失败")
            }
            val samples = audio.samples ?: FloatArray(0)
            if (samples.isEmpty()) return@forEachIndexed
            val sr = audio.sampleRate.takeIf { it > 0 } ?: 24000
            outRate = sr
            val gapMs = if (parts.isNotEmpty()) SpeechPauses.gapMs(chunk.boundaryBefore) else 0
            if (onAudio != null) {
                if (firstPcmMs < 0L) {
                    firstPcmMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                    onFirstAudio?.invoke(firstPcmMs)
                }
                onAudio(SynthAudioPacket(samples, sr, gapBeforeMs = gapMs))
            }
            if (parts.isNotEmpty()) gapsMs.add(gapMs)
            parts.add(samples)
        }
        coroutineContext.ensureActive()
        if (parts.isEmpty()) throw SynthException("合成失败：没有生成音频。")
        val gapFrames = gapsMs.map { AudioMath.framesForMs(it, outRate) }
        val merged = AudioMath.concatWithSilence(parts, gapFrames)
        val elapsed = System.currentTimeMillis() - start
        val audioMs = AudioMath.msForSamples(merged.size, outRate)
        val rtf = if (audioMs > 0) elapsed.toFloat() / audioMs else 0f
        val firstMs = firstPcmMs.coerceAtLeast(0L)
        val gapLog = if (gapsMs.isEmpty()) "0" else gapsMs.joinToString("/")
        Log.i(
            PERF_TAG,
            "engine=ZipVoice threads=$threads chunks=${chunks.size} stream=$stream loadMs=${engine.lastLoadMs} " +
                "gapsMs=$gapLog firstPcmMs=$firstMs elapsedMs=$elapsed audioMs=$audioMs rtf=${String.format(Locale.US, "%.2f", rtf)}"
        )
        return SynthOutput(
            samples = merged,
            sampleRate = outRate,
            elapsedMs = elapsed,
            audioMs = audioMs,
            loadMs = engine.lastLoadMs,
            chunkCount = chunks.size,
            engineTag = "ZipVoice",
            firstPcmMs = firstMs,
            backend = "ZipVoice · $threads 线程"
        )
    }

    private suspend fun doQwenSynthesize(
        text: String,
        voice: VoiceProfile,
        onUpdate: (SynthUpdate) -> Unit,
        stream: Boolean,
        onAudio: ((SynthAudioPacket) -> Unit)?,
        onFirstAudio: ((Long) -> Unit)?
    ): SynthOutput {
        val pack = packManager.installed()?.takeIf { it.hasQwen } ?: throw SynthException(
            "当前离线包不含高质量档 Qwen3-TTS-0.6B，去「离线包」页导入完整离线包 ${Plan.packFileName}。", needQwenPack = true
        )
        val refFile = voiceStore.audioFile(voice)
        if (!refFile.isFile) throw SynthException("音色「${voice.name}」的参考音频不见了，请重新导入或重录。")
        when (VoiceCompat.qwenStatus(true, voice.durationMs)) {
            EngineStatus.Status.AUDIO_TOO_SHORT -> throw SynthException("音色「${voice.name}」的参考音频太短，请换一段 3–10 秒的音频。")
            EngineStatus.Status.NO_AUDIO -> throw SynthException("音色「${voice.name}」缺少参考音频。")
            else -> Unit
        }
        val chunks = TextChunker.splitDetailed(text, QWEN_MAX_CHARS)
        if (chunks.isEmpty()) throw SynthException("先输入要合成的文字。")

        // 与极速档互斥驻留：切到 Qwen3 前先释放 ZipVoice，降低内存峰值
        if (engine.isLoaded) {
            onUpdate(SynthUpdate("load", "切换引擎，正在释放 ZipVoice 内存…", 0f))
            engine.release()
        }

        val root = pack.rootDir
        if (qwenEngine.loadedKeyOrNull != root.absolutePath) {
            onUpdate(SynthUpdate("load", "正在加载 Qwen3-TTS-0.6B（首次需数秒，之后常驻）…", 0f))
            try {
                qwenEngine.ensureOpen(root)
            } catch (e: QwenException) {
                throw SynthException(e.message ?: "Qwen3 模型加载失败")
            }
        }
        val backend = qwenEngine.backendLabel
        onUpdate(SynthUpdate("prepare", "正在准备参考音频 · $backend", 0f))
        val refText = voice.promptText.trim()
        val options = runCatching { prefs.qwenOptions.validatedOrThrow() }.getOrDefault(QwenOptions.DEFAULT)

        // 语种自动识别：系统 TextClassifier（置信度 >=0.9）优先，失败退书写系统判断；识别一次供全部分段复用
        val detectedTarget = languageDetector.detect(text)
        val targetLanguage = detectedTarget ?: QwenText.languageFor(text)
        val refLanguage = if (refText.isNotEmpty()) {
            languageDetector.detect(refText) ?: QwenText.languageFor(refText)
        } else {
            null
        }
        Log.i(
            PERF_TAG,
            "lang target=$targetLanguage detected=${detectedTarget ?: "none"} ref=${refLanguage ?: "none"} " +
                "seed=${options.seed} changedOptions=${options.changedCount}"
        )

        val start = System.currentTimeMillis()
        var firstPcmMs = -1L
        val ctx = coroutineContext
        val parts = ArrayList<FloatArray>(chunks.size)
        val gapsMs = ArrayList<Int>(chunks.size)
        val audioSink: ((SynthAudioPacket) -> Unit)? = if (stream) onAudio else null
        chunks.forEachIndexed { i, chunk ->
            ctx.ensureActive()
            onUpdate(SynthUpdate("synth", "Qwen3 正在合成第 ${i + 1}/${chunks.size} 段…", i.toFloat() / chunks.size))
            val transcript = QwenText.transcriptFor(refText, chunk.text, refLanguage, targetLanguage)
            val chunkLanguage = targetLanguage.takeIf { it != "auto" } ?: QwenText.languageFor(chunk.text)
            val gapMs = if (parts.isNotEmpty()) SpeechPauses.gapMs(chunk.boundaryBefore) else 0
            var firstFragmentOfChunk = true
            val samples = try {
                qwenEngine.synthesize(
                    text = chunk.text,
                    referenceWav = refFile,
                    refText = transcript,
                    language = chunkLanguage,
                    options = options,
                    onPcm = if (audioSink != null) { pcm ->
                        if (pcm.isNotEmpty()) {
                            if (firstPcmMs < 0L) {
                                firstPcmMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                onFirstAudio?.invoke(firstPcmMs)
                            }
                            val gap = if (firstFragmentOfChunk) gapMs else 0
                            firstFragmentOfChunk = false
                            audioSink(SynthAudioPacket(pcm, QwenEngine.SAMPLE_RATE, gap))
                        }
                    } else null,
                    cancelled = { !ctx.isActive }
                )
            } catch (e: QwenException) {
                ctx.ensureActive()
                throw SynthException(e.message ?: "Qwen3 合成失败")
            }
            // 原生侧已被取消会返回空数组，这里立刻抛出 CancellationException
            ctx.ensureActive()
            if (samples.isNotEmpty()) {
                if (parts.isNotEmpty()) gapsMs.add(gapMs)
                parts.add(samples)
            }
        }
        coroutineContext.ensureActive()
        if (parts.isEmpty()) throw SynthException("合成失败：没有生成音频。")
        val outRate = QwenEngine.SAMPLE_RATE
        val gapFrames = gapsMs.map { AudioMath.framesForMs(it, outRate) }
        val merged = AudioMath.concatWithSilence(parts, gapFrames)
        val elapsed = System.currentTimeMillis() - start
        val audioMs = AudioMath.msForSamples(merged.size, outRate)
        val rtf = if (audioMs > 0) elapsed.toFloat() / audioMs else 0f
        val firstMs = firstPcmMs.coerceAtLeast(0L)
        val gapLog = if (gapsMs.isEmpty()) "0" else gapsMs.joinToString("/")
        Log.i(
            PERF_TAG,
            "engine=Qwen3 backend='${qwenEngine.backendLabel}' chunks=${chunks.size} stream=$stream " +
                "gapsMs=$gapLog seed=${options.seed} changedOptions=${options.changedCount} lang=$targetLanguage " +
                "loadMs=${qwenEngine.lastLoadMs} firstPcmMs=$firstMs elapsedMs=$elapsed audioMs=$audioMs " +
                "rtf=${String.format(Locale.US, "%.2f", rtf)}"
        )
        return SynthOutput(
            samples = merged,
            sampleRate = outRate,
            elapsedMs = elapsed,
            audioMs = audioMs,
            loadMs = qwenEngine.lastLoadMs,
            chunkCount = chunks.size,
            engineTag = "Qwen3",
            firstPcmMs = firstMs,
            backend = qwenEngine.backendLabel
        )
    }

    companion object {
        /**
         * Qwen3 每段最多字符数。优先按句号级整句合并，尽量让一段包含 2–3 个完整短句以保留句间韵律；
         * 超长单句再回退逗号切分。96 字在 24 kHz 下输出约 20–25 秒，远低于 max_new_tokens=2048 上限。
         */
        const val QWEN_MAX_CHARS = 96

        /** 单次合成文本上限（约 8 分钟音频，PCM 约 46 MB/份）。 */
        const val MAX_TEXT_CHARS = 2000
        const val PERF_TAG = "LongmaoPerf"
    }
}