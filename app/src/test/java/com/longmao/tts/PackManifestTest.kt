package com.longmao.tts

import com.longmao.tts.pack.PackException
import com.longmao.tts.pack.PackManifestParser
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackManifestTest {

    private val sha = "a".repeat(64)

    /** 当前版本统一包（v8）：VoxCPM 1.5 + Qwen3-TTS-0.6B。 */
    private fun fullJson(
        withAccel: Boolean = true,
        withVox: Boolean = true,
        withQwen: Boolean = true,
        packType: String? = "full",
        engines: List<String>? = null
    ): String {
        val files = JSONArray()
        val paths = ArrayList<String>()
        if (withVox) paths.addAll(PackManifestParser.REQUIRED_VOX_FILES)
        if (withQwen) {
            paths.addAll(PackManifestParser.REQUIRED_QWEN_FILES)
            if (withAccel) paths.add(PackManifestParser.QWEN_SNAPDRAGON_ACCEL)
            paths.add("licenses/ggml-LICENSE.txt")
        }
        paths.add("voices/demo/voice.json")
        for (p in paths) files.put(JSONObject().put("path", p).put("size", 100).put("sha256", sha))
        val eng = JSONArray()
        for (e in engines ?: buildList {
            if (withVox) add("voxcpm")
            if (withQwen) add("qwen3")
        }) eng.put(e)
        val o = JSONObject()
            .put("format", 1)
            .put("packId", "longmao-tts-offline")
            .put("plan", "snapdragon")
            .put("version", 8)
            .put("versionName", "3.2.0")
            .put("minAppVersionCode", 21)
            .put("displayName", "龙猫TTS 完整离线包 · 骁龙方案")
            .put("engines", eng)
            .put("files", files)
        if (packType != null) o.put("packType", packType)
        return o.toString()
    }

    @Test
    fun parsesUnifiedPack() {
        val m = PackManifestParser.parse(fullJson())
        assertEquals(PackManifestParser.PACK_TYPE_FULL, m.packType)
        assertEquals("snapdragon", m.plan)
        assertEquals(8, m.version)
        assertTrue(m.hasVox)
        assertTrue(m.hasQwen)
        assertTrue(m.isFull)
        assertEquals(PackManifestParser.REQUIRED_FILES.size + 2, m.files.size)
        assertTrue(m.toJson().contains("\"packType\":\"full\""))
    }

    @Test
    fun roundTripJsonKeepsFields() {
        val m = PackManifestParser.parse(fullJson())
        val again = PackManifestParser.parse(m.toJson())
        assertEquals(m.plan, again.plan)
        assertEquals(m.files, again.files)
        assertEquals(m.totalBytes, again.totalBytes)
        assertEquals(m.packType, again.packType)
        assertEquals(m.engines, again.engines)
    }

    @Test
    fun qwenCodecUsesF32() {
        assertEquals("qwen-tokenizer-12hz-F32.gguf", PackManifestParser.QWEN_CODEC_NAME)
        assertTrue(PackManifestParser.REQUIRED_FILES.contains("models/qwen3/qwen-tokenizer-12hz-F32.gguf"))
        assertFalse(PackManifestParser.REQUIRED_FILES.any { it.contains("tokenizer") && it.contains("Q4_K_M.gguf") })
    }

    @Test
    fun voxRequiredFilesMatchVoiceBagLayout() {
        val req = PackManifestParser.REQUIRED_FILES
        // 官方权重与默认音色（voxcpm15-official-v1）
        assertTrue(req.contains("models/voxcpm/official/q8-vae-f16.gguf"))
        assertTrue(req.contains("models/voxcpm/official/prompt.f32"))
        assertTrue(req.contains("models/voxcpm/official/prompt_text.txt"))
        // 声码器与 HTP 图（voxcpm15-basic-v1 / voxcpm15-htp-v1）
        assertTrue(req.contains("models/voxcpm/basic/decoder.bin"))
        assertTrue(req.contains("models/voxcpm/basic/audio.cl"))
        assertTrue(req.contains("models/voxcpm/htp/velocity.onnx"))
        assertTrue(req.contains("models/voxcpm/htp/time.f32"))
        assertTrue(req.contains("models/voxcpm/htp/dt.f32"))
        // 运行时（voxcpm15-runtime-v8）与 QNN 运行库（voxcpm15-runtime-v4）
        assertTrue(req.contains("runtime/voxcpm/libvox_cpu_features.so"))
        assertTrue(req.contains("runtime/voxcpm/libvoicebox_voxcpm15.so"))
        assertTrue(req.contains("runtime/voxcpm/int8mm/libvoicebox_voxcpm15.so"))
        assertTrue(req.contains("runtime/voxcpm/provider-probe.onnx"))
        assertTrue(req.contains("runtime/voxcpm/assets/steps/9.f32"))
        assertTrue(req.contains("runtime/voxcpm/assets/steps/11.f32"))
        assertTrue(req.none { it == "runtime/voxcpm/assets/steps/10.f32" })
        assertTrue(req.contains("runtime/voxcpm/qnn/libonnxruntime-qnn.so"))
        assertTrue(req.contains("runtime/voxcpm/qnn/libQnnHtpV75Stub.so"))
        assertTrue(req.contains("runtime/voxcpm/qnn/libQnnHtpV75Skel.so"))
        assertTrue(req.all { PackManifestParser.isSafeEntryPath(it) })
    }

    @Test(expected = PackException::class)
    fun voxMissingWeightRejected() {
        val o = JSONObject(fullJson())
        val files = o.getJSONArray("files")
        val kept = JSONArray()
        for (i in 0 until files.length()) {
            val f = files.getJSONObject(i)
            if (f.getString("path") != "models/voxcpm/official/q8-vae-f16.gguf") kept.put(f)
        }
        o.put("files", kept)
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun missingVoxEngineRejected() {
        PackManifestParser.parse(fullJson(engines = listOf("qwen3")))
    }

    @Test(expected = PackException::class)
    fun missingQwenEngineRejected() {
        PackManifestParser.parse(fullJson(engines = listOf("voxcpm")))
    }

    @Test(expected = PackException::class)
    fun legacyCosyPackEnginesRejected() {
        PackManifestParser.parse(fullJson(engines = listOf("cosyvoice", "qwen3")))
    }

    @Test(expected = PackException::class)
    fun missingVoxFilesRejected() {
        PackManifestParser.parse(fullJson(withVox = false))
    }

    @Test(expected = PackException::class)
    fun missingQwenFilesRejected() {
        PackManifestParser.parse(fullJson(withQwen = false))
    }

    @Test(expected = PackException::class)
    fun q4KMCodecQwenPackRejected() {
        val o = JSONObject(fullJson())
        val files = o.getJSONArray("files")
        for (i in 0 until files.length()) {
            val f = files.getJSONObject(i)
            if (f.getString("path") == "models/qwen3/${PackManifestParser.QWEN_CODEC_NAME}") {
                f.put("path", "models/qwen3/qwen-tokenizer-12hz-Q4_K_M.gguf")
            }
        }
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun snapdragonWithoutAcceleratedRejected() {
        PackManifestParser.parse(fullJson(withAccel = false))
    }

    @Test(expected = PackException::class)
    fun legacyZipvoicePackTypeRejected() {
        PackManifestParser.parse(fullJson(packType = "zipvoice"))
    }

    @Test(expected = PackException::class)
    fun legacyQwenPackTypeRejected() {
        PackManifestParser.parse(fullJson(packType = "qwen3"))
    }

    @Test(expected = PackException::class)
    fun legacyCosyPackTypeRejected() {
        PackManifestParser.parse(fullJson(packType = "cosyvoice"))
    }

    @Test(expected = PackException::class)
    fun manifestWithoutPackTypeRejected() {
        PackManifestParser.parse(fullJson(packType = null))
    }

    @Test(expected = PackException::class)
    fun unknownPackTypeRejected() {
        PackManifestParser.parse(fullJson(packType = "mixed"))
    }

    @Test(expected = PackException::class)
    fun wrongPackIdRejected() {
        val o = JSONObject(fullJson()).put("packId", "other-pack")
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun wrongFormatRejected() {
        val o = JSONObject(fullJson()).put("format", 99)
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun unknownPlanRejected() {
        val o = JSONObject(fullJson()).put("plan", "other")
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun pathTraversalRejected() {
        val o = JSONObject(fullJson())
        val files = o.getJSONArray("files")
        files.put(JSONObject().put("path", "../evil.so").put("size", 1).put("sha256", sha))
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun badShaRejected() {
        val o = JSONObject(fullJson())
        val files = o.getJSONArray("files")
        files.put(JSONObject().put("path", "extra/file.bin").put("size", 1).put("sha256", "xyz"))
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun duplicateFileRejected() {
        val o = JSONObject(fullJson())
        val files = o.getJSONArray("files")
        files.put(JSONObject().put("path", PackManifestParser.REQUIRED_VOX_FILES[0]).put("size", 10).put("sha256", sha))
        PackManifestParser.parse(o.toString())
    }

    @Test
    fun safePathRules() {
        assertTrue(PackManifestParser.isSafeEntryPath("models/voxcpm/htp/velocity.onnx"))
        assertTrue(PackManifestParser.isSafeEntryPath("voices/demo/ref.wav"))
        assertFalse(PackManifestParser.isSafeEntryPath("/etc/passwd"))
        assertFalse(PackManifestParser.isSafeEntryPath("a/../b"))
        assertFalse(PackManifestParser.isSafeEntryPath("a\\b"))
        assertFalse(PackManifestParser.isSafeEntryPath("C:/x"))
        assertFalse(PackManifestParser.isSafeEntryPath("a//b"))
        assertFalse(PackManifestParser.isSafeEntryPath(""))
    }

    @Test
    fun unifiedLimitsFitBothEngines() {
        // 统一包解压约 3.0 GB（VoxCPM 约 1.65 GB + Qwen3 约 1.24 GB），上限 6 GB
        assertTrue(PackManifestParser.maxTotalBytes() >= 3_000L * 1024 * 1024)
        assertTrue(PackManifestParser.maxTotalBytes() <= 6144L * 1024 * 1024)
        assertTrue(PackManifestParser.maxZipBytes() >= 2_600L * 1024 * 1024)
        assertTrue(PackManifestParser.maxZipBytes() <= 6144L * 1024 * 1024)
        assertEquals(
            PackManifestParser.REQUIRED_VOX_FILES.size + PackManifestParser.REQUIRED_QWEN_FILES.size + 1,
            PackManifestParser.REQUIRED_FILES.size
        )
    }
}