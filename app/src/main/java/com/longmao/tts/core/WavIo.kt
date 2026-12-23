package com.longmao.tts.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 极简 WAV 读写：只处理单声道 16-bit PCM 写出，读取支持 8/16/24/32-bit PCM 与 32-bit float。 */
object WavIo {
    data class Pcm(val samples: FloatArray, val sampleRate: Int)

    fun writeMono16(file: File, samples: FloatArray, sampleRate: Int) {
        file.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(file)).use { writeMono16(it, samples, sampleRate) }
    }

    fun writeMono16(out: OutputStream, samples: FloatArray, sampleRate: Int) {
        val dataBytes = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataBytes)
        out.write(header.array())
        val buf = ByteArray(8192)
        var bi = 0
        for (s in samples) {
            val v = (s.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
            buf[bi++] = (v and 0xFF).toByte()
            buf[bi++] = ((v shr 8) and 0xFF).toByte()
            if (bi == buf.size) {
                out.write(buf)
                bi = 0
            }
        }
        if (bi > 0) out.write(buf, 0, bi)
        out.flush()
    }

    fun read(file: File): Pcm = BufferedInputStream(FileInputStream(file)).use { read(it) }

    fun read(input: InputStream): Pcm {
        val all = input.readBytes()
        if (all.size < 12) throw IllegalArgumentException("不是有效的 WAV 文件")
        val bb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN)
        if (String(all, 0, 4, Charsets.US_ASCII) != "RIFF" || String(all, 8, 4, Charsets.US_ASCII) != "WAVE") {
            throw IllegalArgumentException("不是有效的 WAV 文件")
        }
        var pos = 12
        var format = 1
        var channels = 1
        var sampleRate = 24000
        var bits = 16
        var dataOffset = -1
        var dataLen = 0
        while (pos + 8 <= all.size) {
            val id = String(all, pos, 4, Charsets.US_ASCII)
            val size = bb.getInt(pos + 4)
            val body = pos + 8
            if (id == "fmt " && body + 16 <= all.size) {
                format = bb.getShort(body).toInt() and 0xFFFF
                channels = bb.getShort(body + 2).toInt() and 0xFFFF
                sampleRate = bb.getInt(body + 4)
                bits = bb.getShort(body + 14).toInt() and 0xFFFF
            } else if (id == "data") {
                dataOffset = body
                dataLen = if (size <= 0 || body + size > all.size) all.size - body else size
                break
            }
            if (size < 0) break
            pos = body + size + (size and 1)
        }
        if (dataOffset < 0 || channels <= 0 || sampleRate <= 0 || bits <= 0) {
            throw IllegalArgumentException("WAV 文件缺少 fmt 或 data 块")
        }
        val bytesPerSample = bits / 8
        val frameBytes = bytesPerSample * channels
        if (frameBytes <= 0) throw IllegalArgumentException("WAV 位深不受支持")
        val frames = dataLen / frameBytes
        val samples = FloatArray(frames)
        val end = dataOffset + frames * frameBytes
        var p = dataOffset
        for (i in 0 until frames) {
            var acc = 0f
            for (c in 0 until channels) {
                val v = when {
                    format == 3 && bits == 32 -> bb.getFloat(p)
                    bits == 8 -> ((all[p].toInt() and 0xFF) - 128) / 128f
                    bits == 16 -> bb.getShort(p) / 32768f
                    bits == 24 -> {
                        val b0 = all[p].toInt() and 0xFF
                        val b1 = all[p + 1].toInt() and 0xFF
                        val b2 = all[p + 2].toInt()
                        ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
                    }
                    bits == 32 -> bb.getInt(p) / 2147483648f
                    else -> 0f
                }
                acc += v
                p += bytesPerSample
            }
            samples[i] = acc / channels
        }
        if (p > end + bytesPerSample) throw IllegalArgumentException("WAV 数据块异常")
        return Pcm(samples, sampleRate)
    }
}