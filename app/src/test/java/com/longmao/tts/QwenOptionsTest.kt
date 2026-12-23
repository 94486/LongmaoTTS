package com.longmao.tts

import com.longmao.tts.tts.QwenOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QwenOptionsTest {

    @Test
    fun defaultOptionsAreOfficialValues() {
        val d = QwenOptions.DEFAULT
        assertEquals(-1L, d.seed)
        assertTrue(d.doSample)
        assertEquals(0.9f, d.temperature, 0f)
        assertEquals(50, d.topK)
        assertEquals(1.0f, d.topP, 0f)
        assertEquals(1.05f, d.repetitionPenalty, 0f)
        assertTrue(d.subTalkerDoSample)
        assertEquals(0.9f, d.subTalkerTemperature, 0f)
        assertEquals(50, d.subTalkerTopK)
        assertEquals(1.0f, d.subTalkerTopP, 0f)
        assertEquals(2048, d.maxNewTokens)
        assertTrue(d.isDefault)
        assertEquals(0, d.changedCount)
        assertEquals("默认", d.summaryLabel())
    }

    @Test
    fun encodeParseRoundTripKeepsEveryField() {
        val o = QwenOptions(
            seed = 123456789L,
            doSample = false,
            temperature = 0.6f,
            topK = 20,
            topP = 0.85f,
            repetitionPenalty = 1.2f,
            subTalkerDoSample = false,
            subTalkerTemperature = 0.7f,
            subTalkerTopK = 10,
            subTalkerTopP = 0.9f,
            maxNewTokens = 1024
        )
        val back = QwenOptions.parse(o.encode())
        assertEquals(o.seed, back.seed)
        assertEquals(o.doSample, back.doSample)
        assertEquals(o.temperature, back.temperature, 1e-6f)
        assertEquals(o.topK, back.topK)
        assertEquals(o.topP, back.topP, 1e-6f)
        assertEquals(o.repetitionPenalty, back.repetitionPenalty, 1e-6f)
        assertEquals(o.subTalkerDoSample, back.subTalkerDoSample)
        assertEquals(o.subTalkerTemperature, back.subTalkerTemperature, 1e-6f)
        assertEquals(o.subTalkerTopK, back.subTalkerTopK)
        assertEquals(o.subTalkerTopP, back.subTalkerTopP, 1e-6f)
        assertEquals(o.maxNewTokens, back.maxNewTokens)
        assertEquals(11, back.changedCount)
        assertEquals("已调整 11 项", back.summaryLabel())
        assertFalse(back.isDefault)
    }

    @Test
    fun parseFallsBackToDefaultForBrokenOrOutOfRangeJson() {
        assertEquals(QwenOptions.DEFAULT, QwenOptions.parse(null))
        assertEquals(QwenOptions.DEFAULT, QwenOptions.parse(""))
        assertEquals(QwenOptions.DEFAULT, QwenOptions.parse("{not-json"))
        assertEquals(QwenOptions.DEFAULT, QwenOptions.parse("""{"temperature":9.0}"""))
        assertEquals(QwenOptions.DEFAULT, QwenOptions.parse("""{"top_k":-3}"""))
        assertEquals(QwenOptions.DEFAULT, QwenOptions.parse("""{"max_new_tokens":0}"""))
        assertEquals(QwenOptions.DEFAULT, QwenOptions.parse("""{"seed":-5}"""))
        assertEquals(QwenOptions.DEFAULT, QwenOptions.parse("""{"top_p":1.5}"""))
        assertEquals(QwenOptions.DEFAULT, QwenOptions.parse("""{"repetition_penalty":0.0}"""))
    }

    @Test
    fun parseFillsMissingFieldsFromDefaults() {
        val p = QwenOptions.parse("""{"seed":42,"temperature":0.7}""")
        assertEquals(42L, p.seed)
        assertEquals(0.7f, p.temperature, 1e-6f)
        assertEquals(50, p.topK)
        assertEquals(2048, p.maxNewTokens)
        assertEquals(2, p.changedCount)
    }

    @Test
    fun fromFieldsParsesValidInput() {
        val o = QwenOptions.fromFields(
            seedText = " 7 ",
            doSample = true,
            temperatureText = "0.8",
            topKText = "40",
            topPText = "0.95",
            penaltyText = "1.1",
            subDoSample = false,
            subTemperatureText = "0.5",
            subTopKText = "30",
            subTopPText = "0.9",
            maxTokensText = "1024"
        )
        assertEquals(7L, o.seed)
        assertEquals(0.8f, o.temperature, 1e-6f)
        assertEquals(40, o.topK)
        assertEquals(0.95f, o.topP, 1e-6f)
        assertEquals(1.1f, o.repetitionPenalty, 1e-6f)
        assertFalse(o.subTalkerDoSample)
        assertEquals(0.5f, o.subTalkerTemperature, 1e-6f)
        assertEquals(30, o.subTalkerTopK)
        assertEquals(0.9f, o.subTalkerTopP, 1e-6f)
        assertEquals(1024, o.maxNewTokens)
    }

    @Test
    fun fromFieldsRejectsInvalidInputWithChineseMessages() {
        fun attempt(
            seed: String = "-1",
            temp: String = "0.9",
            topK: String = "50",
            topP: String = "1.0",
            penalty: String = "1.05",
            subTemp: String = "0.9",
            subTopK: String = "50",
            subTopP: String = "1.0",
            maxTokens: String = "2048"
        ): String {
            return try {
                QwenOptions.fromFields(seed, true, temp, topK, topP, penalty, true, subTemp, subTopK, subTopP, maxTokens)
                "OK"
            } catch (e: IllegalArgumentException) {
                e.message ?: ""
            }
        }
        assertTrue(attempt(seed = "abc").contains("随机种子"))
        assertTrue(attempt(seed = "-2").contains("随机种子"))
        assertTrue(attempt(temp = "3.0").contains("温度"))
        assertTrue(attempt(temp = "abc").contains("温度"))
        assertTrue(attempt(topK = "101").contains("top_k"))
        assertTrue(attempt(topP = "1.2").contains("top_p"))
        assertTrue(attempt(penalty = "0").contains("重复惩罚"))
        assertTrue(attempt(subTemp = "0").contains("Subtalker 温度"))
        assertTrue(attempt(subTopK = "-1").contains("Subtalker top_k"))
        assertTrue(attempt(subTopP = "-0.1").contains("Subtalker top_p"))
        assertTrue(attempt(maxTokens = "0").contains("最大生成 token"))
        assertTrue(attempt(maxTokens = "4097").contains("最大生成 token"))
        // 确认基准输入本身有效
        assertEquals("OK", attempt())
    }

    @Test
    fun validatedOrThrowRejectsBadCopy() {
        val bad = QwenOptions.DEFAULT.copy(maxNewTokens = 5000)
        val msg = try {
            bad.validatedOrThrow()
            "OK"
        } catch (e: IllegalArgumentException) {
            e.message ?: ""
        }
        assertTrue(msg.contains("最大生成 token"))
    }
}