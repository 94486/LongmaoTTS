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
    fun languageTriplesIncludeChineseAliasAndQwenLanguagesOnlyWhenAsked() {
        val zipOnly = SystemTts.languageTriples(false).toSet()
        assertTrue("cmn-CHN-" in zipOnly)
        assertTrue("zho-CHN-" in zipOnly)
        assertTrue("eng-USA-" in zipOnly)
        assertTrue("jpn-JPN-" !in zipOnly)

        val withQwen = SystemTts.languageTriples(true).toSet()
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
        assertNull(SystemTts.matchLanguage("ja", "JP", false))
        assertNotNull(SystemTts.matchLanguage("ja", "JP", true))
        assertNull(SystemTts.matchLanguage("xx", null, true))
        // TextToSpeechService 回调传入的是 ISO-3 语言/国家码
        assertEquals("zh-CN", SystemTts.matchLanguage("zho", "CHN", false)?.locale?.toLanguageTag())
        assertEquals("en-US", SystemTts.matchLanguage("eng", "USA", false)?.locale?.toLanguageTag())
        assertEquals("en-GB", SystemTts.matchLanguage("eng", "GBR", false)?.locale?.toLanguageTag())
    }

    @Test
    fun speechRateFactorMapsSystemPercentAndClamps() {
        assertEquals(1.0f, SystemTts.speechRateFactor(100), 0.0001f)
        assertEquals(0.7f, SystemTts.speechRateFactor(10), 0.0001f)
        assertEquals(0.7f, SystemTts.speechRateFactor(70), 0.0001f)
        assertEquals(1.3f, SystemTts.speechRateFactor(130), 0.0001f)
        assertEquals(1.3f, SystemTts.speechRateFactor(400), 0.0001f)
        assertEquals(1.0f, SystemTts.speechRateFactor(0), 0.0001f)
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
    fun uniqueVoiceLabelAddsSuffixOnlyOnConflict() {
        val used = HashSet<String>()
        val first = SystemTts.uniqueLabel("小美 · 极速档 · 中文（中国）", "ab12", used)
        val second = SystemTts.uniqueLabel("小美 · 极速档 · 中文（中国）", "cd34", used)
        val third = SystemTts.uniqueLabel("小美 · 极速档 · 中文（中国）", "cd34", used)
        assertEquals("小美 · 极速档 · 中文（中国）", first)
        assertEquals("小美 · 极速档 · 中文（中国） · cd34", second)
        assertEquals("小美 · 极速档 · 中文（中国） · cd34-2", third)
    }
}