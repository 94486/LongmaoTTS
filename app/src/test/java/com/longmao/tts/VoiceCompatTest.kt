package com.longmao.tts

import com.longmao.tts.voice.EngineStatus
import com.longmao.tts.voice.VoiceCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCompatTest {

    @Test
    fun voxReadyRequiresAudioDurationAndText() {
        assertEquals(EngineStatus.Status.READY, VoiceCompat.voxStatus(true, 4000, "今天天气不错"))
        assertEquals(EngineStatus.Status.NEED_TEXT, VoiceCompat.voxStatus(true, 4000, "   "))
        assertEquals(EngineStatus.Status.AUDIO_TOO_SHORT, VoiceCompat.voxStatus(true, 800, "今天天气不错"))
        assertEquals(EngineStatus.Status.NO_AUDIO, VoiceCompat.voxStatus(false, 0, "今天天气不错"))
    }

    @Test
    fun qwenOnlyRequiresAudio() {
        assertEquals(EngineStatus.Status.READY, VoiceCompat.qwenStatus(true, 4000))
        assertEquals(EngineStatus.Status.READY, VoiceCompat.qwenStatus(true, 1200))
        assertEquals(EngineStatus.Status.AUDIO_TOO_SHORT, VoiceCompat.qwenStatus(true, 800))
        assertEquals(EngineStatus.Status.NO_AUDIO, VoiceCompat.qwenStatus(false, 0))
    }

    @Test
    fun badgeTextMatchesStatus() {
        assertEquals("可用", VoiceCompat.badgeTextFor(VoiceCompat.ENGINE_VOXCPM, true, 4000, "参考原文"))
        assertEquals("待补原文", VoiceCompat.badgeTextFor(VoiceCompat.ENGINE_VOXCPM, true, 4000, ""))
        assertEquals("音频太短", VoiceCompat.badgeTextFor(VoiceCompat.ENGINE_VOXCPM, true, 600, "参考原文"))
        assertEquals("缺音频", VoiceCompat.badgeTextFor(VoiceCompat.ENGINE_VOXCPM, false, 0, "参考原文"))
        // 同一段无原文音频：VoxCPM 不可用，Qwen3 可用
        assertFalse(VoiceCompat.isUsableFor(VoiceCompat.ENGINE_VOXCPM, true, 4000, ""))
        assertTrue(VoiceCompat.isUsableAny(true, 4000, ""))
        assertTrue(VoiceCompat.isUsableFor(VoiceCompat.ENGINE_QWEN3, true, 4000, ""))
        assertEquals("可用 · 免原文", VoiceCompat.badgeTextFor(VoiceCompat.ENGINE_QWEN3, true, 4000, ""))
        assertEquals("可用", VoiceCompat.badgeTextFor(VoiceCompat.ENGINE_QWEN3, true, 4000, "原文"))
        assertEquals("待补原文", VoiceCompat.badgeTextFor(VoiceCompat.ENGINE_VOXCPM, true, 4000, ""))
    }

    @Test
    fun checkListsVoxAndQwenStatuses() {
        val list = VoiceCompat.check(true, 4200, "今天天气不错")
        assertEquals(2, list.size)
        assertEquals(VoiceCompat.ENGINE_VOXCPM, list[0].engineId)
        assertEquals("VoxCPM 1.5", list[0].engineName)
        assertEquals(EngineStatus.Status.READY, list[0].status)
        assertEquals(VoiceCompat.ENGINE_QWEN3, list[1].engineId)
        assertEquals(EngineStatus.Status.READY, list[1].status)
        assertTrue(list[1].detail.contains("就绪"))

        // 没有原文时：VoxCPM 需补原文，Qwen3 已经可用
        val noText = VoiceCompat.check(true, 4200, "  ")
        assertEquals(EngineStatus.Status.NEED_TEXT, noText[0].status)
        assertEquals(EngineStatus.Status.READY, noText[1].status)
        assertTrue(noText[1].detail.contains("原文选填"))

        // 音频太短：两个引擎都不可用
        val short = VoiceCompat.check(true, 900, "原文")
        assertEquals(EngineStatus.Status.AUDIO_TOO_SHORT, short[0].status)
        assertEquals(EngineStatus.Status.AUDIO_TOO_SHORT, short[1].status)

        // 可用但时长不足 3 秒：仍 READY，文案提示建议 3–10 秒
        val brief = VoiceCompat.check(true, 2000, "原文")
        assertEquals(EngineStatus.Status.READY, brief[0].status)
        assertEquals(EngineStatus.Status.READY, brief[1].status)
        assertTrue(brief[0].detail.contains("3–10 秒"))
        assertTrue(brief[1].detail.contains("3–10 秒"))
        // 达到建议时长后不再提示偏短
        val okLong = VoiceCompat.check(true, 4000, "原文")
        assertFalse(okLong[0].detail.contains("偏短"))
        assertFalse(okLong[1].detail.contains("偏短"))
    }

    @Test
    fun installedPackDecidesUsable() {
        // 完整包（两个引擎都有）：无原文音色可用（走 Qwen）
        assertTrue(VoiceCompat.isUsableForInstalled(true, true, true, 4000, ""))
        // 仅 VoxCPM：无原文不可用，有原文可用
        assertFalse(VoiceCompat.isUsableForInstalled(true, false, true, 4000, ""))
        assertTrue(VoiceCompat.isUsableForInstalled(true, false, true, 4000, "原文"))
        // 仅 Qwen3：无原文也可用
        assertTrue(VoiceCompat.isUsableForInstalled(false, true, true, 4000, ""))
        assertFalse(VoiceCompat.isUsableForInstalled(false, true, true, 800, "原文"))
        // 还没装包：按通用规则
        assertTrue(VoiceCompat.isUsableForInstalled(false, false, true, 4000, ""))
    }
}