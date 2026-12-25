package com.longmao.tts.client

import android.content.Context
import android.os.Build
import com.longmao.tts.share.ShareClient
import com.longmao.tts.share.ShareProtocol
import org.json.JSONArray
import org.json.JSONObject

/** 客户端本地设置与上次连接信息（B 设备）。 */
class ClientPrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("longmao_client", Context.MODE_PRIVATE)

    var host: String
        get() = sp.getString("host", "").orEmpty()
        set(value) { sp.edit().putString("host", value.trim()).apply() }

    var port: Int
        get() = sp.getInt("port", ShareProtocol.DEFAULT_PORT).let { if (it in 1024..65535) it else ShareProtocol.DEFAULT_PORT }
        set(value) { sp.edit().putInt("port", value.coerceIn(1024, 65535)).apply() }

    val token: String?
        get() = sp.getString("token", null)

    val clientName: String
        get() = sp.getString("client_name", null) ?: (Build.MODEL?.takeIf { it.isNotBlank() } ?: "安卓设备").also {
            sp.edit().putString("client_name", it).apply()
        }

    var lastText: String
        get() = sp.getString("last_text", "").orEmpty()
        set(value) { sp.edit().putString("last_text", value).apply() }

    var lastBookId: String?
        get() = sp.getString("last_book_id", null)
        set(value) { sp.edit().putString("last_book_id", value).apply() }

    fun saveSession(host: String, port: Int, token: String?, info: ShareClient.ServerInfo) {
        val langs = JSONArray()
        for (l in info.languages) langs.put(l)
        val server = JSONObject()
            .put("name", info.name)
            .put("version", info.version)
            .put("voice", info.voice)
            .put("voiceId", info.voiceId)
            .put("engineId", info.engineId)
            .put("engineLabel", info.engineLabel)
            .put("languages", langs)
            .put("port", port)
        sp.edit()
            .putString("host", host.trim())
            .putInt("port", port.coerceIn(1024, 65535))
            .apply { if (!token.isNullOrBlank()) putString("token", token) }
            .putString("server_info", server.toString())
            .putLong("connected_at", System.currentTimeMillis())
            .apply()
    }

    fun loadServerInfo(): ShareClient.ServerInfo? {
        val raw = sp.getString("server_info", null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val langs = ArrayList<String>()
            val arr = o.optJSONArray("languages")
            if (arr != null) for (i in 0 until arr.length()) langs.add(arr.optString(i))
            ShareClient.ServerInfo(
                name = o.optString("name", "龙猫TTS"),
                version = o.optString("version", ""),
                voice = o.optString("voice", ""),
                voiceId = o.optString("voiceId", ""),
                engineId = o.optString("engineId", "voxcpm"),
                engineLabel = o.optString("engineLabel", "VoxCPM 1.5"),
                languages = langs,
                port = o.optInt("port", ShareProtocol.DEFAULT_PORT)
            )
        }.getOrNull()
    }

    fun clearSessionToken() {
        sp.edit().remove("token").apply()
    }
}