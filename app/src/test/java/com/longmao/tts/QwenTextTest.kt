package com.longmao.tts

import com.longmao.tts.tts.QwenText
import org.junit.Assert.assertEquals
import org.junit.Test

class QwenTextTest {

    @Test
    fun detectsDominantScript() {
        assertEquals(1, QwenText.scriptClass("今天天气不错"))
        assertEquals(1, QwenText.scriptClass("你好，欢迎使用龙猫TTS"))
        assertEquals(2, QwenText.scriptClass("Hello there, nice day"))
        assertEquals(2, QwenText.scriptClass("你好 hello"))
        assertEquals(0, QwenText.scriptClass("你好ab"))
        assertEquals(0, QwenText.scriptClass("2026-12-21 !!"))
    }

    @Test
    fun keepsTranscriptForSameLanguage() {
        assertEquals("今天天气不错", QwenText.transcriptFor("今天天气不错", "我们出去走走吧"))
        assertEquals("Hello world", QwenText.transcriptFor("Hello world", "Another English sentence."))
    }

    @Test
    fun dropsTranscriptForCrossLanguage() {
        assertEquals("", QwenText.transcriptFor("你好，欢迎使用龙猫TTS", "Good morning everyone."))
        assertEquals("", QwenText.transcriptFor("Hello world", "今天下午三点开会"))
    }

    @Test
    fun blankReferenceGivesEmptyTranscript() {
        assertEquals("", QwenText.transcriptFor("   ", "任意文本"))
        assertEquals("", QwenText.transcriptFor("", "任意文本"))
    }

    @Test
    fun mixedTargetKeepsTranscript() {
        assertEquals("今天天气不错", QwenText.transcriptFor("今天天气不错", "打开 Wi-Fi 看一下"))
    }

    @Test
    fun languageForTarget() {
        assertEquals("chinese", QwenText.languageFor("今天天气不错"))
        assertEquals("english", QwenText.languageFor("Good morning, everyone."))
        assertEquals("auto", QwenText.languageFor("2026-12-21 !!"))
        assertEquals("chinese", QwenText.languageFor("2026 年 12 月"))
    }

    @Test
    fun detectsKanaHangulCyrillicBeforeHanAndLatin() {
        assertEquals("japanese", QwenText.detectByScript("こんにちは、世界"))
        assertEquals("japanese", QwenText.detectByScript("今日はいい天気ですね"))
        assertEquals("korean", QwenText.detectByScript("안녕하세요"))
        assertEquals("russian", QwenText.detectByScript("Привет, мир"))
        assertEquals("chinese", QwenText.detectByScript("你好，世界"))
        assertEquals("english", QwenText.detectByScript("Hello world"))
        assertEquals(null, QwenText.detectByScript("2026-12-21 !!"))
    }

    @Test
    fun normalizesBcp47AndAliases() {
        assertEquals("chinese", QwenText.normalizeLanguage("zh-CN"))
        assertEquals("english", QwenText.normalizeLanguage("en_US"))
        assertEquals("japanese", QwenText.normalizeLanguage("ja-JP"))
        assertEquals("korean", QwenText.normalizeLanguage("ko"))
        assertEquals("german", QwenText.normalizeLanguage("de-DE"))
        assertEquals("french", QwenText.normalizeLanguage("fr"))
        assertEquals("spanish", QwenText.normalizeLanguage("es-ES"))
        assertEquals("italian", QwenText.normalizeLanguage("it"))
        assertEquals("portuguese", QwenText.normalizeLanguage("pt-BR"))
        assertEquals("russian", QwenText.normalizeLanguage("ru-RU"))
        assertEquals("chinese", QwenText.normalizeLanguage("chinese"))
        assertEquals("auto", QwenText.normalizeLanguage("auto"))
        assertEquals(null, QwenText.normalizeLanguage("xx-YY"))
        assertEquals(null, QwenText.normalizeLanguage("   "))
        assertEquals(null, QwenText.normalizeLanguage(null))
    }

    @Test
    fun explicitLanguageDecidesTranscriptAcrossUnknownScripts() {
        // 德语参考 + 中文目标：书写系统无法区分时用系统识别出的语种，明确不同语种时清空原文
        assertEquals("", QwenText.transcriptFor("Guten Morgen", "今天天气不错", "german", "chinese"))
        // 同为拉丁字母但系统判定为同一语种：保留原文
        assertEquals("Guten Morgen", QwenText.transcriptFor("Guten Morgen", "Schönen Tag", "german", "german"))
        // 目标语种为 auto 时兜底书写系统判断
        assertEquals("", QwenText.transcriptFor("今天天气不错", "Good morning", "chinese", "auto"))
        // 系统识别失败（null）时退回书写系统判断
        assertEquals("Привет", QwenText.transcriptFor("Привет", "Привет, как дела", null, null))
        assertEquals("", QwenText.transcriptFor("Привет", "Hello there", null, null))
    }

    @Test
    fun explicitRefLanguageAutoFallsBackToScript() {
        assertEquals("", QwenText.transcriptFor("你好，欢迎使用龙猫TTS", "Good morning everyone.", "auto", "english"))
        assertEquals("你好，欢迎使用龙猫TTS", QwenText.transcriptFor("你好，欢迎使用龙猫TTS", "我们出去走走吧", "auto", "chinese"))
    }
}