package com.longmao.tts.tts

import android.content.Context
import android.os.Build
import android.util.Log
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import androidx.annotation.RequiresApi

/**
 * Qwen3 语种自动识别：优先使用系统 TextClassifier（本地语言识别），置信度 >= 0.9 才采用；
 * 不可用或置信度不足时由调用方回退到 QwenText.detectByScript。
 */
class QwenLanguageDetector(context: Context) {
    private val appContext = context.applicationContext
    private val classifier by lazy {
        runCatching {
            appContext.getSystemService(TextClassificationManager::class.java)?.textClassifier
        }.onFailure { Log.w(TAG, "TextClassifier unavailable: ${it.message}") }.getOrNull()
    }

    fun detect(text: String): String? {
        // TextClassifier.detectLanguage / TextLanguage 均为 API 29 新增；旧系统直接交给书写系统兜底
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return detectApi29(text)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun detectApi29(text: String): String? {
        val sample = text.trim().take(512)
        if (sample.isEmpty()) return null
        val classifier = classifier ?: return null
        return try {
            val result = classifier.detectLanguage(TextLanguage.Request.Builder(sample).build())
            if (result.localeHypothesisCount <= 0) return null
            val locale = result.getLocale(0)
            val score = result.getConfidenceScore(locale)
            if (score < MIN_CONFIDENCE) return null
            val mapped = QwenText.normalizeLanguage(locale.toLanguageTag())
            Log.i(TAG, "detected='${locale.toLanguageTag()}' confidence=${"%.2f".format(score)} -> ${mapped ?: "unsupported"}")
            mapped
        } catch (e: Throwable) {
            Log.w(TAG, "language detection failed: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    companion object {
        private const val TAG = "LongmaoLang"
        private const val MIN_CONFIDENCE = 0.9f
    }
}