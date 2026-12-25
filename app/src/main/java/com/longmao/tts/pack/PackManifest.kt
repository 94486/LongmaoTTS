package com.longmao.tts.pack

import org.json.JSONArray
import org.json.JSONObject

class PackException(message: String) : Exception(message)

data class PackFile(val path: String, val size: Long, val sha256: String)

/**
 * 离线包清单（format 1，packType="full"）。
 * 一个 zip 同时含 VoxCPM 1.5 与 Qwen3-TTS-0.6B 两个引擎，导入一次即可在合成页切换。
 */
data class PackManifest(
    val format: Int,
    val packId: String,
    val packType: String,
    val plan: String,
    val version: Int,
    val versionName: String,
    val minAppVersionCode: Int,
    val displayName: String,
    val description: String,
    val createdAt: String,
    val engines: List<String>,
    val defaultThreads: Int,
    val files: List<PackFile>
) {
    val totalBytes: Long get() = files.sumOf { it.size }
    val hasVox: Boolean get() = engines.contains(PackManifestParser.ENGINE_VOXCPM)
    val hasQwen: Boolean get() = engines.contains(PackManifestParser.ENGINE_QWEN3)
    val isFull: Boolean get() = hasVox && hasQwen

    fun toJson(): String {
        val arr = JSONArray()
        for (f in files) {
            arr.put(JSONObject().put("path", f.path).put("size", f.size).put("sha256", f.sha256))
        }
        return JSONObject()
            .put("format", format)
            .put("packId", packId)
            .put("packType", packType)
            .put("plan", plan)
            .put("version", version)
            .put("versionName", versionName)
            .put("minAppVersionCode", minAppVersionCode)
            .put("displayName", displayName)
            .put("description", description)
            .put("createdAt", createdAt)
            .put("engines", JSONArray(engines))
            .put("defaultThreads", defaultThreads)
            .put("files", arr)
            .toString()
    }
}

object PackManifestParser {
    const val FORMAT = 1
    const val PACK_ID = "longmao-tts-offline"

    const val PACK_TYPE_FULL = "full"

    const val ENGINE_VOXCPM = "voxcpm"
    const val ENGINE_QWEN3 = "qwen3"

    const val VOXCPM_DIR = "models/voxcpm"
    const val VOXCPM_RUNTIME_DIR = "runtime/voxcpm"
    const val QWEN3_DIR = "models/qwen3"
    const val MAX_FILES = 4000

    /** 统一包（VoxCPM 1.5 + Qwen3-TTS-0.6B）解压约 2.6 GB、zip 约 2.2 GB，上限 6 GB。 */
    const val MAX_TOTAL_BYTES_FULL = 6144L * 1024 * 1024
    const val MAX_ZIP_BYTES_FULL = 6144L * 1024 * 1024

    val PLANS = setOf("snapdragon")
    val PACK_TYPES = setOf(PACK_TYPE_FULL)

    const val VOX_OFFICIAL_GGUF = "official/q8-vae-f16.gguf"
    const val VOX_BASIC_KERNEL = "basic/audio.cl"
    const val VOX_HTP_GRAPH = "htp/velocity.onnx"
    const val VOX_RUNTIME_LIB = "libvoicebox_voxcpm15.so"

    /** VoxCPM 1.5 模型与运行时必需文件（布局与 VoiceBag voxcpm15-runtime-v8 / models-v1 一致）。 */
    val REQUIRED_VOX_FILES: List<String> = buildList {
        add("$VOXCPM_DIR/$VOX_OFFICIAL_GGUF")
        add("$VOXCPM_DIR/official/prompt.f32")
        add("$VOXCPM_DIR/official/prompt_text.txt")
        add("$VOXCPM_DIR/basic/decoder.bin")
        add("$VOXCPM_DIR/$VOX_BASIC_KERNEL")
        add("$VOXCPM_DIR/$VOX_HTP_GRAPH")
        add("$VOXCPM_DIR/htp/time.f32")
        add("$VOXCPM_DIR/htp/dt.f32")
        add("$VOXCPM_RUNTIME_DIR/libvox_cpu_features.so")
        add("$VOXCPM_RUNTIME_DIR/$VOX_RUNTIME_LIB")
        add("$VOXCPM_RUNTIME_DIR/int8mm/$VOX_RUNTIME_LIB")
        add("$VOXCPM_RUNTIME_DIR/provider-probe.onnx")
        // 10 步不放步长表：原生直接读取 models/voxcpm/htp/time.f32 与 dt.f32（已验证的 HTP 图）
        for (step in 4..30) if (step != 10) add("$VOXCPM_RUNTIME_DIR/assets/steps/$step.f32")
        add("$VOXCPM_RUNTIME_DIR/qnn/libonnxruntime-qnn.so")
        add("$VOXCPM_RUNTIME_DIR/qnn/libQnnHtp.so")
        add("$VOXCPM_RUNTIME_DIR/qnn/libQnnHtpPrepare.so")
        add("$VOXCPM_RUNTIME_DIR/qnn/libQnnSystem.so")
        add("$VOXCPM_RUNTIME_DIR/qnn/libQnnHtpV75Stub.so")
        add("$VOXCPM_RUNTIME_DIR/qnn/libQnnHtpV75Skel.so")
    }

    const val QWEN_TALKER_NAME = "qwen-talker-0.6b-base-Q4_K_M.gguf"
    const val QWEN_CODEC_NAME = "qwen-tokenizer-12hz-F32.gguf"

    val REQUIRED_QWEN_FILES = listOf(
        "$QWEN3_DIR/$QWEN_TALKER_NAME",
        "$QWEN3_DIR/$QWEN_CODEC_NAME",
        "runtime/libqwen3_checkpoint.so",
        "runtime/libqwen3_cpu_features.so",
        "runtime/cpu/libqwen3_jni.so"
    )

    /** 骁龙方案的 Qwen3 运行时必须带 Vulkan/HTP 加速版库（缺失则只能走 CPU 回退，但仍可跑）。 */
    const val QWEN_SNAPDRAGON_ACCEL = "runtime/accelerated/libqwen3_jni.so"

    /** 当前版本统一包的全部必需文件。 */
    val REQUIRED_FILES: List<String> = REQUIRED_VOX_FILES + REQUIRED_QWEN_FILES + QWEN_SNAPDRAGON_ACCEL

    fun maxTotalBytes(): Long = MAX_TOTAL_BYTES_FULL

    fun maxZipBytes(): Long = MAX_ZIP_BYTES_FULL

    private val SHA_RE = Regex("^[0-9a-f]{64}$")

    fun isSafeEntryPath(path: String): Boolean {
        if (path.isEmpty() || path.length > 240) return false
        if (path.startsWith("/") || path.contains('\\') || path.contains(':')) return false
        if (path.contains("//")) return false
        val parts = path.split('/')
        return parts.none { it.isEmpty() || it == "." || it == ".." }
    }

    fun parse(json: String): PackManifest {
        val o = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw PackException("离线包清单不是有效的 JSON")
        }
        val format = o.optInt("format", -1)
        if (format != FORMAT) throw PackException("离线包格式版本不受支持（format=$format，当前仅支持 $FORMAT）")
        val packId = o.optString("packId")
        if (packId != PACK_ID) throw PackException("这不是龙猫TTS的离线包（packId=$packId）")
        val packType = o.optString("packType")
        if (packType !in PACK_TYPES) {
            throw PackException("旧版离线包已不再支持（v1.1 起移除 CosyVoice3，改为 VoxCPM 1.5 + Qwen3 双引擎），请导入新版离线包。")
        }
        val plan = o.optString("plan")
        if (plan !in PLANS) throw PackException("离线包方案标识无效（仅支持骁龙方案，plan=$plan）")
        val version = o.optInt("version", -1)
        if (version <= 0) throw PackException("离线包版本号无效")
        val enginesArr = o.optJSONArray("engines") ?: throw PackException("离线包清单缺少 engines")
        val engines = ArrayList<String>()
        for (i in 0 until enginesArr.length()) engines.add(enginesArr.optString(i))
        if (ENGINE_VOXCPM !in engines) {
            throw PackException("离线包缺少 VoxCPM 合成引擎（voxcpm）；旧版 CosyVoice3 离线包已停用，请导入新版离线包。")
        }
        if (ENGINE_QWEN3 !in engines) throw PackException("离线包缺少 Qwen3 合成引擎（qwen3）")
        val arr = o.optJSONArray("files") ?: throw PackException("离线包清单缺少 files 列表")
        if (arr.length() > MAX_FILES) throw PackException("离线包文件数量超出上限（${arr.length()}）")
        val files = ArrayList<PackFile>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: throw PackException("离线包清单第 ${i + 1} 项格式错误")
            val path = f.optString("path")
            val size = f.optLong("size", -1)
            val sha = f.optString("sha256").lowercase()
            if (!isSafeEntryPath(path)) throw PackException("离线包包含非法路径：$path")
            if (path == "manifest.json" || path == "receipt.json") throw PackException("离线包清单路径冲突：$path")
            if (size < 0) throw PackException("离线包清单中 $path 的大小无效")
            if (!SHA_RE.matches(sha)) throw PackException("离线包清单中 $path 缺少有效的 SHA-256")
            if (!seen.add(path)) throw PackException("离线包清单中存在重复文件：$path")
            files.add(PackFile(path, size, sha))
        }
        if (files.isEmpty()) throw PackException("离线包清单没有列出任何文件")
        val total = files.sumOf { it.size }
        if (total > maxTotalBytes()) throw PackException("离线包解压后体积超出上限")
        val missing = REQUIRED_FILES.filter { req -> files.none { it.path == req } }
        if (missing.isNotEmpty()) throw PackException("离线包不完整，缺少：${missing.first()}")
        return PackManifest(
            format = format,
            packId = packId,
            packType = packType,
            plan = plan,
            version = version,
            versionName = o.optString("versionName", version.toString()),
            minAppVersionCode = o.optInt("minAppVersionCode", 1),
            displayName = o.optString("displayName", "龙猫TTS 离线包"),
            description = o.optString("description", ""),
            createdAt = o.optString("createdAt", ""),
            engines = engines,
            defaultThreads = o.optInt("defaultThreads", 0),
            files = files
        )
    }
}