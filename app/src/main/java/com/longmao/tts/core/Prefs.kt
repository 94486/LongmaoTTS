package com.longmao.tts.core

import android.content.Context
import com.longmao.tts.tts.QwenOptions
import com.longmao.tts.voice.VoiceCompat

/**
 * 应用全局偏好设置（SharedPreferences `longmao_prefs`）。
 *
 * 首次启动或从旧版本升级时会执行一次性迁移：清理旧线程配置，并把默认合成引擎切换为 VoxCPM。
 * 迁移只执行一次，之后用户在界面上的选择会被持久保留。
 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("longmao_prefs", Context.MODE_PRIVATE)

    init {
        // 旧版会把默认 4 自动写回 "threads"，无法区分用户是否手动选过；升级到拓扑自适应版本时清一次，
        // 让已有设备也默认启用「自动」，之后用户手动选择的 2/3/4/6 会照常保留。
        if (!sp.getBoolean("threads_auto_migrated", false)) {
            sp.edit().remove("threads").putBoolean("threads_auto_migrated", true).apply()
        }
        // v1.1.1 起默认主引擎由 Qwen3 改为 VoxCPM 1.5：旧版本会把默认值落盘成 "qwen3"，
        // 这里一次性重置为 VoxCPM，让已有安装也切到新默认；之后用户在合成页的选择照常保留。
        if (!sp.getBoolean("default_engine_vox_migrated", false)) {
            sp.edit()
                .putString("synth_engine", VoiceCompat.ENGINE_VOXCPM)
                .putBoolean("default_engine_vox_migrated", true)
                .apply()
        }
    }

    var activeVoiceId: String?
        get() = sp.getString("active_voice", null)
        set(v) {
            sp.edit().putString("active_voice", v).apply()
        }

    /** 旧版手动线程数；仅用于兼容旧设置，未设置时返回 null（使用 CPU 拓扑自动档）。 */
    val manualThreadCount: Int?
        get() = sp.getInt("threads", 0).takeIf { it > 0 }

    fun threadCount(default: Int): Int = manualThreadCount ?: default

    fun setThreadCount(n: Int) {
        sp.edit().putInt("threads", n).apply()
    }

    fun clearThreadCount() {
        sp.edit().remove("threads").apply()
    }

    /** 历史语速倍率：当前两个引擎都不支持语速调节，仅保留读写兼容，不再提供界面入口。 */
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

    /** 合成页当前选择：voxcpm（默认主引擎，VoxCPM 1.5）或 qwen3（Qwen3-TTS-0.6B）；旧版 cosyvoice 自动迁移为 voxcpm。 */
    var synthEngine: String
        get() = VoiceCompat.normalizeEngine(sp.getString("synth_engine", VoiceCompat.ENGINE_VOXCPM))
        set(v) {
            sp.edit().putString("synth_engine", VoiceCompat.normalizeEngine(v)).apply()
        }
    /** 当前选中的书籍 id（书架历史通过 filesDir/reader/library.json 管理）。 */
    var readerBookId: String
        get() = sp.getString("reader_book_id", "") ?: ""
        set(v) {
            sp.edit().putString("reader_book_id", v).apply()
        }

    /** 阅读页正文字号（sp），默认 17，范围 14–26。 */
    var readerFontSize: Int
        get() = sp.getInt("reader_font_size", 17).coerceIn(14, 26)
        set(v) {
            sp.edit().putInt("reader_font_size", v.coerceIn(14, 26)).apply()
        }

    /** 阅读器上次导入的书籍标题与进度（章节索引 + 章节内字符偏移）。 */
    var readerBookTitle: String
        get() = sp.getString("reader_book_title", "") ?: ""
        set(v) {
            sp.edit().putString("reader_book_title", v).apply()
        }

    var readerChapter: Int
        get() = sp.getInt("reader_chapter", 0)
        set(v) {
            sp.edit().putInt("reader_chapter", v.coerceAtLeast(0)).apply()
        }

    var readerOffset: Int
        get() = sp.getInt("reader_offset", 0)
        set(v) {
            sp.edit().putInt("reader_offset", v.coerceAtLeast(0)).apply()
        }

    fun saveReaderProgress(chapter: Int, offset: Int) {
        sp.edit()
            .putInt("reader_chapter", chapter.coerceAtLeast(0))
            .putInt("reader_offset", offset.coerceAtLeast(0))
            .apply()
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