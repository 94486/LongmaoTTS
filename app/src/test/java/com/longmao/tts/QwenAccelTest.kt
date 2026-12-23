package com.longmao.tts

import com.longmao.tts.tts.QwenAccel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class QwenAccelTest {

    @Test
    fun parsesHtpVersionsFromFileNamesSortedAndDeduplicated() {
        val names = listOf(
            "libggml-htp-v73.so",
            "libggml-htp-v68.so",
            "libggml-htp-v81.so",
            "libggml-htp-v73.so",
            "libggml-htp-v73-extra.so",
            "libggml-htp-73.so",
            "libqwen3_jni.so",
            "README.txt"
        )
        assertEquals(listOf(68, 73, 81), QwenAccel.htpVersions(names))
    }

    @Test
    fun parsesHtpVersionsFromFiles() {
        val dir = File(System.getProperty("java.io.tmpdir"), "longmao-accel-test-${System.nanoTime()}")
        dir.mkdirs()
        try {
            File(dir, "libggml-htp-v75.so").writeText("")
            File(dir, "libggml-htp-v69.so").writeText("")
            File(dir, "libggml-htp-v75.so").writeText("")
            File(dir, "libqwen3_jni.so").writeText("")
            assertEquals(listOf(69, 75), QwenAccel.htpVersionsIn(dir.listFiles()!!.asIterable()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun emptyNamesGiveEmptyVersions() {
        assertTrue(QwenAccel.htpVersions(emptyList()).isEmpty())
        assertTrue(QwenAccel.htpVersions(listOf("libggml-htp.so", "libggml-htp-v.so", "libggml-htp-vabc.so")).isEmpty())
    }

    @Test
    fun platformSummaryContainsKeyFields() {
        val s = QwenAccel.platformSummary(35, "TestBrand", "TestDevice", "TestModel", "TestSoC", "qcom")
        assertTrue(s.contains("sdk=35"))
        assertTrue(s.contains("soc=TestSoC"))
        assertTrue(s.contains("model=TestModel"))
        assertTrue(s.contains("hw=qcom"))
    }
}