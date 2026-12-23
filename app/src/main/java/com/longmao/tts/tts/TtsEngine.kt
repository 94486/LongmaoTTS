package com.longmao.tts.tts

import android.content.Context
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsZipVoiceModelConfig
import java.io.File

class TtsException(message: String) : Exception(message)

/** ZipVoice-Distill (sherpa-onnx) 引擎封装：懒加载、线程数变更自动重载。 */
class TtsEngine(private val context: Context) {
    private var tts: OfflineTts? = null
    private var loadedKey: String? = null

    var modelSampleRate: Int = 0
        private set
    var lastLoadMs: Long = 0
        private set

    val loadedKeyOrNull: String?
        @Synchronized get() = loadedKey

    val isLoaded: Boolean
        @Synchronized get() = tts != null

    @Synchronized
    fun ensureLoaded(packRoot: File, threads: Int) {
        val key = keyOf(packRoot, threads)
        if (tts != null && loadedKey == key) return
        releaseLocked()
        val zipDir = File(packRoot, "models/zipvoice")
        val start = System.currentTimeMillis()
        val zipCfg = OfflineTtsZipVoiceModelConfig(
            File(zipDir, "tokens.txt").absolutePath,
            File(zipDir, "encoder.int8.onnx").absolutePath,
            File(zipDir, "decoder.int8.onnx").absolutePath,
            File(zipDir, "vocos_24khz.onnx").absolutePath,
            File(zipDir, "espeak-ng-data").absolutePath,
            File(zipDir, "lexicon.txt").absolutePath,
            0.1f,
            0.5f,
            0.1f,
            1.0f
        )
        val modelCfg = OfflineTtsModelConfig(
            OfflineTtsVitsModelConfig(),
            OfflineTtsMatchaModelConfig(),
            OfflineTtsKokoroModelConfig(),
            zipCfg,
            OfflineTtsKittenModelConfig(),
            OfflineTtsPocketModelConfig(),
            OfflineTtsSupertonicModelConfig(),
            threads.coerceIn(1, 8),
            false,
            "cpu"
        )
        val cfg = OfflineTtsConfig(modelCfg, "", "", 1, 0.2f)
        try {
            // 模型放在应用私有目录（非 assets），必须传 null 走 newFromFile 加载文件系统绝对路径；
            // 传 context.assets 会走 newFromAsset，无法打开文件系统路径。
            val assets: android.content.res.AssetManager? = null
            val t = OfflineTts(assets, cfg)
            if (t.sampleRate() <= 0) {
                try {
                    t.release()
                } catch (_: Throwable) {
                }
                throw TtsException("模型加载失败：采样率无效")
            }
            tts = t
            loadedKey = key
            modelSampleRate = t.sampleRate()
            lastLoadMs = System.currentTimeMillis() - start
        } catch (e: TtsException) {
            throw e
        } catch (e: Throwable) {
            throw TtsException("加载 ZipVoice 模型失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    @Synchronized
    fun synthesize(
        text: String,
        refSamples: FloatArray,
        refSampleRate: Int,
        refText: String,
        speed: Float,
        numSteps: Int = DEFAULT_STEPS
    ): GeneratedAudio {
        val t = synchronized(this) { tts } ?: throw TtsException("模型尚未加载")
        val gen = GenerationConfig(
            0.2f,
            speed,
            0,
            refSamples,
            refSampleRate,
            refText,
            numSteps,
            emptyMap<String, String>(),
            emptyArray<IntArray>(),
            emptyArray<Array<String>>()
        )
        val audio = try {
            t.generateWithConfig(text, gen)
        } catch (e: Throwable) {
            throw TtsException("合成失败：${e.message ?: e.javaClass.simpleName}")
        } ?: throw TtsException("合成失败：引擎没有返回音频")
        val samples = audio.samples
        if (samples.isEmpty()) throw TtsException("合成失败：返回了空音频")
        return audio
    }

    @Synchronized
    fun release() {
        releaseLocked()
    }

    private fun releaseLocked() {
        try {
            tts?.release()
        } catch (_: Throwable) {
        }
        tts = null
        loadedKey = null
        modelSampleRate = 0
    }

    companion object {
        /** sherpa-onnx GenerationConfig 的默认步数（ZipVoice-Distill 蒸馏模型适用）。 */
        const val DEFAULT_STEPS = 5

        fun keyOf(packRoot: File, threads: Int): String = "${packRoot.absolutePath}|$threads"
    }
}