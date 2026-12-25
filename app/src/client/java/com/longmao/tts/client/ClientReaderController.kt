package com.longmao.tts.client

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.longmao.tts.audio.StreamingPlayer
import com.longmao.tts.core.AudioMath
import com.longmao.tts.reader.BookImporter
import com.longmao.tts.reader.BookMeta
import com.longmao.tts.reader.BookParser
import com.longmao.tts.reader.ReaderBook
import com.longmao.tts.reader.ReaderLibrary
import com.longmao.tts.share.ShareClient
import com.longmao.tts.share.ShareProtocol
import com.longmao.tts.voice.VoiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

data class ClientReaderState(
    val bookId: String? = null,
    val bookTitle: String = "",
    val chapterIndex: Int = 0,
    val chapterCount: Int = 0,
    val chapterTitle: String = "",
    val playing: Boolean = false,
    val paused: Boolean = false,
    val busy: Boolean = false,
    val positionMs: Int = 0,
    val totalMs: Int = 0,
    val chapterPositionMs: Int = 0,
    val chapterTotalMs: Int = 0,
    val engineLabel: String = "",
    val finished: Boolean = false,
    val error: String? = null
)

/** 本次朗读会话中某一章在整段播放时间轴上的区间（含章间停顿）。 */
private data class ClientChapterSpan(
    val chapterIndex: Int,
    val startMs: Int,
    val endMs: Int
)

/**
 * 客户端阅读连续朗读控制器：把章节按 64 字单元切分，逐个单元通过局域网请求服务端合成并流式播放；
 * 播放过程中预合成约 45 秒音频，章节结束后自动接下一章。与本地阅读控制器不同，这里没有本地引擎/音色依赖。
 */
class ClientReaderController private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = ClientPrefs(app)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val player = StreamingPlayer(app)
    private val stateLock = Any()
    private val listeners = CopyOnWriteArrayList<(ClientReaderState) -> Unit>()

    val library = ReaderLibrary(File(app.filesDir, "reader"))

    @Volatile
    var state = ClientReaderState()
        private set

    @Volatile
    private var sessionId = 0
    private var job: Job? = null

    @Volatile
    private var book: ReaderBook? = null

    @Volatile
    private var meta: BookMeta? = null

    @Volatile
    private var producedMs = 0

    @Volatile
    private var chapterSpans: List<ClientChapterSpan> = emptyList()

    @Volatile
    private var sessionRate = 0

    @Volatile
    private var sessionCompletedAll = false

    private var openToken = 0

    init {
        player.listener = object : StreamingPlayer.Listener {
            override fun onStreamProgress(positionMs: Int, totalMs: Int) {
                val spans = chapterSpans
                val span = spans.lastOrNull { positionMs >= it.startMs && positionMs < it.endMs }
                    ?: spans.lastOrNull { positionMs >= it.endMs }
                    ?: spans.firstOrNull()
                val prevChapter = state.chapterIndex
                update { s ->
                    val base = s.copy(
                        positionMs = positionMs,
                        totalMs = maxOf(totalMs, s.totalMs)
                    )
                    if (span == null) {
                        base
                    } else {
                        val ch = span.chapterIndex
                        val local = (positionMs - span.startMs)
                            .coerceIn(0, (span.endMs - span.startMs).coerceAtLeast(0))
                        base.copy(
                            chapterIndex = ch,
                            chapterTitle = book?.chapters?.getOrNull(ch)?.title ?: s.chapterTitle,
                            chapterPositionMs = local,
                            chapterTotalMs = (span.endMs - span.startMs).coerceAtLeast(0)
                        )
                    }
                }
                if (span != null && span.chapterIndex != prevChapter && state.playing) {
                    saveProgress(span.chapterIndex, 0)
                }
            }

            override fun onStreamStateChanged(playing: Boolean, paused: Boolean) {
                update { if (it.playing) it.copy(paused = paused) else it }
            }

            override fun onStreamCompleted() {
                val wasPlaying = state.playing
                val lastIndex = book?.chapters?.lastIndex ?: -1
                val completedAll = wasPlaying && sessionCompletedAll && lastIndex >= 0
                update {
                    it.copy(
                        playing = false,
                        paused = false,
                        busy = false,
                        finished = completedAll,
                        chapterPositionMs = if (completedAll) it.chapterTotalMs else it.chapterPositionMs
                    )
                }
                ClientReaderService.stop(app)
                if (completedAll) {
                    saveProgress(lastIndex, 0, finished = true)
                }
            }

            override fun onStreamFailed(message: String) {
                fail("播放失败：$message")
            }
        }
    }

    fun addListener(l: (ClientReaderState) -> Unit) {
        listeners.addIfAbsent(l)
        main.post { l(state) }
    }

    fun removeListener(l: (ClientReaderState) -> Unit) {
        listeners.remove(l)
    }

    private fun update(transform: (ClientReaderState) -> ClientReaderState) {
        val next: ClientReaderState
        synchronized(stateLock) {
            next = transform(state)
            state = next
        }
        main.post { for (l in listeners) runCatching { l(next) } }
    }

    fun books(): List<BookMeta> = library.loadBooks().sortedByDescending { it.lastReadAt }

    /** 导入书籍（阻塞，需在 IO 线程调用）。 */
    @Throws(IOException::class)
    fun importBook(uri: Uri): BookMeta {
        val imported = BookImporter.read(app, uri)
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val m = BookMeta.fromBook(id, imported.title, imported.book, imported.format, imported.fileName, System.currentTimeMillis())
        if (!library.writeSource(id, imported.format, imported.storedBytes)) throw IOException("保存书籍文件失败")
        library.saveBooks(library.loadBooks() + m)
        return m
    }

    fun deleteBook(m: BookMeta) {
        library.deleteSource(m.id)
        library.saveBooks(library.loadBooks().filter { it.id != m.id })
        if (meta?.id == m.id) closeBook()
    }

    fun openBook(m: BookMeta, onLoaded: ((Boolean) -> Unit)? = null) {
        val token = ++openToken
        stop()
        book = null
        meta = null
        update { ClientReaderState() }
        scope.launch {
            val b = library.loadBook(m)
            if (token != openToken) return@launch
            if (b == null || b.chapters.isEmpty()) {
                main.post { onLoaded?.invoke(false) }
                return@launch
            }
            book = b
            meta = m
            prefs.lastBookId = m.id
            val ch = m.progressChapter.coerceIn(0, b.chapters.size - 1)
            update {
                ClientReaderState(
                    bookId = m.id,
                    bookTitle = b.title.ifBlank { m.title },
                    chapterIndex = ch,
                    chapterCount = b.chapters.size,
                    chapterTitle = b.chapters[ch].title,
                    finished = m.finished
                )
            }
            main.post { onLoaded?.invoke(true) }
        }
    }

    fun closeBook() {
        openToken++
        stop()
        book = null
        meta = null
        update { ClientReaderState() }
    }

    fun currentContent(): String = book?.chapters?.getOrNull(state.chapterIndex)?.text ?: ""

    fun currentChapterTitle(): String = book?.chapters?.getOrNull(state.chapterIndex)?.title ?: ""

    fun startPlayback(fromChapter: Int? = null) {
        val b = book ?: return
        val m = meta ?: return
        if (state.playing) return
        if (b.chapters.isEmpty()) return
        val replaying = fromChapter == null && state.finished
        val startCh = when {
            fromChapter != null -> fromChapter.coerceIn(0, b.chapters.size - 1)
            // 已读完的书再次点「重读」：从第一章重新开始，而不是重播最后一章
            replaying -> 0
            else -> state.chapterIndex.coerceIn(0, b.chapters.size - 1)
        }
        val sid = ++sessionId
        job?.cancel()
        producedMs = 0
        chapterSpans = emptyList()
        sessionRate = 0
        sessionCompletedAll = false
        ClientReaderService.start(app, b.title.ifBlank { m.title })
        update {
            it.copy(
                playing = true, paused = false, busy = true, finished = false, error = null,
                chapterIndex = startCh, chapterTitle = b.chapters[startCh].title,
                positionMs = 0, totalMs = 0,
                chapterPositionMs = 0, chapterTotalMs = 0
            )
        }
        if (replaying) saveProgress(startCh, 0, finished = false)
        job = scope.launch {
            try {
                if (!ClientSession.ensureConnected(app)) {
                    fail(ClientSession.lastError ?: "尚未连接服务端，请到「连接」页连接后再朗读")
                    return@launch
                }
                var ch = startCh
                var anyAudio = false
                while (sid == sessionId && ch < b.chapters.size) {
                    ensureActive()
                    val chapter = b.chapters[ch]
                    val units = BookParser.buildUnits(chapter, VoiceCompat.ENGINE_VOXCPM)
                    for (unit in units) {
                        if (sid != sessionId) break
                        ensureActive()
                        // 预合成领先约 45 秒，避免长时间占用服务端导致无法响应停止/切换
                        while (sid == sessionId && producedMs - state.positionMs > MAX_AHEAD_MS) {
                            delay(120)
                            ensureActive()
                        }
                        if (sid != sessionId) break
                        if (unit.text.isBlank()) continue
                        var firstChunk = true
                        val unitGap = BookParser.gapMs(unit)
                        ClientSession.synth(app, unit.text, object : ShareClient.Listener {
                            override fun onBegin(sampleRate: Int, engineId: String, engineLabel: String) {
                                update { it.copy(engineLabel = engineLabel, busy = false) }
                            }

                            override fun onAudio(samples: FloatArray, sampleRate: Int, gapMs: Int) {
                                // 已停止/切章时不追加，但继续读完本次响应，保持 TCP 帧序（同时已发 cancel 让服务端尽快结束）
                                if (sid != sessionId) return
                                if (samples.isEmpty()) return
                                anyAudio = true
                                if (sessionRate <= 0) {
                                    sessionRate = if (sampleRate > 0) sampleRate else 44100
                                    player.start(sessionRate, prebufferMs = 1200, bufferMs = 1200)
                                }
                                val pcm = if (sampleRate > 0 && sampleRate != sessionRate) {
                                    AudioMath.resample(samples, sampleRate, sessionRate)
                                } else samples
                                val gap = if (firstChunk) gapMs + unitGap else gapMs
                                firstChunk = false
                                val gapEffective = if (producedMs > 0) gap else 0
                                val chunkStart = producedMs + gapEffective
                                producedMs = chunkStart + AudioMath.msForSamples(pcm.size, sessionRate)
                                recordChapterSpan(ch, chunkStart, producedMs)
                                player.append(pcm, gapBeforeMs = gap)
                            }
                        })
                        if (sid != sessionId) break
                    }
                    if (sid != sessionId) break
                    ch++
                }
                if (sid == sessionId) {
                    if (!anyAudio) {
                        fail("没有可朗读的正文")
                    } else {
                        sessionCompletedAll = true
                        player.markFinished()
                    }
                }
            } catch (_: CancellationException) {
                // 用户停止/切换章节
            } catch (e: ShareClient.ShareException) {
                if (e.code != ShareProtocol.ERR_CANCELLED && sid == sessionId) fail(e.message ?: "合成失败")
            } catch (e: Throwable) {
                if (sid == sessionId) fail(e.message ?: "朗读失败")
            }
        }
    }

    fun togglePause() {
        if (!state.playing) return
        if (state.paused) {
            player.resume()
            update { it.copy(paused = false) }
        } else {
            // 首段音频到达前 AudioTrack 尚未启动，此时暂停没有意义，避免出现“已暂停但还在准备”的状态
            if (!player.isActive) return
            player.pause()
            update { it.copy(paused = true) }
        }
    }

    fun stop() {
        val wasPlaying = state.playing
        sessionId++
        sessionCompletedAll = false
        job?.cancel()
        job = null
        if (wasPlaying) {
            ClientSession.cancel()
            runCatching { player.stop() }
        }
        producedMs = 0
        chapterSpans = emptyList()
        sessionRate = 0
        ClientReaderService.stop(app)
        if (wasPlaying || state.busy || state.paused) {
            update { it.copy(playing = false, paused = false, busy = false) }
        }
        if (meta != null && wasPlaying) saveProgress(state.chapterIndex, 0)
    }

    private fun fail(message: String) {
        sessionId++
        sessionCompletedAll = false
        job = null
        producedMs = 0
        chapterSpans = emptyList()
        ClientSession.cancel()
        runCatching { player.stop() }
        ClientReaderService.stop(app)
        update { it.copy(playing = false, paused = false, busy = false, finished = false, error = message) }
    }

    fun jumpChapter(delta: Int) {
        val b = book ?: return
        val target = (state.chapterIndex + delta).coerceIn(0, (b.chapters.size - 1).coerceAtLeast(0))
        if (target == state.chapterIndex) return
        val wasPlaying = state.playing
        stop()
        update {
            it.copy(
                chapterIndex = target,
                chapterTitle = b.chapters.getOrNull(target)?.title ?: "",
                positionMs = 0, totalMs = 0,
                chapterPositionMs = 0, chapterTotalMs = 0,
                finished = false,
                error = null
            )
        }
        saveProgress(target, 0)
        if (wasPlaying) startPlayback(target)
    }

    private fun recordChapterSpan(chapter: Int, startMs: Int, endMs: Int) {
        synchronized(stateLock) {
            val list = chapterSpans
            val last = list.lastOrNull()
            chapterSpans = if (last != null && last.chapterIndex == chapter && last.endMs == startMs) {
                list.dropLast(1) + last.copy(endMs = endMs)
            } else {
                list + ClientChapterSpan(chapter, startMs, endMs)
            }
        }
    }

    private fun saveProgress(chapter: Int, offset: Int, finished: Boolean = false) {
        val m = meta ?: return
        val list = library.loadBooks().toMutableList()
        val idx = list.indexOfFirst { it.id == m.id }
        if (idx < 0) return
        val updated = list[idx].copy(
            progressChapter = chapter,
            progressOffset = offset,
            lastReadAt = System.currentTimeMillis(),
            finished = finished
        )
        list[idx] = updated
        if (library.saveBooks(list)) meta = updated
    }

    companion object {
        private const val MAX_AHEAD_MS = 45_000

        @Volatile
        private var instance: ClientReaderController? = null

        fun get(context: Context): ClientReaderController =
            instance ?: synchronized(this) {
                instance ?: ClientReaderController(context.applicationContext).also { instance = it }
            }
    }
}