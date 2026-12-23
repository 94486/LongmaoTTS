package com.longmao.tts.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.sqrt

/** 24kHz 单声道 PCM16 录音器，直接得到与 ZipVoice 匹配的采样率。 */
class VoiceRecorder {
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile
    private var recording = false
    @Volatile
    var latestLevel: Float = 0f
        private set
    @Volatile
    var elapsedMs: Int = 0
        private set
    private val chunks = ArrayList<FloatArray>()
    private var totalFrames = 0

    val isRecording: Boolean get() = recording

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        releaseInternal()
        val minimal = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val minBuf = if (minimal > 0) minimal else SAMPLE_RATE / 5 * 2
        val r = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (e: Throwable) {
            return false
        }
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            try {
                r.release()
            } catch (_: Throwable) {
            }
            return false
        }
        try {
            r.startRecording()
        } catch (e: Throwable) {
            try {
                r.release()
            } catch (_: Throwable) {
            }
            return false
        }
        record = r
        synchronized(chunks) {
            chunks.clear()
            totalFrames = 0
        }
        elapsedMs = 0
        latestLevel = 0f
        recording = true
        thread = Thread({ loop(r) }, "LongmaoRecorder").also {
            it.isDaemon = true
            it.start()
        }
        return true
    }

    private fun loop(r: AudioRecord) {
        val buf = ShortArray(1200) // 50ms
        while (recording) {
            val n = try {
                r.read(buf, 0, buf.size)
            } catch (_: Throwable) {
                -1
            }
            if (n <= 0) {
                if (n < 0) break
                continue
            }
            val f = FloatArray(n)
            var sum = 0.0
            for (i in 0 until n) {
                val v = buf[i] / 32768f
                f[i] = v
                sum += v * v
            }
            synchronized(chunks) {
                chunks.add(f)
                totalFrames += n
                elapsedMs = (totalFrames.toLong() * 1000L / SAMPLE_RATE).toInt()
            }
            latestLevel = sqrt(sum / n).toFloat().coerceIn(0f, 1f)
            if (elapsedMs >= MAX_MS) {
                recording = false
                break
            }
        }
    }

    fun stop(): FloatArray {
        recording = false
        try {
            thread?.join(500)
        } catch (_: InterruptedException) {
        }
        thread = null
        try {
            record?.stop()
        } catch (_: Throwable) {
        }
        try {
            record?.release()
        } catch (_: Throwable) {
        }
        record = null
        latestLevel = 0f
        val out = synchronized(chunks) {
            val arr = FloatArray(totalFrames)
            var p = 0
            for (c in chunks) {
                System.arraycopy(c, 0, arr, p, c.size)
                p += c.size
            }
            arr
        }
        synchronized(chunks) {
            chunks.clear()
            totalFrames = 0
        }
        return out
    }

    fun cancel() {
        recording = false
        try {
            thread?.join(250)
        } catch (_: InterruptedException) {
        }
        thread = null
        try {
            record?.stop()
        } catch (_: Throwable) {
        }
        try {
            record?.release()
        } catch (_: Throwable) {
        }
        record = null
        synchronized(chunks) {
            chunks.clear()
            totalFrames = 0
        }
        latestLevel = 0f
    }

    private fun releaseInternal() {
        cancel()
    }

    companion object {
        const val SAMPLE_RATE = 24000
        const val MAX_MS = 20000
    }
}