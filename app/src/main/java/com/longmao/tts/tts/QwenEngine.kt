package com.longmao.tts.tts

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.system.Os
import android.util.Log
import com.longmao.tts.pack.PackManifestParser
import com.qwen3.android.Engine
import dev.renakoni.voicebox.model.qwen3.QwenDevices
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class QwenException(message: String) : Exception(message)

/**
 * Qwen3-TTS-0.6B 离线引擎封装（qwen3-android ggml 运行时）。
 *
 * - Talker（0.6B Q4_K_M）固定在 CPU 上推理；12 Hz 编解码器优先走 Vulkan，并尝试 Hexagon HTP，
 *   探测失败自动逐级回退。
 * - 参考音频传 24 kHz 单声道 WAV 路径；参考原文可选（为空走 x_vector_only 音色特征模式，非空走完整上下文克隆）。
 * - 回调在合成线程同步触发，直接拷贝 PCM 到列表，合成结束后拼接。
 */
class QwenEngine(private val context: Context) {
    @Volatile private var handle = 0L
    @Volatile private var loadedKey: String? = null
    @Volatile private var backend = ""
    @Volatile private var libsLoaded = false
    @Volatile private var libAccel = false
    @Volatile private var libInt8 = false
    @Volatile private var htpReady = false
    @Volatile private var vulkanReady = false

    @Volatile var lastLoadMs: Long = 0L
        private set

    /** 最近一次实际加载中：.so 加载与硬件探测耗时。 */
    @Volatile var lastLibsMs: Long = 0L
        private set

    /** 最近一次实际加载中：Engine.open 装载权重与分配 KV 的耗时（含失败尝试）。 */
    @Volatile var lastOpenMs: Long = 0L
        private set

    @Volatile var lastOpenAttempts: Int = 0
        private set

    /** 当前进程已加载的 runtime 目录 .so 指纹；导入新包后若变化，需重启进程才能加载新运行时。 */
    @Volatile var loadedRuntimeSignature: String? = null
        private set

    // 只读状态不加 @Synchronized：合成期间 synthesize() 长时间持有对象锁，
    // UI 线程刷新状态若等待同一把锁会阻塞甚至 ANR。
    val loadedKeyOrNull: String?
        get() = loadedKey

    val backendLabel: String
        get() = backend

    val isLoaded: Boolean
        get() = handle != 0L

    @Synchronized
    fun ensureOpen(packRoot: File) {
        val key = packRoot.absolutePath
        if (handle != 0L && loadedKey == key) return
        releaseLocked()
        val talker = File(packRoot, "models/qwen3/${PackManifestParser.QWEN_TALKER_NAME}")
        val codec = File(packRoot, "models/qwen3/${PackManifestParser.QWEN_CODEC_NAME}")
        val runtime = File(packRoot, "runtime")
        if (!talker.isFile || !codec.isFile) {
            throw QwenException("当前离线包缺少 Qwen3 模型权重，请重新导入完整离线包。")
        }
        val start = System.currentTimeMillis()
        lastLibsMs = 0L
        lastOpenMs = 0L
        lastOpenAttempts = 0
        try {
            ensureLibsLocked(runtime)
        } catch (e: QwenException) {
            throw e
        } catch (e: Throwable) {
            throw QwenException("Qwen3 运行时加载失败：${e.message ?: e.javaClass.simpleName}")
        }
        lastLibsMs = System.currentTimeMillis() - start
        val openStart = System.currentTimeMillis()
        val talkerPath = talker.absolutePath.toByteArray(Charsets.UTF_8)
        val codecPath = codec.absolutePath.toByteArray(Charsets.UTF_8)
        val cpu = "CPU".toByteArray(Charsets.UTF_8)
        var lastErr: String? = null
        for (dev in codecDeviceCandidates()) {
            lastOpenAttempts += 1
            try {
                val h = Engine.open(talkerPath, codecPath, cpu, dev.toByteArray(Charsets.UTF_8))
                if (h != 0L) {
                    handle = h
                    loadedKey = key
                    backend = labelFor(dev)
                    lastOpenMs = System.currentTimeMillis() - openStart
                    lastLoadMs = System.currentTimeMillis() - start
                    Log.i(
                        TAG,
                        "Qwen3 ready in ${lastLoadMs} ms: libs=${lastLibsMs} ms open=${lastOpenMs} ms " +
                            "attempts=$lastOpenAttempts backend='$backend' device='$dev' " +
                            "vulkan=$vulkanReady htp=$htpReady int8=$libInt8"
                    )
                    return
                }
                lastErr = "open 返回空句柄"
            } catch (e: Throwable) {
                lastErr = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "Qwen3 open failed for codec device '$dev': $lastErr")
            }
        }
        lastOpenMs = System.currentTimeMillis() - openStart
        throw QwenException("Qwen3 模型加载失败：${lastErr ?: "未知错误"}")
    }

    private fun ensureLibsLocked(runtime: File) {
        if (libsLoaded) return
        val cpuFeatures = File(runtime, "libqwen3_cpu_features.so")
        val checkpoint = File(runtime, "libqwen3_checkpoint.so")
        if (!checkpoint.isFile || !cpuFeatures.isFile) {
            throw QwenException("当前离线包缺少 Qwen3 运行时组件，请重新导入完整离线包。")
        }
        System.load(cpuFeatures.absolutePath)
        val accelDir = File(runtime, "accelerated")
        val accelBase = File(accelDir, "libqwen3_jni.so")
        val accelI8 = File(accelDir, "int8mm/libqwen3_jni.so")
        val cpuJni = File(runtime, "cpu/libqwen3_jni.so")

        // 加速库（Vulkan / Hexagon HTP 路径）只在 Android 12（API 31）及以上尝试，低版本直接用 CPU 运行库
        if (Build.VERSION.SDK_INT >= 31 && accelBase.isFile) {
            val useI8 = try {
                QwenDevices.hasInt8Kernels()
            } catch (e: Throwable) {
                Log.w(TAG, "hasInt8Kernels failed: ${e.message}")
                false
            }
            val jni = if (useI8 && accelI8.isFile) accelI8 else accelBase
            val htpLibs = accelDir.listFiles { f -> f.isFile && f.name.startsWith("libggml-htp-v") && f.name.endsWith(".so") }
                ?.map { it.name }
                ?.sorted()
                .orEmpty()
            val htpVersions = QwenAccel.htpVersions(htpLibs)
            val wantHtp = htpVersions.isNotEmpty()
            val socModel = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else null

            // 关键顺序：ggml 的 Hexagon/Vulkan 后端可能在 System.load 阶段就读取环境变量。
            // 因此必须在加载加速版 libqwen3_jni.so 之前把 GGML_VK_CACHE_DIR 与 HTP 环境配置好，
            // 再 load 运行库并探测；这与先前“先 load 再 setenv”的顺序不同。
            try {
                Os.setenv("GGML_VK_CACHE_DIR", context.cacheDir.absolutePath, true)
            } catch (_: Throwable) {
            }
            if (wantHtp) setHtpEnv(accelDir)
            try {
                System.load(jni.absolutePath)
                System.load(checkpoint.absolutePath)
            } catch (e: Throwable) {
                clearHtpEnv()
                throw e
            }
            libAccel = true
            libInt8 = jni == accelI8
            Log.i(
                TAG,
                "Qwen accel runtime: lib=${jni.relativeTo(runtime).path} int8mm=$libInt8 htpVers=$htpVersions " +
                    "(envBeforeLoad=$wantHtp) " +
                    QwenAccel.platformSummary(
                        Build.VERSION.SDK_INT, Build.MANUFACTURER, Build.BRAND, Build.MODEL, socModel, Build.HARDWARE
                    )
            )
            htpReady = if (!wantHtp) {
                Log.i(TAG, "HTP skipped: no libggml-htp-v*.so in ${accelDir.absolutePath}")
                false
            } else try {
                if (QwenDevices.probe(true)) {
                    Log.i(TAG, "HTP probe: available (arch candidates=$htpVersions)")
                    true
                } else {
                    // 探测失败后把三个开关全部撤掉，避免残留环境影响 Vulkan 探测或后续设备选择
                    clearHtpEnv()
                    Log.w(TAG, "HTP probe: unavailable (probe returned false, arch candidates=$htpVersions); fallback to Vulkan/CPU codec")
                    false
                }
            } catch (e: Throwable) {
                clearHtpEnv()
                Log.w(TAG, "HTP probe failed: ${e.message ?: e.javaClass.simpleName}")
                false
            }
            vulkanReady = try {
                if (QwenDevices.probe(false)) {
                    Log.i(TAG, "Vulkan probe: available")
                    true
                } else {
                    Log.w(TAG, "Vulkan probe: unavailable (probe returned false); fallback to CPU codec")
                    false
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Vulkan probe failed: ${e.message ?: e.javaClass.simpleName}")
                false
            }
            Log.i(TAG, "Qwen codec device candidates=${codecDeviceCandidates()}")
        } else {
            if (!cpuJni.isFile) {
                throw QwenException("当前离线包缺少 Qwen3 的 CPU 运行时组件，请重新导入完整离线包。")
            }
            val reason = when {
                Build.VERSION.SDK_INT < 31 -> "sdk=${Build.VERSION.SDK_INT}<31"
                else -> "missing ${accelBase.absolutePath}"
            }
            Log.i(TAG, "Qwen CPU runtime fallback: $reason")
            System.load(cpuJni.absolutePath)
            System.load(checkpoint.absolutePath)
            libAccel = false
        }
        loadedRuntimeSignature = runtimeSignature(runtime)
        libsLoaded = true
    }

    private fun setHtpEnv(accelDir: File) {
        runCatching { Os.setenv("GGML_HEXAGON_LIBHTP_DIR", accelDir.absolutePath, true) }
        runCatching { Os.setenv("GGML_HEXAGON_DEVICES", "HTP0", true) }
        runCatching { Os.setenv("GGML_ENABLE_HEXAGON", "1", true) }
    }

    private fun clearHtpEnv() {
        runCatching { Os.unsetenv("GGML_ENABLE_HEXAGON") }
        runCatching { Os.unsetenv("GGML_HEXAGON_DEVICES") }
        runCatching { Os.unsetenv("GGML_HEXAGON_LIBHTP_DIR") }
    }

    /** 给界面展示的一行加速状态摘要（只反映当前进程已加载的运行库）。 */
    fun accelerationSummary(): String {
        if (!libsLoaded) return "尚未加载"
        val lib = when {
            !libAccel -> "CPU 运行库"
            libInt8 -> "Vulkan/i8mm 运行库"
            else -> "Vulkan 运行库"
        }
        return "$lib · HTP ${if (htpReady) "可用" else "不可用"} · Vulkan ${if (vulkanReady) "可用" else "不可用"}"
    }

    private fun codecDeviceCandidates(): List<String> {
        if (!libAccel) return listOf("")
        val out = ArrayList<String>(3)
        if (htpReady && vulkanReady) out.add("Vulkan0+HTP0")
        if (vulkanReady) out.add("Vulkan0")
        out.add("")
        return out
    }

    private fun labelFor(dev: String): String {
        val i8 = if (libInt8) " · i8mm" else ""
        return when (dev) {
            "Vulkan0+HTP0" -> "Talker CPU · 编解码 Vulkan + Hexagon$i8"
            "Vulkan0" -> "Talker CPU · 编解码 Vulkan$i8"
            else -> if (libAccel) "Talker CPU · 编解码 CPU 回退$i8" else "CPU$i8"
        }
    }

    /**
     * 合成一段文本，返回 24 kHz 单声道 PCM。
     * @param referenceWav 24 kHz 单声道 16-bit WAV（音色库 ref.wav）
     * @param refText 参考音频对应原文；空字符串表示只取音色特征（x_vector_only）
     * @param language 目标语种：chinese / english / japanese / ... / auto
     * @param options seed 与采样参数；默认值即官方推荐设置
     * @param onPcm 流式回调：每收到一块 24 kHz 单声道 PCM 就同步回调一次（用于边生成边播）
     * @param cancelled 取消检查；在原生回调线程同步调用，返回 true 后原生侧立即停止生成
     */
    @Synchronized
    fun synthesize(
        text: String,
        referenceWav: File,
        refText: String,
        language: String = "auto",
        options: QwenOptions = QwenOptions.DEFAULT,
        onPcm: ((FloatArray) -> Unit)? = null,
        cancelled: () -> Boolean = { false }
    ): FloatArray {
        val opts = options.validatedOrThrow()
        val h = handle
        if (h == 0L) throw QwenException("Qwen3 模型尚未加载")
        val chunks = ArrayList<FloatArray>()
        var total = 0
        // 看门狗：原生侧在 Talker 每个 AR 步（约 50–80 ms）轮询 isCancelled；若 CodecDecode/加载等
        // 阶段长时间没有新 PCM，标记超时后 Sink 返回 false 让原生在下一个可取消点停下，避免无限等待。
        val timedOut = AtomicBoolean(false)
        val lastPcmAt = AtomicLong(SystemClock.elapsedRealtime())
        val watchdogDone = CountDownLatch(1)
        val sink = object : Engine.Sink {
            override fun receive(pcm: FloatArray): Boolean {
                if (timedOut.get() || cancelled()) return false
                if (pcm.isNotEmpty()) {
                    lastPcmAt.set(SystemClock.elapsedRealtime())
                    val copy = pcm.copyOf()
                    synchronized(chunks) {
                        chunks.add(copy)
                        total += copy.size
                    }
                    if (onPcm != null) {
                        try {
                            onPcm(copy)
                        } catch (e: Throwable) {
                            Log.w(TAG, "PCM 流式回调异常：${e.message ?: e.javaClass.simpleName}")
                        }
                    }
                }
                return true
            }

            override fun isCancelled(): Boolean = timedOut.get() || cancelled()
        }
        val watchdog = Thread({
            try {
                while (!watchdogDone.await(WATCHDOG_POLL_MS, TimeUnit.MILLISECONDS)) {
                    val idleMs = SystemClock.elapsedRealtime() - lastPcmAt.get()
                    if (idleMs >= PCM_STALL_TIMEOUT_MS) {
                        if (timedOut.compareAndSet(false, true)) {
                            Log.w(TAG, "Qwen3 连续 ${idleMs}ms 无 PCM 输出（阈值 ${PCM_STALL_TIMEOUT_MS}ms），请求原生中止")
                        }
                        return@Thread
                    }
                }
            } catch (_: InterruptedException) {
            }
        }, "LongmaoQwenWatchdog").apply {
            isDaemon = true
            start()
        }
        val ok = try {
            Engine.synthesizeConfigured(
                h,
                text.toByteArray(Charsets.UTF_8),
                language.toByteArray(Charsets.UTF_8),
                referenceWav.absolutePath.toByteArray(Charsets.UTF_8),
                refText.toByteArray(Charsets.UTF_8),
                null,
                opts.doSample, opts.temperature, opts.topK, opts.topP, opts.repetitionPenalty,
                opts.subTalkerDoSample, opts.subTalkerTemperature, opts.subTalkerTopK, opts.subTalkerTopP,
                opts.maxNewTokens, opts.seed, sink
            )
        } catch (e: Throwable) {
            if (timedOut.get()) {
                throw QwenException("Qwen3 超过 ${PCM_STALL_TIMEOUT_MS / 1000} 秒无音频输出，已中止，请重试。")
            }
            if (cancelled()) return FloatArray(0)
            throw QwenException("Qwen3 合成失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            watchdogDone.countDown()
            try {
                watchdog.join(2000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        if (timedOut.get()) {
            throw QwenException("Qwen3 超过 ${PCM_STALL_TIMEOUT_MS / 1000} 秒无音频输出，已中止，请重试。")
        }
        if (cancelled()) return FloatArray(0)
        if (!ok) throw QwenException("Qwen3 合成未返回音频")
        val count = synchronized(chunks) { total }
        if (count <= 0) throw QwenException("Qwen3 返回了空音频")
        val out = FloatArray(count)
        var pos = 0
        synchronized(chunks) {
            for (c in chunks) {
                System.arraycopy(c, 0, out, pos, c.size)
                pos += c.size
            }
        }
        return out
    }

    @Synchronized
    fun release() {
        releaseLocked()
    }

    private fun releaseLocked() {
        if (handle != 0L) {
            try {
                Engine.close(handle)
            } catch (_: Throwable) {
            }
        }
        handle = 0L
        loadedKey = null
        backend = ""
    }

    companion object {
        private const val TAG = "LongmaoQwen"
        const val SAMPLE_RATE = 24000

        /** 连续无 PCM 输出阈值：覆盖冷态首音（约 6–15 秒）及 CodecDecode 抖动（最长实测约 9 秒）。 */
        const val PCM_STALL_TIMEOUT_MS = 30_000L
        private const val WATCHDOG_POLL_MS = 100L

        val isSupportedAbi: Boolean
            get() = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }

        /** 对 runtime 目录下全部 .so（路径 + 内容）计算 SHA-256 指纹，用于检测离线包运行时是否变化。 */
        fun runtimeSignature(runtime: File): String {
            if (!runtime.isDirectory) return ""
            val files = runtime.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".so") }
                .sortedBy { it.relativeTo(runtime).path }
                .toList()
            if (files.isEmpty()) return ""
            return try {
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(64 * 1024)
                for (f in files) {
                    md.update(f.relativeTo(runtime).path.toByteArray(Charsets.UTF_8))
                    f.inputStream().use { ins ->
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            md.update(buf, 0, n)
                        }
                    }
                }
                md.digest().joinToString("") { "%02x".format(it) }
            } catch (_: Exception) {
                ""
            }
        }
    }
}