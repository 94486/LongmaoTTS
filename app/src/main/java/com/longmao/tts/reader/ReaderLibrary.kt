package com.longmao.tts.reader

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

/** 书架里一本书的元信息与阅读进度。 */
data class BookMeta(
    val id: String,
    val title: String,
    val author: String = "",
    val format: String = "TXT",
    val fileName: String = "",
    val chapterCount: Int = 0,
    val chapterLengths: List<Int> = emptyList(),
    val progressChapter: Int = 0,
    val progressOffset: Int = 0,
    val lastReadAt: Long = 0L,
    val addedAt: Long = 0L,
    val finished: Boolean = false
) {
    val totalChars: Int get() = chapterLengths.sum()

    fun progressFraction(): Float {
        if (finished) return 1f
        if (chapterLengths.isEmpty()) {
            if (chapterCount <= 0) return 0f
            return (progressChapter.coerceIn(0, chapterCount) / chapterCount.toFloat()).coerceIn(0f, 1f)
        }
        val total = totalChars.coerceAtLeast(1)
        val ch = progressChapter.coerceIn(0, chapterLengths.lastIndex)
        var before = 0
        for (i in 0 until ch) before += chapterLengths[i].coerceAtLeast(0)
        val curLen = chapterLengths.getOrElse(ch) { 0 }.coerceAtLeast(0)
        val offset = progressOffset.coerceIn(0, curLen)
        return ((before + offset).toFloat() / total).coerceIn(0f, 1f)
    }

    fun chapterFraction(): Float {
        val curLen = chapterLengths.getOrElse(progressChapter) { 0 }.coerceAtLeast(0)
        if (curLen == 0) return 0f
        return (progressOffset.coerceIn(0, curLen).toFloat() / curLen).coerceIn(0f, 1f)
    }

    companion object {
        fun fromBook(
            id: String,
            title: String,
            book: ReaderBook,
            format: String,
            fileName: String,
            now: Long
        ): BookMeta = BookMeta(
            id = id,
            title = title,
            author = book.author,
            format = format,
            fileName = fileName,
            chapterCount = book.chapters.size,
            chapterLengths = book.chapters.map { it.text.length },
            progressChapter = 0,
            progressOffset = 0,
            lastReadAt = now,
            addedAt = now,
            finished = false
        )
    }
}

/** 本地书架存储：filesDir/reader/library.json + books/<id>/source.{txt,epub}。 */
class ReaderLibrary(private val root: File) {
    private val libraryFile = File(root, "library.json")
    private val booksDir = File(root, "books")
    val legacyBookFile: File get() = File(root, "current_book.txt")

    fun loadBooks(): List<BookMeta> = synchronized(this) {
        val raw = runCatching { if (libraryFile.isFile) libraryFile.readText() else null }.getOrNull()
        if (raw.isNullOrBlank()) return emptyList()
        runCatching { BookMetaCodec.decode(raw) }.getOrElse { emptyList() }
    }

    fun saveBooks(books: List<BookMeta>): Boolean = synchronized(this) {
        return runCatching {
            root.mkdirs()
            val tmp = File(root, "library.json.tmp")
            tmp.writeText(BookMetaCodec.encode(books), StandardCharsets.UTF_8)
            if (libraryFile.exists()) libraryFile.delete()
            if (!tmp.renameTo(libraryFile)) {
                libraryFile.writeText(BookMetaCodec.encode(books), StandardCharsets.UTF_8)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
    }

    fun writeSource(id: String, format: String, bytes: ByteArray): Boolean = synchronized(this) {
        return runCatching {
            val dir = bookDir(id)
            dir.mkdirs()
            val name = if (format.equals("EPUB", ignoreCase = true)) "source.epub" else "source.txt"
            val target = File(dir, name)
            val tmp = File(dir, "$name.tmp")
            tmp.writeBytes(bytes)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
            // 防止同一本书格式变更后残留另一份大文件
            val other = File(dir, if (name == "source.epub") "source.txt" else "source.epub")
            if (other.exists()) other.delete()
            true
        }.getOrDefault(false)
    }

    fun readSource(meta: BookMeta): ByteArray? = synchronized(this) {
        val dir = bookDir(meta.id)
        val preferred = File(dir, if (meta.format.equals("EPUB", ignoreCase = true)) "source.epub" else "source.txt")
        val f = if (preferred.isFile) preferred else listOf(File(dir, "source.txt"), File(dir, "source.epub")).firstOrNull { it.isFile }
        runCatching { f?.readBytes() }.getOrNull()
    }

    /** 从本地源文件恢复解析后的书籍；损坏或缺失时返回 null。 */
    fun loadBook(meta: BookMeta): ReaderBook? = synchronized(this) {
        val bytes = readSource(meta) ?: return null
        runCatching {
            if (meta.format.equals("EPUB", ignoreCase = true)) {
                val parsed = EpubParser.parse(bytes, meta.title)
                ReaderBook(
                    title = meta.title.ifBlank { parsed.title },
                    chapters = parsed.chapters,
                    author = meta.author.ifBlank { parsed.author },
                    format = "EPUB"
                )
            } else {
                val raw = TxtImporter.decode(bytes)
                val parsed = BookParser.parse(raw, meta.title.ifBlank { "未命名" })
                ReaderBook(
                    title = meta.title.ifBlank { parsed.title },
                    chapters = parsed.chapters,
                    author = meta.author,
                    format = "TXT"
                )
            }
        }.getOrNull()
    }

    fun deleteSource(id: String): Boolean = synchronized(this) {
        runCatching { bookDir(id).deleteRecursively() }.getOrDefault(false)
    }

    private fun bookDir(id: String): File {
        val safe = id.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return File(booksDir, safe)
    }
}

object BookMetaCodec {
    fun encode(books: List<BookMeta>): String {
        val array = JSONArray()
        for (b in books) {
            val o = JSONObject()
            o.put("id", b.id)
            o.put("title", b.title)
            o.put("author", b.author)
            o.put("format", b.format)
            o.put("fileName", b.fileName)
            o.put("chapterCount", b.chapterCount)
            val lens = JSONArray()
            for (len in b.chapterLengths) lens.put(len)
            o.put("chapterLengths", lens)
            o.put("progressChapter", b.progressChapter)
            o.put("progressOffset", b.progressOffset)
            o.put("lastReadAt", b.lastReadAt)
            o.put("addedAt", b.addedAt)
            o.put("finished", b.finished)
            array.put(o)
        }
        val root = JSONObject()
        root.put("version", 1)
        root.put("books", array)
        return root.toString()
    }

    fun decode(json: String): List<BookMeta> {
        val root = JSONObject(json)
        val array = root.optJSONArray("books") ?: return emptyList()
        val out = ArrayList<BookMeta>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            if (id.isEmpty()) continue
            val lensArray = o.optJSONArray("chapterLengths")
            val lens = ArrayList<Int>()
            if (lensArray != null) {
                for (j in 0 until lensArray.length()) lens.add(lensArray.optInt(j, 0).coerceAtLeast(0))
            }
            out.add(
                BookMeta(
                    id = id,
                    title = o.optString("title").ifBlank { "未命名" },
                    author = o.optString("author", ""),
                    format = o.optString("format", "TXT").ifBlank { "TXT" },
                    fileName = o.optString("fileName", ""),
                    chapterCount = o.optInt("chapterCount", lens.size).coerceAtLeast(0),
                    chapterLengths = lens,
                    progressChapter = o.optInt("progressChapter", 0).coerceAtLeast(0),
                    progressOffset = o.optInt("progressOffset", 0).coerceAtLeast(0),
                    lastReadAt = o.optLong("lastReadAt", 0L),
                    addedAt = o.optLong("addedAt", 0L),
                    finished = o.optBoolean("finished", false)
                )
            )
        }
        return out
    }
}