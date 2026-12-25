package com.longmao.tts.reader

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * 轻量 EPUB 2/3 解析器（无第三方依赖）：
 * - 读取 META-INF/container.xml 找到 OPF，解析标题、作者与 spine 阅读顺序；
 * - 逐个 XHTML 提取正文段落与首个标题，生成与 TXT 相同的 ReaderChapter / ReaderParagraph 结构；
 * - 跳过图片、字体、音频等大体积二进制条目，限制总解压体积，避免恶意压缩包耗尽内存。
 */
object EpubParser {
    data class Parsed(val title: String, val author: String, val chapters: List<ReaderChapter>)

    private const val MAX_TOTAL_UNZIPPED = 96 * 1024 * 1024
    private const val MAX_ENTRIES = 4000

    private val binaryExts = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "tif", "tiff", "ico",
        "ttf", "otf", "woff", "woff2", "eot", "mp3", "m4a", "mp4", "ogg", "wav", "zip"
    )

    fun parse(bytes: ByteArray, fallbackTitle: String): Parsed {
        if (bytes.isEmpty()) throw IllegalArgumentException("EPUB 文件为空")
        val entries = readEntries(bytes)
        val containerXml = findEntry(entries, "META-INF/container.xml")?.let { decode(it) }
        var opfPath = containerXml?.let { xml ->
            Regex("""<(?:\w+:)?rootfile\b[^>]*full-path\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(xml)?.groupValues?.get(1)
        }?.let { normalizePath(it) }
        if (opfPath == null || findEntry(entries, opfPath) == null) {
            opfPath = entries.keys.firstOrNull { it.lowercase(Locale.ROOT).endsWith(".opf") }
        }
        if (opfPath == null) throw IllegalArgumentException("EPUB 缺少 OPF 内容清单")
        val opf = findEntry(entries, opfPath)?.let { decode(it) }
            ?: throw IllegalArgumentException("EPUB 缺少 OPF 内容清单")

        val opfDir = opfPath.substringBeforeLast('/', "")
        val title = firstTagText(opf, listOf("dc:title", "title"))
            .ifBlank { fallbackTitle.ifBlank { "未命名" } }
        val author = firstTagText(opf, listOf("dc:creator", "creator")).trim()

        data class ManifestItem(val href: String, val mediaType: String, val properties: String)
        val manifest = HashMap<String, ManifestItem>()
        Regex("""<(?:\w+:)?item\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(opf).forEach { m ->
            val attrs = attributes(m.value)
            val id = attrs["id"] ?: return@forEach
            manifest[id] = ManifestItem(
                href = attrs["href"] ?: "",
                mediaType = attrs["media-type"] ?: "",
                properties = attrs["properties"] ?: ""
            )
        }
        val spineIds = ArrayList<String>()
        Regex("""<(?:\w+:)?itemref\b[^>]*>""", RegexOption.IGNORE_CASE).findAll(opf).forEach { m ->
            val attrs = attributes(m.value)
            if (attrs["linear"]?.equals("no", ignoreCase = true) == true) return@forEach
            attrs["idref"]?.let { spineIds.add(it) }
        }
        if (spineIds.isEmpty()) throw IllegalArgumentException("EPUB 没有可朗读的正文（spine 为空）")

        val chapters = ArrayList<ReaderChapter>()
        for (id in spineIds) {
            val item = manifest[id] ?: continue
            if (item.properties.split(' ').any { it == "nav" }) continue
            val media = item.mediaType.lowercase(Locale.ROOT)
            val ext = item.href.substringBefore('#').substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)
            val looksHtml = media.contains("html") || ext == "xhtml" || ext == "html" || ext == "htm"
            if (!looksHtml) continue
            val path = resolvePath(opfDir, item.href)
            val htmlBytes = findEntry(entries, path) ?: findEntry(entries, normalizePath(item.href)) ?: continue
            val html = decode(htmlBytes)
            val extracted = extractHtml(html)
            val lines = extracted.paragraphs.toMutableList()
            // 章节大标题会随正文一起被提取出来，展示时章节标题已单独显示，避免重复一行
            if (lines.isNotEmpty() && extracted.heading.isNotBlank() && lines.first().trim() == extracted.heading.trim()) {
                lines.removeAt(0)
            }
            val paragraphs = BookParser.paragraphsFromLines(lines)
            if (paragraphs.isEmpty()) continue
            val chapterTitle = extracted.heading.ifBlank {
                extracted.pageTitle.ifBlank { "第 ${chapters.size + 1} 章" }
            }
            chapters.add(ReaderChapter(chapterTitle, paragraphs))
        }
        if (chapters.isEmpty()) throw IllegalArgumentException("EPUB 中没有提取到正文文本")
        return Parsed(title, author, chapters)
    }

    /** 把 HTML/XHTML 转成段落行 + 首个标题 + 页面标题。 */
    fun extractHtml(html: String): HtmResult {
        var s = html.replace("\r\n", "\n").replace('\r', '\n')
        s = s.replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), " ")
        val pageTitle = firstTagText(s, listOf("title")).trim()
        var heading = ""
        var headingStart = Int.MAX_VALUE
        for (level in 1..6) {
            val m = Regex("""<h$level\b[^>]*>(.*?)</h$level\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(s) ?: continue
            if (m.range.first < headingStart) {
                headingStart = m.range.first
                heading = cleanInline(m.groupValues[1])
            }
        }
        s = s.replace(Regex("""(?is)<head\b.*?</head\s*>"""), " ")
        s = s.replace(Regex("""(?is)<(script|style|svg|nav|noscript|rt|rp)\b.*?</\1\s*>"""), " ")
        s = s.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
        s = s.replace(
            Regex(
                """</?(?:p|div|h[1-6]|li|ul|ol|blockquote|section|article|header|footer|aside|main|tr|td|th|table|pre|figure|figcaption|hr)\b[^>]*>""",
                RegexOption.IGNORE_CASE
            ),
            "\n"
        )
        s = s.replace(Regex("""<[^>]+>"""), "")
        s = decodeEntities(s)
        val paragraphs = s.lines()
            .map { it.replace(Regex("""[\t\u000B\f ]+"""), " ").trim() }
            .filter { it.isNotEmpty() }
        return HtmResult(heading, pageTitle, paragraphs)
    }

    data class HtmResult(val heading: String, val pageTitle: String, val paragraphs: List<String>)

    private fun readEntries(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var count = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (++count > MAX_ENTRIES) throw IllegalArgumentException("EPUB 内文件条目过多")
                    if (entry.isDirectory) continue
                    val name = normalizePath(entry.name)
                    val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (ext in binaryExts) continue
                    // 仅读取容器/OPF/XHTML 等文本条目，其余未知扩展名也暂存（小文件）
                    val data = readLimited(zip) ?: continue
                    total += data.size
                    if (total > MAX_TOTAL_UNZIPPED) throw IllegalArgumentException("EPUB 解压后内容过大")
                    out[name] = data
                }
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Throwable) {
            throw IllegalArgumentException("EPUB 文件损坏或不是有效的 EPUB：${e.message ?: e.javaClass.simpleName}")
        }
        if (out.isEmpty()) throw IllegalArgumentException("EPUB 文件为空或无法解压")
        return out
    }

    private fun readLimited(zip: ZipInputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var size = 0
        while (true) {
            val n = zip.read(buf)
            if (n <= 0) break
            size += n
            if (size > 32 * 1024 * 1024) throw IllegalArgumentException("EPUB 单个文件解压后过大")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun findEntry(entries: Map<String, ByteArray>, path: String): ByteArray? {
        val norm = normalizePath(path)
        entries[norm]?.let { return it }
        val lower = norm.lowercase(Locale.ROOT)
        entries.entries.firstOrNull { it.key.lowercase(Locale.ROOT) == lower }?.let { return it.value }
        val decoded = runCatching { URLDecoder.decode(norm, "UTF-8") }.getOrNull()
        if (decoded != null && decoded != norm) {
            entries[decoded]?.let { return it }
            entries.entries.firstOrNull { it.key.lowercase(Locale.ROOT) == decoded.lowercase(Locale.ROOT) }?.let { return it.value }
        }
        return null
    }

    private fun decode(bytes: ByteArray): String = TxtImporter.decode(bytes)

    private fun normalizePath(raw: String): String {
        var p = raw.trim().replace('\\', '/').substringBefore('#').substringBefore('?')
        while (p.startsWith("./")) p = p.substring(2)
        while (p.startsWith("/")) p = p.substring(1)
        val parts = ArrayList<String>()
        for (seg in p.split('/')) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") {
                if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
            } else parts.add(seg)
        }
        return parts.joinToString("/")
    }

    private fun resolvePath(baseDir: String, href: String): String {
        val clean = href.trim().replace('\\', '/')
        return normalizePath(if (clean.startsWith("/")) clean else if (baseDir.isEmpty()) clean else "$baseDir/$clean")
    }

    private fun attributes(tag: String): Map<String, String> {
        val map = HashMap<String, String>()
        Regex("""([\w:.-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""").findAll(tag).forEach { m ->
            val value = m.groupValues[2].ifEmpty { m.groupValues[3] }
            map[m.groupValues[1].lowercase(Locale.ROOT)] = value
        }
        return map
    }

    private fun firstTagText(xml: String, tagNames: List<String>): String {
        for (tag in tagNames) {
            val m = Regex("""<$tag\b[^>]*>(.*?)</$tag\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(xml)
            if (m != null) {
                val text = cleanInline(m.groupValues[1])
                if (text.isNotBlank()) return text
            }
        }
        return ""
    }

    private fun cleanInline(raw: String): String {
        val stripped = raw.replace(Regex("""<[^>]+>"""), " ")
        return decodeEntities(stripped).replace(Regex("""\s+"""), " ").trim()
    }

    fun decodeEntities(input: String): String {
        val named = mapOf(
            "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
            "nbsp" to " ", "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’",
            "hellip" to "…", "mdash" to "—", "ndash" to "–", "middot" to "·",
            "copy" to "©", "reg" to "®", "trade" to "™", "emsp" to " ", "ensp" to " ",
            "thinsp" to " ", "shy" to ""
        )
        val regex = Regex("""&(#x?[0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]+);""")
        return regex.replace(input) { m ->
            val token = m.groupValues[1]
            try {
                when {
                    token.startsWith("#x", ignoreCase = true) ->
                        String(Character.toChars(token.substring(2).toInt(16)))
                    token.startsWith("#") ->
                        String(Character.toChars(token.substring(1).toInt()))
                    else -> named[token.lowercase(Locale.ROOT)] ?: m.value
                }
            } catch (_: Throwable) {
                m.value
            }
        }
    }
}