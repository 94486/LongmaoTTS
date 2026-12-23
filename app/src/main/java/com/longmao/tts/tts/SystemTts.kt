package com.longmao.tts.tts

import java.util.Locale
import kotlin.math.roundToInt

/**
 * 系统 TTS 引擎（TextToSpeechService）用到的纯逻辑工具，便于单元测试：
 * 语种列表/匹配、系统语速换算、PCM16 编码、音色显示名去重。
 */
object SystemTts {
    data class VoiceLang(
        val locale: Locale,
        val triple: String,
        val label: String,
        val zipVoice: Boolean,
        val qwen3: Boolean
    )

    val LANGUAGES: List<VoiceLang> = listOf(
        VoiceLang(Locale.SIMPLIFIED_CHINESE, "cmn-CHN-", "中文（中国）", zipVoice = true, qwen3 = true),
        VoiceLang(Locale.US, "eng-USA-", "英语（美国）", zipVoice = true, qwen3 = true),
        VoiceLang(Locale.UK, "eng-GBR-", "英语（英国）", zipVoice = true, qwen3 = true),
        VoiceLang(Locale.JAPAN, "jpn-JPN-", "日语（日本）", zipVoice = false, qwen3 = true),
        VoiceLang(Locale.KOREA, "kor-KOR-", "韩语（韩国）", zipVoice = false, qwen3 = true),
        VoiceLang(Locale.GERMANY, "deu-DEU-", "德语（德国）", zipVoice = false, qwen3 = true),
        VoiceLang(Locale.FRANCE, "fra-FRA-", "法语（法国）", zipVoice = false, qwen3 = true),
        VoiceLang(Locale.ITALY, "ita-ITA-", "意大利语（意大利）", zipVoice = false, qwen3 = true),
        VoiceLang(Locale.forLanguageTag("pt-PT"), "por-PRT-", "葡萄牙语（葡萄牙）", zipVoice = false, qwen3 = true),
        VoiceLang(Locale.forLanguageTag("es-ES"), "spa-ESP-", "西班牙语（西班牙）", zipVoice = false, qwen3 = true),
        VoiceLang(Locale.forLanguageTag("ru-RU"), "rus-RUS-", "俄语（俄罗斯）", zipVoice = false, qwen3 = true)
    )

    const val ENGINE_ZIPVOICE = "zipvoice"
    const val ENGINE_QWEN3 = "qwen3"
    const val ENGINE_LABEL_ZIPVOICE = "极速档"
    const val ENGINE_LABEL_QWEN3 = "高质量档"
    const val MIN_SPEED = 0.7f
    const val MAX_SPEED = 1.3f

    /** 系统 onGetLanguage 返回的语种三元组列表；始终包含 cmn/zho 两种中文写法以兼容不同客户端。 */
    fun languageTriples(includeQwen: Boolean): Array<String> {
        val out = LinkedHashSet<String>()
        for (lang in LANGUAGES) {
            if (lang.zipVoice || (includeQwen && lang.qwen3)) out.add(lang.triple)
        }
        out.add("zho-CHN-")
        return out.toTypedArray()
    }

    fun includesQwen(engines: Collection<String>): Boolean = engines.any { it == ENGINE_QWEN3 }

    fun canonicalLanguage(language: String?): String? {
        val raw = language?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_') ?: return null
        if (raw.isEmpty() || raw == "und") return null
        return when (raw) {
            "zh", "zho", "chi", "cmn" -> "zh"
            "en", "eng" -> "en"
            "ja", "jpn" -> "ja"
            "ko", "kor" -> "ko"
            "de", "deu", "ger" -> "de"
            "fr", "fra", "fre" -> "fr"
            "it", "ita" -> "it"
            "pt", "por" -> "pt"
            "es", "spa" -> "es"
            "ru", "rus" -> "ru"
            else -> raw
        }
    }

    /** 系统 TTS 回调使用 ISO-3 国家码（CHN/USA/GBR…），统一成 Locale 的 ISO-2 国家码便于匹配。 */
    fun canonicalCountry(country: String?): String {
        val raw = country?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (raw.isEmpty()) return ""
        return when (raw) {
            "CHN", "156", "CN" -> "CN"
            "USA", "840", "US" -> "US"
            "GBR", "826", "UK", "GB" -> "GB"
            "JPN", "392", "JP" -> "JP"
            "KOR", "410", "KR" -> "KR"
            "DEU", "276", "GER", "DE" -> "DE"
            "FRA", "250", "FRE", "FR" -> "FR"
            "ITA", "380", "IT" -> "IT"
            "PRT", "620", "PT" -> "PT"
            "ESP", "724", "ES" -> "ES"
            "RUS", "643", "RU" -> "RU"
            else -> raw
        }
    }

    /** 按语言/国家匹配引擎可提供的语种；没有任何匹配时返回 null。 */
    fun matchLanguage(language: String?, country: String?, includeQwen: Boolean): VoiceLang? {
        val canon = canonicalLanguage(language) ?: return null
        val candidates = LANGUAGES.filter {
            (it.zipVoice || (includeQwen && it.qwen3)) && it.locale.language == canon
        }
        if (candidates.isEmpty()) return null
        val c = canonicalCountry(country)
        if (c.isNotEmpty()) {
            candidates.firstOrNull { it.locale.country.equals(c, ignoreCase = true) }?.let { return it }
        }
        return candidates.first()
    }

    /** 请求语种为空或不受支持时：优先系统默认语言，其次中文，最后第一个可用语种。 */
    fun matchOrDefault(language: String?, country: String?, includeQwen: Boolean): VoiceLang? {
        matchLanguage(language, country, includeQwen)?.let { return it }
        val sys = Locale.getDefault()
        matchLanguage(sys.language, sys.country, includeQwen)?.let { return it }
        return matchLanguage("zh", "CN", includeQwen)
            ?: LANGUAGES.firstOrNull { it.zipVoice || (includeQwen && it.qwen3) }
    }

    /** 系统语速（100 = 正常）换算成 ZipVoice 的 0.7–1.3× 语速。 */
    fun speechRateFactor(systemRate: Int): Float {
        if (systemRate <= 0) return 1.0f
        return (systemRate / 100f).coerceIn(MIN_SPEED, MAX_SPEED)
    }

    /**
     * 把 Float PCM 转成 16-bit 小端 PCM 字节，写入 out[outOffset..]。
     * 返回写入的字节数（count * 2）；注意 out 必须有足够空间。
     */
    fun encodePcm16(samples: FloatArray, offset: Int, count: Int, out: ByteArray, outOffset: Int = 0): Int {
        var o = outOffset
        val end = offset + count
        var i = offset
        while (i < end) {
            val clamped = samples[i].coerceIn(-1f, 1f)
            val value = when {
                clamped >= 1f -> 32767
                clamped <= -1f -> -32768
                else -> (clamped * 32767f).roundToInt().coerceIn(-32768, 32767)
            }
            out[o++] = (value and 0xFF).toByte()
            out[o++] = ((value shr 8) and 0xFF).toByte()
            i++
        }
        return (o - outOffset)
    }

    fun voiceLabel(profileName: String, engineId: String, lang: VoiceLang): String {
        val engine = if (engineId == ENGINE_QWEN3) ENGINE_LABEL_QWEN3 else ENGINE_LABEL_ZIPVOICE
        return "$profileName · $engine · ${lang.label}"
    }

    /** 音色重名时追加短 ID/序号，保证系统音色列表里的名称唯一。 */
    fun uniqueLabel(base: String, suffix: String, used: MutableSet<String>): String {
        if (used.add(base)) return base
        var candidate = "$base · $suffix"
        var n = 2
        while (!used.add(candidate)) {
            candidate = "$base · $suffix-$n"
            n++
        }
        return candidate
    }
}