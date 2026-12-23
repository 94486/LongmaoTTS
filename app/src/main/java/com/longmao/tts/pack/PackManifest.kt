package com.longmao.tts.pack

import org.json.JSONArray
import org.json.JSONObject

class PackException(message: String) : Exception(message)

data class PackFile(val path: String, val size: Long, val sha256: String)

/**
 * 离线包清单。
 * 新包统一为 packType="full"：一个 zip 同时含极速档（ZipVoice）与高质量档（Qwen3-TTS-0.6B），一次导入即可切换两个引擎。
 * 兼容解析旧的 packType="zipvoice" / "qwen3" 单档清单（缺省按 zipvoice）。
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
    val hasZipVoice: Boolean get() = engines.contains(PackManifestParser.ENGINE_ZIPVOICE)
    val hasQwen: Boolean get() = engines.contains(PackManifestParser.ENGINE_QWEN3)
    val isFull: Boolean get() = hasZipVoice && hasQwen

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
    const val PACK_TYPE_ZIPVOICE = "zipvoice"
    const val PACK_TYPE_QWEN3 = "qwen3"

    const val ENGINE_ZIPVOICE = "zipvoice"
    const val ENGINE_QWEN3 = "qwen3"

    const val ZIPVOICE_DIR = "models/zipvoice"
    const val QWEN3_DIR = "models/qwen3"
    const val MAX_FILES = 4000

    /** 旧版单档极速包上限。 */
    const val MAX_TOTAL_BYTES = 1536L * 1024 * 1024
    const val MAX_ZIP_BYTES = 1200L * 1024 * 1024

    /** 统一包解压约 1.41 GB（骁龙）/ 1.36 GB（天玑）、zip 约 1.28 GB，上限 2 GB。 */
    const val MAX_TOTAL_BYTES_FULL = 2048L * 1024 * 1024
    const val MAX_ZIP_BYTES_FULL = 2048L * 1024 * 1024

    /** 旧版单档高质量包上限。 */
    const val MAX_TOTAL_BYTES_QWEN3 = 2048L * 1024 * 1024
    const val MAX_ZIP_BYTES_QWEN3 = 2048L * 1024 * 1024

    val PLANS = setOf("snapdragon", "dimensity")
    val PACK_TYPES = setOf(PACK_TYPE_FULL, PACK_TYPE_ZIPVOICE, PACK_TYPE_QWEN3)

    val REQUIRED_FILES = listOf(
        "$ZIPVOICE_DIR/encoder.int8.onnx",
        "$ZIPVOICE_DIR/decoder.int8.onnx",
        "$ZIPVOICE_DIR/vocos_24khz.onnx",
        "$ZIPVOICE_DIR/tokens.txt",
        "$ZIPVOICE_DIR/lexicon.txt",
        "$ZIPVOICE_DIR/espeak-ng-data/phontab",
        "$ZIPVOICE_DIR/espeak-ng-data/phonindex",
        "$ZIPVOICE_DIR/espeak-ng-data/phondata"
    )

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

    fun maxTotalBytes(packType: String): Long = when (packType) {
        PACK_TYPE_FULL -> MAX_TOTAL_BYTES_FULL
        PACK_TYPE_QWEN3 -> MAX_TOTAL_BYTES_QWEN3
        else -> MAX_TOTAL_BYTES
    }

    fun maxZipBytes(packType: String): Long = when (packType) {
        PACK_TYPE_FULL -> MAX_ZIP_BYTES_FULL
        PACK_TYPE_QWEN3 -> MAX_ZIP_BYTES_QWEN3
        else -> MAX_ZIP_BYTES
    }

    private fun qwenRequired(plan: String): List<String> =
        if (plan == "snapdragon") REQUIRED_QWEN_FILES + QWEN_SNAPDRAGON_ACCEL else REQUIRED_QWEN_FILES

    fun requiredFiles(packType: String, plan: String): List<String> = when (packType) {
        PACK_TYPE_FULL -> REQUIRED_FILES + qwenRequired(plan)
        PACK_TYPE_QWEN3 -> qwenRequired(plan)
        else -> REQUIRED_FILES
    }

    /** 天玑包是纯 ZipVoice 包，必须带上 espeak-ng-data 等全部极速档文件，且不允许混入 Qwen3 文件。 */
    const val QWEN3_DIR_PREFIX = QWEN3_DIR + "/"
    const val QWEN_RUNTIME_PREFIX = "runtime/"

    fun containsQwenPayload(paths: Collection<String>): Boolean =
        paths.any {
            it.startsWith(QWEN3_DIR_PREFIX) || it.startsWith(QWEN_RUNTIME_PREFIX) ||
                it.startsWith("licenses/Qwen3") || it.startsWith("licenses/qwentts") ||
                it.startsWith("licenses/ggml") || it.startsWith("licenses/VoiceBox")
        }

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
        val packType = o.optString("packType", PACK_TYPE_ZIPVOICE)
        if (packType !in PACK_TYPES) throw PackException("离线包类型无效（packType=$packType）")
        val plan = o.optString("plan")
        if (plan !in PLANS) throw PackException("离线包方案标识无效（plan=$plan）")
        val version = o.optInt("version", -1)
        if (version <= 0) throw PackException("离线包版本号无效")
        val enginesArr = o.optJSONArray("engines") ?: throw PackException("离线包清单缺少 engines")
        val engines = ArrayList<String>()
        for (i in 0 until enginesArr.length()) engines.add(enginesArr.optString(i))
        when (packType) {
            PACK_TYPE_FULL -> {
                if (plan == "dimensity") throw PackException("天玑方案只使用 ZipVoice 极速档，请导入天玑专用离线包（不含 Qwen3）")
                if (ENGINE_ZIPVOICE !in engines) throw PackException("离线包缺少极速合成引擎（zipvoice）")
                if (ENGINE_QWEN3 !in engines) throw PackException("离线包缺少高质量合成引擎（qwen3）")
            }
            PACK_TYPE_ZIPVOICE -> {
                if (ENGINE_ZIPVOICE !in engines) throw PackException("离线包缺少极速合成引擎（zipvoice）")
                if (plan == "dimensity" && ENGINE_QWEN3 in engines) {
                    throw PackException("天玑方案只使用 ZipVoice 极速档，请导入天玑专用离线包（不含 Qwen3）")
                }
            }
            PACK_TYPE_QWEN3 -> {
                if (plan == "dimensity") throw PackException("天玑方案不支持 Qwen3，请改用天玑专用 ZipVoice 离线包")
                if (ENGINE_QWEN3 !in engines) throw PackException("离线包缺少高质量合成引擎（qwen3）")
            }
        }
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
        if (plan == "dimensity" && containsQwenPayload(files.map { it.path })) {
            throw PackException("天玑离线包不应包含 Qwen3 模型或运行时文件，请导入天玑专用 ZipVoice 离线包")
        }
        val total = files.sumOf { it.size }
        if (total > maxTotalBytes(packType)) throw PackException("离线包解压后体积超出上限")
        val missing = requiredFiles(packType, plan).filter { req -> files.none { it.path == req } }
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