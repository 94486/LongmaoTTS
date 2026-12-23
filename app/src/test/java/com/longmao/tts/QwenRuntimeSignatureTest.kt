package com.longmao.tts

import com.longmao.tts.tts.QwenEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class QwenRuntimeSignatureTest {

    @Test
    fun missingOrEmptyRuntimeReturnsEmptySignature() {
        val root = Files.createTempDirectory("qwen-sig").toFile()
        try {
            assertEquals("", QwenEngine.runtimeSignature(java.io.File(root, "missing")))
            assertTrue(QwenEngine.runtimeSignature(root).isEmpty())
            // 非 .so 文件不参与指纹
            java.io.File(root, "README.txt").writeText("hello")
            assertTrue(QwenEngine.runtimeSignature(root).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun signatureDependsOnRelativePathAndContent() {
        val root = Files.createTempDirectory("qwen-sig").toFile()
        try {
            val dir = java.io.File(root, "cpu").apply { mkdirs() }
            val lib = java.io.File(dir, "libqwen3_jni.so")
            lib.writeBytes(byteArrayOf(1, 2, 3, 4))
            val sig1 = QwenEngine.runtimeSignature(root)
            assertEquals(64, sig1.length)
            assertEquals(sig1, QwenEngine.runtimeSignature(root))

            // 内容变化 → 指纹变化
            lib.writeBytes(byteArrayOf(1, 2, 3, 5))
            val sig2 = QwenEngine.runtimeSignature(root)
            assertNotEquals(sig1, sig2)

            // 相对路径变化（同名文件放到 accelerated/）→ 指纹变化
            val accel = java.io.File(root, "accelerated").apply { mkdirs() }
            java.io.File(accel, "libqwen3_jni.so").writeBytes(byteArrayOf(1, 2, 3, 5))
            assertNotEquals(sig2, QwenEngine.runtimeSignature(root))
        } finally {
            root.deleteRecursively()
        }
    }
}
