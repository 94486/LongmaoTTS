package com.longmao.tts.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ReaderLibraryTest {
    @Test
    fun bookMetaCodecRoundTripsAndProgressFraction() {
        val book = BookMeta(
            id = "b1",
            title = "测试书",
            author = "作者",
            format = "EPUB",
            fileName = "test.epub",
            chapterCount = 2,
            chapterLengths = listOf(100, 100),
            progressChapter = 1,
            progressOffset = 50,
            lastReadAt = 123456L,
            addedAt = 100L,
            finished = false
        )
        assertEquals(0.75f, book.progressFraction(), 0.0001f)
        assertEquals(1f, book.copy(finished = true).progressFraction(), 0.0001f)
        assertEquals(0.5f, book.chapterFraction(), 0.0001f)

        val decoded = BookMetaCodec.decode(BookMetaCodec.encode(listOf(book, book.copy(id = "b2", finished = true))))
        assertEquals(2, decoded.size)
        val first = decoded[0]
        assertEquals("b1", first.id)
        assertEquals("测试书", first.title)
        assertEquals("作者", first.author)
        assertEquals("EPUB", first.format)
        assertEquals(listOf(100, 100), first.chapterLengths)
        assertEquals(1, first.progressChapter)
        assertEquals(50, first.progressOffset)
        assertEquals(123456L, first.lastReadAt)
        assertTrue(decoded[1].finished)
    }

    @Test
    fun librarySavesSourcesAndRemovesThem() {
        val dir = Files.createTempDirectory("longmao-reader-test").toFile()
        try {
            val lib = ReaderLibrary(dir)
            val now = System.currentTimeMillis()
            val raw = "第一章 开始\n这是正文。\n第二段。"
            val parsed = BookParser.parse(raw, "本地书")
            val meta = BookMeta.fromBook("id_1", "本地书", parsed, "TXT", "book.txt", now)
                .copy(progressChapter = 0, progressOffset = 2, lastReadAt = now)

            assertTrue(lib.writeSource(meta.id, "TXT", raw.toByteArray(Charsets.UTF_8)))
            assertTrue(lib.saveBooks(listOf(meta)))
            val loaded = lib.loadBooks()
            assertEquals(1, loaded.size)
            assertEquals(meta, loaded[0])

            val restored = lib.loadBook(meta)
            assertNotNull(restored)
            assertEquals("本地书", restored!!.title)
            assertEquals(parsed.chapters.size, restored.chapters.size)
            assertEquals(parsed.chapters[0].text, restored.chapters[0].text)

            assertTrue(lib.deleteSource(meta.id))
            assertNull(lib.loadBook(meta))
            // 损坏的 library.json 不导致崩溃，返回空书架
            java.io.File(dir, "library.json").writeText("{broken")
            assertTrue(lib.loadBooks().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}