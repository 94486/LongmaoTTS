package com.longmao.tts

import com.longmao.tts.voice.VoiceFilter
import com.longmao.tts.voice.VoiceLibrary
import com.longmao.tts.voice.VoiceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLibraryTest {

    private fun voice(
        id: String,
        name: String = id,
        prompt: String = "这是一段参考原文内容",
        style: String = "",
        gender: String = "不指定",
        language: String = "中文",
        orig: String = "录音",
        updatedAt: Long = 0L,
        builtIn: Boolean = false
    ) = VoiceProfile(
        id = id, name = name, promptText = prompt, gender = gender, style = style,
        language = language, durationMs = 4000, sampleRate = 24000, origFileName = orig,
        createdAt = updatedAt, updatedAt = updatedAt, builtIn = builtIn
    )

    @Test
    fun uniqueNameAppendsSuffixAndRespectsLengthLimit() {
        assertEquals("我的音色", VoiceLibrary.uniqueName("我的音色", emptyList()))
        assertEquals("我的音色 2", VoiceLibrary.uniqueName("我的音色", listOf("我的音色")))
        assertEquals("我的音色 3", VoiceLibrary.uniqueName("我的音色", listOf("我的音色", "我的音色 2")))
        val long = "一二三四五六七八九十一二三四五六七八九十一二三四"
        val name = VoiceLibrary.uniqueName(long, listOf(long.take(VoiceLibrary.MAX_NAME_LENGTH)))
        assertTrue(name.endsWith(" 2"))
        assertEquals(VoiceLibrary.MAX_NAME_LENGTH, name.length)
    }

    @Test
    fun defaultNameFromFileNameOrRecording() {
        assertEquals("我的音色", VoiceLibrary.defaultNameFrom("录音"))
        assertEquals("我的音色", VoiceLibrary.defaultNameFrom("  "))
        assertEquals("test_voice", VoiceLibrary.defaultNameFrom("test_voice.wav"))
        assertEquals("康康原声", VoiceLibrary.defaultNameFrom("康康原声.mp3"))
        assertEquals("我的音色", VoiceLibrary.defaultNameFrom(".mp3"))
    }

    @Test
    fun organizePinsActiveThenUserThenDemoAndSortsByUpdated() {
        val demo = voice("demo", name = "示例", builtIn = true, updatedAt = 900)
        val old = voice("old", updatedAt = 100)
        val new = voice("new", updatedAt = 200)
        val active = voice("active", updatedAt = 50)
        val out = VoiceLibrary.organize(
            listOf(demo, old, active, new), "", VoiceFilter.ALL, "active",
            hasAudio = { true }, usable = { true }
        )
        assertEquals(listOf("active", "new", "old", "demo"), out.map { it.id })
    }

    @Test
    fun organizeFiltersReadyAndTodoByUsability() {
        val ok = voice("ok", prompt = "完整原文")
        val noText = voice("noText", prompt = "")
        val voices = listOf(ok, noText)
        val ready = VoiceLibrary.organize(voices, "", VoiceFilter.READY, null, { true }, { it.promptText.isNotBlank() })
        assertEquals(listOf("ok"), ready.map { it.id })
        val todo = VoiceLibrary.organize(voices, "", VoiceFilter.TODO, null, { true }, { it.promptText.isNotBlank() })
        assertEquals(listOf("noText"), todo.map { it.id })
        val missingAudio = VoiceLibrary.organize(listOf(ok), "", VoiceFilter.TODO, null, { false }, { true })
        assertEquals(listOf("ok"), missingAudio.map { it.id })
    }

    @Test
    fun queryMatchesNamePromptStyleAndAllTokens() {
        val a = voice("a", name = "新闻主播", prompt = "早上好，欢迎收听新闻", style = "沉稳")
        val b = voice("b", name = "温柔女声", prompt = "晚安", style = "睡前")
        assertTrue(VoiceLibrary.matchesQuery(a, "新闻"))
        assertTrue(VoiceLibrary.matchesQuery(a, "沉稳 早上"))
        assertFalse(VoiceLibrary.matchesQuery(a, "睡前"))
        assertTrue(VoiceLibrary.matchesQuery(b, "女声 睡前"))
        assertTrue(VoiceLibrary.matchesQuery(a, "   "))
        val out = VoiceLibrary.organize(listOf(a, b), "睡前", VoiceFilter.ALL, null, { true }, { true })
        assertEquals(listOf("b"), out.map { it.id })
    }

    @Test
    fun recordScriptsAreReadyToUse() {
        val scripts = VoiceLibrary.recordScripts()
        assertEquals(3, scripts.size)
        assertTrue(scripts.all { it.length in 20..60 })
        assertEquals(scripts[0], VoiceLibrary.recordScript(3))
        assertEquals(scripts[2], VoiceLibrary.recordScript(-1))
    }
}