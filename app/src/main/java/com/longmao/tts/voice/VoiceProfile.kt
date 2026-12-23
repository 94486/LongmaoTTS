package com.longmao.tts.voice

import org.json.JSONObject

data class VoiceProfile(
    val id: String,
    val name: String,
    val promptText: String,
    val gender: String,
    val style: String,
    val language: String,
    val durationMs: Int,
    val sampleRate: Int,
    val origFileName: String,
    val createdAt: Long,
    val updatedAt: Long,
    val builtIn: Boolean = false
) {
    val initial: String get() = name.trim().firstOrNull()?.toString() ?: "音"

    val metaLine: String
        get() {
            val sec = "%.1f 秒".format(durationMs / 1000f)
            val parts = ArrayList<String>()
            if (gender.isNotBlank() && gender != "不指定") parts.add(gender)
            if (language.isNotBlank()) parts.add(language)
            parts.add(sec)
            if (style.isNotBlank()) parts.add(style)
            return parts.joinToString(" · ")
        }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("promptText", promptText)
        .put("gender", gender)
        .put("style", style)
        .put("language", language)
        .put("durationMs", durationMs)
        .put("sampleRate", sampleRate)
        .put("origFileName", origFileName)
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)
        .put("builtIn", builtIn)

    companion object {
        fun fromJson(o: JSONObject): VoiceProfile = VoiceProfile(
            id = o.getString("id"),
            name = o.optString("name", "未命名音色"),
            promptText = o.optString("promptText", ""),
            gender = o.optString("gender", "不指定"),
            style = o.optString("style", ""),
            language = o.optString("language", "中文"),
            durationMs = o.optInt("durationMs", 0),
            sampleRate = o.optInt("sampleRate", 24000),
            origFileName = o.optString("origFileName", ""),
            createdAt = o.optLong("createdAt", 0L),
            updatedAt = o.optLong("updatedAt", 0L),
            builtIn = o.optBoolean("builtIn", false)
        )
    }
}