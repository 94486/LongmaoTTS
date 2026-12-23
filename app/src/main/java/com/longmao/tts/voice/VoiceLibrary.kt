package com.longmao.tts.voice

import java.util.Locale

enum class VoiceFilter { ALL, READY, TODO }

/** 音色库的纯逻辑：搜索、筛选、排序、默认命名与录音范本，方便单测。 */
object VoiceLibrary {
    const val MAX_NAME_LENGTH = 24

    private val scripts = listOf(
        "今天的风很轻，阳光落在窗台上。我想把这一刻的声音，认真地说给你听。",
        "晚上好，欢迎收听今晚的节目。忙碌了一天，先坐下来，喝口水，慢慢聊。",
        "清晨的街道刚刚醒来，远处的天空泛着柔和的蓝。新的一天，就从这一句话开始吧。"
    )

    fun recordScripts(): List<String> = scripts

    fun recordScript(index: Int): String = scripts[((index % scripts.size) + scripts.size) % scripts.size]

    /** 多关键词空格分隔，全部命中才算匹配；范围覆盖名称、原文、风格、类型、语言与来源文件名。 */
    fun matchesQuery(voice: VoiceProfile, query: String): Boolean {
        val tokens = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return true
        val haystack = listOf(
            voice.name, voice.promptText, voice.style, voice.gender, voice.language, voice.origFileName
        ).joinToString("\n").lowercase(Locale.ROOT)
        return tokens.all { haystack.contains(it) }
    }

    fun organize(
        voices: List<VoiceProfile>,
        query: String,
        filter: VoiceFilter,
        activeId: String?,
        hasAudio: (VoiceProfile) -> Boolean,
        usable: (VoiceProfile) -> Boolean
    ): List<VoiceProfile> {
        val filtered = voices.filter { v ->
            if (!matchesQuery(v, query)) return@filter false
            val ready = hasAudio(v) && usable(v)
            when (filter) {
                VoiceFilter.ALL -> true
                VoiceFilter.READY -> ready
                VoiceFilter.TODO -> !ready
            }
        }
        return sortForDisplay(filtered, activeId)
    }

    /** 当前音色置顶，其次用户音色（最近修改靠前），示例音色放最后。 */
    fun sortForDisplay(voices: List<VoiceProfile>, activeId: String?): List<VoiceProfile> {
        return voices.sortedWith(
            compareBy<VoiceProfile> {
                when {
                    it.id == activeId -> 0
                    it.builtIn -> 2
                    else -> 1
                }
            }.thenByDescending { it.updatedAt }.thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    fun defaultNameFrom(origName: String?): String {
        val n = origName?.trim().orEmpty()
        if (n.isEmpty() || n == "录音") return "我的音色"
        val dot = n.lastIndexOf('.')
        val base = if (dot >= 0) n.substring(0, dot) else n
        return base.take(16).trim().ifEmpty { "我的音色" }
    }

    /** 重名时自动追加 2、3…，并保证总长度不超过 24 字。 */
    fun uniqueName(base: String, existingNames: Collection<String>, fallback: String = "我的音色"): String {
        val root = base.trim().ifEmpty { fallback }.take(MAX_NAME_LENGTH)
        val used = existingNames.map { it.trim() }.toHashSet()
        if (root !in used) return root
        var i = 2
        while (true) {
            val suffix = " $i"
            val candidate = root.take(MAX_NAME_LENGTH - suffix.length).trimEnd() + suffix
            if (candidate !in used) return candidate
            i++
        }
    }
}