package com.longmao.tts.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import com.longmao.tts.core.AudioMath
import java.nio.ByteOrder

/** 用系统 MediaExtractor/MediaCodec 解码任意音频文件，统一转成 24kHz 单声道 float PCM。 */
object AudioDecoder {
    const val TARGET_RATE = 24000
    const val MAX_PROMPT_MS = 15000
    private const val MAX_SOURCE_SECONDS = 90

    class DecodeException(message: String) : Exception(message)

    data class Decoded(
        val samples: FloatArray,
        val sampleRate: Int,
        val origDurationMs: Int,
        val usedDurationMs: Int
    )

    fun decode(context: Context, uri: Uri): Decoded {
        var pfd: ParcelFileDescriptor? = null
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw DecodeException("无法打开这个音频文件")
            extractor = MediaExtractor()
            extractor.setDataSource(pfd.fileDescriptor)
            var trackIndex = -1
            var mime: String? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("audio/")) {
                    trackIndex = i
                    mime = m
                    break
                }
            }
            if (trackIndex < 0 || mime == null) throw DecodeException("这个文件里没有音频轨道")
            val format = extractor.getTrackFormat(trackIndex)
            val srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val srcChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            if (srcRate <= 0) throw DecodeException("音频采样率无效")
            extractor.selectTrack(trackIndex)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val mono = decodeLoop(extractor, codec, srcRate, srcChannels)
            if (mono.isEmpty()) throw DecodeException("没有解码出声音内容")
            val origMs = (mono.size.toLong() * 1000L / srcRate).toInt()
            val trimmed = AudioMath.trimSilence(mono, srcRate, -45f, 120)
            val maxFrames = (srcRate.toLong() * MAX_PROMPT_MS / 1000L).toInt()
            val capped = if (trimmed.size > maxFrames) trimmed.copyOf(maxFrames) else trimmed
            val resampled = AudioMath.resample(capped, srcRate, TARGET_RATE)
            if (resampled.isEmpty() || AudioMath.peak(resampled) < 0.002f) {
                throw DecodeException("音频里几乎听不到人声，换一段清晰一点的录音")
            }
            val usedMs = (resampled.size.toLong() * 1000L / TARGET_RATE).toInt()
            return Decoded(resampled, TARGET_RATE, origMs, usedMs)
        } catch (e: DecodeException) {
            throw e
        } catch (e: Exception) {
            throw DecodeException("无法解码这个音频（${e.message ?: "格式不受支持"}）。支持 mp3 / m4a / wav / flac / ogg，也可以直接录音。")
        } finally {
            if (codec != null) {
                try {
                    codec.stop()
                } catch (_: Throwable) {
                }
                try {
                    codec.release()
                } catch (_: Throwable) {
                }
            }
            try {
                extractor?.release()
            } catch (_: Throwable) {
            }
            try {
                pfd?.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun decodeLoop(extractor: MediaExtractor, codec: MediaCodec, srcRate: Int, srcChannels: Int): FloatArray {
        val info = MediaCodec.BufferInfo()
        val out = FloatList()
        var inputDone = false
        var outputDone = false
        var outChannels = srcChannels
        val maxFrames = srcRate.toLong() * MAX_SOURCE_SECONDS
        while (!outputDone) {
            if (!inputDone) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)
                    if (buf == null) {
                        inputDone = true
                    } else {
                        val size = try {
                            extractor.readSampleData(buf, 0)
                        } catch (_: Throwable) {
                            -1
                        }
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            try {
                                extractor.advance()
                            } catch (_: Throwable) {
                                inputDone = true
                            }
                        }
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(info, 10_000)
            when {
                outIdx >= 0 -> {
                    if (info.size > 0) {
                        val buf = codec.getOutputBuffer(outIdx)
                        if (buf != null) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val sb = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                            val n = sb.remaining()
                            val ch = outChannels.coerceAtLeast(1)
                            var i = 0
                            while (i + ch <= n) {
                                var acc = 0f
                                for (c in 0 until ch) acc += sb.get(i + c) / 32768f
                                out.add(acc / ch)
                                i += ch
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    if (out.size >= maxFrames) outputDone = true
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val of = codec.outputFormat
                    // 两参 getInteger(String, int) 需 API 29；旧系统用单参并先判断字段存在
                    outChannels = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        of.getInteger(MediaFormat.KEY_CHANNEL_COUNT, srcChannels)
                    } else if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    } else {
                        srcChannels
                    }.coerceAtLeast(1)
                }
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
            }
        }
        return out.toArray()
    }

    private class FloatList {
        private var data = FloatArray(1 shl 15)
        var size = 0
            private set

        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = v
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }
}