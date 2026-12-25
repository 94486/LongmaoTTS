package com.longmao.tts.pack

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.longmao.tts.BuildConfig
import com.longmao.tts.core.Fmt
import com.longmao.tts.core.Plan
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipFile

/**
 * 离线包管理：每套方案只有一个统一离线包（一个 zip 同时含 VoxCPM 1.5 与 Qwen3-TTS-0.6B），
 * 一次导入、先完整校验再原子替换，任何一步失败都不动现有模型。
 */
class PackManager(private val context: Context) {

    data class Installed(
        val rootDir: File,
        val manifest: PackManifest,
        val installedAt: Long,
        val zipName: String,
        val zipSize: Long
    ) {
        val hasVox: Boolean get() = manifest.hasVox
        val hasQwen: Boolean get() = manifest.hasQwen
    }

    data class ImportProgress(val fraction: Float, val title: String, val detail: String)

    sealed class ImportOutcome {
        data class Success(val pack: Installed) : ImportOutcome()
        data class Failure(val message: String) : ImportOutcome()
    }

    private val baseDir = File(context.filesDir, "models")
    private val currentDir = File(baseDir, "current")
    private val stagingDir = File(baseDir, ".staging")
    private val oldDir = File(baseDir, ".old")
    private val cacheZip = File(context.cacheDir, "pack_import.zip")

    /** 串行化导入/校验/卸载/启动清理，避免旋转重建后的新页面与旧阻塞任务并发改同一批目录。 */
    private val opLock = ReentrantLock()
    private val cacheLock = Any()
    @Volatile
    private var installedCached = false
    @Volatile
    private var cachedInstalled: Installed? = null

    val isBusy: Boolean get() = opLock.isLocked

    /** 读取已安装离线包（结果缓存；导入/卸载/启动清理后失效）。完整哈希校验用 verifyInstalled。 */
    fun installed(): Installed? {
        if (installedCached) return cachedInstalled
        synchronized(cacheLock) {
            if (installedCached) return cachedInstalled
            val v = loadInstalled()
            cachedInstalled = v
            installedCached = true
            return v
        }
    }

    private fun invalidateInstalledCache() {
        synchronized(cacheLock) {
            installedCached = false
            cachedInstalled = null
        }
    }

    private fun loadInstalled(): Installed? {
        val rf = File(currentDir, "receipt.json")
        if (!rf.isFile || !currentDir.isDirectory) return null
        return try {
            val o = JSONObject(rf.readText())
            val m = PackManifestParser.parse(o.getJSONObject("manifest").toString())
            if (m.plan != Plan.id || !m.isFull) return null
            if (!File(currentDir, "${PackManifestParser.VOXCPM_DIR}/${PackManifestParser.VOX_OFFICIAL_GGUF}").isFile) return null
            if (!File(currentDir, "runtime/voxcpm/${PackManifestParser.VOX_RUNTIME_LIB}").isFile) return null
            val talker = File(currentDir, "${PackManifestParser.QWEN3_DIR}/${PackManifestParser.QWEN_TALKER_NAME}")
            val codec = File(currentDir, "${PackManifestParser.QWEN3_DIR}/${PackManifestParser.QWEN_CODEC_NAME}")
            val checkpoint = File(currentDir, "runtime/libqwen3_checkpoint.so")
            if (!talker.isFile || !codec.isFile || !checkpoint.isFile) return null
            Installed(
                rootDir = currentDir,
                manifest = m,
                installedAt = o.optLong("installedAt", 0L),
                zipName = o.optString("zipName", ""),
                zipSize = o.optLong("zipSize", 0L)
            )
        } catch (e: Exception) {
            null
        }
    }

    fun hasVox(): Boolean = installed()?.hasVox == true
    fun hasQwen(): Boolean = installed()?.hasQwen == true

    /** 启动时同步恢复被中断的目录切换（仅同分区重命名，很快），确保随后读取 installed() 得到正确结果。 */
    fun recoverInterruptedSwap() {
        opLock.lock()
        try {
            recoverInterruptedSwapLocked()
            invalidateInstalledCache()
        } finally {
            opLock.unlock()
        }
    }

    /** App 换方案（同一 applicationId 覆盖安装）后清理不匹配的模型；同时清掉旧版拆分目录遗留的 Qwen 包。 */
    fun discardIfPlanChanged() {
        opLock.lock()
        try {
            recoverInterruptedSwapLocked()
            val rf = File(currentDir, "receipt.json")
            if (rf.isFile) {
                val m = try {
                    PackManifestParser.parse(JSONObject(rf.readText()).getJSONObject("manifest").toString())
                } catch (e: Exception) {
                    null
                }
                // 方案不匹配，或是切换到 VoxCPM 之前的旧版离线包（缺少 voxcpm 引擎）：清掉旧模型，等用户导入新包
                if (m != null && (m.plan != Plan.id || !m.hasVox || !m.hasQwen)) {
                    deleteRecursively(currentDir)
                }
            }
            // current 已存在时 .old 是上次切换后未删完的残留；staging 是未完成导入的临时目录
            if (currentDir.exists()) deleteRecursively(oldDir)
            deleteRecursively(stagingDir)
            // 旧版（CosyVoice3 时代）的音色特征缓存不再使用，清理掉释放空间
            try {
                val legacyCosyVoices = File(context.filesDir, "cosyvoice")
                if (legacyCosyVoices.exists()) deleteRecursively(legacyCosyVoices)
                val legacyCosyCache = File(context.cacheDir, "cosyvoice")
                if (legacyCosyCache.exists()) deleteRecursively(legacyCosyCache)
            } catch (_: Exception) {
            }
            // 旧版（0.2.x）把高质量档单独装在 models_qwen3；统一包时代不再使用，清理掉释放空间
            try {
                val legacyQwen = File(context.filesDir, "models_qwen3")
                if (legacyQwen.exists()) deleteRecursively(legacyQwen)
                File(context.cacheDir, "qwen3_pack_import.zip").delete()
            } catch (_: Exception) {
            }
            invalidateInstalledCache()
        } finally {
            opLock.unlock()
        }
    }

    /** 仅在持有 opLock 时调用：若上次在 current→old 之后、staging→current 之前退出，把 .old 挪回 current。 */
    private fun recoverInterruptedSwapLocked() {
        if (!currentDir.exists() && oldDir.isDirectory) {
            try {
                oldDir.renameTo(currentDir)
            } catch (_: Exception) {
            }
        }
    }

    fun importFromUri(uri: Uri, onProgress: (ImportProgress) -> Unit): ImportOutcome {
        if (!opLock.tryLock()) return ImportOutcome.Failure("正在导入或校验离线包，请稍候再试")
        try {
            return try {
                doImport(uri, onProgress)
            } catch (e: PackException) {
                cleanupAfterFailure()
                ImportOutcome.Failure(e.message ?: "导入失败")
            } catch (e: IOException) {
                cleanupAfterFailure()
                ImportOutcome.Failure("读取或写入失败：${e.message ?: e.javaClass.simpleName}")
            } catch (e: OutOfMemoryError) {
                cleanupAfterFailure()
                ImportOutcome.Failure("内存不足，无法处理这个离线包")
            } catch (e: Exception) {
                cleanupAfterFailure()
                ImportOutcome.Failure("导入失败：${e.message ?: e.javaClass.simpleName}")
            }
        } finally {
            invalidateInstalledCache()
            opLock.unlock()
        }
    }

    private fun doImport(uri: Uri, onProgress: (ImportProgress) -> Unit): ImportOutcome {
        val maxZipHard = PackManifestParser.MAX_ZIP_BYTES_FULL
        baseDir.mkdirs()
        recoverInterruptedSwapLocked()
        if (currentDir.exists()) deleteRecursively(oldDir)
        deleteRecursively(stagingDir)
        cacheZip.delete()

        // 1) 复制到临时 zip
        onProgress(ImportProgress(0f, "读取离线包", "正在复制到临时目录…"))
        val displayName = queryDisplayName(uri) ?: "离线包.zip"
        val declaredSize = querySize(uri)
        if (declaredSize != null && declaredSize > maxZipHard) {
            throw PackException("文件超过 ${Fmt.mb(maxZipHard)} 上限，可能选错了文件")
        }
        if (declaredSize != null && declaredSize > 0 && baseDir.usableSpace in 1 until (declaredSize + 128L * 1024 * 1024)) {
            throw PackException("存储空间不足：导入这个离线包至少需要 ${Fmt.mb(declaredSize * 2 + 256L * 1024 * 1024)} 可用空间（含解压）")
        }
        var copied = 0L
        var lastReportBytes = 0L
        val src = context.contentResolver.openInputStream(uri) ?: throw PackException("无法读取所选文件")
        src.use { ins ->
            BufferedOutputStream(FileOutputStream(cacheZip), 256 * 1024).use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    copied += n
                    if (copied > maxZipHard) throw PackException("文件超过 ${Fmt.mb(maxZipHard)} 上限，可能选错了文件")
                    if (declaredSize != null && declaredSize > 0 &&
                        (copied - lastReportBytes >= 4 * 1024 * 1024 || copied == declaredSize)
                    ) {
                        lastReportBytes = copied
                        val f = 0.02f + 0.10f * (copied.toFloat() / declaredSize)
                        onProgress(
                            ImportProgress(
                                f.coerceAtMost(0.12f), "读取离线包",
                                "已读取 ${Fmt.mb(copied)} / ${Fmt.mb(declaredSize)}"
                            )
                        )
                    }
                }
            }
        }
        if (copied <= 0L) throw PackException("所选文件是空的")
        if (declaredSize == null || declaredSize <= 0) {
            onProgress(ImportProgress(0.08f, "读取离线包", "已读取 ${Fmt.mb(copied)}"))
        }

        // 2) 检查清单
        onProgress(ImportProgress(0.13f, "检查离线包", "正在读取清单与方案信息…"))
        val manifest: PackManifest
        ZipFile(cacheZip).use { zip ->
            val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
            if (entries.size > PackManifestParser.MAX_FILES + 1) {
                throw PackException("离线包文件数量异常（${entries.size} 个），已拒绝导入")
            }
            val mf = zip.getEntry("manifest.json") ?: throw PackException("离线包缺少 manifest.json，文件可能不完整")
            if (mf.size > 512 * 1024) throw PackException("离线包清单异常偏大")
            manifest = PackManifestParser.parse(zip.getInputStream(mf).use { it.readBytes().toString(Charsets.UTF_8) })

            if (manifest.plan != Plan.id) {
                throw PackException(
                    "这是「${Plan.labelOf(manifest.plan)}」的离线包，当前 App 仅支持「${Plan.displayName}」。请导入骁龙方案离线包。"
                )
            }
            if (manifest.minAppVersionCode > BuildConfig.VERSION_CODE) {
                throw PackException("这个离线包需要更新版本的 App（需要 versionCode ≥ ${manifest.minAppVersionCode}）")
            }

            val byPath = manifest.files.associateBy { it.path }
            val extras = entries.map { it.name }.filter { it != "manifest.json" && it !in byPath }
            if (extras.isNotEmpty()) throw PackException("离线包包含清单之外的文件：${extras.first()}")
            for (f in manifest.files) {
                val e = zip.getEntry(f.path) ?: throw PackException("离线包缺少文件：${f.path}")
                if (e.size != f.size) throw PackException("文件大小与清单不符：${f.path}")
            }

            // 3) 空间检查（此时临时 zip 已占用部分空间，这里检查解压所需余量）
            val total = manifest.totalBytes
            if (total <= 0L) throw PackException("离线包内容为空")
            if (total > PackManifestParser.maxTotalBytes()) {
                throw PackException("离线包解压后体积超出上限")
            }
            val needed = (total * 1.04).toLong() + 64L * 1024 * 1024
            val usable = baseDir.usableSpace
            if (usable in 1 until needed) {
                throw PackException("存储空间不足：解压还需要约 ${Fmt.mb(needed - usable)} 可用空间")
            }

            // 4) 解压并逐文件校验
            stagingDir.mkdirs()
            val stagingCanonical = stagingDir.canonicalPath + File.separator
            var doneBytes = 0L
            var lastReportAt = 0L
            val buf = ByteArray(256 * 1024)
            onProgress(ImportProgress(0.16f, "校验并解压", "共 ${manifest.files.size} 个文件 · ${Fmt.mb(total)}"))
            manifest.files.forEachIndexed { idx, f ->
                val target = File(stagingDir, f.path)
                if (!target.canonicalPath.startsWith(stagingCanonical)) throw PackException("离线包包含非法路径：${f.path}")
                target.parentFile?.mkdirs()
                val entry = zip.getEntry(f.path)!!
                val md = MessageDigest.getInstance("SHA-256")
                var read = 0L
                zip.getInputStream(entry).use { ins ->
                    DigestOutputStream(BufferedOutputStream(FileOutputStream(target), 128 * 1024), md).use { out ->
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            read += n
                            doneBytes += n
                            if (read > f.size) throw PackException("文件大小异常：${f.path}")
                            val now = System.currentTimeMillis()
                            if (now - lastReportAt > 150) {
                                lastReportAt = now
                                val frac = 0.16f + 0.78f * (doneBytes.toFloat() / total.coerceAtLeast(1L))
                                onProgress(
                                    ImportProgress(
                                        frac.coerceAtMost(0.94f), "校验并解压",
                                        "文件 ${idx + 1}/${manifest.files.size} · ${Fmt.mb(doneBytes)} / ${Fmt.mb(total)}"
                                    )
                                )
                            }
                        }
                    }
                }
                if (read != f.size) throw PackException("文件读取不完整：${f.path}")
                val sha = md.digest().joinToString("") { "%02x".format(it) }
                if (sha != f.sha256) throw PackException("校验失败：${f.path} 内容与清单不一致，离线包可能已损坏")
                val frac = 0.16f + 0.78f * (doneBytes.toFloat() / total.coerceAtLeast(1L))
                onProgress(
                    ImportProgress(
                        frac.coerceAtMost(0.94f), "校验并解压",
                        "文件 ${idx + 1}/${manifest.files.size} · ${Fmt.mb(doneBytes)} / ${Fmt.mb(total)}"
                    )
                )
            }
        }

        // 5) 写入回执并原子切换
        onProgress(ImportProgress(0.97f, "启用离线包", "校验通过，正在切换到新模型…"))
        val receipt = JSONObject()
            .put("manifest", JSONObject(manifest.toJson()))
            .put("installedAt", System.currentTimeMillis())
            .put("zipName", displayName)
            .put("zipSize", copied)
        File(stagingDir, "receipt.json").writeText(receipt.toString())

        val hadCurrent = currentDir.exists()
        if (hadCurrent && !currentDir.renameTo(oldDir)) {
            throw PackException("切换模型目录失败：无法移走旧模型，请重试")
        }
        if (!stagingDir.renameTo(currentDir)) {
            if (hadCurrent) oldDir.renameTo(currentDir)
            throw PackException("切换模型目录失败，已保留原模型")
        }
        deleteRecursively(oldDir)
        cacheZip.delete()
        invalidateInstalledCache()
        val pack = installed() ?: throw PackException("导入完成但读取离线包信息失败")
        onProgress(ImportProgress(1f, "已就绪", "离线包导入完成"))
        return ImportOutcome.Success(pack)
    }

    /** 重新校验已安装离线包的全部文件，返回 null 表示完整。 */
    fun verifyInstalled(onProgress: ((Float, String) -> Unit)? = null): String? {
        if (!opLock.tryLock()) return "正在导入或校验离线包，请稍候再试"
        try {
            val pack = installed() ?: return "离线包尚未安装或已损坏"
            val total = pack.manifest.totalBytes.coerceAtLeast(1L)
            var done = 0L
            for (f in pack.manifest.files) {
                val file = File(pack.rootDir, f.path)
                if (!file.isFile) return "缺少文件：${f.path}"
                if (file.length() != f.size) return "文件大小异常：${f.path}"
                val md = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { ins ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        done += n
                        onProgress?.invoke((done.toFloat() / total).coerceIn(0f, 1f), "正在校验：${f.path}")
                    }
                }
                val sha = md.digest().joinToString("") { "%02x".format(it) }
                if (sha != f.sha256) return "校验失败：${f.path} 内容已变化"
            }
            onProgress?.invoke(1f, "校验通过")
            return null
        } finally {
            opLock.unlock()
        }
    }

    fun uninstall() {
        opLock.lock()
        try {
            deleteRecursively(currentDir)
            deleteRecursively(stagingDir)
            deleteRecursively(oldDir)
            cacheZip.delete()
            invalidateInstalledCache()
        } finally {
            opLock.unlock()
        }
    }

    private fun cleanupAfterFailure() {
        try {
            deleteRecursively(stagingDir)
        } catch (_: Exception) {
        }
        try {
            cacheZip.delete()
        } catch (_: Exception) {
        }
    }

    private fun deleteRecursively(f: File) {
        if (!f.exists()) return
        if (f.isDirectory) {
            f.listFiles()?.forEach { deleteRecursively(it) }
        }
        f.delete()
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun querySize(uri: Uri): Long? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        const val MAX_ZIP_BYTES = PackManifestParser.MAX_ZIP_BYTES_FULL
    }
}