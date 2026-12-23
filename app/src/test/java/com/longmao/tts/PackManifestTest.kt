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

    /** 旧版单档极速包清单（没有 packType，按 zipvoice 兼容解析）。 */
    private fun validJson(plan: String = "snapdragon", packType: String = ""): String {
        val files = JSONArray()
        for (p in PackManifestParser.REQUIRED_FILES) {
            files.put(JSONObject().put("path", p).put("size", 10).put("sha256", sha))
        }
        files.put(JSONObject().put("path", "voices/demo/voice.json").put("size", 50).put("sha256", "b".repeat(64)))
        val o = JSONObject()
            .put("format", 1)
            .put("packId", "longmao-tts-offline")
            .put("plan", plan)
            .put("version", 1)
            .put("versionName", "1.0")
            .put("minAppVersionCode", 1)
            .put("displayName", "龙猫TTS 离线包 · 骁龙方案")
            .put("engines", JSONArray().put("zipvoice"))
            .put("defaultThreads", 4)
            .put("files", files)
        if (packType.isNotEmpty()) o.put("packType", packType)
        return o.toString()
    }

    /** 新版统一包：一个 zip 同时含极速档与高质量档。 */
    private fun fullJson(
        plan: String = "snapdragon",
        withAccel: Boolean = true,
        withZip: Boolean = true,
        withQwen: Boolean = true,
        packType: String = "full"
    ): String {
        val files = JSONArray()
        val paths = ArrayList<String>()
        if (withZip) paths.addAll(PackManifestParser.REQUIRED_FILES)
        if (withQwen) {
            paths.addAll(PackManifestParser.REQUIRED_QWEN_FILES)
            if (plan == "snapdragon" && withAccel) paths.add(PackManifestParser.QWEN_SNAPDRAGON_ACCEL)
            paths.add("runtime/accelerated/int8mm/libqwen3_jni.so")
            paths.add("licenses/ggml-LICENSE.txt")
        }
        paths.add("voices/demo/voice.json")
        for (p in paths) files.put(JSONObject().put("path", p).put("size", 100).put("sha256", sha))
        val engines = JSONArray()
        if (withZip) engines.put("zipvoice")
        if (withQwen) engines.put("qwen3")
        return JSONObject()
            .put("format", 1)
            .put("packId", "longmao-tts-offline")
            .put("packType", packType)
            .put("plan", plan)
            .put("version", 2)
            .put("versionName", "2.0.0")
            .put("minAppVersionCode", 3)
            .put("displayName", "龙猫TTS 完整离线包")
            .put("engines", engines)
            .put("defaultThreads", 4)
            .put("files", files)
            .toString()
    }

    @Test
    fun parsesValidLegacyManifest() {
        val m = PackManifestParser.parse(validJson())
        assertEquals("snapdragon", m.plan)
        assertEquals(1, m.version)
        assertEquals(PackManifestParser.PACK_TYPE_ZIPVOICE, m.packType)
        assertTrue(m.hasZipVoice)
        assertFalse(m.hasQwen)
        assertFalse(m.isFull)
        assertEquals(PackManifestParser.REQUIRED_FILES.size + 1, m.files.size)
        assertEquals(PackManifestParser.REQUIRED_FILES.size * 10L + 50L, m.totalBytes)
        assertEquals("龙猫TTS 离线包 · 骁龙方案", m.displayName)
    }

    @Test
    fun roundTripJsonKeepsFields() {
        val m = PackManifestParser.parse(validJson("dimensity"))
        val again = PackManifestParser.parse(m.toJson())
        assertEquals(m.plan, again.plan)
        assertEquals(m.files, again.files)
        assertEquals(m.totalBytes, again.totalBytes)
        assertEquals(m.packType, again.packType)
    }

    @Test(expected = PackException::class)
    fun wrongPackIdRejected() {
        val o = JSONObject(validJson()).put("packId", "other-pack")
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun wrongFormatRejected() {
        val o = JSONObject(validJson()).put("format", 99)
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun unknownPlanRejected() {
        PackManifestParser.parse(validJson("exynos"))
    }

    @Test(expected = PackException::class)
    fun missingDecoderRejected() {
        val o = JSONObject(validJson())
        val files = o.getJSONArray("files")
        val kept = JSONArray()
        for (i in 0 until files.length()) {
            val f = files.getJSONObject(i)
            if (!f.getString("path").endsWith("decoder.int8.onnx")) kept.put(f)
        }
        o.put("files", kept)
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun pathTraversalRejected() {
        val o = JSONObject(validJson())
        val files = o.getJSONArray("files")
        files.put(JSONObject().put("path", "../evil.so").put("size", 1).put("sha256", sha))
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun badShaRejected() {
        val o = JSONObject(validJson())
        val files = o.getJSONArray("files")
        files.put(JSONObject().put("path", "extra/file.bin").put("size", 1).put("sha256", "xyz"))
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun duplicateFileRejected() {
        val o = JSONObject(validJson())
        val files = o.getJSONArray("files")
        files.put(JSONObject().put("path", PackManifestParser.REQUIRED_FILES[0]).put("size", 10).put("sha256", sha))
        PackManifestParser.parse(o.toString())
    }

    @Test
    fun safePathRules() {
        assertTrue(PackManifestParser.isSafeEntryPath("models/zipvoice/decoder.int8.onnx"))
        assertTrue(PackManifestParser.isSafeEntryPath("voices/demo/ref.wav"))
        assertFalse(PackManifestParser.isSafeEntryPath("/etc/passwd"))
        assertFalse(PackManifestParser.isSafeEntryPath("a/../b"))
        assertFalse(PackManifestParser.isSafeEntryPath("a\\b"))
        assertFalse(PackManifestParser.isSafeEntryPath("C:/x"))
        assertFalse(PackManifestParser.isSafeEntryPath("a//b"))
        assertFalse(PackManifestParser.isSafeEntryPath(""))
    }

    // ---------- 新版统一包 ----------

    @Test
    fun parsesUnifiedPackForSnapdragon() {
        val sd = PackManifestParser.parse(fullJson("snapdragon"))
        assertEquals(PackManifestParser.PACK_TYPE_FULL, sd.packType)
        assertTrue(sd.hasZipVoice)
        assertTrue(sd.hasQwen)
        assertTrue(sd.isFull)
        assertTrue(sd.toJson().contains("\"packType\":\"full\""))
    }

    @Test
    fun dimensityZipVoiceOnlyPackAccepted() {
        val dm = PackManifestParser.parse(validJson("dimensity", packType = "zipvoice"))
        assertEquals("dimensity", dm.plan)
        assertEquals(PackManifestParser.PACK_TYPE_ZIPVOICE, dm.packType)
        assertTrue(dm.hasZipVoice)
        assertFalse(dm.hasQwen)
        assertFalse(dm.isFull)
    }

    @Test(expected = PackException::class)
    fun dimensityFullPackWithQwenRejected() {
        // 天玑版 Qwen3 已移除：带 Qwen3 的旧统一包必须拒绝，引导导入专用 ZipVoice 包
        PackManifestParser.parse(fullJson("dimensity", withAccel = false))
    }

    @Test(expected = PackException::class)
    fun dimensityQwenOnlyPackRejected() {
        PackManifestParser.parse(JSONObject(fullJson("dimensity", withZip = false, packType = "qwen3")).toString())
    }

    @Test(expected = PackException::class)
    fun dimensityZipVoicePackWithQwenPayloadRejected() {
        val o = JSONObject(validJson("dimensity", packType = "zipvoice"))
        val files = o.getJSONArray("files")
        files.put(JSONObject().put("path", "models/qwen3/qwen-talker-0.6b-base-Q4_K_M.gguf").put("size", 1).put("sha256", sha))
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun fullMissingZipVoiceFilesRejected() {
        PackManifestParser.parse(fullJson(withZip = false))
    }

    @Test(expected = PackException::class)
    fun fullMissingQwenFilesRejected() {
        PackManifestParser.parse(fullJson(withQwen = false))
    }

    @Test(expected = PackException::class)
    fun fullWithOnlyZipVoiceEngineRejected() {
        val o = JSONObject(fullJson()).put("engines", JSONArray().put("zipvoice"))
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun fullWithOnlyQwenEngineRejected() {
        val o = JSONObject(fullJson()).put("engines", JSONArray().put("qwen3"))
        PackManifestParser.parse(o.toString())
    }

    @Test(expected = PackException::class)
    fun fullSnapdragonWithoutAcceleratedRejected() {
        PackManifestParser.parse(fullJson("snapdragon", withAccel = false))
    }

    @Test
    fun legacySingleTierPacksStillParse() {
        val legacyZip = PackManifestParser.parse(validJson())
        assertTrue(legacyZip.hasZipVoice)
        assertFalse(legacyZip.isFull)

        val legacyQwen = JSONObject(fullJson(withZip = false, packType = "qwen3"))
        val m = PackManifestParser.parse(legacyQwen.toString())
        assertTrue(m.hasQwen)
        assertFalse(m.hasZipVoice)
    }

    @Test(expected = PackException::class)
    fun qwenWithoutPackTypeTreatedAsZipvoiceAndRejected() {
        // 没有 packType 的旧格式清单按极速档解析，只有 qwen3 引擎/文件会失败
        PackManifestParser.parse(fullJson(withZip = false, withQwen = true, packType = "").replace("\"packType\":\"\",", ""))
    }

    @Test(expected = PackException::class)
    fun unknownPackTypeRejected() {
        val o = JSONObject(fullJson()).put("packType", "cosyvoice")
        PackManifestParser.parse(o.toString())
    }

    @Test
    fun unifiedLimitsFitBothEngines() {
        // 统一包解压约 1.41 GB（骁龙），上限 2 GB
        assertTrue(PackManifestParser.maxTotalBytes(PackManifestParser.PACK_TYPE_FULL) >= 1_460L * 1024 * 1024)
        assertTrue(PackManifestParser.maxTotalBytes(PackManifestParser.PACK_TYPE_FULL) <= 2048L * 1024 * 1024)
        assertTrue(PackManifestParser.maxZipBytes(PackManifestParser.PACK_TYPE_FULL) >= 1_300L * 1024 * 1024)
        assertEquals(
            PackManifestParser.REQUIRED_FILES.size + PackManifestParser.REQUIRED_QWEN_FILES.size + 1,
            PackManifestParser.requiredFiles(PackManifestParser.PACK_TYPE_FULL, "snapdragon").size
        )
    }
}