package com.longmao.tts.tts

import android.util.Log
import com.longmao.tts.core.AudioMath
import com.longmao.tts.core.Plan
import com.longmao.tts.core.Prefs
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
    val needVoxPack: Boolean = false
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
    val engineTag: String = "Qwen3",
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

/**
 * 合成流水线：校验素材 → 懒加载模型 → 长文本分块 → 流式音频回调 / 拼接 → 返回统计。
 * 支持 VoxCPM 1.5（默认主引擎，44.1 kHz）与 Qwen3-TTS-0.6B（24 kHz）；两套模型互斥驻留以控制内存峰值。
 */
class SynthService(
    private val voxEngine: VoxEngine,
    private val qwenEngine: QwenEngine,
    private val packManager: PackManager,
    private val voiceStore: VoiceStore,
    private val prefs: Prefs,
    private val languageDetector: QwenLanguageDetector
) {
    /** 原生合成不可重入：同一时间只允许一个合成任务（取消后也要等当前分块跑完）。 */
    private val synthMutex = Mutex()

    /**
     * @param stream true 时边生成边通过 [onAudio] 输出分片：VoxCPM 1.5 按 64 字均衡块逐段合成并回调原生分片；
     *               Qwen3 为原生回调分片级真流式。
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
                    doVoxSynthesize(text, voice, onUpdate, stream, onAudio, onFirstAudio)
                }
            }
        }
    }

    /**
     * 非阻塞合成（供局域网共享服务使用）：若当前已有本机或其它设备的合成任务占用引擎，立即返回 null，
     * 由调用方回复「服务端正忙」，不排队等待，避免互相阻塞。
     */
    suspend fun trySynthesize(
        text: String,
        voice: VoiceProfile,
        speed: Float,
        engineId: String,
        onUpdate: (SynthUpdate) -> Unit,
        stream: Boolean = false,
        onAudio: ((SynthAudioPacket) -> Unit)? = null,
        onFirstAudio: ((Long) -> Unit)? = null
    ): SynthOutput? {
        val chars = text.trim().length
        if (chars > MAX_TEXT_CHARS) {
            throw SynthException("文本过长（$chars 字），单次最多 $MAX_TEXT_CHARS 字，请分段合成。")
        }
        return withContext(Dispatchers.Default) {
            if (!synthMutex.tryLock()) return@withContext null
            try {
                if (engineId == VoiceCompat.ENGINE_QWEN3) {
                    doQwenSynthesize(text, voice, onUpdate, stream, onAudio, onFirstAudio)
                } else {
                    doVoxSynthesize(text, voice, onUpdate, stream, onAudio, onFirstAudio)
                }
            } finally {
                synthMutex.unlock()
            }
        }
    }

    private suspend fun doVoxSynthesize(
        text: String,
        voice: VoiceProfile,
        onUpdate: (SynthUpdate) -> Unit,
        stream: Boolean,
        onAudio: ((SynthAudioPacket) -> Unit)?,
        onFirstAudio: ((Long) -> Unit)?
    ): SynthOutput {
        val pack = packManager.installed()?.takeIf { it.hasVox } ?: throw SynthException(
            "当前没有可用的 VoxCPM 1.5 引擎，先去「离线包」页导入离线包 ${Plan.packFileName}。", needVoxPack = true
        )
        val refFile = voiceStore.audioFile(voice)
        if (!refFile.isFile) throw SynthException("音色「${voice.name}」的参考音频不见了，请重新导入或重录。")
        when (VoiceCompat.voxStatus(true, voice.durationMs, voice.promptText)) {
            EngineStatus.Status.NEED_TEXT -> throw SynthException(
                "音色「${voice.name}」还没有填写参考原文。VoxCPM 1.5 需要这段音频逐字对应的文字才能克隆。", needVoiceText = true
            )
            EngineStatus.Status.AUDIO_TOO_SHORT -> throw SynthException("音色「${voice.name}」的参考音频太短，请换一段 3–10 秒的音频。")
            EngineStatus.Status.NO_AUDIO -> throw SynthException("音色「${voice.name}」缺少参考音频。")
            else -> Unit
        }

        // 与 Qwen3 互斥驻留：VoxCPM（Q8_0 约 1.0 GB + HTP 图）跑在独立 serve 线程里，切回来前先彻底释放
        if (qwenEngine.isLoaded) {
            onUpdate(SynthUpdate("load", "切换引擎，正在释放 Qwen3 内存…", 0f))
            qwenEngine.release()
            try {
                System.gc()
                System.runFinalization()
                Thread.sleep(80)
            } catch (_: Throwable) {
            }
        }

        val root = pack.rootDir
        if (!voxEngine.isLoadedFor(root)) {
            onUpdate(SynthUpdate("load", "正在加载 VoxCPM 1.5（首次可能需编译 HTP 图，数秒到数十秒）…", 0f))
            try {
                voxEngine.ensureOpen(root)
            } catch (e: VoxException) {
                throw SynthException(e.message ?: "VoxCPM 1.5 模型加载失败")
            }
            // 重新打开原生引擎后 prompt 状态失效
            try {
                voxEngine.warmUp(root, refFile, voice.promptText.trim(), onExtract = {
                    onUpdate(SynthUpdate("prepare", "首次使用该音色，正在提取参考音频特征（约数秒）…", 0f))
                })
            } catch (e: VoxException) {
                throw SynthException(e.message ?: "VoxCPM 1.5 参考音色准备失败")
            }
        }
        onUpdate(SynthUpdate("prepare", "正在准备参考音频 · ${voxEngine.backend}", 0f))
        val refText = voice.promptText.trim()

        // VoxCPM 1.5 上下文 4096 token，理论上可整章合成；但按 64 字均衡块分段可把首音压到 1 秒级、
        // 每段结束即时回调 PCM 边生成边播，同时限制单次失败重试代价；原生每次生成都是独立请求，prompt 只设置一次。
        val chunks = TextChunker.splitPackedDetailed(text, VOX_MAX_CHARS)
        if (chunks.isEmpty()) throw SynthException("先输入要合成的文字。")
        val start = System.currentTimeMillis()
        var firstPcmMs = -1L
        val ctx = coroutineContext
        val audioSink: ((SynthAudioPacket) -> Unit)? = if (stream) onAudio else null
        val parts = ArrayList<FloatArray>(chunks.size)
        var lastRoute = voxEngine.backend
        chunks.forEachIndexed { i, chunk ->
            ctx.ensureActive()
            val gapMs = if (i > 0) SpeechPauses.gapMs(chunk.boundaryBefore) else 0
            var chunkGapSent = false
            onUpdate(SynthUpdate("synth", "VoxCPM 正在合成第 ${i + 1}/${chunks.size} 段…", i.toFloat() / chunks.size))
            val result = try {
                voxEngine.synthesize(
                    packRoot = root,
                    referenceWav = refFile,
                    promptText = refText,
                    text = chunk.text,
                    onExtract = {
                        onUpdate(SynthUpdate("prepare", "首次使用该音色，正在提取参考音频特征（约数秒）…", 0f))
                    },
                    onPcm = if (audioSink != null) { pcm ->
                        if (pcm.isNotEmpty()) {
                            if (firstPcmMs < 0L) {
                                firstPcmMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                                onFirstAudio?.invoke(firstPcmMs)
                            }
                            val pendingGap = if (!chunkGapSent) gapMs else 0
                            chunkGapSent = true
                            audioSink(SynthAudioPacket(pcm, VoxEngine.SAMPLE_RATE, pendingGap))
                        }
                    } else null,
                    cancelled = { !ctx.isActive }
                )
            } catch (e: VoxException) {
                ctx.ensureActive()
                throw SynthException(e.message ?: "VoxCPM 1.5 合成失败")
            } catch (e: Exception) {
                ctx.ensureActive()
                throw SynthException(e.message ?: "VoxCPM 1.5 合成失败")
            }
            ctx.ensureActive()
            lastRoute = VoxEngine.routeLabel(result.mode)
            if (result.samples.isNotEmpty()) parts.add(result.samples)
        }
        ctx.ensureActive()
        if (parts.isEmpty()) throw SynthException("合成失败：没有生成音频。")
        val gaps = List(parts.size - 1) { idx -> SpeechPauses.gapMs(chunks[idx + 1].boundaryBefore) }
        val merged = AudioMath.concatWithSilence(parts, gaps)
        val outRate = VoxEngine.SAMPLE_RATE
        val elapsed = System.currentTimeMillis() - start
        val audioMs = AudioMath.msForSamples(merged.size, outRate)
        val rtf = if (audioMs > 0) elapsed.toFloat() / audioMs else 0f
        val firstMs = firstPcmMs.coerceAtLeast(0L)
        Log.i(
            PERF_TAG,
            "engine=VoxCPM mode=${voxEngine.backend} chunks=${chunks.size} chars=${text.trim().length} stream=$stream " +
                "loadMs=${voxEngine.lastLoadMs} firstPcmMs=$firstMs elapsedMs=$elapsed audioMs=$audioMs " +
                "rtf=${String.format(Locale.US, "%.2f", rtf)}"
        )
        return SynthOutput(
            samples = merged,
            sampleRate = outRate,
            elapsedMs = elapsed,
            audioMs = audioMs,
            loadMs = voxEngine.lastLoadMs,
            chunkCount = chunks.size,
            engineTag = "VoxCPM",
            firstPcmMs = firstMs,
            backend = lastRoute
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
        val flowStart = System.currentTimeMillis()
        val pack = packManager.installed()?.takeIf { it.hasQwen } ?: throw SynthException(
            "当前离线包不含 Qwen3-TTS-0.6B，去「离线包」页导入离线包 ${Plan.packFileName}。", needQwenPack = true
        )
        val refFile = voiceStore.audioFile(voice)
        if (!refFile.isFile) throw SynthException("音色「${voice.name}」的参考音频不见了，请重新导入或重录。")
        when (VoiceCompat.qwenStatus(true, voice.durationMs)) {
            EngineStatus.Status.AUDIO_TOO_SHORT -> throw SynthException("音色「${voice.name}」的参考音频太短，请换一段 3–10 秒的音频。")
            EngineStatus.Status.NO_AUDIO -> throw SynthException("音色「${voice.name}」缺少参考音频。")
            else -> Unit
        }
        // Qwen3 使用均衡打包：短段落/短句合并、按最少块数均分，避免 96+4 尾块和长文多块退化
        val chunks = TextChunker.splitQwenDetailed(text, QWEN_MAX_CHARS)
        if (chunks.isEmpty()) throw SynthException("先输入要合成的文字。")


        // 与 VoxCPM 互斥驻留：切到 Qwen3 前先释放 VoxCPM，降低内存峰值
        if (voxEngine.isLoaded) {
            onUpdate(SynthUpdate("load", "切换引擎，正在释放 VoxCPM 内存…", 0f))
            voxEngine.release()
            // 释放 VoxCPM 后立刻 GC 并让出调度，降低内存紧张时 Qwen CodecDecode 从 ~1.5s 飘到 4–9s 的概率
            try {
                System.gc()
                System.runFinalization()
                Thread.sleep(80)
            } catch (_: Throwable) {
            }
        }

        val root = pack.rootDir
        val loadStart = System.currentTimeMillis()
        val alreadyLoaded = qwenEngine.loadedKeyOrNull == root.absolutePath
        if (!alreadyLoaded) {
            onUpdate(SynthUpdate("load", "正在加载 Qwen3-TTS-0.6B（首次需数秒，之后常驻）…", 0f))
            try {
                withAudioThreadPriority { qwenEngine.ensureOpen(root) }
            } catch (e: QwenException) {
                throw SynthException(e.message ?: "Qwen3 模型加载失败")
            }
        }
        val loadedAt = System.currentTimeMillis()
        val loadMsThis = if (alreadyLoaded) 0L else loadedAt - loadStart
        val switchMs = (loadStart - flowStart).coerceAtLeast(0L)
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
        val prepMs = (start - loadedAt).coerceAtLeast(0L)
        var firstPcmMs = -1L
        var firstPcmAt = -1L
        var firstCallMs = -1L
        var firstChunkMs = -1L
        var pcmCallbacks = 0
        var pcmFrames = 0
        var lastPcmAt = -1L
        var maxGapMs = 0L
        var maxGapAtMs = 0L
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
            val callStart = System.currentTimeMillis()
            val samples = try {
                withAudioThreadPriority {
                    qwenEngine.synthesize(
                        text = chunk.text,
                        referenceWav = refFile,
                        refText = transcript,
                        language = chunkLanguage,
                        options = options,
                        onPcm = { pcm ->
                            if (pcm.isNotEmpty()) {
                                val now = System.currentTimeMillis()
                                pcmCallbacks += 1
                                pcmFrames += pcm.size
                                if (lastPcmAt > 0L) {
                                    val gap = (now - lastPcmAt).coerceAtLeast(0L)
                                    if (gap > maxGapMs) {
                                        maxGapMs = gap
                                        maxGapAtMs = (lastPcmAt - start).coerceAtLeast(0L)
                                    }
                                }
                                lastPcmAt = now
                                if (firstPcmMs < 0L) {
                                    firstPcmMs = (now - start).coerceAtLeast(1L)
                                    firstPcmAt = now
                                    firstCallMs = (now - callStart).coerceAtLeast(1L)
                                    onFirstAudio?.invoke(firstPcmMs)
                                }
                                if (audioSink != null) {
                                    val gap = if (firstFragmentOfChunk) gapMs else 0
                                    firstFragmentOfChunk = false
                                    audioSink(SynthAudioPacket(pcm, QwenEngine.SAMPLE_RATE, gap))
                                }
                            }
                        },
                        cancelled = { !ctx.isActive }
                    )
                }
            } catch (e: QwenException) {
                ctx.ensureActive()
                throw SynthException(e.message ?: "Qwen3 合成失败")
            }
            if (i == 0) {
                firstChunkMs = (System.currentTimeMillis() - start).coerceAtLeast(0L)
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
        val firstPcmTotalMs = if (firstPcmAt > 0) (firstPcmAt - flowStart).coerceAtLeast(0L) else 0L
        val timing = QwenColdTiming(
            loadMs = loadMsThis,
            libsMs = if (loadMsThis > 0L) qwenEngine.lastLibsMs else 0L,
            openMs = if (loadMsThis > 0L) qwenEngine.lastOpenMs else 0L,
            openAttempts = if (loadMsThis > 0L) qwenEngine.lastOpenAttempts else 0,
            switchMs = switchMs,
            prepMs = prepMs,
            firstCallMs = firstCallMs.coerceAtLeast(0L),
            firstChunkMs = firstChunkMs.coerceAtLeast(0L),
            firstPcmMs = firstMs,
            firstPcmTotalMs = firstPcmTotalMs
        )
        val gapLog = if (gapsMs.isEmpty()) "0" else gapsMs.joinToString("/")
        Log.i(
            PERF_TAG,
            "engine=Qwen3 backend='${qwenEngine.backendLabel}' chunks=${chunks.size} stream=$stream " +
                "gapsMs=$gapLog seed=${options.seed} changedOptions=${options.changedCount} lang=$targetLanguage " +
                "pcmChunks=$pcmCallbacks pcmFrames=$pcmFrames pcmMaxGapMs=$maxGapMs pcmMaxGapAtMs=$maxGapAtMs " +
                timing.logFields() + " elapsedMs=$elapsed audioMs=$audioMs " +
                "rtf=${String.format(Locale.US, "%.2f", rtf)}"
        )
        return SynthOutput(
            samples = merged,
            sampleRate = outRate,
            elapsedMs = elapsed,
            audioMs = audioMs,
            loadMs = loadMsThis,
            chunkCount = chunks.size,
            engineTag = "Qwen3",
            firstPcmMs = firstMs,
            backend = qwenEngine.backendLabel
        )
    }

    private fun <T> withAudioThreadPriority(block: () -> T): T {
        val tid = android.os.Process.myTid()
        val before = runCatching { android.os.Process.getThreadPriority(tid) }
            .getOrDefault(android.os.Process.THREAD_PRIORITY_DEFAULT)
        val raised = runCatching {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
            true
        }.getOrDefault(false)
        return try {
            block()
        } finally {
            if (raised) {
                runCatching { android.os.Process.setThreadPriority(tid, before) }
            }
        }
    }

    companion object {
        /**
         * Qwen3 每段最多字符数：使用 splitQwenDetailed 在段落/短句间均衡打包，
         * 尽量让每块接近 96 字且避免 96+4 之类的超短尾块；96 字在 24 kHz 下输出约 20–25 秒，
         * 远低于 max_new_tokens=2048 上限。
         */
        const val QWEN_MAX_CHARS = 96

        /** VoxCPM 1.5 每段最多字符数：64 字均衡装箱，首音约 1 秒级，约 12–16 秒音频。 */
        const val VOX_MAX_CHARS = 64

        /** 单次合成文本上限（约 8 分钟音频，PCM 约 46 MB/份）。 */
        const val MAX_TEXT_CHARS = 2000
        const val PERF_TAG = "LongmaoPerf"
    }
}