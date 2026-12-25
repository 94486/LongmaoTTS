package com.longmao.tts.share

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList

/** 共享服务设置（A 设备）：开关、端口、配对码、已配对客户端 token。 */
class SharePrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("longmao_share", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(value) { sp.edit().putBoolean("enabled", value).apply() }

    var port: Int
        get() = sp.getInt("port", ShareProtocol.DEFAULT_PORT).let { if (it in 1024..65535) it else ShareProtocol.DEFAULT_PORT }
        set(value) { sp.edit().putInt("port", value.coerceIn(1024, 65535)).apply() }

    /** 6 位数字配对码；首次访问时自动生成。 */
    val pairCode: String
        get() = sp.getString("pair_code", null) ?: ShareAuth.newPairCode().also {
            sp.edit().putString("pair_code", it).apply()
        }

    val clientToken: String?
        get() = sp.getString("client_token", null)

    var clientName: String?
        get() = sp.getString("client_name", null)
        set(value) { sp.edit().putString("client_name", value).apply() }

    var lastClientAt: Long
        get() = sp.getLong("last_client_at", 0L)
        set(value) { sp.edit().putLong("last_client_at", value).apply() }

    /** 重置配对码并踢掉已配对客户端。 */
    fun rotatePairCode(): String {
        val code = ShareAuth.newPairCode()
        sp.edit().putString("pair_code", code).remove("client_token").remove("client_name").apply()
        return code
    }

    fun issueToken(name: String?, token: String) {
        sp.edit().putString("client_token", token).putString("client_name", name).putLong("last_client_at", System.currentTimeMillis()).apply()
    }

    fun clearClient() {
        sp.edit().remove("client_token").remove("client_name").apply()
    }
}

data class ShareStatus(
    val running: Boolean = false,
    val port: Int = ShareProtocol.DEFAULT_PORT,
    val addresses: List<String> = emptyList(),
    val pairCode: String = "",
    val clientConnected: Boolean = false,
    val clientPaired: Boolean = false,
    val clientName: String? = null,
    val serving: Boolean = false,
    val activeVoiceName: String? = null,
    val activeEngineLabel: String? = null,
    val lastError: String? = null
)

/** 共享服务状态变更通知（UI 卡片、前台服务通知）。回调可能在任意线程触发。 */
object ShareBus {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    fun notifyChanged() {
        for (l in listeners) {
            runCatching { l() }
        }
    }
}