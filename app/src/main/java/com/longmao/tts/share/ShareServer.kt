package com.longmao.tts.share

import android.content.Context
import com.longmao.tts.AppGraph
import com.longmao.tts.core.Plan
import com.longmao.tts.tts.QwenEngine
import com.longmao.tts.tts.SynthException
import com.longmao.tts.tts.VoxEngine
import com.longmao.tts.voice.EngineSelector
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Collections
import kotlin.concurrent.thread

/**
 * A 设备（服务端）共享服务：TCP 端口对外提供 TTS；UDP 发现端口响应局域网客户端搜索。
 * 同一时间只服务一台已连接设备；已有连接时新连接直接收到 BUSY 并断开，不排队。
 * 音色始终使用本机「当前音色」（prefs.activeVoiceId），引擎按 EngineSelector 解析（默认 VoxCPM，必要时回退 Qwen3）。
 */
class ShareServer(private val context: Context, private val graph: AppGraph) {
    private val prefs = SharePrefs(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    @Volatile private var running = false
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var discoverySocket: DatagramSocket? = null
    @Volatile private var session: Session? = null
    @Volatile private var serving = false
    @Volatile private var activeVoiceName: String? = null
    @Volatile private var activeEngineLabel: String? = null
    @Volatile private var lastError: String? = null

    private inner class Session(@Volatile var socket: Socket) {
        val writeLock = Any()
        lateinit var input: BufferedInputStream
        lateinit var output: BufferedOutputStream
        @Volatile var name: String? = null
        @Volatile var synthJob: Job? = null
        @Volatile var currentId: String? = null
    }

    fun status(): ShareStatus {
        val s = session
        return ShareStatus(
            running = running,
            port = prefs.port,
            addresses = localAddresses(),
            pairCode = prefs.pairCode,
            clientConnected = s != null,
            clientPaired = prefs.clientToken != null,
            clientName = s?.name ?: prefs.clientName,
            serving = serving,
            activeVoiceName = activeVoiceName ?: currentVoice()?.name,
            activeEngineLabel = activeEngineLabel,
            lastError = lastError
        )
    }

    /** 在后台线程调用（会 bind 端口）。成功后 running=true；状态变化通过 ShareBus 通知。 */
    @Synchronized
    fun start(): Boolean {
        if (running && serverSocket?.isClosed == false) return true
        val port = prefs.port
        lastError = null
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(port))
            serverSocket = ss
            running = true
            prefs.enabled = true
            thread(name = "LongmaoShareAccept", isDaemon = true) { acceptLoop(ss) }
            try {
                val ds = DatagramSocket(null)
                ds.reuseAddress = true
                ds.broadcast = true
                ds.bind(InetSocketAddress(ShareProtocol.DISCOVERY_PORT))
                discoverySocket = ds
                thread(name = "LongmaoShareDiscovery", isDaemon = true) { discoveryLoop(ds) }
            } catch (e: Throwable) {
                lastError = "局域网发现端口不可用（不影响手动连接）：${e.message ?: e.javaClass.simpleName}"
            }
            ShareBus.notifyChanged()
            true
        } catch (e: Throwable) {
            lastError = "端口 $port 启动失败：${e.message ?: e.javaClass.simpleName}"
            running = false
            runCatching { serverSocket?.close() }
            serverSocket = null
            prefs.enabled = false
            ShareBus.notifyChanged()
            false
        }
    }

    @Synchronized
    fun stop() {
        prefs.enabled = false
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { discoverySocket?.close() }
        discoverySocket = null
        val s = session
        session = null
        if (s != null) closeSession(s, abortSynth = true)
        serving = false
        activeVoiceName = null
        activeEngineLabel = null
        ShareBus.notifyChanged()
    }

    /** 踢掉当前连接的客户端（不影响已配对 token，同一设备可自动重连）。 */
    fun disconnectClient() {
        val s = session
        if (s != null) {
            session = null
            closeSession(s, abortSynth = true)
            ShareBus.notifyChanged()
        }
    }

    private fun closeSession(s: Session, abortSynth: Boolean) {
        if (abortSynth) {
            runCatching { s.synthJob?.cancel() }
            s.synthJob = null
            s.currentId = null
            serving = false
        }
        runCatching { s.socket.close() }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running && !ss.isClosed) {
            val sock = try {
                ss.accept()
            } catch (_: Throwable) {
                break
            }
            if (!running) {
                runCatching { sock.close() }
                break
            }
            val accepted = synchronized(lock) {
                if (session != null) {
                    null
                } else {
                    val s = Session(sock)
                    session = s
                    s
                }
            }
            if (accepted == null) {
                // 单客户端策略：已有设备在用 → 直接回 BUSY，不排队
                thread(name = "LongmaoShareReject", isDaemon = true) {
                    try {
                        sock.tcpNoDelay = true
                        sock.soTimeout = 1500
                        val inp = BufferedInputStream(sock.getInputStream())
                        val out = BufferedOutputStream(sock.getOutputStream())
                        // 先读掉客户端的 hello，避免带着未读数据关闭套接字触发 RST 把 BUSY 响应冲掉
                        runCatching { ShareProtocol.readFrame(inp) }
                        ShareProtocol.writeJson(out, errorJson(null, ShareProtocol.ERR_BUSY, "服务端已有设备在使用，请稍后再试"))
                    } catch (_: Throwable) {
                    } finally {
                        runCatching { sock.close() }
                    }
                }
                continue
            }
            ShareBus.notifyChanged()
            thread(name = "LongmaoShareSession", isDaemon = true) { runSession(accepted) }
        }
    }

    private fun runSession(s: Session) {
        var issuedName: String? = null
        try {
            s.socket.tcpNoDelay = true
            s.socket.keepAlive = true
            s.socket.soTimeout = 20000
            s.input = BufferedInputStream(s.socket.getInputStream())
            s.output = BufferedOutputStream(s.socket.getOutputStream())

            // 1) 握手：hello → welcome / error
            val first = ShareProtocol.readFrame(s.input) ?: return
            if (first.kind != ShareProtocol.KIND_JSON) return
            val hello = ShareProtocol.parseJson(first)
            if (hello.optString("type") != "hello") {
                sendJson(s, errorJson(null, ShareProtocol.ERR_BAD_REQUEST, "首条消息必须是 hello"))
                return
            }
            if (hello.optInt("proto", 0) != ShareProtocol.PROTO_VERSION) {
                sendJson(s, errorJson(null, ShareProtocol.ERR_BAD_REQUEST, "协议版本不匹配，请升级客户端"))
                return
            }
            val name = hello.optString("name").trim().take(40).ifEmpty { "未命名设备" }
            val auth = ShareAuth.authenticate(
                code = hello.optString("code").takeIf { it.isNotBlank() },
                token = hello.optString("token").takeIf { it.isNotBlank() },
                pairCode = prefs.pairCode,
                storedToken = prefs.clientToken
            )
            val token: String
            when (auth) {
                ShareAuth.Result.BAD -> {
                    sendJson(s, errorJson(null, ShareProtocol.ERR_BAD_AUTH, "配对码不正确或配对已失效"))
                    return
                }
                ShareAuth.Result.OK_TOKEN -> token = prefs.clientToken ?: ShareAuth.newToken().also { prefs.issueToken(name, it) }
                ShareAuth.Result.OK_CODE -> {
                    token = ShareAuth.newToken()
                    prefs.issueToken(name, token)
                }
            }
            issuedName = name
            s.name = name
            ShareBus.notifyChanged()

            val welcome = JSONObject()
                .put("type", "welcome")
                .put("proto", ShareProtocol.PROTO_VERSION)
                .put("token", token)
                .put("server", serverInfoJson())
            sendJson(s, welcome)

            // 2) 消息循环：synth 在独立协程执行，本线程继续收 cancel / ping，并感知客户端断开
            s.socket.soTimeout = 0
            while (running) {
                val frame = ShareProtocol.readFrame(s.input) ?: break
                if (frame.kind != ShareProtocol.KIND_JSON) continue
                val msg = ShareProtocol.parseJson(frame)
                when (msg.optString("type")) {
                    "synth" -> onSynthRequest(s, msg)
                    "cancel" -> onCancel(s, msg)
                    "ping" -> sendJson(s, JSONObject().put("type", "pong"))
                    "bye" -> break
                }
            }
        } catch (_: Throwable) {
            // 断开/超时：下面 finally 统一清理
        } finally {
            synchronized(lock) {
                if (session === s) {
                    session = null
                    serving = false
                    activeVoiceName = null
                    activeEngineLabel = null
                }
            }
            closeSession(s, abortSynth = true)
            if (issuedName != null) ShareBus.notifyChanged()
        }
    }

    private fun onCancel(s: Session, msg: JSONObject) {
        val id = msg.optString("id")
        val job = s.synthJob
        if (job != null && job.isActive && (id.isBlank() || id == s.currentId)) {
            job.cancel()
        }
    }

    private fun onSynthRequest(s: Session, msg: JSONObject) {
        val id = msg.optString("id").ifBlank { "req-" + System.nanoTime() }
        val text = msg.optString("text").trim()
        if (text.isEmpty()) {
            sendJson(s, errorJson(id, ShareProtocol.ERR_BAD_REQUEST, "文本为空"))
            return
        }
        if (text.length > ShareProtocol.MAX_TEXT_CHARS) {
            sendJson(s, errorJson(id, ShareProtocol.ERR_TEXT_TOO_LONG, "单次文本最多 ${ShareProtocol.MAX_TEXT_CHARS} 字，请分段发送"))
            return
        }
        synchronized(lock) {
            if (s.synthJob?.isActive == true) {
                sendJson(s, errorJson(id, ShareProtocol.ERR_BUSY, "上一次请求仍在合成，请先等待或取消"))
                return
            }
            s.currentId = id
            s.synthJob = scope.launch { handleSynth(s, id, text) }
        }
    }

    private suspend fun handleSynth(s: Session, id: String, text: String) {
        serving = true
        ShareBus.notifyChanged()
        try {
            val voice = currentVoice()
            if (voice == null || !graph.voiceStore.hasAudio(voice)) {
                sendJson(s, errorJson(id, ShareProtocol.ERR_NO_VOICE, "服务端当前没有可用音色，请先在服务端选择或导入音色"))
                return
            }
            val voxReady = graph.packManager.hasVox() && VoxEngine.isRuntimeSupported()
            val qwenReady = graph.packManager.hasQwen()
            if (!voxReady && !qwenReady) {
                sendJson(s, errorJson(id, ShareProtocol.ERR_NO_VOICE, "服务端尚未导入可用离线包"))
                return
            }
            val choice = EngineSelector.resolve(graph.prefs.synthEngine, voxReady, qwenReady, voice, text)
            val engineId = choice.engineId
            val label = ShareProtocol.engineLabel(engineId)
            activeVoiceName = voice.name
            activeEngineLabel = label
            ShareBus.notifyChanged()

            var seq = 0
            var began = false
            var rate = 0
            val result = graph.synth.trySynthesize(
                text = text,
                voice = voice,
                speed = 1.0f,
                engineId = engineId,
                onUpdate = {},
                stream = true,
                onAudio = { pkt ->
                    if (pkt.samples.isNotEmpty()) {
                        if (!began) {
                            began = true
                            rate = pkt.sampleRate
                            val begin = JSONObject()
                                .put("type", "begin")
                                .put("id", id)
                                .put("sampleRate", pkt.sampleRate)
                                .put("engine", engineId)
                                .put("engineLabel", label)
                                .put("voice", voice.name)
                                .apply { if (choice.fallbackReason != null) put("fallback", choice.fallbackReason) }
                            sendJson(s, begin)
                        }
                        // 按约 40ms 切片下发，客户端可更细粒度地流式播放
                        val chunk = (pkt.sampleRate / 25).coerceAtLeast(240)
                        var off = 0
                        while (off < pkt.samples.size) {
                            val n = minOf(chunk, pkt.samples.size - off)
                            val pcm = ShareProtocol.encodePcm16(pkt.samples, off, n)
                            synchronized(s.writeLock) {
                                ShareProtocol.writeAudioFrame(s.output, seq++, if (off == 0) pkt.gapBeforeMs else 0, pcm)
                            }
                            off += n
                        }
                    }
                }
            )
            if (result == null) {
                sendJson(s, errorJson(id, ShareProtocol.ERR_BUSY, "服务端正忙（可能正在本机合成），请稍后重试"))
                return
            }
            val end = JSONObject()
                .put("type", "end")
                .put("id", id)
                .put("audioMs", result.audioMs)
                .put("rtf", if (result.audioMs > 0) Math.round(result.elapsedMs * 1000.0 / result.audioMs) / 1000.0 else 0.0)
                .put("firstPcmMs", result.firstPcmMs)
                .put("engine", engineId)
                .put("engineLabel", label)
                .put("voice", voice.name)
            sendJson(s, end)
        } catch (c: CancellationException) {
            runCatching { synchronized(s.writeLock) { ShareProtocol.writeJson(s.output, JSONObject().put("type", "cancelled").put("id", id)) } }
        } catch (e: SynthException) {
            sendJson(s, errorJson(id, ShareProtocol.ERR_SYNTH, e.message ?: "合成失败"))
        } catch (e: Throwable) {
            if (e is IOException) {
                // 连接已断，直接结束会话
                runCatching { s.socket.close() }
            } else {
                sendJson(s, errorJson(id, ShareProtocol.ERR_SYNTH, e.message ?: "合成失败"))
            }
        } finally {
            serving = false
            synchronized(lock) {
                if (session === s) {
                    s.synthJob = null
                    s.currentId = null
                }
            }
            ShareBus.notifyChanged()
        }
    }

    private fun sendJson(s: Session, obj: JSONObject) {
        try {
            synchronized(s.writeLock) { ShareProtocol.writeJson(s.output, obj) }
        } catch (_: Throwable) {
        }
    }

    private fun errorJson(id: String?, code: String, message: String): JSONObject {
        val o = JSONObject().put("type", "error").put("code", code).put("message", message)
        if (!id.isNullOrBlank()) o.put("id", id)
        return o
    }

    private fun currentVoice(): VoiceProfile? = graph.prefs.activeVoiceId?.let { graph.voiceStore.get(it) }

    private fun serverInfoJson(): JSONObject {
        val voice = currentVoice()
        val voiceUsable = voice != null && graph.voiceStore.hasAudio(voice)
        val voxUsable = voiceUsable && graph.packManager.hasVox() && VoxEngine.isRuntimeSupported() &&
            VoiceCompat.isUsableFor(VoiceCompat.ENGINE_VOXCPM, true, voice!!.durationMs, voice.promptText)
        val qwenUsable = voiceUsable && graph.packManager.hasQwen() &&
            VoiceCompat.isUsableFor(VoiceCompat.ENGINE_QWEN3, true, voice!!.durationMs, voice.promptText)
        val languages = ShareProtocol.languagesFor(voxUsable, qwenUsable)
        val preferred = EngineSelector.resolve(
            graph.prefs.synthEngine, voxUsable, qwenUsable,
            voice ?: VOICE_PLACEHOLDER, "你好"
        ).engineId
        return JSONObject()
            .put("name", "龙猫TTS")
            .put("version", com.longmao.tts.BuildConfig.VERSION_NAME)
            .put("voice", voice?.name ?: "")
            .put("voiceId", voice?.id ?: "")
            .put("engineId", preferred)
            .put("engine", ShareProtocol.engineLabel(preferred))
            .put("languages", JSONArray(languages))
            .put("pack", Plan.packFileName)
    }

    private fun discoveryLoop(ds: DatagramSocket) {
        val buf = ByteArray(256)
        while (running && !ds.isClosed) {
            try {
                val req = DatagramPacket(buf, buf.size)
                ds.receive(req)
                val text = String(req.data, req.offset, req.length, Charsets.UTF_8).trim()
                if (text != ShareProtocol.DISCOVERY_MAGIC) continue
                val info = serverInfoJson()
                val reply = JSONObject()
                    .put("type", "discovery")
                    .put("name", info.optString("name"))
                    .put("port", prefs.port)
                    .put("voice", info.optString("voice"))
                    .put("engine", info.optString("engine"))
                    .put("languages", info.optJSONArray("languages"))
                    .toString().toByteArray(Charsets.UTF_8)
                ds.send(DatagramPacket(reply, reply.size, req.address, req.port))
            } catch (_: SocketException) {
                break
            } catch (_: Throwable) {
                // 单个坏包忽略
            }
        }
    }

    companion object {
        private val VOICE_PLACEHOLDER = VoiceProfile(
            id = "share", name = "共享音色", promptText = "参考原文", gender = "不指定", style = "",
            language = "中文", durationMs = 5000, sampleRate = 24000, origFileName = "", createdAt = 0L, updatedAt = 0L
        )

        /** 本机可用于客户端连接的局域网 IPv4 地址（Wi-Fi / 热点 SoftAP）。 */
        fun localAddresses(): List<String> {
            val out = ArrayList<String>()
            try {
                val ifaces = Collections.list(NetworkInterface.getNetworkInterfaces())
                for (nif in ifaces) {
                    if (!nif.isUp || nif.isLoopback) continue
                    for (addr in Collections.list(nif.inetAddresses)) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            addr.hostAddress?.let { if (it !in out) out.add(it) }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            return out
        }

        /** 广播搜索局域网内的共享服务端（阻塞，需在 IO 线程调用）。 */
        fun discover(timeoutMs: Int = 1500): List<JSONObject> {
            val found = ArrayList<JSONObject>()
            var ds: DatagramSocket? = null
            try {
                ds = DatagramSocket()
                ds.broadcast = true
                ds.soTimeout = 250
                val magic = ShareProtocol.DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)
                val targets = ArrayList<InetAddress>()
                targets.add(InetAddress.getByName("255.255.255.255"))
                // 同时向本机所在网段的定向广播地址发一份，部分设备/热点会丢弃 255.255.255.255
                try {
                    for (nif in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                        if (!nif.isUp || nif.isLoopback) continue
                        for (ia in nif.interfaceAddresses ?: emptyList()) {
                            ia.broadcast?.let { b -> if (targets.none { it.hostAddress == b.hostAddress }) targets.add(b) }
                        }
                    }
                } catch (_: Throwable) {
                }
                for (t in targets) {
                    runCatching { ds.send(DatagramPacket(magic, magic.size, t, ShareProtocol.DISCOVERY_PORT)) }
                }
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(1024)
                while (System.currentTimeMillis() < deadline) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        ds.receive(pkt)
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    }
                    val text = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                    val obj = runCatching { JSONObject(text) }.getOrNull() ?: continue
                    if (obj.optString("type") != "discovery") continue
                    val ip = pkt.address.hostAddress ?: continue
                    if (found.none { it.optString("host") == ip && it.optInt("port") == obj.optInt("port") }) {
                        found.add(obj.put("host", ip))
                    }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { ds?.close() }
            }
            return found
        }
    }
}