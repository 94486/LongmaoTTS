package com.longmao.tts.client

import android.content.Context
import com.longmao.tts.share.ShareClient
import com.longmao.tts.share.ShareProtocol
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 客户端全局连接与请求协调器：
 * - 整个客户端进程共用一条到服务端的 TCP 连接（服务端同一时间只接受一台设备，避免自己把自己顶掉）；
 * - 所有合成请求共用一把非阻塞锁：已有朗读/系统 TTS 在合成时，第二个请求立即收到 BUSY，不排队。
 */
object ClientSession {
    private val connectLock = Any()
    private val synthLock = ReentrantLock()
    // 刚取消的请求可能还在等连接读回 cancelled 帧并占着 synthLock；仅对这种“取消收尾”短暂等待，避免停止后立刻重播/切章被误判 BUSY
    private val cancelPending = AtomicBoolean(false)
    private val cancelWaiterClaim = AtomicBoolean(false)

    @Volatile var client: ShareClient? = null
        private set
    @Volatile var info: ShareClient.ServerInfo? = null
        private set
    @Volatile var lastError: String? = null
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    private fun changed() {
        for (l in listeners) runCatching { l() }
    }

    val isConnected: Boolean
        get() = client?.isConnected == true && info != null

    fun connect(
        context: Context,
        host: String,
        port: Int,
        code: String?,
        timeoutMs: Int = 4000
    ): ShareClient.ConnectResult {
        val app = context.applicationContext
        val prefs = ClientPrefs(app)
        val res = synchronized(connectLock) {
            val prefsNow = ClientPrefs(app)
            val existing = client
            if (code.isNullOrBlank() && existing?.isConnected == true && info != null &&
                prefsNow.host == host.trim() && prefsNow.port == port.coerceIn(1024, 65535)
            ) {
                return@synchronized ShareClient.ConnectResult(true, token = prefsNow.token, info = info)
            }
            val fresh = ShareClient()
            val r = fresh.connect(host, port, prefs.clientName, code, prefs.token, timeoutMs)
            if (r.ok && r.info != null) {
                val old = client
                client = fresh
                info = r.info
                lastError = null
                prefs.saveSession(host, port, r.token, r.info)
                runCatching { old?.close() }
            } else {
                fresh.close()
                lastError = r.message ?: "连接失败"
            }
            r
        }
        changed()
        return res
    }

    /** 若当前无连接则用上次保存的地址 + token 自动连接（需在 IO 线程调用）。 */
    fun ensureConnected(context: Context, timeoutMs: Int = 4000): Boolean {
        val app = context.applicationContext
        if (isConnected) return true
        val prefs = ClientPrefs(app)
        val host = prefs.host
        if (host.isBlank()) {
            lastError = "尚未配置服务端地址，请到「连接」页填写"
            changed()
            return false
        }
        val res = connect(app, host, prefs.port, null, timeoutMs)
        return res.ok
    }

    fun disconnect() {
        synchronized(connectLock) {
            val old = client
            client = null
            info = null
            runCatching { old?.close() }
        }
        changed()
    }

    /**
     * 通过共享连接发起一次合成，同步阻塞到 end。
     * 若本机已有另一个合成请求占用，立即抛 BUSY（不排队）。
     */
    fun synth(context: Context, text: String, listener: ShareClient.Listener): ShareClient.SynthEnd {
        if (!ensureConnected(context)) {
            throw ShareClient.ShareException("NOT_CONNECTED", lastError ?: "尚未连接服务端，请到「连接」页连接")
        }
        var acquired = false
        var cancelTimedOut = false
        if (cancelPending.get() && cancelWaiterClaim.compareAndSet(false, true)) {
            try {
                acquired = synthLock.tryLock(CANCEL_WAIT_MS, TimeUnit.MILLISECONDS)
                cancelTimedOut = !acquired
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                cancelWaiterClaim.set(false)
            }
        } else {
            acquired = synthLock.tryLock()
        }
        if (!acquired) {
            val msg = if (cancelTimedOut) "上一段朗读正在停止，请稍后再试" else "本机正在朗读，请稍后再试"
            throw ShareClient.ShareException(ShareProtocol.ERR_BUSY, msg)
        }
        cancelPending.set(false)
        try {
            val c = client ?: throw ShareClient.ShareException("NOT_CONNECTED", "尚未连接服务端")
            try {
                return c.synth(text, listener)
            } catch (e: ShareClient.ShareException) {
                if (e.code == "CLOSED" || e.code == "NOT_CONNECTED") {
                    // 服务端断开/重启：清掉坏连接，下次调用自动重连
                    disconnect()
                }
                throw e
            }
        } finally {
            synthLock.unlock()
        }
    }

    /** 取消当前合成（可从任意线程调用）；连接保持，后续请求可继续复用。 */
    fun cancel() {
        if (synthLock.isLocked) cancelPending.set(true)
        client?.cancel()
    }

    // VoxCPM 取消在原生 64 字块边界生效，单块最长约 4~5 秒；等待覆盖这一块收尾即可避免停止后立刻重播误报 BUSY
    private const val CANCEL_WAIT_MS = 6000L
}