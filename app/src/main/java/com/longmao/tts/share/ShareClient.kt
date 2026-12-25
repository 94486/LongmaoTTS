package com.longmao.tts.share

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 客户端网络层（B 设备）：同步阻塞 API，需在 IO 线程调用。
 * connect() 完成 hello → welcome 握手并记住 token；synth() 发送文本并同步读取音频帧直到 end；cancel() 可从其它线程调用。
 */
class ShareClient : Closeable {
    data class ServerInfo(
        val name: String,
        val version: String,
        val voice: String,
        val voiceId: String,
        val engineId: String,
        val engineLabel: String,
        val languages: List<String>,
        val port: Int = ShareProtocol.DEFAULT_PORT
    )

    data class ConnectResult(
        val ok: Boolean,
        val token: String? = null,
        val info: ServerInfo? = null,
        val code: String? = null,
        val message: String? = null
    )

    data class SynthEnd(
        val audioMs: Int,
        val rtf: Double,
        val firstPcmMs: Int,
        val engineId: String,
        val engineLabel: String,
        val voice: String
    )

    interface Listener {
        fun onBegin(sampleRate: Int, engineId: String, engineLabel: String) {}
        fun onAudio(samples: FloatArray, sampleRate: Int, gapMs: Int) {}
        fun onEnd(end: SynthEnd) {}
    }

    class ShareException(val code: String, message: String) : IOException(message)

    @Volatile private var socket: Socket? = null
    @Volatile private var input: BufferedInputStream? = null
    @Volatile private var output: BufferedOutputStream? = null
    private val writeLock = Any()
    @Volatile private var currentRequestId: String? = null
    @Volatile private var currentRate: Int = 0

    val isConnected: Boolean
        get() = socket?.let { it.isConnected && !it.isClosed } == true

    fun connect(
        host: String,
        port: Int,
        clientName: String,
        code: String? = null,
        token: String? = null,
        timeoutMs: Int = 4000
    ): ConnectResult {
        val h = host.trim()
        if (h.isEmpty()) return ConnectResult(false, code = "BAD_HOST", message = "请填写服务端地址")
        val sock = Socket()
        return try {
            sock.tcpNoDelay = true
            sock.connect(InetSocketAddress(h, port), timeoutMs)
            sock.soTimeout = timeoutMs
            val out = BufferedOutputStream(sock.getOutputStream())
            val inp = BufferedInputStream(sock.getInputStream())
            val hello = JSONObject()
                .put("type", "hello")
                .put("proto", ShareProtocol.PROTO_VERSION)
                .put("name", clientName)
            if (!token.isNullOrBlank()) hello.put("token", token)
            if (!code.isNullOrBlank()) hello.put("code", code.trim())
            ShareProtocol.writeJson(out, hello)

            var result: ConnectResult? = null
            val deadline = System.currentTimeMillis() + timeoutMs + 500L
            while (result == null && System.currentTimeMillis() < deadline) {
                val frame = ShareProtocol.readFrame(inp)
                if (frame == null) {
                    result = ConnectResult(false, code = "CLOSED", message = "服务端已断开连接")
                    break
                }
                if (frame.kind != ShareProtocol.KIND_JSON) continue
                val msg = ShareProtocol.parseJson(frame)
                when (msg.optString("type")) {
                    "welcome" -> result = ConnectResult(true, token = msg.optString("token"), info = parseServer(msg.optJSONObject("server")))
                    "error" -> result = ConnectResult(
                        false,
                        code = msg.optString("code", "ERROR"),
                        message = msg.optString("message", "服务端拒绝连接")
                    )
                }
            }
            val r = result ?: ConnectResult(false, code = "TIMEOUT", message = "等待服务端响应超时")
            if (r.ok) {
                sock.soTimeout = 0
                sock.keepAlive = true
                val old = socket
                socket = sock
                input = inp
                output = out
                runCatching { old?.close() }
            } else {
                runCatching { sock.close() }
            }
            r
        } catch (e: Throwable) {
            runCatching { sock.close() }
            ConnectResult(false, code = "NETWORK", message = friendlyNetError(e))
        }
    }

    private fun friendlyNetError(e: Throwable): String = when (e) {
        is java.net.SocketTimeoutException -> "连接超时，请确认两台设备在同一 Wi-Fi / 热点且服务端已开启共享"
        is java.net.ConnectException -> "无法连接服务端（${e.message ?: "拒绝连接"}），请检查地址与端口"
        is java.net.UnknownHostException -> "地址无法解析：${e.message ?: ""}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun parseServer(o: JSONObject?): ServerInfo {
        if (o == null) return ServerInfo("龙猫TTS", "", "", "", "voxcpm", "VoxCPM 1.5", emptyList())
        val langs = ArrayList<String>()
        val arr: JSONArray? = o.optJSONArray("languages")
        if (arr != null) for (i in 0 until arr.length()) langs.add(arr.optString(i))
        val engineId = o.optString("engineId").ifBlank { ShareProtocol.engineIdFromLabel(o.optString("engine")) }
        return ServerInfo(
            name = o.optString("name", "龙猫TTS"),
            version = o.optString("version", ""),
            voice = o.optString("voice", ""),
            voiceId = o.optString("voiceId", ""),
            engineId = engineId,
            engineLabel = o.optString("engine", ShareProtocol.engineLabel(engineId)),
            languages = langs,
            port = o.optInt("port", ShareProtocol.DEFAULT_PORT)
        )
    }

    /**
     * 发送一次合成请求并阻塞读取到 end。
     * @throws ShareException 服务端返回 error / cancelled，或连接断开
     */
    fun synth(text: String, listener: Listener, requestId: String? = null): SynthEnd {
        val out = output ?: throw ShareException("NOT_CONNECTED", "尚未连接服务端")
        val inp = input ?: throw ShareException("NOT_CONNECTED", "尚未连接服务端")
        if (!isConnected) throw ShareException("NOT_CONNECTED", "尚未连接服务端")
        val id = requestId ?: ("r-" + System.nanoTime())
        currentRequestId = id
        currentRate = 0
        try {
            synchronized(writeLock) {
                ShareProtocol.writeJson(out, JSONObject().put("type", "synth").put("id", id).put("text", text))
            }
            while (true) {
                val frame = ShareProtocol.readFrame(inp) ?: throw ShareException("CLOSED", "服务端已断开连接")
                if (frame.kind == ShareProtocol.KIND_AUDIO) {
                    if (currentRate <= 0) continue
                    val payload = frame.payload
                    if (payload.size <= ShareProtocol.AUDIO_HEADER_BYTES) continue
                    val gap = ShareProtocol.audioGapMs(payload)
                    val samples = ShareProtocol.decodePcm16(payload, ShareProtocol.AUDIO_HEADER_BYTES, payload.size - ShareProtocol.AUDIO_HEADER_BYTES)
                    if (samples.isNotEmpty()) listener.onAudio(samples, currentRate, gap)
                    continue
                }
                if (frame.kind != ShareProtocol.KIND_JSON) continue
                val msg = ShareProtocol.parseJson(frame)
                val msgId = msg.optString("id")
                when (msg.optString("type")) {
                    "begin" -> {
                        currentRate = msg.optInt("sampleRate", 24000)
                        listener.onBegin(currentRate, msg.optString("engine", "voxcpm"), msg.optString("engineLabel", "VoxCPM 1.5"))
                    }
                    "end" -> {
                        if (msgId.isNotEmpty() && msgId != id) continue
                        val end = SynthEnd(
                            audioMs = msg.optInt("audioMs", 0),
                            rtf = msg.optDouble("rtf", 0.0),
                            firstPcmMs = msg.optInt("firstPcmMs", 0),
                            engineId = msg.optString("engine", "voxcpm"),
                            engineLabel = msg.optString("engineLabel", "VoxCPM 1.5"),
                            voice = msg.optString("voice", "")
                        )
                        listener.onEnd(end)
                        return end
                    }
                    "error" -> {
                        if (msgId.isNotEmpty() && msgId != id) continue
                        throw ShareException(msg.optString("code", "ERROR"), msg.optString("message", "服务端合成失败"))
                    }
                    "cancelled" -> {
                        if (msgId.isNotEmpty() && msgId != id) continue
                        throw ShareException(ShareProtocol.ERR_CANCELLED, "已取消")
                    }
                    "pong" -> Unit
                }
            }
        } finally {
            if (currentRequestId == id) currentRequestId = null
        }
    }

    /** 请求取消当前合成；可从任意线程调用。 */
    fun cancel() {
        val out = output ?: return
        val id = currentRequestId ?: return
        runCatching {
            synchronized(writeLock) {
                ShareProtocol.writeJson(out, JSONObject().put("type", "cancel").put("id", id))
            }
        }
    }

    /** 发送 ping（用于保活/检测链路）；不会等待 pong，pong 会在下一次 synth 读循环中忽略。 */
    fun ping() {
        val out = output ?: return
        runCatching { synchronized(writeLock) { ShareProtocol.writeJson(out, JSONObject().put("type", "ping")) } }
    }

    override fun close() {
        val s = socket
        socket = null
        input = null
        output = null
        runCatching { s?.close() }
    }
}