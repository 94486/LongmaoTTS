package com.longmao.tts.core

import android.content.Context
import com.longmao.tts.tts.QwenOptions

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("longmao_prefs", Context.MODE_PRIVATE)

    var activeVoiceId: String?
        get() = sp.getString("active_voice", null)
        set(v) {
            sp.edit().putString("active_voice", v).apply()
        }

    fun threadCount(default: Int): Int {
        val v = sp.getInt("threads", 0)
        return if (v <= 0) default else v
    }

    fun setThreadCount(n: Int) {
        sp.edit().putInt("threads", n).apply()
    }

    fun clearThreadCount() {
        sp.edit().remove("threads").apply()
    }

    var speed: Float
        get() = sp.getFloat("speed", 1.0f)
        set(v) {
            sp.edit().putFloat("speed", v).apply()
        }

    var lastText: String
        get() = sp.getString("last_text", "") ?: ""
        set(v) {
            sp.edit().putString("last_text", v).apply()
        }

    var demoSeededPackVersion: Int
        get() = sp.getInt("demo_pack_version", -1)
        set(v) {
            sp.edit().putInt("demo_pack_version", v).apply()
        }

    /** 合成页当前选择：zipvoice（极速档）或 qwen3（高质量档）。 */
    var synthEngine: String
        get() = sp.getString("synth_engine", "zipvoice") ?: "zipvoice"
        set(v) {
            sp.edit().putString("synth_engine", v).apply()
        }

    /** Qwen3 高级推理参数（seed、采样、最大生成长度）；默认值不落盘，损坏的 JSON 自动回落默认。 */
    var qwenOptions: QwenOptions
        get() = QwenOptions.parse(sp.getString(QwenOptions.KEY_JSON, null))
        set(v) {
            val edit = sp.edit()
            if (v.isDefault) edit.remove(QwenOptions.KEY_JSON) else edit.putString(QwenOptions.KEY_JSON, v.encode())
            edit.apply()
        }
}