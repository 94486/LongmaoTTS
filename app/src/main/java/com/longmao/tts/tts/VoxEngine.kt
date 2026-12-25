package com.longmao.tts.tts

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import com.longmao.tts.core.WavIo
import dev.renakoni.voicebox.model.voxcpm15.VoxNative
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class VoxException(message: String) : Exception(message)

data class VoxResult(
    val samples: FloatArray,
    val elapsedMs: Long,
    val mode: String,
    val firstPcmMs: Long,
    val rtf: Double,
    val cancelled: Boolean = false
)

/**
 * VoxCPM 1.5（Q8_0）离线引擎封装（VoiceBag voxcpm15-runtime v8：VoxCPM.cpp + ggml + OpenCL + ONNX Runtime QNN）。
 *
 * - 生成走常驻 serve 子线程（管道命令协议）：CPU 负责语言模型主干与采样，声码器走 OpenCL；
 *   检测到 Hexagon HTP 且探针通过时，Velocity 估计走 QNN HTP（route=htp），失败自动回退 opencl / cpu。
 * - 参考音色：参考音频 + 逐字原文一起作为 prompt；音频编码结果（encoded-prompt.f32）按音频 SHA-256 缓存，
 *   原文变化时只需重新设置 prompt 文本，无需重新提取音色。
 * - 流式：原生按解码分片写出 0.pcm / 1.pcm…（44.1 kHz 单声道 int16），这里边轮询边回调 PCM。
 * - 输出 44.1 kHz 单声道 float；运行时要求 Android 12（API 31）及以上、arm64-v8a。
 */
class VoxEngine(private val context: Context) {

    private class Session(
        val root: File,
        val route: String,
        val workDir: File,
        val streamDir: File,
        val commandOut: ParcelFileDescriptor,
        val commandWriter: BufferedWriter,
        val reportIn: ParcelFileDescriptor,
        val responseQueue: LinkedBlockingQueue<String>,
        val readerThread: Thread,
        val engineThread: Thread
    ) {
        @Volatile var promptKey: String? = null
    }

    @Volatile private var session: Session? = null
    @Volatile private var backendLabel = ""
    private var libsLoaded = false
    private var gpuReady = false
    private var htpReady = false
    private val failedRoutes = HashSet<String>()

    /** 本进程已加载的 VoxCPM 运行时 .so 指纹（无法卸载；离线包运行时变化后需重启 App 才生效）。 */
    @Volatile var loadedRuntimeSignature: String? = null
        private set

    @Volatile var lastLoadMs: Long = 0L
        private set

    /** 最近一次合成实际使用的路线：htp / opencl / cpu。 */
    val isLoaded: Boolean get() = session?.engineThread?.isAlive == true
    val backend: String get() = backendLabel

    private val voxCacheDir: File get() = File(context.cacheDir, "voxcpm")
    private val workDir: File get() = File(voxCacheDir, "work")
    private val streamDir: File get() = File(voxCacheDir, "stream")
    private val voiceCacheDir: File get() = File(context.filesDir, "voxcpm/voices")

    fun isLoadedFor(packRoot: File): Boolean {
        val s = session ?: return false
        return s.root.absolutePath == packRoot.absolutePath && s.engineThread.isAlive
    }

    @Synchronized
    fun ensureOpen(packRoot: File) {
        if (!isRuntimeSupported()) {
            throw VoxException(
                "VoxCPM 1.5 需要 Android 12 及以上、arm64-v8a 设备（当前 Android ${Build.VERSION.RELEASE}），请改用 Qwen3 引擎。"
            )
        }
        val current = session
        if (current != null && current.root.absolutePath == packRoot.absolutePath && current.engineThread.isAlive) return
        closeSessionLocked()
        val models = modelsDir(packRoot)
        val runtime = runtimeDir(packRoot)
        validatePack(models, runtime)

        val start = System.currentTimeMillis()
        try {
            ensureLibsLocked(runtime)
            probeAccelerationLocked(models, runtime)
        } catch (e: VoxException) {
            throw e
        } catch (t: Throwable) {
            throw VoxException("VoxCPM 运行时加载失败：${t.message ?: t.javaClass.simpleName}")
        }

        val baseRoutes = ArrayList<String>(3)
        if (gpuReady && htpReady) baseRoutes.add("htp")
        if (gpuReady) baseRoutes.add("opencl")
        baseRoutes.add("cpu")
        val candidates = baseRoutes.filter { it !in failedRoutes }.ifEmpty { listOf("cpu") }
        var lastErr: String? = null
        for (route in candidates) {
            try {
                val s = openRouteLocked(packRoot, route, models, runtime)
                session = s
                backendLabel = routeLabel(route)
                lastLoadMs = System.currentTimeMillis() - start
                Log.i(TAG, "opened route=$route in ${lastLoadMs}ms gpu=$gpuReady htp=$htpReady")
                return
            } catch (t: Throwable) {
                lastErr = t.message ?: t.javaClass.simpleName
                Log.w(TAG, "route=$route 打开失败：$lastErr")
                failedRoutes.add(route)
                closeSessionLocked()
            }
        }
        throw VoxException("VoxCPM 模型加载失败：${lastErr ?: "未知错误"}")
    }

    /**
     * 合成一段文本。
     * @param onExtract 首次为新音色提取参考特征时的回调（耗时数秒）
     * @param onPcm 每个 PCM 分片（44.1 kHz 单声道 float）到达时回调；分片顺序与播放顺序一致
     */
    @Synchronized
    fun synthesize(
        packRoot: File,
        referenceWav: File,
        promptText: String,
        text: String,
        onExtract: () -> Unit = {},
        onPcm: ((FloatArray) -> Unit)? = null,
        cancelled: () -> Boolean = { false }
    ): VoxResult {
        val transcript = promptText.trim()
        if (transcript.isEmpty()) throw VoxException("VoxCPM 需要参考原文：请在该音色里填写与参考音频逐字对应的文字。")
        if (!referenceWav.isFile) throw VoxException("该音色缺少参考音频，请先录音或导入音频。")
        if (text.isBlank()) throw VoxException("没有可朗读的文本。")

        var lastErr: String? = null
        val maxAttempts = 4
        for (attempt in 0 until maxAttempts) {
            if (cancelled()) return VoxResult(FloatArray(0), 0L, "", 0L, 0.0, cancelled = true)
            var emitted = false
            var route = "cpu"
            try {
                ensureOpen(packRoot)
                val s = session ?: throw VoxException("VoxCPM 会话尚未就绪，请重试。")
                route = s.route
                ensurePromptLocked(s, referenceWav, transcript, onExtract, cancelled)
                if (cancelled()) return cancelLocked(route)

                s.workDir.mkdirs()
                File(s.workDir, "text.txt").writeText(text.trim())
                clearDir(s.streamDir, keep = false)
                s.streamDir.mkdirs()

                val t0 = SystemClock.elapsedRealtime()
                command(s, "stream $SAMPLING_STEPS $CFG_VALUE ${s.streamDir.absolutePath}")
                var firstPcmMs = 0L
                var elapsedMs = 0L
                var totalSamples = 0
                var pcmOut: AppendBuffer = AppendBuffer()
                var report: JSONObject? = null
                var nextFragment = 0
                var done = false
                var generationStartedAt = SystemClock.elapsedRealtime()
                val deadline = generationStartedAt + GENERATION_TIMEOUT_MS
                val gate = LeadingSilenceGate()
                fun emit(pcm: FloatArray) {
                    totalSamples += pcm.size
                    pcmOut.append(pcm)
                    if (firstPcmMs == 0L) {
                        firstPcmMs = ((SystemClock.elapsedRealtime() - generationStartedAt).coerceAtLeast(1L))
                    }
                    emitted = true
                    if (onPcm != null) {
                        try {
                            onPcm(pcm)
                        } catch (t: Throwable) {
                            Log.w(TAG, "onPcm 回调异常：${t.message}")
                        }
                    }
                }
                fun accept(pcm: FloatArray) {
                    val ready = gate.feed(pcm)
                    if (ready.isNotEmpty()) emit(ready)
                }

                while (!done) {
                    if (cancelled()) return cancelLocked(route)
                    val now = SystemClock.elapsedRealtime()
                    if (firstPcmMs == 0L && now - generationStartedAt > FIRST_PCM_TIMEOUT_MS) {
                        throw VoxException("VoxCPM 首次合成长时间无响应（已超过 ${FIRST_PCM_TIMEOUT_MS / 1000} 秒），已中止，请重试。")
                    }
                    if (now > deadline) {
                        throw VoxException("VoxCPM 合成超时（已超过 ${GENERATION_TIMEOUT_MS / 1000} 秒），已中止，请重试。")
                    }

                    // 先取走所有已落盘的分片，再处理引擎回报，尽量压低首片回调延迟
                    while (true) {
                        val frag = File(s.streamDir, "$nextFragment.pcm")
                        if (!frag.isFile) break
                        val pcm = try {
                            readFragment(frag)
                        } catch (t: Throwable) {
                            throw VoxException("VoxCPM 音频分片读取失败：${t.message}")
                        }
                        frag.delete()
                        nextFragment++
                        accept(pcm)
                    }

                    val line = s.responseQueue.poll(15, TimeUnit.MILLISECONDS) ?: continue
                    if (line == EOF_LINE) throw VoxException("VoxCPM 引擎意外退出")
                    if (line.startsWith("ERROR ")) {
                        throw VoxException(mapEngineError(line.removePrefix("ERROR ").trim()))
                    }
                    if (line.startsWith("{\"trial\"")) {
                        report = try {
                            JSONObject(line)
                        } catch (t: Throwable) {
                            throw VoxException("VoxCPM 返回数据异常：${line.take(120)}")
                        }
                        continue
                    }
                    if (line == "DONE") {
                        done = true
                    }
                }

                // 收尾：把 DONE 之前最后几个分片也读干净
                while (true) {
                    val frag = File(s.streamDir, "$nextFragment.pcm")
                    if (!frag.isFile) break
                    val pcm = readFragment(frag)
                    frag.delete()
                    nextFragment++
                    accept(pcm)
                }
                elapsedMs = SystemClock.elapsedRealtime() - t0

                val rep = report
                if (rep != null) {
                    if (!rep.optBoolean("stopped", true)) {
                        throw VoxException("文本超出 VoxCPM 上下文长度，请拆成更短的段落后重试。")
                    }
                    val reported = rep.optInt("samples", 0)
                    if (reported > 0 && reported != totalSamples + gate.droppedSamples) {
                        Log.w(TAG, "分片样本数 $totalSamples（裁掉前导静音 ${gate.droppedSamples}）与引擎报告 $reported 不一致")
                    }
                }
                if (totalSamples <= 0) throw VoxException("VoxCPM 未产生音频。")
                // 流式分片已收齐，删掉原生同时落盘的整段 WAV，避免占用缓存空间
                File(s.workDir, "speech.wav").delete()
                val out = pcmOut.toArray()
                val rtf = if (totalSamples > 0) elapsedMs.toDouble() / (totalSamples * 1000.0 / SAMPLE_RATE) else 0.0
                if (gate.droppedSamples > 0) {
                    Log.i(TAG, "trimmed leading silence=${gate.droppedSamples * 1000 / SAMPLE_RATE}ms")
                }
                Log.i(
                    TAG,
                    "synth route=$route chars=${text.length} samples=$totalSamples elapsed=${elapsedMs}ms firstPcm=${firstPcmMs}ms rtf=${"%.3f".format(rtf)}"
                )
                return VoxResult(out, elapsedMs, route, firstPcmMs, rtf)
            } catch (e: VoxException) {
                if (cancelled()) return cancelLocked(route)
                lastErr = e.message ?: "VoxCPM 合成失败"
                // 已经通过回调输出过 PCM（流式半途失败）时不自动回退，避免同一段被播两遍
                if (emitted) {
                    closeSessionLocked()
                    throw VoxException("VoxCPM 合成中断：$lastErr")
                }
                Log.w(TAG, "route=$route 合成失败（未输出音频）：$lastErr")
                failedRoutes.add(route)
                closeSessionLocked()
                // 清掉音频特征缓存不可信的情况：仅当 ENROLLED 失败时由原生报错，这里保留缓存文件；下一路线重新校验
                if (attempt == maxAttempts - 1) break
            } catch (t: Throwable) {
                if (cancelled()) return cancelLocked(route)
                lastErr = t.message ?: t.javaClass.simpleName
                Log.w(TAG, "route=$route 合成异常：$lastErr")
                closeSessionLocked()
                if (emitted) throw VoxException("VoxCPM 合成中断：$lastErr")
                failedRoutes.add(route)
                if (attempt == maxAttempts - 1) break
            }
        }
        throw VoxException("VoxCPM 合成失败：${lastErr ?: "未知错误"}")
    }

    /** 只加载模型与参考音色（含首次特征提取），不合成。 */
    @Synchronized
    fun warmUp(packRoot: File, referenceWav: File, promptText: String, onExtract: () -> Unit = {}) {
        ensureOpen(packRoot)
        val s = session ?: throw VoxException("VoxCPM 会话尚未就绪，请重试。")
        ensurePromptLocked(s, referenceWav, promptText.trim(), onExtract) { false }
    }

    @Synchronized
    fun release() {
        closeSessionLocked()
        failedRoutes.clear()
        backendLabel = ""
    }

    // ---------- 内部 ----------

    private fun cancelLocked(route: String): VoxResult {
        closeSessionLocked()
        return VoxResult(FloatArray(0), 0L, route, 0L, 0.0, cancelled = true)
    }

    private fun ensurePromptLocked(
        s: Session,
        wav: File,
        transcript: String,
        onExtract: () -> Unit,
        cancelled: () -> Boolean
    ) {
        val hash = audioHash(wav)
        val key = "$hash\u0000$transcript"
        if (s.promptKey == key && File(s.workDir, "prompt.f32").isFile) return
        val cached = File(voiceCacheDir, "$hash.f32")
        if (!cached.isFile || cached.length() == 0L) {
            if (cancelled()) return
            onExtract()
            s.workDir.mkdirs()
            voiceCacheDir.mkdirs()
            val reference = File(s.workDir, "reference.wav")
            val encoded = File(s.workDir, "encoded-prompt.f32")
            if (encoded.exists()) encoded.delete()
            try {
                if (wav.extension.equals("wav", ignoreCase = true)) {
                    // VoxCPM 是续写式克隆：参考音频若在语音中途结束，模型会把截断的尾音续到每段开头。
                    // 编码前统一补 0.5s 静音作为语音结束边界，避免每段首帧出现无意义音节。
                    val pcm = WavIo.read(wav)
                    val tail = FloatArray(pcm.sampleRate * REFERENCE_TAIL_SILENCE_MS / 1000)
                    WavIo.writeMono16(reference, pcm.samples + tail, pcm.sampleRate)
                } else {
                    throw VoxException("参考音频格式不受支持（需要 WAV）。")
                }
                if (cancelled()) return
                command(s, "enroll")
                waitLine(s, "ENROLLED", ENROLL_TIMEOUT_MS)
                if (cancelled()) return
                if (!encoded.isFile || encoded.length() == 0L) {
                    throw VoxException("参考音频特征提取失败，请换一段 3–10 秒的清晰人声。")
                }
                val pending = File(voiceCacheDir, "$hash.pending.f32")
                Files.move(encoded.toPath(), pending.toPath(), StandardCopyOption.REPLACE_EXISTING)
                Files.move(pending.toPath(), cached.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: VoxException) {
                if (cached.isFile && cached.length() == 0L) cached.delete()
                throw e
            } catch (t: Throwable) {
                throw VoxException("参考音频特征提取失败：${t.message ?: t.javaClass.simpleName}")
            } finally {
                if (reference.exists()) reference.delete()
                if (encoded.exists()) encoded.delete()
            }
        }
        val prompt = File(s.workDir, "prompt.f32")
        try {
            cached.copyTo(prompt, overwrite = true)
            File(s.workDir, "prompt_text.txt").writeText(transcript)
        } catch (t: Throwable) {
            throw VoxException("准备参考音色失败：${t.message ?: t.javaClass.simpleName}")
        }
        command(s, "prompt")
        waitLine(s, "PROMPT", PROMPT_TIMEOUT_MS)
        s.promptKey = key
    }

    private fun waitLine(s: Session, expected: String, timeoutMs: Long): String {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) throw VoxException("VoxCPM 响应超时（等待 $expected）")
            val line = s.responseQueue.poll(minOf(left, 200L), TimeUnit.MILLISECONDS) ?: continue
            if (line == EOF_LINE) throw VoxException("VoxCPM 引擎意外退出")
            if (line.startsWith("ERROR ")) throw VoxException(mapEngineError(line.removePrefix("ERROR ").trim()))
            if (line.startsWith(expected)) return line
            if (line.startsWith("{")) {
                Log.i(TAG, "engine report: $line")
                continue
            }
            Log.w(TAG, "忽略未知回报：$line")
        }
    }

    private fun command(s: Session, value: String) {
        try {
            s.commandWriter.write(value)
            s.commandWriter.newLine()
            s.commandWriter.flush()
        } catch (t: Throwable) {
            throw VoxException("VoxCPM 命令通道已断开：${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun openRouteLocked(packRoot: File, route: String, models: File, runtime: File): Session {
        clearDir(workDir, keep = false)
        clearDir(streamDir, keep = false)
        workDir.mkdirs()
        streamDir.mkdirs()

        val qnnDir = File(runtime, "qnn")
        val cache = if (route == "htp") resolveHtpCache(models, qnnDir).absolutePath else ""
        val commandPipe = ParcelFileDescriptor.createPipe()
        val reportPipe = ParcelFileDescriptor.createPipe()
        val commandOut = commandPipe[1]
        val commandIn = commandPipe[0]
        val reportIn = reportPipe[0]
        val reportOut = reportPipe[1]
        val commandWriter = ParcelFileDescriptor.AutoCloseOutputStream(commandOut).bufferedWriter()
        val queue = LinkedBlockingQueue<String>()

        val engineThread = Thread({
            try {
                commandIn.use { input ->
                    reportOut.use { output ->
                        VoxNative.serve(
                            models.absolutePath,
                            if (route == "htp") qnnDir.absolutePath else "",
                            workDir.absolutePath,
                            route,
                            cache,
                            File(runtime, "assets/steps").absolutePath,
                            input.fd,
                            output.fd
                        )
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "serve($route) 退出：${t.message ?: t.javaClass.simpleName}")
                runCatching { queue.offer("ERROR ${t.message ?: t.javaClass.simpleName}") }
            } finally {
                queue.offer(EOF_LINE)
                runCatching { commandIn.close() }
                runCatching { reportOut.close() }
            }
        }, "VoxCPM-engine-$route").apply { isDaemon = true }

        val readerThread = Thread({
            try {
                ParcelFileDescriptor.AutoCloseInputStream(reportIn).bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        queue.offer(line)
                    }
                }
            } catch (t: Throwable) {
                if (queue.isEmpty()) queue.offer("ERROR ${t.message ?: t.javaClass.simpleName}")
            } finally {
                runCatching { reportIn.close() }
                queue.offer(EOF_LINE)
            }
        }, "VoxCPM-report-$route").apply { isDaemon = true }

        engineThread.start()
        readerThread.start()
        val s = Session(packRoot, route, workDir, streamDir, commandOut, commandWriter, reportIn, queue, readerThread, engineThread)
        try {
            val loadLine = waitLine(s, "{\"load_seconds\"", OPEN_TIMEOUT_MS)
            Log.i(TAG, "serve route=$route $loadLine")
            return s
        } catch (e: VoxException) {
            closeSessionLocked(s)
            throw e
        }
    }

    private fun closeSessionLocked(target: Session? = session) {
        val s = target ?: return
        if (target === session) session = null
        runCatching { s.commandWriter.close() }
        runCatching { s.commandOut.close() }
        try {
            s.engineThread.join(CLOSE_JOIN_MS)
        } catch (_: InterruptedException) {
        }
        if (s.engineThread.isAlive) Log.w(TAG, "VoxCPM 引擎线程未在 ${CLOSE_JOIN_MS}ms 内退出（仍在生成中）")
        runCatching { s.reportIn.close() }
        try {
            s.readerThread.join(1_000L)
        } catch (_: InterruptedException) {
        }
    }

    private fun ensureLibsLocked(runtime: File) {
        if (libsLoaded) return
        val cpu = File(runtime, "libvox_cpu_features.so")
        val base = File(runtime, "libvoicebox_voxcpm15.so")
        if (!cpu.isFile || !base.isFile) throw VoxException("VoxCPM 离线包缺少运行时组件，请重新导入离线包。")
        VoxNative.load(runtime)
        libsLoaded = true
        loadedRuntimeSignature = QwenEngine.runtimeSignature(runtime)
        Log.i(TAG, "runtime loaded: $runtime")
    }

    private fun probeAccelerationLocked(models: File, runtime: File) {
        if (!gpuReady && !htpReady) {
            gpuReady = try {
                val kernel = File(models, "basic/audio.cl")
                kernel.isFile && VoxNative.probeGpu(kernel.readText())
            } catch (t: Throwable) {
                Log.w(TAG, "OpenCL 探针失败：${t.message}")
                false
            }
            val qnn = File(runtime, "qnn")
            htpReady = gpuReady && try {
                qnn.isDirectory && File(qnn, "libonnxruntime-qnn.so").isFile &&
                    VoxNative.probeHtp(qnn.absolutePath, File(runtime, "provider-probe.onnx").absolutePath)
            } catch (t: Throwable) {
                Log.w(TAG, "HTP 探针失败：${t.message}")
                false
            }
            Log.i(TAG, "acceleration probes: gpu=$gpuReady htp=$htpReady")
        }
    }

    private fun validatePack(models: File, runtime: File) {
        val required = listOf(
            File(models, "official/q8-vae-f16.gguf"),
            File(models, "official/prompt.f32"),
            File(models, "official/prompt_text.txt"),
            File(models, "basic/decoder.bin"),
            File(models, "basic/audio.cl"),
            File(models, "htp/velocity.onnx"),
            File(models, "htp/time.f32"),
            File(models, "htp/dt.f32"),
            File(runtime, "libvox_cpu_features.so"),
            File(runtime, "libvoicebox_voxcpm15.so"),
            File(runtime, "provider-probe.onnx"),
            File(runtime, "assets/steps")
        )
        val missing = required.firstOrNull { !it.exists() }
        if (missing != null) {
            throw VoxException("VoxCPM 离线包不完整（缺少 ${missing.relativeTo(missing.parentFile?.parentFile?.parentFile ?: missing).path}），请重新导入离线包。")
        }
    }

    /** QNN HTP 首次运行需要编译 context binary；缓存键绑定设备指纹、HTP 图与 QNN 库，换包后自动失效。 */
    private fun resolveHtpCache(models: File, qnn: File): File {
        val cacheDir = File(context.codeCacheDir, "voxcpm15").apply { mkdirs() }
        val identity = File(cacheDir, "device-build")
        val build = buildString {
            appendLine(Build.FINGERPRINT)
            val source = File(models, "htp/velocity.onnx")
            val libs = qnn.listFiles { f -> f.isFile && f.name.endsWith(".so") }.orEmpty().sorted()
            (listOf(source) + libs + listOf(File(qnn, "libQnnHtpPrepare.so"))).forEach {
                appendLine("${it.name}:${it.length()}:${it.lastModified()}")
            }
        }
        val graph = File(cacheDir, "velocity.onnx")
        if (!identity.isFile || identity.readText() != build) {
            Files.deleteIfExists(graph.toPath())
            cacheDir.listFiles { f -> f.isDirectory }.orEmpty().forEach { d -> d.deleteRecursively() }
            identity.writeText(build)
        }
        return graph
    }

    private fun readFragment(file: File): FloatArray {
        val bytes = file.readBytes()
        val n = bytes.size / 2
        if (n <= 0) return FloatArray(0)
        val bb = ByteBuffer.wrap(bytes, 0, n * 2).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(n)
        for (i in 0 until n) {
            out[i] = bb.short / 32768f
        }
        return out
    }

    private fun mapEngineError(message: String): String = when {
        message.contains("Request exceeds model context", ignoreCase = true) ->
            "文本超出 VoxCPM 上下文长度，请拆成更短的段落后重试。"
        message.contains("HTP", ignoreCase = true) && message.contains("fail", ignoreCase = true) ->
            "VoxCPM HTP 执行失败：$message"
        else -> "VoxCPM 引擎错误：$message"
    }

    private fun audioHash(wav: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("voxcpm15-v2-tailpad500\u0000".toByteArray(Charsets.UTF_8))
        wav.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun clearDir(dir: File, keep: Boolean) {
        if (dir.isDirectory) dir.listFiles()?.forEach { it.deleteRecursively() }
        if (keep) dir.mkdirs()
    }

    private fun modelsDir(packRoot: File): File = File(packRoot, "models/voxcpm")

    private fun runtimeDir(packRoot: File): File = File(packRoot, "runtime/voxcpm")

    /** 只追加、不重复拷贝的 float 缓冲，汇总全部分片用于结果卡与 WAV 导出。 */
    private class AppendBuffer {
        private var data = FloatArray(16 * 1024)
        private var size = 0
        fun append(samples: FloatArray) {
            if (size + samples.size > data.size) {
                var cap = data.size
                while (cap < size + samples.size) cap = cap shl 1
                data = data.copyOf(cap)
            }
            System.arraycopy(samples, 0, data, size, samples.size)
            size += samples.size
        }
        fun toArray(): FloatArray = data.copyOf(size)
    }

    companion object {
        private const val TAG = "VoxEngine"
        private const val EOF_LINE = "__EOF__"

        const val SAMPLE_RATE = 44100
        const val SAMPLING_STEPS = 10
        const val CFG_VALUE = 2.0f
        private const val REFERENCE_TAIL_SILENCE_MS = 500

        private const val OPEN_TIMEOUT_MS = 180_000L
        private const val PROMPT_TIMEOUT_MS = 60_000L
        private const val ENROLL_TIMEOUT_MS = 90_000L
        private const val FIRST_PCM_TIMEOUT_MS = 45_000L
        private const val GENERATION_TIMEOUT_MS = 240_000L
        private const val CLOSE_JOIN_MS = 60_000L

        /** VoxCPM 1.5 运行时要求 Android 12（API 31）+ arm64-v8a。 */
        fun isRuntimeSupported(): Boolean =
            Build.VERSION.SDK_INT >= 31 && Build.SUPPORTED_ABIS.contains("arm64-v8a")

        fun routeLabel(route: String): String = when (route) {
            "htp" -> "VoxCPM · CPU + OpenCL + HTP"
            "opencl" -> "VoxCPM · CPU + OpenCL"
            else -> "VoxCPM · 纯 CPU"
        }
    }
}