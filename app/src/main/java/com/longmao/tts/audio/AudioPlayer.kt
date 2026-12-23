package com.longmao.tts.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper

/** 轻量 PCM float 播放器：支持播放/暂停/拖动/进度回调，不复用 MediaPlayer。 */
class AudioPlayer {
    interface Listener {
        fun onPlayerStateChanged(playing: Boolean) {}
        fun onPlayerProgress(positionMs: Int, durationMs: Int) {}
        fun onPlayerCompleted() {}
    }

    var listener: Listener? = null

    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var samples: FloatArray = FloatArray(0)
    @Volatile
    private var sampleRate: Int = 24000
    @Volatile
    private var playing = false
    @Volatile
    private var paused = false
    @Volatile
    private var generation = 0
    @Volatile
    private var startFrame = 0
    @Volatile
    private var currentFrame = 0
    @Volatile
    private var track: AudioTrack? = null
    private var worker: Thread? = null

    val durationMs: Int
        get() {
            val s = samples
            val r = sampleRate
            return if (r <= 0) 0 else ((s.size.toLong() * 1000L) / r).toInt()
        }

    val positionMs: Int
        get() = ((currentFrame.toLong() * 1000L) / sampleRate.coerceAtLeast(1)).toInt()

    val isPlaying: Boolean get() = playing && !paused

    val hasAudio: Boolean get() = samples.isNotEmpty()

    fun load(newSamples: FloatArray, rate: Int) {
        synchronized(lock) {
            stopWorkerLocked()
            samples = newSamples
            sampleRate = if (rate > 0) rate else 24000
            startFrame = 0
            currentFrame = 0
            playing = false
            paused = false
            notifyProgress()
            notifyState()
        }
    }

    fun play() {
        synchronized(lock) {
            if (samples.isEmpty()) return
            if (playing) {
                if (paused) {
                    paused = false
                    try {
                        track?.play()
                    } catch (_: Throwable) {
                    }
                    notifyState()
                }
                return
            }
            if (startFrame >= samples.size) {
                startFrame = 0
                currentFrame = 0
            }
            playing = true
            paused = false
            startWorkerLocked()
            notifyState()
        }
    }

    fun pause() {
        synchronized(lock) {
            if (!playing || paused) return
            paused = true
            try {
                track?.pause()
            } catch (_: Throwable) {
            }
            notifyState()
        }
    }

    fun toggle() {
        if (playing && !paused) pause() else play()
    }

    fun seekTo(ms: Int) {
        synchronized(lock) {
            val s = samples
            val r = sampleRate
            if (s.isEmpty()) return
            val frame = ((ms.coerceIn(0, durationMs).toLong() * r) / 1000L).toInt().coerceIn(0, s.size - 1)
            val wasActive = playing && !paused
            stopWorkerLocked()
            startFrame = frame
            currentFrame = frame
            if (wasActive) {
                playing = true
                paused = false
                startWorkerLocked()
            } else {
                playing = false
                paused = false
            }
            notifyProgress()
            notifyState()
        }
    }

    fun stop() {
        synchronized(lock) {
            val changed = playing || currentFrame != 0
            stopWorkerLocked()
            startFrame = 0
            currentFrame = 0
            playing = false
            paused = false
            if (changed) {
                notifyProgress()
                notifyState()
            }
        }
    }

    fun release() {
        synchronized(lock) {
            stopWorkerLocked()
            playing = false
            paused = false
            samples = FloatArray(0)
            startFrame = 0
            currentFrame = 0
            listener = null
        }
    }

    private fun startWorkerLocked() {
        generation++
        val gen = generation
        val data = samples
        val rate = sampleRate
        val from = startFrame.coerceIn(0, data.size)
        val t = Thread({ runWorker(gen, data, rate, from) }, "LongmaoAudioPlayer")
        t.isDaemon = true
        worker = t
        t.start()
    }

    private fun stopWorkerLocked() {
        generation++
        val t = track
        track = null
        worker = null
        try {
            t?.pause()
            t?.flush()
        } catch (_: Throwable) {
        }
        try {
            t?.release()
        } catch (_: Throwable) {
        }
    }

    private fun runWorker(gen: Int, data: FloatArray, rate: Int, from: Int) {
        val minBuf = try {
            AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        } catch (_: Throwable) {
            -1
        }
        val bufBytes = maxOf(if (minBuf > 0) minBuf * 2 else rate / 5 * 4, rate / 10 * 4)
        val at = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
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
            failPlayback(gen)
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
        try {
            at.play()
            var pos = from
            currentFrame = pos
            val chunk = 1024
            var lastNotify = 0L
            while (gen == generation && pos < data.size) {
                if (paused) {
                    Thread.sleep(15)
                    continue
                }
                val n = minOf(chunk, data.size - pos)
                val written = at.write(data, pos, n, AudioTrack.WRITE_BLOCKING)
                if (written < 0) break
                if (written > 0) {
                    pos += written
                    currentFrame = pos
                    val now = System.currentTimeMillis()
                    if (now - lastNotify > 80) {
                        lastNotify = now
                        notifyProgress()
                    }
                }
            }
            if (gen == generation) {
                currentFrame = data.size
                startFrame = 0
                playing = false
                paused = false
                notifyProgress()
                notifyState()
                main.post { listener?.onPlayerCompleted() }
            }
        } catch (_: Throwable) {
        } finally {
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
        }
    }

    private fun failPlayback(gen: Int) {
        synchronized(lock) {
            if (gen != generation) return
            playing = false
            paused = false
            notifyState()
        }
    }

    private fun notifyState() {
        val p = playing && !paused
        main.post { listener?.onPlayerStateChanged(p) }
    }

    private fun notifyProgress() {
        val pos = positionMs
        val dur = durationMs
        main.post { listener?.onPlayerProgress(pos, dur) }
    }
}