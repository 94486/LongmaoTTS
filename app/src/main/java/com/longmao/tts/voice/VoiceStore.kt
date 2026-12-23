package com.longmao.tts.voice

import android.content.Context
import com.longmao.tts.core.AudioMath
import com.longmao.tts.core.WavIo
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 音色库：每个音色一个目录（ref.wav + meta.json），音频统一保存为 24kHz 单声道 16-bit WAV。 */
class VoiceStore(private val context: Context) {
    private val dir: File get() = File(context.filesDir, "voices")

    fun list(): List<VoiceProfile> {
        val root = dir
        if (!root.isDirectory) return emptyList()
        val out = ArrayList<VoiceProfile>()
        root.listFiles()?.forEach { d ->
            if (d.isDirectory) readMeta(d)?.let { out.add(it) }
        }
        out.sortWith(compareBy<VoiceProfile> { it.builtIn }.thenByDescending { it.updatedAt })
        return out
    }

    fun get(id: String): VoiceProfile? {
        if (!isSafeId(id)) return null
        return readMeta(File(dir, id))
    }

    fun audioFile(profile: VoiceProfile): File = audioFile(profile.id)

    fun audioFile(id: String): File = File(dir, "$id/ref.wav")

    fun hasAudio(profile: VoiceProfile): Boolean {
        val f = audioFile(profile)
        return f.isFile && f.length() > 44
    }

    fun create(
        name: String,
        promptText: String,
        gender: String,
        style: String,
        language: String,
        samples: FloatArray,
        sampleRate: Int,
        origFileName: String,
        id: String? = null,
        builtIn: Boolean = false,
        createdAt: Long = System.currentTimeMillis()
    ): VoiceProfile {
        val vid = id?.takeIf { isSafeId(it) } ?: UUID.randomUUID().toString()
        val d = File(dir, vid)
        d.mkdirs()
        WavIo.writeMono16(File(d, "ref.wav"), samples, sampleRate)
        val now = System.currentTimeMillis()
        val profile = VoiceProfile(
            id = vid,
            name = name.trim().ifEmpty { "未命名音色" },
            promptText = promptText.trim(),
            gender = gender.ifBlank { "不指定" },
            style = style.trim(),
            language = language.ifBlank { "中文" },
            durationMs = (samples.size.toLong() * 1000L / sampleRate.coerceAtLeast(1)).toInt(),
            sampleRate = sampleRate,
            origFileName = origFileName,
            createdAt = createdAt,
            updatedAt = now,
            builtIn = builtIn
        )
        writeMeta(d, profile)
        return profile
    }

    fun update(
        profile: VoiceProfile,
        newSamples: FloatArray? = null,
        sampleRate: Int = 24000,
        newOrigFileName: String? = null
    ): VoiceProfile {
        val d = File(dir, profile.id)
        d.mkdirs()
        var durationMs = profile.durationMs
        var sr = profile.sampleRate
        var orig = profile.origFileName
        if (newSamples != null) {
            WavIo.writeMono16(File(d, "ref.wav"), newSamples, sampleRate)
            durationMs = (newSamples.size.toLong() * 1000L / sampleRate.coerceAtLeast(1)).toInt()
            sr = sampleRate
            if (newOrigFileName != null) orig = newOrigFileName
        }
        val updated = profile.copy(
            name = profile.name.trim().ifEmpty { "未命名音色" },
            promptText = profile.promptText.trim(),
            gender = profile.gender.ifBlank { "不指定" },
            style = profile.style.trim(),
            language = profile.language.ifBlank { "中文" },
            durationMs = durationMs,
            sampleRate = sr,
            origFileName = orig,
            updatedAt = System.currentTimeMillis()
        )
        writeMeta(d, updated)
        return updated
    }

    fun delete(id: String) {
        if (!isSafeId(id)) return
        // 内置示例音色不允许删除（菜单与编辑页都应隐藏入口，这里做最终兜底）
        if (get(id)?.builtIn == true) return
        deleteRecursively(File(dir, id))
    }

    fun duplicate(id: String): VoiceProfile? {
        val src = get(id) ?: return null
        val wav = audioFile(src)
        if (!wav.isFile) return null
        val pcm = WavIo.read(wav)
        val frac = pcm.samples.copyOf()
        return create(
            name = src.name + " 副本",
            promptText = src.promptText,
            gender = src.gender,
            style = src.style,
            language = src.language,
            samples = frac,
            sampleRate = pcm.sampleRate,
            origFileName = src.origFileName,
            builtIn = false
        )
    }

    /**
     * 从离线包中导入示例音色（voices/demo/voice.json + ref.wav）。
     * 每个离线包版本只在首次导入时铺一次，用户删除后不会强行恢复。
     */
    fun provisionDemoIfNeeded(packRoot: File, packVersion: Int, seededVersion: Int, onSeeded: () -> Unit) {
        // 每个离线包版本只铺一次；即使示例音色之后丢失也不再复活（>= 兼容降级回旧包）
        if (seededVersion >= packVersion) return
        val demoDir = File(packRoot, "voices/demo")
        val wav = File(demoDir, "ref.wav")
        val meta = File(demoDir, "voice.json")
        if (!wav.isFile || !meta.isFile) {
            onSeeded()
            return
        }
        try {
            val o = JSONObject(meta.readText())
            val pcm = WavIo.read(wav)
            val samples = if (pcm.sampleRate == 24000) pcm.samples else AudioMath.resample(pcm.samples, pcm.sampleRate, 24000)
            // 覆盖旧的示例音色，但保留用户自建音色
            create(
                name = o.optString("name", "示例音色"),
                promptText = o.optString("promptText", ""),
                gender = o.optString("gender", "不指定"),
                style = o.optString("style", "示例"),
                language = o.optString("language", "中文"),
                samples = samples,
                sampleRate = 24000,
                origFileName = o.optString("origFileName", "示例音色.wav"),
                id = DEMO_ID,
                builtIn = true,
                createdAt = System.currentTimeMillis()
            )
        } catch (_: Exception) {
            // 示例音色损坏不影响主流程
        }
        onSeeded()
    }

    fun totalBytes(): Long {
        val root = dir
        if (!root.isDirectory) return 0
        var sum = 0L
        root.walkTopDown().forEach { if (it.isFile) sum += it.length() }
        return sum
    }

    private fun readMeta(d: File): VoiceProfile? {
        val f = File(d, "meta.json")
        if (!f.isFile) return null
        return try {
            VoiceProfile.fromJson(JSONObject(f.readText()))
        } catch (e: Exception) {
            null
        }
    }

    private fun writeMeta(d: File, profile: VoiceProfile) {
        File(d, "meta.json").writeText(profile.toJson().toString())
    }

    private fun isSafeId(id: String): Boolean =
        id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    private fun deleteRecursively(file: File) {
        if (!file.exists()) return
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursively(it) }
        file.delete()
    }

    companion object {
        const val DEMO_ID = "demo"
    }
}