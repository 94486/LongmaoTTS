package com.longmao.tts.reader

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream

/**
 * 书籍导入：通过 SAF 读取 TXT / EPUB（不申请存储权限）。
 * TXT 自动识别 UTF-8 / UTF-16 / GB18030；EPUB 解析 OPF spine 生成章节与段落。
 */
object BookImporter {
    private const val MAX_TXT_BYTES = 24 * 1024 * 1024
    private const val MAX_EPUB_BYTES = 80 * 1024 * 1024

    data class Imported(
        val fileName: String,
        val format: String,
        val title: String,
        val author: String,
        val book: ReaderBook,
        val storedBytes: ByteArray
    )

    fun read(context: Context, uri: Uri): Imported {
        val name = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: "未命名.txt"
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()?.lowercase().orEmpty()
        val isEpub = isEpubName(name) || mime == "application/epub+zip"
        val isTxt = name.lowercase().endsWith(".txt") || mime.startsWith("text/plain")
        if (!isEpub && !isTxt) {
            throw IllegalArgumentException("仅支持 TXT 和 EPUB 文件")
        }
        val limit = if (isEpub) MAX_EPUB_BYTES else MAX_TXT_BYTES
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > limit) {
                    val mb = limit / (1024 * 1024)
                    throw IllegalArgumentException("文件超过 ${mb}MB，暂不支持整本导入")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: throw IllegalArgumentException("无法读取所选文件")
        return parse(name, bytes)
    }

    /** 纯字节入口（便于单测）：根据文件名后缀决定 TXT / EPUB 解析方式。 */
    fun parse(fileName: String, bytes: ByteArray): Imported {
        if (bytes.isEmpty()) throw IllegalArgumentException("文件为空")
        val baseName = fileName.substringAfterLast('/', fileName).substringAfterLast('\\', fileName)
        val fallbackTitle = baseName.substringBeforeLast('.', baseName).trim().ifBlank { "未命名" }
        if (isEpubName(baseName)) {
            val parsed = EpubParser.parse(bytes, fallbackTitle)
            val book = ReaderBook(
                title = parsed.title,
                chapters = parsed.chapters,
                author = parsed.author,
                format = "EPUB"
            )
            return Imported(baseName, "EPUB", parsed.title, parsed.author, book, bytes)
        }
        val raw = TxtImporter.decode(bytes)
        val normalized = BookParser.normalizeText(raw)
        val book = BookParser.parse(normalized, fallbackTitle)
        if (book.chapters.isEmpty()) throw IllegalArgumentException("文件中没有可朗读的正文")
        return Imported(
            fileName = baseName,
            format = "TXT",
            title = fallbackTitle,
            author = "",
            book = book,
            storedBytes = normalized.toByteArray(Charsets.UTF_8)
        )
    }

    private fun isEpubName(name: String): Boolean = name.lowercase().endsWith(".epub")

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}