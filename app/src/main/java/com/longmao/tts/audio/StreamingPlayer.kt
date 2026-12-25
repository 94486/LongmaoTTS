package com.longmao.tts.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.ArrayDeque

/**
 * 流式 PCM float 播放器：合成线程不断 append 分片，后台线程阻塞写入 AudioTrack，实现边生成边播。
 * 支持暂停/继续、首音延迟统计友好的实时进度、音频焦点与耳机拔出自动暂停；不支持拖动进度（流式内容不可回跳）。
 * 构造时只接收 application context，Activity/Fragment 重建不会中断已开始的流式播放。
 */
class StreamingPlayer(context: Context) : AutoCloseable {
    interface Listener {
        /** playing=true 表示正在播放或等待下一片数据；paused=true 表示用户暂停。 */
        fun onStreamStateChanged(playing: Boolean, paused: Boolean) {}

        /** 已播放位置（按实际出声的 playbackHeadPosition）与当前已缓冲总时长。 */
        fun onStreamProgress(positionMs: Int, totalMs: Int) {}

        /** 队列中数据已全部播完，且合成端已调用 markFinished。 */
        fun onStreamCompleted() {}

        /** AudioTrack 创建或写入失败；调用方应停止流式播放，改用普通结果播放兜底。 */
        fun onStreamFailed(message: String) {}
    }

    @Volatile
    var listener: Listener? = null

    private val appContext = context.applicationContext
    private val lock = Object()
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<FloatArray>()

    private var generation = 0
    private var sampleRate = 0
    private var active = false
    private var paused = false
    private var finished = false
    private var failed = false
    private var totalFrames = 0
    private var framesWritten = 0
    private var prebufferFrames = 0
    private var lastPositionMs = 0
    private var track: AudioTrack? = null
    private var worker: Thread? = null

    private val audioManager by lazy { appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }
    private var focusRequest: AudioFocusRequest? = null
    private var focusHeld = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> pause()
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause()
        }
    }

    private val attrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    init {
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    val isActive: Boolean get() = synchronized(lock) { active }
    val isPaused: Boolean get() = synchronized(lock) { active && paused }
    val isPlaying: Boolean get() = synchronized(lock) { active && !paused }

    /**
     * 开始一次新的流式会话；会丢弃上一会话的状态并立即创建播放线程。
     * @param prebufferMs > 0 时先攒够约这么多毫秒音频再开始出声（或合成端标记结束后立即开播），
     *                    避免首段很短、下一段还在生成时播到一半断粮造成卡顿；0 表示首片到达即播。
     * @param bufferMs AudioTrack 硬件缓冲目标时长；Qwen3 块间空窗较大，由调用方传 1500 ms，
     *                 VoxCPM 传 1000 ms。
     */
    fun start(rate: Int, prebufferMs: Int = 0, bufferMs: Int = BUFFER_MS) {
        synchronized(lock) {
            teardownLocked()
            generation++
            sampleRate = if (rate > 0) rate else 24000
            prebufferFrames = (prebufferMs.coerceAtLeast(0).toLong() * sampleRate / 1000L).toInt()
            active = true
            paused = false
            finished = false
            failed = false
            totalFrames = 0
            framesWritten = 0
            lastPositionMs = 0
            val gen = generation
            val effectiveBufferMs = bufferMs.coerceIn(MIN_BUFFER_MS, MAX_BUFFER_MS)
            val t = Thread({ runWorker(gen, sampleRate, effectiveBufferMs) }, "LongmaoStreamPlayer")
            t.isDaemon = true
            worker = t
            t.start()
            notifyState()
            notifyProgress()
        }
        requestFocus()
    }

    /**
     * 追加分片（必须先调用 [start] 开始会话；未开始或已停止/失败时忽略）。
     * gapBeforeMs 会在本片前插入对应时长的静音（仅当队列非空时生效，避免开头出现静音）。
     * samples 所有权移交播放器：调用方之后不应修改该数组，这样长文本流式播放无需再拷贝一份 PCM。
     */
    fun append(samples: FloatArray, gapBeforeMs: Int = 0) {
        if (samples.isEmpty() && gapBeforeMs <= 0) return
        synchronized(lock) {
            if (!active) return
            if (gapBeforeMs > 0 && totalFrames > 0 && sampleRate > 0) {
                val gap = (gapBeforeMs.toLong() * sampleRate / 1000L).toInt().coerceAtLeast(0)
                if (gap > 0) {
                    queue.addLast(FloatArray(gap))
                    totalFrames += gap
                }
            }
            if (samples.isNotEmpty()) {
                queue.addLast(samples)
                totalFrames += samples.size
            }
            lock.notifyAll()
            notifyProgress()
        }
    }

    /** 合成端通知不会再有新数据；队列播完后触发 onStreamCompleted。 */
    fun markFinished() {
        synchronized(lock) {
            if (!active) return
            finished = true
            lock.notifyAll()
        }
    }

    fun pause() {
        synchronized(lock) {
            if (!active || paused) return
            paused = true
            try {
                track?.pause()
            } catch (_: Throwable) {
            }
            lock.notifyAll()
            notifyState()
        }
    }

    fun resume() {
        var resumeFocus = false
        synchronized(lock) {
            if (!active || !paused) return
            paused = false
            try {
                track?.play()
            } catch (_: Throwable) {
            }
            lock.notifyAll()
            notifyState()
            resumeFocus = true
        }
        if (resumeFocus) requestFocus()
    }

    fun togglePause() {
        if (isPaused) resume() else pause()
    }

    /** 立即停止当前会话并清空缓冲（用于取消合成或重新生成）。不会触发 onStreamCompleted。 */
    fun stop() {
        synchronized(lock) {
            generation++
            queue.clear()
            active = false
            paused = false
            finished = false
            failed = false
            totalFrames = 0
            framesWritten = 0
            lastPositionMs = 0
            // 不在调用线程直接 pause/release AudioTrack：工作线程会在 generation 变化后自行收尾并 release，
            // 避免与正在阻塞写入的 AudioTrack.write 并发操作导致偶发异常。
            track = null
            worker = null
            lock.notifyAll()
            notifyState()
            notifyProgress()
        }
        abandonFocus()
    }

    companion object {
        /** Qwen3 输出 24 kHz；VoxCPM 输出 44.1 kHz，由调用方按引擎传入实际采样率。 */
        const val SAMPLE_RATE = 24000

        /** AudioTrack 硬件缓冲默认目标时长（调用方会按引擎覆盖为 1000–1500 ms）。 */
        const val BUFFER_MS = 1000

        private const val MIN_BUFFER_MS = 300
        private const val MAX_BUFFER_MS = 3000

        private const val TAG = "LongmaoAudio"

        private fun underrunCount(at: AudioTrack): Int = try {
            at.underrunCount
        } catch (_: Throwable) {
            -1
        }
    }

    override fun close() {
        stop()
        listener = null
        runCatching { appContext.unregisterReceiver(noisyReceiver) }
    }

    /** 只能在持有 lock 时调用。 */
    private fun teardownLocked() {
        generation++
        queue.clear()
        active = false
        paused = false
        finished = false
        failed = false
        totalFrames = 0
        framesWritten = 0
        lastPositionMs = 0
        // 同上：旧工作线程会在发现 generation 变化后自行 release 自己的 AudioTrack
        track = null
        worker = null
        lock.notifyAll()
    }

    private fun runWorker(gen: Int, rate: Int, bufferMs: Int) {
        // 播放线程必须高于普通后台线程：Qwen3 流式合成会把合成线程提升到 AUDIO 优先级，
        // 若播放线程仍是默认优先级，在开头几帧 + UI 同时抢核时容易错过写入时机导致 AudioTrack 断粮。
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Throwable) {
        }
        val minBuf = try {
            AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        } catch (_: Throwable) {
            -1
        }
        // 按会话配置硬件缓冲（Qwen3 1500 ms / VoxCPM 1000 ms）：吸收回调间隔抖动及系统调度延迟；
        // 暂停/停止仍立即作用于 AudioTrack，不会让用户操作延迟一个缓冲周期。
        val targetBytes = (rate.toLong() * 4L * bufferMs / 1000L).toInt()
        val bufBytes = maxOf(if (minBuf > 0) minBuf * 2 else 0, targetBytes)
        val prebufferMs = synchronized(lock) { prebufferFrames * 1000L / rate }
        val at = try {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .build()
                )
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Throwable) {
            failStart(gen, "无法创建音频输出")
            return
        }
        synchronized(lock) {
            if (gen != generation) {
                try {
                    at.release()
                } catch (_: Throwable) {
                }
                return
            }
            track = at
        }
        var writtenLocal = 0
        var lastNotify = 0L
        var playbackStarted = false
        var lastUnderruns = 0
        try {
            while (true) {
                // 取出下一片（等待合成线程追加数据）
                var data: FloatArray? = null
                var shouldStop = false
                var waitPrebuffer = false
                synchronized(lock) {
                    if (gen != generation || !active) return
                    if (!playbackStarted && prebufferFrames > 0 && (totalFrames - framesWritten) < prebufferFrames && !finished) {
                        // 预缓冲：先等攒够 prebufferMs（或合成结束），避免开头播完一小段后长时间等下一段
                        try {
                            lock.wait(40)
                        } catch (_: InterruptedException) {
                            return
                        }
                        waitPrebuffer = true
                    } else if (paused) {
                        try {
                            lock.wait(30)
                        } catch (_: InterruptedException) {
                            return
                        }
                    } else if (queue.isEmpty()) {
                        if (finished) {
                            shouldStop = true
                        } else {
                            try {
                                lock.wait(40)
                            } catch (_: InterruptedException) {
                                return
                            }
                        }
                    } else {
                        data = queue.peekFirst()
                    }
                }
                if (waitPrebuffer) continue
                if (shouldStop) break
                val chunkData = data ?: continue
                var localPos = 0
                if (!playbackStarted) {
                    // 先写入首块再 play：AudioTrack 在空缓冲状态直接 play 可能立即计一次 underrun。
                    val firstN = minOf(512, chunkData.size)
                    val firstWritten = at.write(chunkData, 0, firstN, AudioTrack.WRITE_BLOCKING)
                    if (firstWritten < 0) {
                        if (gen != generation) return
                        throw IllegalStateException("AudioTrack.write=$firstWritten")
                    }
                    if (firstWritten > 0) {
                        localPos = firstWritten
                        synchronized(lock) {
                            if (gen != generation) return
                            framesWritten += firstWritten
                            writtenLocal += firstWritten
                        }
                    }
                    at.play()
                    playbackStarted = true
                }
                while (localPos < chunkData.size) {
                    var isPaused = false
                    synchronized(lock) {
                        if (gen != generation || !active) return
                        isPaused = paused
                        if (isPaused) {
                            try {
                                lock.wait(30)
                            } catch (_: InterruptedException) {
                                return
                            }
                        }
                    }
                    if (isPaused) continue
                    val n = minOf(512, chunkData.size - localPos)
                    val written = at.write(chunkData, localPos, n, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) {
                        if (gen != generation) return
                        throw IllegalStateException("AudioTrack.write=$written")
                    }
                    if (written > 0) {
                        localPos += written
                        synchronized(lock) {
                            if (gen != generation) return
                            framesWritten += written
                            writtenLocal += written
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastNotify > 80) {
                            lastNotify = now
                            val u = underrunCount(at)
                            if (u > lastUnderruns) {
                                val head = try {
                                    at.playbackHeadPosition
                                } catch (_: Throwable) {
                                    -1
                                }
                                Log.w(
                                    TAG,
                                    "stream underrun +${u - lastUnderruns} total=$u bufferMs=$bufferMs " +
                                        "written=$writtenLocal head=$head"
                                )
                                lastUnderruns = u
                            }
                            notifyProgress()
                        }
                    }
                }
                synchronized(lock) {
                    if (gen != generation) return
                    queue.pollFirst()
                }
            }

            // finished 且队列已空：等待已写入缓冲真正播完（非暂停状态最多等 2.5 秒，避免异常设备卡死；
            // 用户暂停时不计时，继续播放后再重新计时）
            var deadline = System.currentTimeMillis() + 2500L
            var drained = false
            while (!drained) {
                var isPaused = false
                synchronized(lock) {
                    if (gen != generation || !active) return
                    val head = try {
                        at.playbackHeadPosition
                    } catch (_: Throwable) {
                        writtenLocal
                    }
                    val total = framesWritten
                    isPaused = paused
                    val now = System.currentTimeMillis()
                    if (!isPaused) {
                        if (head >= total || now >= deadline) drained = true
                    } else {
                        deadline = now + 2500L
                    }
                }
                if (!drained) {
                    try {
                        Thread.sleep(20)
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }

            var completed = false
            synchronized(lock) {
                if (gen == generation && active) {
                    active = false
                    paused = false
                    lastPositionMs = totalMs(totalFrames, rate)
                    completed = true
                    notifyState()
                    notifyProgress()
                }
            }
            Log.i(
                TAG,
                "stream completed durationMs=${totalMs(totalFrames, rate)} bufferMs=$bufferMs " +
                    "prebufferMs=$prebufferMs underruns=${underrunCount(at)}"
            )
            if (completed) main.post { listener?.onStreamCompleted() }
        } catch (e: Throwable) {
            var failure: String? = null
            synchronized(lock) {
                if (gen == generation && active) {
                    active = false
                    paused = false
                    failed = true
                    finished = true
                    queue.clear()
                    failure = e.message ?: e.javaClass.simpleName
                    notifyState()
                }
            }
            failure?.let { msg -> main.post { listener?.onStreamFailed(msg) } }
        } finally {
            releaseTrack(at, gen, bufferMs)
        }
    }

    private fun releaseTrack(at: AudioTrack, gen: Int, bufferMs: Int) {
        val underruns = underrunCount(at)
        Log.i(TAG, "stream released bufferMs=$bufferMs underruns=$underruns")
        synchronized(lock) {
            if (track === at) track = null
        }
        try {
            at.stop()
        } catch (_: Throwable) {
        }
        try {
            at.release()
        } catch (_: Throwable) {
        }
        if (gen == generation) abandonFocus()
    }

    private fun failStart(gen: Int, message: String) {
        var notify = false
        synchronized(lock) {
            if (gen != generation) return
            active = false
            paused = false
            failed = true
            finished = true
            queue.clear()
            notify = true
            notifyState()
        }
        if (notify) {
            abandonFocus()
            main.post { listener?.onStreamFailed(message) }
        }
    }

    private fun totalMs(frames: Int, rate: Int): Int {
        if (rate <= 0) return 0
        return ((frames.toLong() * 1000L) / rate).toInt()
    }

    private fun notifyState() {
        val playing: Boolean
        val pausedNow: Boolean
        synchronized(lock) {
            playing = active && !paused
            pausedNow = active && paused
        }
        main.post { listener?.onStreamStateChanged(playing, pausedNow) }
    }

    private fun notifyProgress() {
        var pos = lastPositionMs
        var total = 0
        synchronized(lock) {
            total = totalMs(totalFrames, sampleRate)
            val t = track
            if (t != null && active) {
                val head = try {
                    t.playbackHeadPosition
                } catch (_: Throwable) {
                    -1
                }
                if (head >= 0) {
                    val ms = totalMs(head, sampleRate)
                    if (ms > pos) pos = ms
                }
            }
            pos = pos.coerceAtMost(maxOf(total, 0))
            lastPositionMs = pos
        }
        val p = pos
        val d = total
        main.post { listener?.onStreamProgress(p, d) }
    }

    @Synchronized
    private fun requestFocus() {
        if (!isActive) return
        val am = audioManager ?: return
        try {
            if (focusRequest == null) {
                focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
            }
            val r = am.requestAudioFocus(focusRequest!!)
            focusHeld = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    private fun abandonFocus() {
        if (!focusHeld) return
        focusHeld = false
        try {
            audioManager?.abandonAudioFocusRequest(focusRequest!!)
        } catch (_: Throwable) {
        }
    }
}