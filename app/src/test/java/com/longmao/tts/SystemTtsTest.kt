package com.longmao.tts

import com.longmao.tts.tts.SystemTts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemTtsTest {

    @Test
    fun languageTriplesExposeOnlyChineseAndEnglishWithoutQwen() {
        val voxOnly = SystemTts.languageTriples(false).toSet()
        assertTrue("cmn-CHN-" in voxOnly)
        assertTrue("zho-CHN-" in voxOnly)
        assertTrue("eng-USA-" in voxOnly)
        assertTrue("eng-GBR-" in voxOnly)
        // VoxCPM 1.5 仅支持中英，日/韩/德/法/意/葡/西/俄都只有 Qwen3 支持
        assertTrue("jpn-JPN-" !in voxOnly)
        assertTrue("kor-KOR-" !in voxOnly)
        assertTrue("deu-DEU-" !in voxOnly)
        assertTrue("ita-ITA-" !in voxOnly)

        val withQwen = SystemTts.languageTriples(true).toSet()
        assertTrue("ita-ITA-" in withQwen)
        assertTrue("jpn-JPN-" in withQwen)
        assertTrue("kor-KOR-" in withQwen)
        assertTrue("deu-DEU-" in withQwen)
    }

    @Test
    fun matchLanguageHandlesAliasesAndCountryPreference() {
        assertEquals("zh-CN", SystemTts.matchLanguage("zh", "CN", false)?.locale?.toLanguageTag())
        assertEquals("zh-CN", SystemTts.matchLanguage("cmn", "CN", false)?.locale?.toLanguageTag())
        assertEquals("zh-CN", SystemTts.matchLanguage("zho", null, false)?.locale?.toLanguageTag())
        assertEquals("en-US", SystemTts.matchLanguage("en", "US", false)?.locale?.toLanguageTag())
        assertEquals("en-GB", SystemTts.matchLanguage("eng", "GB", false)?.locale?.toLanguageTag())
        // VoxCPM 不支持日语/意大利语；Qwen3 支持
        assertNull(SystemTts.matchLanguage("ja", "JP", false))
        assertNotNull(SystemTts.matchLanguage("ja", "JP", true))
        assertNull(SystemTts.matchLanguage("it", "IT", false))
        assertNotNull(SystemTts.matchLanguage("it", "IT", true))
        assertNull(SystemTts.matchLanguage("xx", null, true))
        // TextToSpeechService 回调传入的是 ISO-3 语言/国家码
        assertEquals("zh-CN", SystemTts.matchLanguage("zho", "CHN", false)?.locale?.toLanguageTag())
        assertEquals("en-US", SystemTts.matchLanguage("eng", "USA", false)?.locale?.toLanguageTag())
        assertEquals("en-GB", SystemTts.matchLanguage("eng", "GBR", false)?.locale?.toLanguageTag())
    }

    @Test
    fun matchOrDefaultFallsBackToChineseWhenLanguageUnsupported() {
        val l = SystemTts.matchOrDefault("ja", "JP", false)
        assertNotNull(l)
        assertEquals("zh", l!!.locale.language)
    }

    @Test
    fun encodePcm16WritesLittleEndianAndClamps() {
        val samples = floatArrayOf(0f, 1f, -1f, 2f, -2f)
        val out = ByteArray(10)
        val written = SystemTts.encodePcm16(samples, 0, samples.size, out)
        assertEquals(10, written)
        assertArrayEquals(
            byteArrayOf(
                0x00, 0x00,
                0xFF.toByte(), 0x7F,
                0x00, 0x80.toByte(),
                0xFF.toByte(), 0x7F,
                0x00, 0x80.toByte()
            ),
            out
        )
    }

    @Test
    fun voiceLabelUsesEngineNames() {
        val zh = SystemTts.LANGUAGES.first()
        assertEquals("小美 · VoxCPM 1.5 · 中文（中国）", SystemTts.voiceLabel("小美", SystemTts.ENGINE_VOXCPM, zh))
        assertEquals("小美 · Qwen3-TTS · 中文（中国）", SystemTts.voiceLabel("小美", SystemTts.ENGINE_QWEN3, zh))
    }

    @Test
    fun uniqueVoiceLabelAddsSuffixOnlyOnConflict() {
        val used = HashSet<String>()
        val first = SystemTts.uniqueLabel("小美 · VoxCPM 1.5 · 中文（中国）", "ab12", used)
        val second = SystemTts.uniqueLabel("小美 · VoxCPM 1.5 · 中文（中国）", "cd34", used)
        val third = SystemTts.uniqueLabel("小美 · VoxCPM 1.5 · 中文（中国）", "cd34", used)
        assertEquals("小美 · VoxCPM 1.5 · 中文（中国）", first)
        assertEquals("小美 · VoxCPM 1.5 · 中文（中国） · cd34", second)
        assertEquals("小美 · VoxCPM 1.5 · 中文（中国） · cd34-2", third)
    }
}