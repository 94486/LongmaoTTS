package com.longmao.tts.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubParserTest {
    private fun buildEpub(
        title: String = "小王子",
        author: String = "圣埃克苏佩里",
        ch1Title: String = "Chapter One",
        includeNav: Boolean = true
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put(
                "META-INF/container.xml",
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                   <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                   </container>"""
            )
            val navItem = if (includeNav) {
                """<item id="nav" href="Text/nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"""
            } else ""
            val navRef = if (includeNav) """<itemref idref="nav"/>""" else ""
            put(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                   <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                     <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                       <dc:title>$title</dc:title>
                       <dc:creator>$author</dc:creator>
                     </metadata>
                     <manifest>
                       <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                       <item id="ch2" href="Text/ch2.xhtml" media-type="application/xhtml+xml"/>
                       <item id="img" href="Images/cover.jpg" media-type="image/jpeg"/>
                       $navItem
                     </manifest>
                     <spine>
                       <itemref idref="ch1"/>
                       <itemref idref="ch2"/>
                       $navRef
                     </spine>
                   </package>"""
            )
            put(
                "OEBPS/Text/ch1.xhtml",
                """<?xml version="1.0" encoding="utf-8"?>
                   <html xmlns="http://www.w3.org/1999/xhtml"><head><title>$ch1Title</title></head>
                   <body><h1>$ch1Title</h1><p>Hello &amp; world.</p><p>Second&nbsp;paragraph.</p></body></html>"""
            )
            put(
                "OEBPS/Text/ch2.xhtml",
                """<?xml version="1.0" encoding="utf-8"?>
                   <html xmlns="http://www.w3.org/1999/xhtml"><head><title>第二章</title></head>
                   <body><h2>第二章 星星</h2><p>中文段落。</p><p>Another line&#x21;</p></body></html>"""
            )
            put(
                "OEBPS/Text/nav.xhtml",
                """<html><body><nav><ol><li>目录项</li></ol></nav></body></html>"""
            )
            // 大体积图片即使存在也应被跳过
            zip.putNextEntry(ZipEntry("OEBPS/Images/cover.jpg"))
            zip.write(ByteArray(2048) { 1 })
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    @Test
    fun parsesEpubMetadataSpineAndChapters() {
        val parsed = EpubParser.parse(buildEpub(), "fallback")
        assertEquals("小王子", parsed.title)
        assertEquals("圣埃克苏佩里", parsed.author)
        assertEquals(2, parsed.chapters.size)
        assertEquals("Chapter One", parsed.chapters[0].title)
        // 章节大标题不重复出现在正文段落里
        assertEquals(listOf("Hello & world.", "Second paragraph."), parsed.chapters[0].paragraphs.map { it.text })
        assertEquals("第二章 星星", parsed.chapters[1].title)
        assertEquals(listOf("中文段落。", "Another line!"), parsed.chapters[1].paragraphs.map { it.text })
        // 段落偏移与章节拼接文本对齐
        val ch = parsed.chapters[0]
        assertEquals(ch.text.indexOf("Second"), ch.paragraphs[1].startOffset)

        // nav 页面不会混入正文
        assertTrue(parsed.chapters.none { it.paragraphs.any { p -> p.text.contains("目录项") } })
    }

    @Test
    fun bookImporterParsesEpubAndTxt() {
        val epub = BookImporter.parse("prince.epub", buildEpub())
        assertEquals("EPUB", epub.format)
        assertEquals("小王子", epub.title)
        assertEquals("圣埃克苏佩里", epub.author)
        assertEquals(2, epub.book.chapters.size)
        assertTrue(epub.storedBytes.isNotEmpty())

        val txt = "第一章 清晨\n阳光照进窗户。\n第二段。".toByteArray(Charsets.UTF_8)
        val plain = BookImporter.parse("我的短文.txt", txt)
        assertEquals("TXT", plain.format)
        assertEquals("我的短文", plain.title)
        assertEquals(listOf("第一章 清晨"), plain.book.chapters.map { it.title })

        val invalid = "not a zip".toByteArray()
        try {
            BookImporter.parse("broken.epub", invalid)
            fail("损坏的 EPUB 应该抛出异常")
        } catch (e: IllegalArgumentException) {
            assertNotNull(e.message)
        }
    }

    @Test
    fun decodesHtmlEntitiesAndHeadingFallbacks() {
        assertEquals("A & B “引号” … 中", EpubParser.decodeEntities("A &amp; B &ldquo;引号&rdquo; &hellip; &#x4E2D;"))
        val r = EpubParser.extractHtml("<html><head><title>文章标题</title></head><body><p>第一段</p><p>第二段<br/>换行</p></body></html>")
        assertEquals("文章标题", r.pageTitle)
        assertEquals("", r.heading)
        assertEquals(listOf("第一段", "第二段", "换行"), r.paragraphs)
    }
}