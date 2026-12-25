package com.longmao.tts

import com.longmao.tts.voice.EngineSelector
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineSelectorTest {

    private fun voice(prompt: String, durationMs: Int = 5000, name: String = "测试音色") = VoiceProfile(
        id = "v1",
        name = name,
        promptText = prompt,
        gender = "",
        style = "",
        language = "中文",
        durationMs = durationMs,
        sampleRate = 24000,
        origFileName = "ref.wav",
        createdAt = 0L,
        updatedAt = 0L
    )

    @Test
    fun normalize_defaultsToVoxCpm() {
        assertEquals(VoiceCompat.ENGINE_VOXCPM, EngineSelector.DEFAULT_ENGINE)
        assertEquals(VoiceCompat.ENGINE_VOXCPM, EngineSelector.normalize(null))
        assertEquals(VoiceCompat.ENGINE_VOXCPM, EngineSelector.normalize(""))
        assertEquals(VoiceCompat.ENGINE_VOXCPM, EngineSelector.normalize("unknown"))
        assertEquals(VoiceCompat.ENGINE_VOXCPM, EngineSelector.normalize("cosyvoice"))
        assertEquals(VoiceCompat.ENGINE_VOXCPM, EngineSelector.normalize("voxcpm"))
        assertEquals(VoiceCompat.ENGINE_QWEN3, EngineSelector.normalize("qwen3"))
    }

    @Test
    fun voxTextSupport_chineseEnglishPunctAccepted() {
        assertTrue(EngineSelector.isVoxTextSupported("傍晚的风从窗边吹进来，42 度——Hello, world! “引号”（全角）…"))
        assertTrue(EngineSelector.isVoxTextSupported(""))
        assertTrue(EngineSelector.isVoxTextSupported("1234 !?、。"))
        assertTrue(EngineSelector.isVoxTextSupported("Café naïve résumé"))
    }

    @Test
    fun voxTextSupport_otherScriptsRejected() {
        assertFalse(EngineSelector.isVoxTextSupported("こんにちは世界"))
        assertFalse(EngineSelector.isVoxTextSupported("カタカナ"))
        assertFalse(EngineSelector.isVoxTextSupported("안녕하세요"))
        assertFalse(EngineSelector.isVoxTextSupported("Привет мир"))
        assertFalse(EngineSelector.isVoxTextSupported("Γειά σου"))
        assertFalse(EngineSelector.isVoxTextSupported("مرحبا"))
        assertFalse(EngineSelector.isVoxTextSupported("中文里混了 한글"))
    }

    @Test
    fun resolve_preferredVoxWithUsableVoiceAndChinese_staysVox() {
        val c = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_VOXCPM,
            voxReady = true,
            qwenReady = true,
            voice = voice("我也准备了，但是我忘记拿了"),
            text = "傍晚的风从窗边吹进来。"
        )
        assertEquals(VoiceCompat.ENGINE_VOXCPM, c.engineId)
        assertNull(c.fallbackReason)
        assertFalse(c.fellBack)
    }

    @Test
    fun resolve_voxVoiceMissingPrompt_fallsBackToQwen() {
        val c = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_VOXCPM,
            voxReady = true,
            qwenReady = true,
            voice = voice(""),
            text = "你好世界"
        )
        assertEquals(VoiceCompat.ENGINE_QWEN3, c.engineId)
        assertTrue(c.fellBack)
        assertNotNull(c.fallbackReason)
        assertTrue(c.fallbackReason!!.contains("参考原文"))
    }

    @Test
    fun resolve_voxTextUnsupported_fallsBackToQwen() {
        val c = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_VOXCPM,
            voxReady = true,
            qwenReady = true,
            voice = voice("こんにちは"),
            text = "こんにちは、世界"
        )
        assertEquals(VoiceCompat.ENGINE_QWEN3, c.engineId)
        assertTrue(c.fellBack)
        assertTrue(c.fallbackReason!!.contains("中英文以外"))
    }

    @Test
    fun resolve_voxPackMissing_fallsBackToQwen() {
        val c = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_VOXCPM,
            voxReady = false,
            qwenReady = true,
            voice = voice("原文"),
            text = "你好"
        )
        assertEquals(VoiceCompat.ENGINE_QWEN3, c.engineId)
        assertTrue(c.fellBack)
        assertTrue(c.fallbackReason!!.contains("VoxCPM"))
    }

    @Test
    fun resolve_nothingAvailable_keepsPreferredWithoutFallback() {
        val c = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_VOXCPM,
            voxReady = false,
            qwenReady = false,
            voice = voice(""),
            text = "你好"
        )
        assertEquals(VoiceCompat.ENGINE_VOXCPM, c.engineId)
        assertFalse(c.fellBack)

        val noPrompt = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_VOXCPM,
            voxReady = true,
            qwenReady = false,
            voice = voice(""),
            text = "你好"
        )
        assertEquals(VoiceCompat.ENGINE_VOXCPM, noPrompt.engineId)
        assertFalse(noPrompt.fellBack)
    }

    @Test
    fun resolve_preferredQwen_keptWhenReady() {
        val c = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_QWEN3,
            voxReady = true,
            qwenReady = true,
            voice = voice("原文"),
            text = "你好"
        )
        assertEquals(VoiceCompat.ENGINE_QWEN3, c.engineId)
        assertNull(c.fallbackReason)
    }

    @Test
    fun resolve_preferredQwenMissing_fallsBackToVox() {
        val c = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_QWEN3,
            voxReady = true,
            qwenReady = false,
            voice = voice("原文"),
            text = "你好"
        )
        assertEquals(VoiceCompat.ENGINE_VOXCPM, c.engineId)
        assertTrue(c.fellBack)
        assertTrue(c.fallbackReason!!.contains("Qwen3"))
    }

    @Test
    fun resolve_shortVoice_bothEnginesUnusable_keepsPreferred() {
        val c = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_VOXCPM,
            voxReady = true,
            qwenReady = true,
            voice = voice("原文", durationMs = 800),
            text = "你好"
        )
        assertEquals(VoiceCompat.ENGINE_VOXCPM, c.engineId)
        assertFalse(c.fellBack)
        // 两个引擎都要求 ≥1.2 秒参考音频，此时不回退、由调用方提示「音频不足 1.2 秒」
        assertTrue(
            EngineSelector.voxUnavailableReason(true, voice("原文", durationMs = 800), "你好")!!
                .contains("1.2 秒")
        )
    }

    @Test
    fun resolve_nullVoice_checksPackAndTextOnly() {
        val ok = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_VOXCPM,
            voxReady = true,
            qwenReady = true,
            voice = null,
            text = "你好"
        )
        assertEquals(VoiceCompat.ENGINE_VOXCPM, ok.engineId)
        val jp = EngineSelector.resolve(
            preferred = VoiceCompat.ENGINE_VOXCPM,
            voxReady = true,
            qwenReady = true,
            voice = null,
            text = "おはよう"
        )
        assertEquals(VoiceCompat.ENGINE_QWEN3, jp.engineId)
        assertTrue(jp.fellBack)
    }
}