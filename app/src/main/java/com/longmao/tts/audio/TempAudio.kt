package com.longmao.tts.audio

import android.content.Context
import com.longmao.tts.core.WavIo
import java.io.File
import java.util.UUID

/**
 * 录音 / 导入解码结果的临时落盘。
 * 大 FloatArray（最长 20 秒约 1.9 MB）不能放进 Fragment arguments 或 result Bundle，
 * 否则后台保存状态时可能超过 Binder 事务上限；统一写入 cacheDir 后只传文件路径。
 */
object TempAudio {
    private const val DIR_NAME = "pending_audio"
    private const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    fun write(context: Context, samples: FloatArray, sampleRate: Int): File {
        val dir = File(context.cacheDir, DIR_NAME).apply { mkdirs() }
        cleanupOld(dir)
        val f = File(dir, "voice_${UUID.randomUUID()}.wav")
        WavIo.writeMono16(f, samples, sampleRate)
        return f
    }

    private fun cleanupOld(dir: File) {
        val now = System.currentTimeMillis()
        try {
            dir.listFiles()?.forEach { f ->
                if (f.isFile && now - f.lastModified() > MAX_AGE_MS) f.delete()
            }
        } catch (_: Exception) {
        }
    }
}
