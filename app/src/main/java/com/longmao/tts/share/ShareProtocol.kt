package com.longmao.tts.share

import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * 局域网 TTS 共享协议（TCP 端口默认 18765，UDP 发现 18766）。
 *
 * 帧格式（所有整数均为大端）：
 *   4 字节 payload 总长度（含 kind 字节，不含这 4 字节） + 1 字节 kind + payload
 *     kind = 1：UTF-8 JSON 控制消息（hello / welcome / synth / begin / end / cancel / error / ping / pong）
 *     kind = 2：音频分片：4 字节 seq + 4 字节 gapBeforeMs + PCM16LE（单声道）
 *
 * 控制消息方向：
 *   客户端 → 服务端：hello {proto,name,code?,token?} / synth {id,text} / cancel {id} / ping {}
 *   服务端 → 客户端：welcome {token,server{name,voice,engine,languages,version}} / begin {id,sampleRate,engine,engineLabel,voice}
 *                    / end {id,audioMs,rtf,engine,engineLabel,voice} / cancelled {id} / error {id?,code,message} / pong {}
 */
object ShareProtocol {
    const val DEFAULT_PORT = 18765
    const val DISCOVERY_PORT = 18766
    const val DISCOVERY_MAGIC = "LONGMAO_TTS_DISCOVER_V1"
    const val PROTO_VERSION = 1

    const val KIND_JSON = 1
    const val KIND_AUDIO = 2
    const val AUDIO_HEADER_BYTES = 8
    const val MAX_FRAME_BYTES = 8 * 1024 * 1024
    const val MAX_TEXT_CHARS = 2000

    const val ERR_BUSY = "BUSY"
    const val ERR_BAD_AUTH = "BAD_AUTH"
    const val ERR_BAD_REQUEST = "BAD_REQUEST"
    const val ERR_NO_VOICE = "NO_VOICE"
    const val ERR_TEXT_TOO_LONG = "TEXT_TOO_LONG"
    const val ERR_SYNTH = "SYNTH"
    const val ERR_CANCELLED = "CANCELLED"

    /** 中英文以外 Qwen3 支持的语种（VoxCPM 1.5 只支持中英文）。 */
    val EXTRA_LANGUAGES = listOf("ja", "ko", "de", "fr", "it", "pt", "es", "ru")
    val VOX_LANGUAGES = listOf("zh", "en")

    class Frame(val kind: Int, val payload: ByteArray)

    /** 服务端对外宣称的语种列表：与当前音色、已装引擎可用性相关。 */
    fun languagesFor(voxUsable: Boolean, qwenUsable: Boolean): List<String> = when {
        voxUsable && qwenUsable -> VOX_LANGUAGES + EXTRA_LANGUAGES
        voxUsable -> VOX_LANGUAGES
        qwenUsable -> VOX_LANGUAGES + EXTRA_LANGUAGES
        else -> emptyList()
    }

    fun engineLabel(engineId: String?): String =
        if (engineId == "qwen3") "Qwen3-TTS 0.6B" else "VoxCPM 1.5"

    fun engineIdFromLabel(label: String?): String =
        if (label != null && label.startsWith("Qwen", ignoreCase = true)) "qwen3" else "voxcpm"

    fun writeFrame(out: OutputStream, kind: Int, payload: ByteArray, offset: Int = 0, length: Int = payload.size) {
        val total = 1 + length
        val header = ByteArray(5)
        header[0] = (total ushr 24).toByte()
        header[1] = (total ushr 16).toByte()
        header[2] = (total ushr 8).toByte()
        header[3] = total.toByte()
        header[4] = kind.toByte()
        out.write(header)
        if (length > 0) out.write(payload, offset, length)
        out.flush()
    }

    fun writeJson(out: OutputStream, obj: JSONObject) {
        writeFrame(out, KIND_JSON, obj.toString().toByteArray(StandardCharsets.UTF_8))
    }

    /** 音频帧：seq 从 0 递增；gapBeforeMs 仅在本段首帧生效（段间停顿）。 */
    fun writeAudioFrame(out: OutputStream, seq: Int, gapBeforeMs: Int, pcm16le: ByteArray) {
        val payload = ByteArray(AUDIO_HEADER_BYTES + pcm16le.size)
        payload[0] = (seq ushr 24).toByte()
        payload[1] = (seq ushr 16).toByte()
        payload[2] = (seq ushr 8).toByte()
        payload[3] = seq.toByte()
        payload[4] = (gapBeforeMs ushr 24).toByte()
        payload[5] = (gapBeforeMs ushr 16).toByte()
        payload[6] = (gapBeforeMs ushr 8).toByte()
        payload[7] = gapBeforeMs.toByte()
        System.arraycopy(pcm16le, 0, payload, AUDIO_HEADER_BYTES, pcm16le.size)
        writeFrame(out, KIND_AUDIO, payload)
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    /** 读一帧；流在帧边界正常结束返回 null，帧中途断开抛 EOFException。 */
    fun readFrame(input: InputStream): Frame? {
        val header = ByteArray(5)
        if (!readFully(input, header)) return null
        val total = ((header[0].toInt() and 0xFF) shl 24) or
            ((header[1].toInt() and 0xFF) shl 16) or
            ((header[2].toInt() and 0xFF) shl 8) or
            (header[3].toInt() and 0xFF)
        if (total < 1 || total > MAX_FRAME_BYTES) throw IOException("非法帧长度：$total")
        val kind = header[4].toInt() and 0xFF
        val payload = ByteArray(total - 1)
        if (payload.isNotEmpty() && !readFully(input, payload)) throw EOFException("帧数据不完整")
        return Frame(kind, payload)
    }

    fun parseJson(frame: Frame): JSONObject = JSONObject(String(frame.payload, StandardCharsets.UTF_8))

    /** PCM16LE 载荷 → float 样本（与播放器一致：short / 32768f）。 */
    fun decodePcm16(payload: ByteArray, offset: Int, length: Int): FloatArray {
        val bytes = (length / 2) * 2
        val out = FloatArray(bytes / 2)
        var i = 0
        var o = 0
        while (i < bytes) {
            val lo = payload[offset + i].toInt() and 0xFF
            val hi = payload[offset + i + 1].toInt()
            val s = ((hi shl 8) or lo).toShort().toInt()
            out[o++] = s / 32768f
            i += 2
        }
        return out
    }

    fun encodePcm16(samples: FloatArray, offset: Int, count: Int): ByteArray {
        val buf = ByteArray(count * 2)
        var i = 0
        while (i < count) {
            val v = (samples[offset + i].coerceIn(-1f, 1f) * 32767f).toInt()
            buf[i * 2] = (v and 0xFF).toByte()
            buf[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            i++
        }
        return buf
    }

    fun audioSeq(payload: ByteArray): Int = intAt(payload, 0)

    fun audioGapMs(payload: ByteArray): Int = intAt(payload, 4)

    private fun intAt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
}

/** 配对鉴权规则（纯逻辑，便于单测）：优先已签发 token，其次用当前配对码换新 token。 */
object ShareAuth {
    enum class Result { OK_TOKEN, OK_CODE, BAD }

    fun authenticate(code: String?, token: String?, pairCode: String, storedToken: String?): Result = when {
        !token.isNullOrBlank() && !storedToken.isNullOrBlank() && token == storedToken -> Result.OK_TOKEN
        !code.isNullOrBlank() && code.trim() == pairCode -> Result.OK_CODE
        else -> Result.BAD
    }

    fun newToken(): String = java.util.UUID.randomUUID().toString().replace("-", "")

    fun newPairCode(): String = (100000 + java.util.Random().nextInt(900000)).toString()
}