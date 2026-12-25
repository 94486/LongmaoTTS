package com.longmao.tts.reader

import android.content.Context
import android.util.Log
import com.longmao.tts.App
import com.longmao.tts.audio.StreamingPlayer
import com.longmao.tts.core.PlaybackTuning
import com.longmao.tts.tts.VoxEngine
import com.longmao.tts.voice.EngineSelector
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.coroutines.coroutineContext

data class ReaderState(
    val loaded: Boolean = false,
    /** 按最近阅读时间倒序的书架/阅读历史。 */
    val library: List<BookMeta> = emptyList(),
    val currentBookId: String? = null,
    /** 是否正在文章阅读页；false 时显示书架与阅读历史。 */
    val opened: Boolean = false,
    val bookTitle: String = "",
    val author: String = "",
    val format: String = "",
    val chapterIndex: Int = 0,
    val chapterCount: Int = 0,
    val chapterTitle: String = "",
    val unitIndex: Int = 0,
    val unitCount: Int = 0,
    val paragraphIndex: Int = -1,
    val resumeOffset: Int = 0,
    /** 用于界面平滑进度展示的章节内字符偏移（块内按播放时间插值）；恢复播放仍用块首 resumeOffset。 */
    val progressOffset: Int = 0,
    val playing: Boolean = false,
    val paused: Boolean = false,
    val busy: Boolean = false,
    val finished: Boolean = false,
    val positionMs: Int = 0,
    val totalMs: Int = 0,
    val engineLabel: String = "",
    val voiceName: String = "",
    val error: String? = null
)

/**
 * 阅读/听书控制器（进程内单例，由前台服务保活）：
 * - 管理本地书架与阅读历史（TXT / EPUB），每本书独立保存源文件、章节和阅读进度；
 * - 按引擎选择分块（VoxCPM 64 字段落内打包 / Qwen 96 字跨短段均衡打包），逐块合成并即时追加到 StreamingPlayer，
 *   合成下一块的同时当前块在播放，实现整本书单会话边播边预合成；
 * - 通过播放位置到朗读单元的音频跨度映射，精确高亮当前段落并支持跨章节自动续播、拖动跳转。
 */
class ReaderController private constructor(app: Context) {
    private val appContext = app.applicationContext
    private val graph = (appContext as App).graph
    private val prefs = graph.prefs
    private val voiceStore = graph.voiceStore
    private val synth = graph.synth
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val player = StreamingPlayer(appContext)
    private val readerRoot = File(appContext.filesDir, "reader")
    private val libraryStore = ReaderLibrary(readerRoot)

    private val stateLock = Any()
    @Volatile
    var state: ReaderState = ReaderState()
        private set

    @Volatile
    private var book: ReaderBook? = null
    @Volatile
    private var loadedOnce = false
    private val library = ArrayList<BookMeta>()
    private var job: Job? = null
    @Volatile
    private var sessionId = 0L
    @Volatile
    private var pausedFlag = false

    private val audioLock = Any()
    private val spans = AudioSpanTimeline()
    private var totalAudioMs = 0

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val saveLock = Any()
    private var saveJob: Job? = null

    init {
        player.listener = object : StreamingPlayer.Listener {
            override fun onStreamProgress(positionMs: Int, totalMs: Int) = handleProgress(positionMs, totalMs)
            override fun onStreamCompleted() = handleChapterComplete()
            override fun onStreamFailed(message: String) {
                if (!state.playing && !state.busy) return
                player.stop()
                mutate { it.copy(playing = false, paused = false, busy = false, error = "播放失败：$message") }
                ReaderService.stop(appContext)
            }
        }
    }

    private inline fun mutate(transform: (ReaderState) -> ReaderState) {
        synchronized(stateLock) {
            state = transform(state)
        }
    }

    fun chapters(): List<ReaderChapter> = book?.chapters ?: emptyList()

    private fun readerVoxReady(): Boolean = graph.packManager.hasVox() && VoxEngine.isRuntimeSupported()

    private fun readerQwenReady(): Boolean = graph.packManager.hasQwen()

    /** 当前音色 + 章节文字下实际应使用的引擎：VoxCPM 不可用（缺原文 / 非中英文）时自动回退 Qwen3。 */
    private fun effectiveEngine(chapter: ReaderChapter?): String {
        val voice = prefs.activeVoiceId?.let { voiceStore.get(it) }?.takeIf { voiceStore.hasAudio(it) }
        return EngineSelector.resolve(
            preferred = prefs.synthEngine,
            voxReady = readerVoxReady(),
            qwenReady = readerQwenReady(),
            voice = voice,
            text = chapter?.text.orEmpty()
        ).engineId
    }

    /** 首次进入阅读页时读取本地书架与历史；只在 IO 线程调用。 */
    @Synchronized
    fun ensureLoaded() {
        if (loadedOnce) return
        loadedOnce = true
        val loaded = libraryStore.loadBooks().toMutableList()
        if (loaded.isEmpty()) migrateLegacy(loaded)
        library.clear()
        library.addAll(loaded.sortedByDescending { it.lastReadAt })
        val currentId = prefs.readerBookId.takeIf { id -> library.any { it.id == id } }
            ?: library.maxByOrNull { it.lastReadAt }?.id
        prefs.readerBookId = currentId.orEmpty()
        val meta = library.firstOrNull { it.id == currentId }
        mutate {
            it.copy(
                loaded = true,
                library = library.toList(),
                currentBookId = currentId,
                opened = false,
                bookTitle = meta?.title.orEmpty(),
                author = meta?.author.orEmpty(),
                format = meta?.format.orEmpty(),
                chapterIndex = meta?.progressChapter ?: 0,
                chapterCount = meta?.chapterCount ?: 0,
                chapterTitle = "",
                progressOffset = meta?.progressOffset ?: 0,
                resumeOffset = meta?.progressOffset ?: 0,
                finished = meta?.finished ?: false,
                error = null
            )
        }
    }

    /** 兼容旧版本的单一 current_book.txt：升级后自动迁移进书架，保留原章节与偏移进度。 */
    private fun migrateLegacy(target: MutableList<BookMeta>) {
        val old = libraryStore.legacyBookFile
        if (!old.isFile || old.length() <= 0L) return
        val raw = runCatching { old.readText() }.getOrNull() ?: return
        if (raw.isBlank()) return
        val title = prefs.readerBookTitle.ifBlank { "未命名" }
        val parsed = BookParser.parse(raw, title)
        if (parsed.chapters.isEmpty()) return
        val now = System.currentTimeMillis()
        val id = "legacy-$now"
        val meta = BookMeta.fromBook(id, title, parsed, "TXT", old.name, now).copy(
            progressChapter = prefs.readerChapter.coerceIn(0, parsed.chapters.lastIndex),
            progressOffset = prefs.readerOffset.coerceAtLeast(0),
            lastReadAt = now
        )
        if (libraryStore.writeSource(id, "TXT", raw.toByteArray(StandardCharsets.UTF_8))) {
            target.add(meta)
            saveLibraryNow(target)
            prefs.readerBookId = id
            old.delete()
        }
    }

    /** 打开书架中的某本书；showArticle=false 时只切换当前书不进入文章页。 */
    @Synchronized
    fun openBook(id: String, play: Boolean = false): Boolean {
        ensureLoaded()
        val meta = library.firstOrNull { it.id == id } ?: return false
        val sameBook = state.currentBookId == id && book != null
        if (!sameBook) {
            stopInternal(persist = false)
            val parsed = libraryStore.loadBook(meta)
            if (parsed == null || parsed.chapters.isEmpty()) {
                mutate { it.copy(opened = false, error = "《${meta.title}》本地文件缺失或已损坏，请重新导入") }
                return false
            }
            book = parsed
            prefs.readerBookId = id
            if (meta.finished) {
                val chIdx = parsed.chapters.lastIndex
                val chapter = parsed.chapters[chIdx]
                val units = BookParser.buildUnits(chapter, effectiveEngine(chapter))
                mutate {
                    it.copy(
                        currentBookId = id,
                        bookTitle = meta.title.ifBlank { parsed.title },
                        author = meta.author.ifBlank { parsed.author },
                        format = meta.format,
                        chapterIndex = chIdx,
                        chapterCount = parsed.chapters.size,
                        chapterTitle = chapter.title,
                        unitCount = units.size,
                        unitIndex = (units.size - 1).coerceAtLeast(0),
                        paragraphIndex = chapter.paragraphs.lastIndex,
                        resumeOffset = 0,
                        progressOffset = chapter.text.length,
                        finished = true,
                        positionMs = 0,
                        totalMs = 0,
                        error = null
                    )
                }
            } else {
                mutate {
                    it.copy(
                        currentBookId = id,
                        bookTitle = meta.title.ifBlank { parsed.title },
                        author = meta.author.ifBlank { parsed.author },
                        format = meta.format,
                        chapterCount = parsed.chapters.size,
                        error = null
                    )
                }
                applyChapterState(
                    meta.progressChapter.coerceIn(0, parsed.chapters.lastIndex),
                    meta.progressOffset,
                    persist = false,
                    finished = false
                )
            }
        }
        touchLastRead(id)
        mutate { it.copy(opened = true) }
        if (play) startPlayback()
        return true
    }

    /** 从通知或界面「继续阅读」进入当前书的文章页。 */
    @Synchronized
    fun openCurrent() {
        ensureLoaded()
        val id = state.currentBookId?.takeIf { cid -> library.any { it.id == cid } }
            ?: library.firstOrNull()?.id
            ?: return
        openBook(id, play = false)
    }

    /** 返回书架：不打断正在进行的后台朗读。 */
    fun closeBook() {
        mutate { it.copy(opened = false) }
    }

    /** 导入新书（IO 线程调用）：写入书架并切换到文章页，进度从第一章开始。 */
    @Synchronized
    fun importBook(imported: BookImporter.Imported): Boolean {
        ensureLoaded()
        stopInternal(persist = false)
        ReaderService.stop(appContext)
        val b = imported.book
        if (b.chapters.isEmpty()) {
            mutate { it.copy(loaded = true, error = "文件中没有可朗读的正文") }
            return false
        }
        val now = System.currentTimeMillis()
        val existing = library.firstOrNull {
            it.fileName == imported.fileName && it.format == imported.format && it.title == imported.title
        }
        val id = existing?.id ?: UUID.randomUUID().toString()
        val title = imported.title.ifBlank { existing?.title ?: "未命名" }
        val author = imported.author.ifBlank { existing?.author.orEmpty() }
        if (!libraryStore.writeSource(id, imported.format, imported.storedBytes)) {
            mutate { it.copy(error = "无法保存书籍文件，请检查可用存储空间") }
            return false
        }
        val meta = BookMeta.fromBook(id, title, b, imported.format, imported.fileName, now).copy(
            author = author,
            addedAt = existing?.addedAt ?: now,
            lastReadAt = now
        )
        library.removeAll { it.id == id }
        library.add(meta)
        library.sortByDescending { it.lastReadAt }
        saveLibraryNow()
        book = b
        prefs.readerBookId = id
        prefs.saveReaderProgress(0, 0)
        val firstChapter = b.chapters[0]
        val units = BookParser.buildUnits(firstChapter, effectiveEngine(firstChapter))
        mutate {
            it.copy(
                loaded = true,
                library = library.toList(),
                currentBookId = id,
                opened = true,
                bookTitle = title,
                author = author,
                format = imported.format,
                chapterIndex = 0,
                chapterCount = b.chapters.size,
                chapterTitle = firstChapter.title,
                unitCount = units.size,
                unitIndex = 0,
                paragraphIndex = units.firstOrNull()?.paragraphIndex ?: 0,
                resumeOffset = 0,
                progressOffset = 0,
                playing = false,
                paused = false,
                busy = false,
                finished = false,
                positionMs = 0,
                totalMs = 0,
                engineLabel = "",
                voiceName = "",
                error = null
            )
        }
        return true
    }

    /** 从书架删除一本书（同时删除本地源文件）；若在朗读会停止。 */
    @Synchronized
    fun deleteBook(id: String) {
        ensureLoaded()
        val isCurrent = state.currentBookId == id
        if (isCurrent) {
            stopInternal(persist = false)
            ReaderService.stop(appContext)
            book = null
        }
        library.removeAll { it.id == id }
        saveLibraryNow()
        libraryStore.deleteSource(id)
        if (isCurrent) {
            val nextId = library.maxByOrNull { it.lastReadAt }?.id
            prefs.readerBookId = nextId.orEmpty()
            mutate {
                it.copy(
                    library = library.toList(),
                    currentBookId = nextId,
                    opened = false,
                    bookTitle = "",
                    author = "",
                    format = "",
                    chapterIndex = 0,
                    chapterCount = 0,
                    chapterTitle = "",
                    unitIndex = 0,
                    unitCount = 0,
                    paragraphIndex = -1,
                    resumeOffset = 0,
                    progressOffset = 0,
                    playing = false,
                    paused = false,
                    busy = false,
                    finished = false,
                    positionMs = 0,
                    totalMs = 0,
                    error = null
                )
            }
        } else {
            mutate { it.copy(library = library.toList()) }
        }
    }

    /** 切换章节；如果原先正在朗读则从新章节开头继续。 */
    fun selectChapter(index: Int, play: Boolean = false) {
        val b = book ?: return
        val idx = index.coerceIn(0, b.chapters.lastIndex)
        val wasPlaying = state.playing || state.busy
        stopInternal(persist = false)
        applyChapterState(idx, 0, persist = true, finished = false)
        if (play || wasPlaying) startPlayback()
    }

    fun nextChapter(play: Boolean = false) = selectChapter(state.chapterIndex + 1, play)

    fun prevChapter(play: Boolean = false) = selectChapter(state.chapterIndex - 1, play)

    /** 点击正文段落：从该段开头开始朗读。 */
    fun playFromParagraph(paragraphIndex: Int) {
        val chapter = book?.chapters?.getOrNull(state.chapterIndex) ?: return
        val para = chapter.paragraphs.getOrNull(paragraphIndex) ?: return
        stopInternal(persist = false)
        applyChapterState(state.chapterIndex, para.startOffset, persist = true, finished = false, exactStart = true)
        startPlayback()
    }

    /** 拖动进度条：按当前章节字符比例跳转；之前在播放则从新位置继续播放。 */
    fun seekToFraction(fraction: Float) {
        val b = book ?: return
        val chapter = b.chapters.getOrNull(state.chapterIndex) ?: return
        val offset = (chapter.text.length * fraction.coerceIn(0f, 1f)).toInt()
        val wasPlaying = state.playing || state.busy
        stopInternal(persist = false)
        applyChapterState(state.chapterIndex, offset, persist = true, finished = false)
        if (wasPlaying) startPlayback()
    }

    private fun applyChapterState(
        chapterIndex: Int,
        offset: Int,
        persist: Boolean,
        finished: Boolean,
        exactStart: Boolean = false
    ) {
        val b = book ?: return
        val chapter = b.chapters.getOrNull(chapterIndex) ?: return
        val units = BookParser.buildUnits(chapter, effectiveEngine(chapter))
        val startUnit = units.indexOfFirst { it.endOffset > offset }.let { if (it < 0) 0 else it }
        val selected = units.getOrNull(startUnit)
        // 普通续播/拖动仍从单元开头起播（避免从句子中间切开）；点击短段落时允许从该段精确偏移起播
        val resume = if (exactStart) {
            offset.coerceIn(0, chapter.text.length)
        } else {
            selected?.startOffset ?: offset.coerceIn(0, chapter.text.length)
        }
        val progress = if (finished) chapter.text.length else resume
        val para = if (exactStart) {
            chapter.paragraphs.indexOfFirst { offset < it.startOffset + it.text.length }
                .let { if (it < 0) chapter.paragraphs.lastIndex.coerceAtLeast(0) else it }
        } else {
            selected?.paragraphIndex ?: 0
        }
        mutate {
            it.copy(
                chapterIndex = chapterIndex,
                chapterTitle = chapter.title,
                unitCount = units.size,
                unitIndex = startUnit,
                paragraphIndex = para,
                resumeOffset = resume,
                progressOffset = progress,
                finished = finished,
                positionMs = 0,
                totalMs = 0,
                error = null
            )
        }
        if (persist) persistProgress(chapterIndex, resume, finished, immediate = true)
    }

    /** 播放 / 暂停 / 继续的统一入口。 */
    @Synchronized
    fun togglePause() {
        val s = state
        if (!s.playing) {
            startPlayback()
            return
        }
        if (s.paused) {
            pausedFlag = false
            player.resume()
            mutate { it.copy(paused = false) }
        } else {
            pausedFlag = true
            player.pause()
            mutate { it.copy(paused = true) }
        }
        ReaderService.update(appContext)
    }

    @Synchronized
    fun startPlayback() {
        ensureLoaded()
        val b = book ?: return
        if (b.chapters.isEmpty()) return
        if (state.finished) {
            // 读完后的「重新朗读」：从头开始并清除已读完标记
            stopInternal(persist = false)
            applyChapterState(0, 0, persist = true, finished = false)
        }
        val voiceId = prefs.activeVoiceId
        val voice = voiceId?.let { voiceStore.get(it) }
        if (voice == null || !voiceStore.hasAudio(voice)) {
            mutate { it.copy(error = "还没有可用音色，请先到「音色」页新建或导入一个音色") }
            return
        }
        val engineId = run {
            val text = b.chapters.getOrNull(state.chapterIndex.coerceIn(0, b.chapters.size - 1))?.text.orEmpty()
            val choice = EngineSelector.resolve(prefs.synthEngine, readerVoxReady(), readerQwenReady(), voice, text)
            if (choice.fellBack) {
                Log.i("LongmaoReader", "engine fallback ${prefs.synthEngine} -> ${choice.engineId}: ${choice.fallbackReason}")
            }
            choice.engineId
        }
        val speed = prefs.speed
        val chapterIdx = state.chapterIndex.coerceIn(0, b.chapters.size - 1)
        val offset = state.resumeOffset.coerceAtLeast(0)
        beginSession(chapterIdx, offset, voice, engineId, speed)
    }

    @Synchronized
    fun stop() {
        stopInternal(persist = true)
        ReaderService.stop(appContext)
    }

    private fun stopInternal(persist: Boolean) {
        sessionId++
        job?.cancel()
        job = null
        pausedFlag = false
        runCatching { player.stop() }
        synchronized(audioLock) {
            spans.clear()
            totalAudioMs = 0
        }
        val s = state
        if (persist && s.chapterCount > 0 && s.currentBookId != null) {
            persistProgress(s.chapterIndex, s.resumeOffset, s.finished, immediate = true)
        }
        mutate {
            it.copy(playing = false, paused = false, busy = false, positionMs = 0, totalMs = 0)
        }
    }

    @Synchronized
    private fun beginSession(chapterIndex: Int, startOffset: Int, voice: VoiceProfile, engineId: String, speed: Float) {
        val session = ++sessionId
        job?.cancel()
        pausedFlag = false
        runCatching { player.stop() }
        synchronized(audioLock) {
            spans.clear()
            totalAudioMs = 0
        }
        val engineLabel = if (engineId == VoiceCompat.ENGINE_QWEN3) "Qwen3-TTS" else "VoxCPM 1.5"
        val vox = engineId == VoiceCompat.ENGINE_VOXCPM
        val prebuffer = if (engineId == VoiceCompat.ENGINE_QWEN3) {
            PlaybackTuning.QWEN_READER_PREBUFFER_MS
        } else {
            PlaybackTuning.VOX_READER_PREBUFFER_MS
        }
        val bufferMs = if (vox) {
            PlaybackTuning.VOX_STREAM_BUFFER_MS
        } else {
            PlaybackTuning.QWEN_STREAM_BUFFER_MS
        }
        val outRate = if (vox) com.longmao.tts.tts.VoxEngine.SAMPLE_RATE else StreamingPlayer.SAMPLE_RATE
        player.start(outRate, prebuffer, bufferMs)
        persistProgress(chapterIndex, startOffset, finished = false, immediate = true)
        mutate {
            it.copy(
                playing = true,
                paused = false,
                busy = true,
                finished = false,
                chapterIndex = chapterIndex,
                unitIndex = 0,
                paragraphIndex = 0,
                resumeOffset = startOffset,
                progressOffset = startOffset,
                positionMs = 0,
                totalMs = 0,
                engineLabel = engineLabel,
                voiceName = voice.name,
                error = null
            )
        }
        ReaderService.start(appContext)
        job = scope.launch {
            runSession(session, chapterIndex, startOffset, voice, engineId, speed)
        }
    }

    private suspend fun runSession(
        session: Long,
        startChapter: Int,
        startOffset: Int,
        voice: VoiceProfile,
        engineId: String,
        speed: Float
    ) {
        val b = book ?: return
        var emittedAny = false
        for (chIdx in startChapter until b.chapters.size) {
            if (session != sessionId) return
            val chapter = b.chapters.getOrNull(chIdx) ?: continue
            val units = BookParser.buildUnits(chapter, engineId)
            if (units.isEmpty()) continue
            val from = if (chIdx == startChapter) {
                units.indexOfFirst { it.endOffset > startOffset }.let { if (it < 0) 0 else it }
            } else 0
            val firstUnit = if (chIdx == startChapter && startOffset > units[from].startOffset) {
                units[from].sliceFrom(startOffset)
            } else {
                units[from]
            }
            if (chIdx == startChapter) {
                withContext(Dispatchers.Main) {
                    if (session != sessionId) return@withContext
                    mutate {
                        it.copy(
                            chapterTitle = chapter.title,
                            unitCount = units.size,
                            unitIndex = from,
                            paragraphIndex = firstUnit.paragraphIndex,
                            resumeOffset = firstUnit.startOffset
                        )
                    }
                    ReaderService.update(appContext)
                }
            }
            for (i in from until units.size) {
                if (session != sessionId) return
                while (pausedFlag) {
                    if (session != sessionId) return
                    delay(60)
                }
                // 预合成节流：最多领先播放位置约 45 秒（约 3 个合成块），既保证章节交界处提前合成下一章，
                // 又避免整本书 PCM 同时堆积在内存里
                while (true) {
                    if (session != sessionId) return
                    while (pausedFlag) {
                        if (session != sessionId) return
                        delay(60)
                    }
                    val aheadMs = synchronized(audioLock) { totalAudioMs - state.positionMs }
                    if (aheadMs <= MAX_AHEAD_MS) break
                    delay(120)
                }
                coroutineContext.ensureActive()
                val unit = if (chIdx == startChapter && i == from) firstUnit else units[i]
                var firstPacket = true
                try {
                    synth.synthesize(
                        text = unit.text,
                        voice = voice,
                        speed = speed,
                        engineId = engineId,
                        onUpdate = {},
                        stream = true,
                        onAudio = audio@{ pkt ->
                            if (session != sessionId) return@audio
                            val extraGap = if (firstPacket && emittedAny) BookParser.gapMs(unit) else 0
                            firstPacket = false
                            emittedAny = true
                            appendPacket(
                                session, chIdx, chapter.title, units.size, i, unit,
                                pkt.samples, pkt.sampleRate, pkt.gapBeforeMs + extraGap
                            )
                        }
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Throwable) {
                    withContext(Dispatchers.Main) {
                        if (session == sessionId) {
                            runCatching { player.stop() }
                            mutate {
                                it.copy(
                                    playing = false,
                                    paused = false,
                                    busy = false,
                                    error = e.message ?: "朗读失败"
                                )
                            }
                            ReaderService.stop(appContext)
                        }
                    }
                    return
                }
            }
        }
        withContext(Dispatchers.Main) {
            if (session == sessionId) {
                mutate { it.copy(busy = false) }
                player.markFinished()
                ReaderService.update(appContext)
            }
        }
    }

    private fun appendPacket(
        session: Long,
        chapterIndex: Int,
        chapterTitle: String,
        chapterUnitCount: Int,
        unitIndex: Int,
        unit: ReadingUnit,
        samples: FloatArray,
        sampleRate: Int,
        gapMs: Int
    ) {
        if (samples.isEmpty()) return
        synchronized(audioLock) {
            if (session != sessionId) return
            val rate = if (sampleRate > 0) sampleRate else StreamingPlayer.SAMPLE_RATE
            val actualGap = if (totalAudioMs > 0) gapMs.coerceAtLeast(0) else 0
            val durMs = ((samples.size.toLong() * 1000L) / rate).toInt().coerceAtLeast(1)
            val start = totalAudioMs + actualGap
            val end = start + durMs
            val last = spans.last()
            if (last != null && last.chapterIndex == chapterIndex && last.unitIndex == unitIndex && last.endMs <= start + 2) {
                spans.replaceLast(last.copy(endMs = end, endOffset = unit.endOffset))
            } else {
                spans.add(
                    AudioSpan(
                        chapterIndex, chapterTitle, chapterUnitCount, unitIndex,
                        unit.paragraphIndex, start, end, unit.startOffset, unit.endOffset, unit.segments
                    )
                )
            }
            totalAudioMs = end
            player.append(samples, actualGap)
        }
    }

    private fun handleProgress(positionMs: Int, totalMs: Int) {
        val s = state
        if (!s.playing) return
        var span: AudioSpan? = null
        synchronized(audioLock) {
            span = spans.locate(positionMs)
        }
        val sp = span
        val unitIndex = sp?.unitIndex ?: -1
        var para = sp?.paragraphIndex ?: -1
        val startOffset = sp?.startOffset ?: -1
        val chIdx = sp?.chapterIndex ?: -1
        val chTitle = sp?.chapterTitle.orEmpty()
        val chUnitCount = sp?.chapterUnitCount ?: 0
        val spanEndOffset = sp?.endOffset ?: 0
        val spanStartMs = sp?.startMs ?: 0
        val spanEndMs = sp?.endMs ?: 0
        if (unitIndex >= 0) {
            val spanDur = (spanEndMs - spanStartMs).coerceAtLeast(1)
            val frac = ((positionMs - spanStartMs).toFloat() / spanDur).coerceIn(0f, 1f)
            var progressOffset = startOffset + ((spanEndOffset - startOffset).coerceAtLeast(0) * frac).toInt()
            val segs = sp?.segments.orEmpty()
            if (segs.isNotEmpty()) {
                val totalSegChars = segs.sumOf { (it.textEnd - it.textStart).coerceAtLeast(0) }.coerceAtLeast(1)
                val segPos = (frac * totalSegChars).toInt().coerceIn(0, totalSegChars - 1)
                var acc = 0
                var chosen = segs.last()
                var inSeg = 0
                for (seg in segs) {
                    val len = (seg.textEnd - seg.textStart).coerceAtLeast(0)
                    if (segPos < acc + len) {
                        chosen = seg
                        inSeg = segPos - acc
                        break
                    }
                    acc += len
                }
                val segTextLen = (chosen.textEnd - chosen.textStart).coerceAtLeast(1)
                val segCharLen = (chosen.endOffset - chosen.startOffset).coerceAtLeast(0)
                progressOffset = chosen.startOffset + (segCharLen * inSeg / segTextLen)
                para = chosen.paragraphIndex
            }
            val changed = s.chapterIndex != chIdx || s.unitIndex != unitIndex || s.paragraphIndex != para
            mutate {
                it.copy(
                    chapterIndex = chIdx,
                    chapterTitle = chTitle,
                    unitCount = chUnitCount,
                    unitIndex = unitIndex,
                    paragraphIndex = para,
                    resumeOffset = startOffset,
                    progressOffset = progressOffset,
                    finished = false,
                    positionMs = positionMs,
                    totalMs = totalMs
                )
            }
            if (changed) persistProgress(chIdx, startOffset, finished = false)
        } else {
            mutate { it.copy(positionMs = positionMs, totalMs = totalMs) }
        }
    }

    /** 整本书音频播完：停在书末并关闭前台服务。 */
    private fun handleChapterComplete() {
        val s = state
        if (!s.playing) return
        val lastChapterLen = book?.chapters?.getOrNull(s.chapterIndex)?.text?.length ?: 0
        persistProgress(s.chapterIndex, lastChapterLen, finished = true, immediate = true)
        mutate {
            it.copy(
                playing = false,
                paused = false,
                busy = false,
                finished = true,
                positionMs = s.totalMs,
                resumeOffset = 0,
                progressOffset = lastChapterLen,
                error = null
            )
        }
        ReaderService.stop(appContext)
    }

    /** 把进度写入书架元信息与旧版偏好，供书架历史展示。 */
    @Synchronized
    private fun persistProgress(chapter: Int, offset: Int, finished: Boolean, immediate: Boolean = false) {
        val id = state.currentBookId ?: return
        prefs.saveReaderProgress(chapter, offset)
        val idx = library.indexOfFirst { it.id == id }
        if (idx < 0) return
        val old = library[idx]
        val now = System.currentTimeMillis()
        library[idx] = old.copy(
            progressChapter = chapter.coerceAtLeast(0),
            progressOffset = offset.coerceAtLeast(0),
            lastReadAt = now,
            finished = finished
        )
        library.sortByDescending { it.lastReadAt }
        mutate { it.copy(library = library.toList()) }
        val snapshot = library.toList()
        if (immediate) {
            // 跳转/停止/读完保持同步落盘语义，避免进程随后被回收时丢失关键进度。
            saveLibraryNow(snapshot)
        } else {
            scheduleLibrarySave(snapshot)
        }
    }

    /** 关键节点同步落盘前取消尚未执行的去抖写，避免旧快照覆盖新状态。 */
    private fun saveLibraryNow(books: List<BookMeta> = library.toList()) {
        synchronized(saveLock) {
            saveJob?.cancel()
            saveJob = null
            libraryStore.saveBooks(books)
        }
    }

    /**
     * 播放中按单元切换时的书架进度落盘：去抖后异步写入，避免在播放回调线程
     * 同步编码并写 library.json；跳转/停止/读完仍走 [saveLibraryNow]。
     */
    private fun scheduleLibrarySave(snapshot: List<BookMeta>) {
        synchronized(saveLock) {
            saveJob?.cancel()
            saveJob = ioScope.launch {
                delay(LIBRARY_SAVE_DEBOUNCE_MS)
                libraryStore.saveBooks(snapshot)
            }
        }
    }

    /** 仅刷新最近阅读时间，不改动进度与读完状态。 */
    private fun touchLastRead(id: String) {
        val idx = library.indexOfFirst { it.id == id }
        if (idx < 0) return
        library[idx] = library[idx].copy(lastReadAt = System.currentTimeMillis())
        library.sortByDescending { it.lastReadAt }
        saveLibraryNow()
        mutate { it.copy(library = library.toList()) }
    }

    companion object {
        /** 预合成最多领先当前播放位置约 45 秒：覆盖 2–3 个 64 字块（含章节交界），同时限制 PCM 内存。 */
        private const val MAX_AHEAD_MS = 45_000

        /** 播放中进度变化的书架落盘去抖窗口；关键节点会走 immediate 分支。 */
        private const val LIBRARY_SAVE_DEBOUNCE_MS = 750L

        @Volatile
        private var instance: ReaderController? = null

        fun get(context: Context): ReaderController {
            return instance ?: synchronized(this) {
                instance ?: ReaderController(context.applicationContext).also { instance = it }
            }
        }
    }
}