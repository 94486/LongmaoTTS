package com.longmao.tts.tts

import org.json.JSONObject

/**
 * Qwen3-TTS 高级推理参数，默认值即官方推荐设置。
 *
 * seed = -1 表示每次随机。这些参数只作用于 Qwen3-TTS-0.6B，不影响 VoxCPM 1.5。
 */
data class QwenOptions(
    val seed: Long = -1L,
    val doSample: Boolean = true,
    val temperature: Float = 0.9f,
    val topK: Int = 50,
    val topP: Float = 1.0f,
    val repetitionPenalty: Float = 1.05f,
    val subTalkerDoSample: Boolean = true,
    val subTalkerTemperature: Float = 0.9f,
    val subTalkerTopK: Int = 50,
    val subTalkerTopP: Float = 1.0f,
    val maxNewTokens: Int = 2048
) {
    val isDefault: Boolean get() = this == DEFAULT

    val changedCount: Int
        get() = listOf(
            seed != DEFAULT.seed,
            doSample != DEFAULT.doSample,
            temperature != DEFAULT.temperature,
            topK != DEFAULT.topK,
            topP != DEFAULT.topP,
            repetitionPenalty != DEFAULT.repetitionPenalty,
            subTalkerDoSample != DEFAULT.subTalkerDoSample,
            subTalkerTemperature != DEFAULT.subTalkerTemperature,
            subTalkerTopK != DEFAULT.subTalkerTopK,
            subTalkerTopP != DEFAULT.subTalkerTopP,
            maxNewTokens != DEFAULT.maxNewTokens
        ).count { it }

    fun summaryLabel(): String = if (changedCount == 0) "默认" else "已调整 $changedCount 项"

    fun encode(): String = JSONObject()
        .put("seed", seed)
        .put("do_sample", doSample)
        .put("temperature", temperature.toDouble())
        .put("top_k", topK)
        .put("top_p", topP.toDouble())
        .put("repetition_penalty", repetitionPenalty.toDouble())
        .put("subtalker_do_sample", subTalkerDoSample)
        .put("subtalker_temperature", subTalkerTemperature.toDouble())
        .put("subtalker_top_k", subTalkerTopK)
        .put("subtalker_top_p", subTalkerTopP.toDouble())
        .put("max_new_tokens", maxNewTokens)
        .toString()

    fun validatedOrThrow(): QwenOptions {
        require(seed >= -1L) { "随机种子需为 -1 或非负整数" }
        require(temperature in TEMP_MIN..TEMP_MAX) { "Talker 温度范围 $TEMP_MIN–$TEMP_MAX" }
        require(topK in TOP_K_MIN..TOP_K_MAX) { "Talker top_k 范围 $TOP_K_MIN–$TOP_K_MAX" }
        require(topP in 0f..1f) { "Talker top_p 范围 0–1" }
        require(repetitionPenalty in PENALTY_MIN..PENALTY_MAX) { "重复惩罚范围 $PENALTY_MIN–$PENALTY_MAX" }
        require(subTalkerTemperature in TEMP_MIN..TEMP_MAX) { "Subtalker 温度范围 $TEMP_MIN–$TEMP_MAX" }
        require(subTalkerTopK in TOP_K_MIN..TOP_K_MAX) { "Subtalker top_k 范围 $TOP_K_MIN–$TOP_K_MAX" }
        require(subTalkerTopP in 0f..1f) { "Subtalker top_p 范围 0–1" }
        require(maxNewTokens in MIN_NEW_TOKENS..MAX_NEW_TOKENS) { "最大生成 token 数范围 $MIN_NEW_TOKENS–$MAX_NEW_TOKENS" }
        return this
    }

    companion object {
        const val TEMP_MIN = 0.01f
        const val TEMP_MAX = 2.0f
        const val TOP_K_MIN = 0
        const val TOP_K_MAX = 100
        const val PENALTY_MIN = 0.01f
        const val PENALTY_MAX = 2.0f
        const val MIN_NEW_TOKENS = 1
        const val MAX_NEW_TOKENS = 4096
        const val KEY_JSON = "qwen_options_json"

        val DEFAULT = QwenOptions()

        /** 从持久化的 JSON 读取；任何字段缺失或越界都整份回落到默认值，避免坏配置影响合成。 */
        fun parse(raw: String?): QwenOptions {
            if (raw.isNullOrBlank()) return DEFAULT
            return runCatching {
                val o = JSONObject(raw)
                QwenOptions(
                    seed = o.optLong("seed", DEFAULT.seed),
                    doSample = o.optBoolean("do_sample", DEFAULT.doSample),
                    temperature = o.optDouble("temperature", DEFAULT.temperature.toDouble()).toFloat(),
                    topK = o.optInt("top_k", DEFAULT.topK),
                    topP = o.optDouble("top_p", DEFAULT.topP.toDouble()).toFloat(),
                    repetitionPenalty = o.optDouble("repetition_penalty", DEFAULT.repetitionPenalty.toDouble()).toFloat(),
                    subTalkerDoSample = o.optBoolean("subtalker_do_sample", DEFAULT.subTalkerDoSample),
                    subTalkerTemperature = o.optDouble("subtalker_temperature", DEFAULT.subTalkerTemperature.toDouble()).toFloat(),
                    subTalkerTopK = o.optInt("subtalker_top_k", DEFAULT.subTalkerTopK),
                    subTalkerTopP = o.optDouble("subtalker_top_p", DEFAULT.subTalkerTopP.toDouble()).toFloat(),
                    maxNewTokens = o.optInt("max_new_tokens", DEFAULT.maxNewTokens)
                ).validatedOrThrow()
            }.getOrDefault(DEFAULT)
        }

        fun parseSeed(text: String): Long {
            val v = text.trim().toLongOrNull() ?: throw IllegalArgumentException("随机种子需为整数（-1 表示随机）")
            require(v >= -1L) { "随机种子需为 -1 或非负整数" }
            return v
        }

        fun parseFloatField(text: String, label: String, min: Float, max: Float): Float {
            val v = text.trim().toFloatOrNull() ?: throw IllegalArgumentException("${label}需为数字")
            require(v.isFinite() && v in min..max) { "$label 范围 $min–$max" }
            return v
        }

        fun parseIntField(text: String, label: String, min: Int, max: Int): Int {
            val v = text.trim().toIntOrNull() ?: throw IllegalArgumentException("${label}需为整数")
            require(v in min..max) { "$label 范围 $min–$max" }
            return v
        }

        /** 供高级设置面板把输入框文本转换成合法参数；失败时抛出带中文提示的 IllegalArgumentException。 */
        fun fromFields(
            seedText: String,
            doSample: Boolean,
            temperatureText: String,
            topKText: String,
            topPText: String,
            penaltyText: String,
            subDoSample: Boolean,
            subTemperatureText: String,
            subTopKText: String,
            subTopPText: String,
            maxTokensText: String
        ): QwenOptions = QwenOptions(
            seed = parseSeed(seedText),
            doSample = doSample,
            temperature = parseFloatField(temperatureText, "Talker 温度", TEMP_MIN, TEMP_MAX),
            topK = parseIntField(topKText, "Talker top_k", TOP_K_MIN, TOP_K_MAX),
            topP = parseFloatField(topPText, "Talker top_p", 0f, 1f),
            repetitionPenalty = parseFloatField(penaltyText, "重复惩罚", PENALTY_MIN, PENALTY_MAX),
            subTalkerDoSample = subDoSample,
            subTalkerTemperature = parseFloatField(subTemperatureText, "Subtalker 温度", TEMP_MIN, TEMP_MAX),
            subTalkerTopK = parseIntField(subTopKText, "Subtalker top_k", TOP_K_MIN, TOP_K_MAX),
            subTalkerTopP = parseFloatField(subTopPText, "Subtalker top_p", 0f, 1f),
            maxNewTokens = parseIntField(maxTokensText, "最大生成 token 数", MIN_NEW_TOKENS, MAX_NEW_TOKENS)
        ).validatedOrThrow()
    }
}