package com.longmao.tts.ui

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.longmao.tts.App
import com.longmao.tts.R
import com.longmao.tts.databinding.FragmentReaderBinding
import com.longmao.tts.reader.BookImporter
import com.longmao.tts.reader.BookMeta
import com.longmao.tts.reader.ReaderController
import com.longmao.tts.reader.ReaderParagraph
import com.longmao.tts.reader.ReaderState
import com.longmao.tts.voice.VoiceCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 阅读页：
 * - 书架/阅读历史：继续阅读卡片 + 多本书历史列表，支持 TXT / EPUB 导入、切换与移除；
 * - 文章阅读页：纸张质感正文、跨章目录、字号调节、点击段落起播、进度拖动跳转与连续朗读高亮。
 */
class ReaderFragment : Fragment() {

    private var _binding: FragmentReaderBinding? = null
    private val binding get() = _binding!!

    private lateinit var controller: ReaderController
    private val handler = Handler(Looper.getMainLooper())
    private val paragraphViews = ArrayList<TextView>()
    private var renderedChapterKey: String? = null
    private var renderedParagraphIndex = -2
    private var renderedHistorySignature: String? = null
    private var lastShownError: String? = null
    private var isUserSeeking = false
    private var currentFontSize = 17

    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val imported = BookImporter.read(ctx, uri)
                    val ok = controller.importBook(imported)
                    if (!ok) throw IllegalStateException(controller.state.error ?: "导入失败")
                    imported
                }
            }
            result.onFailure {
                Toast.makeText(ctx, "导入失败：${it.message ?: "无法读取文件"}", Toast.LENGTH_LONG).show()
            }
            result.onSuccess { imported ->
                resetReaderCache()
                renderedHistorySignature = null
                render()
                Toast.makeText(ctx, "已导入《${imported.title}》，可点击播放开始朗读", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (_binding == null) return
            render()
            handler.postDelayed(this, 220)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentReaderBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val app = requireContext().applicationContext as App
        controller = ReaderController.get(app)
        currentFontSize = app.graph.prefs.readerFontSize

        binding.btnImport.setOnClickListener { launchPicker() }
        binding.btnEmptyImport.setOnClickListener { launchPicker() }
        binding.cardContinue.setOnClickListener { openContinueBook() }
        binding.btnContinueOpen.setOnClickListener { openContinueBook() }
        binding.btnBackLibrary.setOnClickListener {
            controller.closeBook()
            resetReaderCache()
            render()
        }
        binding.btnCatalog.setOnClickListener { showChapterPicker() }
        binding.tvChapterTitleBox.setOnClickListener { showChapterPicker() }
        binding.btnToggle.setOnClickListener {
            requestNotificationPermissionIfNeeded()
            controller.togglePause()
            renderedParagraphIndex = -2
            render()
        }
        binding.btnStop.setOnClickListener {
            controller.stop()
            render()
        }
        binding.btnPrevChapter.setOnClickListener {
            controller.prevChapter()
            resetReaderCache()
            render()
        }
        binding.btnNextChapter.setOnClickListener {
            controller.nextChapter()
            resetReaderCache()
            render()
        }
        binding.btnFontMinus.setOnClickListener { changeFontSize(-1) }
        binding.btnFontPlus.setOnClickListener { changeFontSize(1) }
        binding.readerProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = false
                val fraction = (seekBar?.progress ?: 0) / 1000f
                controller.seekToFraction(fraction)
                renderedParagraphIndex = -2
                render()
            }
        })

        lifecycleScope.launch {
            withContext(Dispatchers.IO) { controller.ensureLoaded() }
            resetReaderCache()
            renderedHistorySignature = null
            render()
        }
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 120)
        openCurrentFromIntent()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        handler.removeCallbacks(ticker)
        if (!hidden && isAdded) {
            handler.postDelayed(ticker, 120)
            openCurrentFromIntent()
        }
    }

    override fun onResume() {
        super.onResume()
        openCurrentFromIntent()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(ticker)
    }

    override fun onDestroyView() {
        handler.removeCallbacks(ticker)
        _binding = null
        super.onDestroyView()
    }

    /** 通知栏点击「龙猫朗读」回到文章阅读页；由 MainActivity 转发。 */
    fun openCurrentFromIntent() {
        val act = activity as? MainActivity ?: return
        if (!act.consumeOpenReaderToPlayer()) return
        val ctx = requireContext().applicationContext
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                controller.ensureLoaded()
                controller.openCurrent()
            }
            resetReaderCache()
            render()
        }
    }

    private fun launchPicker() {
        runCatching { openDocument.launch(arrayOf("*/*")) }
            .onFailure { Toast.makeText(requireContext(), "没有可用的文件选择器", Toast.LENGTH_SHORT).show() }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF) }
    }

    private fun resetReaderCache() {
        renderedChapterKey = null
        renderedParagraphIndex = -2
    }

    private fun render() {
        val b = _binding ?: return
        val s = controller.state
        val showArticle = s.opened && s.bookTitle.isNotBlank() && s.chapterCount > 0
        b.containerLibrary.visibility = if (showArticle) View.GONE else View.VISIBLE
        b.containerReader.visibility = if (showArticle) View.VISIBLE else View.GONE

        if (s.error != null) {
            if (s.error != lastShownError) {
                lastShownError = s.error
                Toast.makeText(requireContext().applicationContext, s.error, Toast.LENGTH_LONG).show()
            }
        } else {
            lastShownError = null
        }

        if (showArticle) renderArticle(b, s) else renderLibrary(b, s)
    }

    // ==================== 书架 / 阅读历史 ====================

    private fun renderLibrary(b: FragmentReaderBinding, s: ReaderState) {
        val books = s.library
        val hasBooks = books.isNotEmpty()
        b.cardEmpty.visibility = if (hasBooks) View.GONE else View.VISIBLE
        b.cardContinue.visibility = if (hasBooks) View.VISIBLE else View.GONE
        b.rowHistoryHeader.visibility = if (hasBooks) View.VISIBLE else View.GONE
        b.containerHistory.visibility = if (hasBooks) View.VISIBLE else View.GONE
        if (!hasBooks) {
            renderedHistorySignature = null
            return
        }
        b.tvHistoryCount.text = "${books.size} 本"

        val current = books.firstOrNull { it.id == s.currentBookId } ?: books.first()
        val isPlayingThis = s.playing && s.currentBookId == current.id
        val frac = liveProgressFraction(current, s)
        val pct = (frac * 100f).roundToInt().coerceIn(0, 100)
        b.tvContinueStatus.text = when {
            isPlayingThis && s.paused -> "已暂停"
            isPlayingThis -> "正在朗读"
            current.finished -> "已读完"
            frac > 0f -> "继续阅读"
            else -> "新书"
        }
        b.tvContinueMeta.text = listOfNotNull(
            current.format.takeIf { it.isNotBlank() },
            current.author.takeIf { it.isNotBlank() },
            "${current.chapterCount} 章"
        ).joinToString(" · ")
        b.tvContinueTitle.text = current.title
        val chapterNo = (current.progressChapter + 1).coerceIn(1, current.chapterCount.coerceAtLeast(1))
        b.tvContinueChapter.text = when {
            isPlayingThis && s.chapterTitle.isNotBlank() ->
                "第 $chapterNo / ${current.chapterCount} 章 · ${s.chapterTitle}"
            current.finished -> "全书已读完 · 共 ${current.chapterCount} 章"
            frac > 0f -> "第 $chapterNo / ${current.chapterCount} 章 · 接着上次的位置"
            else -> "共 ${current.chapterCount} 章 · 还未开始"
        }
        b.continueProgress.progress = (frac * 1000f).roundToInt().coerceIn(0, 1000)
        b.tvContinuePercent.text = "已读 $pct% · 共 ${current.totalChars.coerceAtLeast(0)} 字"
        b.btnContinueOpen.text = when {
            isPlayingThis && s.paused -> "继续朗读"
            isPlayingThis -> "回到朗读"
            current.finished -> "重新阅读"
            else -> "继续阅读"
        }

        val sig = books.joinToString("|") {
            "${it.id}:${(it.progressFraction() * 100f).toInt()}:${it.finished}:${it.lastReadAt / 60000}:${it.chapterCount}"
        }
        if (sig != renderedHistorySignature) {
            renderedHistorySignature = sig
            rebuildHistory(books)
        }
    }

    private fun liveProgressFraction(meta: BookMeta, s: ReaderState): Float {
        if (meta.id == s.currentBookId && s.chapterCount > 0 && meta.chapterLengths.isNotEmpty()) {
            val lens = meta.chapterLengths
            val total = lens.sum().coerceAtLeast(1)
            val ch = s.chapterIndex.coerceIn(0, lens.lastIndex)
            var before = 0
            for (i in 0 until ch) before += lens[i].coerceAtLeast(0)
            val curLen = lens[ch].coerceAtLeast(0)
            val off = if (s.finished) curLen else s.progressOffset.coerceIn(0, curLen)
            return ((before + off).toFloat() / total).coerceIn(0f, 1f)
        }
        return meta.progressFraction()
    }

    private fun rebuildHistory(books: List<BookMeta>) {
        val b = _binding ?: return
        b.containerHistory.removeAllViews()
        val ctx = requireContext()
        val now = System.currentTimeMillis()
        for (book in books) {
            val card = MaterialCardView(ctx).apply {
                radius = dp(18).toFloat()
                strokeColor = ContextCompat.getColor(ctx, R.color.outline)
                strokeWidth = dp(1)
                cardElevation = 0f
                setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.surface))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
                setOnClickListener { openBookWithConfirm(book) }
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(12), dp(6), dp(12))
            }

            val cover = TextView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(66)).apply { marginEnd = dp(12) }
                gravity = Gravity.CENTER
                text = book.title.trim().firstOrNull()?.toString() ?: "书"
                setTextColor(ContextCompat.getColor(ctx, R.color.white))
                textSize = 22f
                typeface = Typeface.create("serif", Typeface.BOLD)
                background = coverDrawable(book)
                isSingleLine = true
            }

            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val titleRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleTv = TextView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                text = book.title
                textSize = 16f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val deleteBtn = ImageButton(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                setBackgroundResource(0)
                setImageResource(R.drawable.ic_delete)
                imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.text_tertiary))
                contentDescription = "移除阅读记录"
                setOnClickListener { confirmDelete(book) }
            }
            titleRow.addView(titleTv)
            titleRow.addView(deleteBtn)

            val metaTv = TextView(ctx).apply {
                text = listOfNotNull(
                    book.format.takeIf { it.isNotBlank() },
                    book.author.takeIf { it.isNotBlank() },
                    "${book.chapterCount} 章"
                ).joinToString(" · ")
                textSize = 11f
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(1) }
            }

            val frac = book.progressFraction()
            val pct = (frac * 100f).roundToInt().coerceIn(0, 100)
            val progress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                this.progress = (frac * 1000f).roundToInt().coerceIn(0, 1000)
                progressTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.brand_primary))
                progressBackgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.surface_variant))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(4)
                ).apply { topMargin = dp(8) }
            }

            val footRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(5) }
            }
            val chapterNo = (book.progressChapter + 1).coerceIn(1, book.chapterCount.coerceAtLeast(1))
            val stateText = if (book.finished) "已读完" else "已读 $pct% · 第 $chapterNo/${book.chapterCount} 章"
            val stateTv = TextView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                text = stateText
                textSize = 11f
                setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val timeTv = TextView(ctx).apply {
                text = relativeTime(book.lastReadAt, now)
                textSize = 11f
                setTextColor(ContextCompat.getColor(ctx, R.color.text_tertiary))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) }
            }
            footRow.addView(stateTv)
            footRow.addView(timeTv)

            col.addView(titleRow)
            col.addView(metaTv)
            col.addView(progress)
            col.addView(footRow)

            row.addView(cover)
            row.addView(col)
            card.addView(row)
            b.containerHistory.addView(card)
        }
    }

    private fun coverDrawable(book: BookMeta): GradientDrawable {
        val ctx = requireContext()
        val palettes = listOf(
            R.color.avatar0_bg to R.color.avatar0_fg,
            R.color.avatar1_bg to R.color.avatar1_fg,
            R.color.avatar2_bg to R.color.avatar2_fg,
            R.color.avatar3_bg to R.color.avatar3_fg,
            R.color.avatar4_bg to R.color.avatar4_fg,
            R.color.avatar5_bg to R.color.avatar5_fg,
            R.color.avatar6_bg to R.color.avatar6_fg,
            R.color.avatar7_bg to R.color.avatar7_fg
        )
        val pair = palettes[(book.id.hashCode() and 0x7fffffff) % palettes.size]
        val start = ContextCompat.getColor(ctx, pair.second)
        val end = ContextCompat.getColor(ctx, pair.second).let { adjustColor(it, 0.82f) }
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(start, end)).apply {
            cornerRadius = dp(12).toFloat()
        }
    }

    private fun adjustColor(color: Int, factor: Float): Int {
        val a = (color ushr 24) and 0xFF
        val r = (((color shr 16) and 0xFF) * factor).toInt().coerceIn(0, 255)
        val g = (((color shr 8) and 0xFF) * factor).toInt().coerceIn(0, 255)
        val b = ((color and 0xFF) * factor).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun openContinueBook() {
        val s = controller.state
        val book = s.library.firstOrNull { it.id == s.currentBookId } ?: s.library.firstOrNull() ?: return
        openBookWithConfirm(book)
    }

    private fun openBookWithConfirm(book: BookMeta) {
        val s = controller.state
        if ((s.playing || s.busy) && s.currentBookId != book.id) {
            val currentTitle = s.library.firstOrNull { it.id == s.currentBookId }?.title ?: "当前书籍"
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("切换书籍？")
                .setMessage("正在朗读《$currentTitle》，切换后会停止当前朗读并打开《${book.title}》。")
                .setPositiveButton("切换") { _, _ -> openBook(book.id) }
                .setNegativeButton("取消", null)
                .show()
        } else {
            openBook(book.id)
        }
    }

    private fun openBook(id: String) {
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) { controller.openBook(id) }
            resetReaderCache()
            render()
        }
    }

    private fun confirmDelete(book: BookMeta) {
        val s = controller.state
        val playing = s.playing && s.currentBookId == book.id
        val message = buildString {
            append("《${book.title}》和本机保存的正文文件会一起删除。")
            if (playing) append("\n当前正在朗读这本书，移除后会停止朗读。")
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("移除阅读记录？")
            .setMessage(message)
            .setPositiveButton("移除") { _, _ ->
                controller.deleteBook(book.id)
                renderedHistorySignature = null
                resetReaderCache()
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ==================== 文章阅读页 ====================

    private fun renderArticle(b: FragmentReaderBinding, s: ReaderState) {
        val ctx = requireContext()
        val app = ctx.applicationContext as App
        val prefs = app.graph.prefs
        val font = prefs.readerFontSize
        if (font != currentFontSize) {
            currentFontSize = font
            updateParagraphFontSize()
        }

        b.tvReaderBook.text = s.bookTitle
        b.tvReaderMeta.text = listOfNotNull(
            s.author.takeIf { it.isNotBlank() },
            s.format.takeIf { it.isNotBlank() }
        ).joinToString(" · ").ifBlank { "本机离线朗读" }
        b.tvChapterTitle.text = s.chapterTitle.ifBlank { "未命名章节" }
        b.tvChapterIndicator.text = "第 ${s.chapterIndex + 1} / ${s.chapterCount} 章"
        b.btnPrevChapter.isEnabled = s.chapterIndex > 0
        b.btnNextChapter.isEnabled = s.chapterIndex < s.chapterCount - 1

        val chapter = controller.chapters().getOrNull(s.chapterIndex)
        if (chapter != null) {
            val key = "${s.currentBookId}|${s.chapterIndex}|${chapter.paragraphs.size}|${chapter.title}"
            if (key != renderedChapterKey) {
                renderedChapterKey = key
                rebuildParagraphs(chapter.paragraphs)
                renderedParagraphIndex = -2
            }
            val chapterChars = chapter.text.length.coerceAtLeast(1)
            val fraction = if (s.finished) 1f else (s.progressOffset.toFloat() / chapterChars).coerceIn(0f, 1f)
            if (!isUserSeeking) {
                b.readerProgress.progress = (fraction * 1000f).roundToInt().coerceIn(0, 1000)
            }
            val percent = (fraction * 100f).roundToInt().coerceIn(0, 100)
            b.tvReaderProgressMeta.text = "本章 $percent% · 字体 ${currentFontSize}sp"
            val paraShown = if (s.paragraphIndex >= 0) s.paragraphIndex + 1 else 0
            b.tvProgressText.text = if (s.finished) {
                "第 ${chapter.paragraphs.size}/${chapter.paragraphs.size} 段 · 全书已读完"
            } else {
                String.format(
                    Locale.US, "第 %d/%d 段 · 已播放 %s",
                    paraShown, chapter.paragraphs.size, formatMs(s.positionMs)
                )
            }
        }

        // 段落高亮与自动跟随
        if (s.paragraphIndex != renderedParagraphIndex) {
            paragraphViews.getOrNull(renderedParagraphIndex)?.let { old ->
                old.setBackgroundResource(0)
                old.setTextColor(ContextCompat.getColor(ctx, R.color.reader_ink))
            }
            val cur = paragraphViews.getOrNull(s.paragraphIndex)
            if (cur != null) {
                cur.setBackgroundResource(R.drawable.bg_reader_highlight)
                cur.setTextColor(ContextCompat.getColor(ctx, R.color.brand_on_primary_container))
                if (s.playing) scrollToView(cur)
            }
            renderedParagraphIndex = s.paragraphIndex
        }

        // 底部控制与状态
        b.btnToggle.text = when {
            s.playing && s.paused -> "继续"
            s.playing -> "暂停"
            s.finished -> "重新朗读"
            else -> "开始朗读"
        }
        b.btnStop.isEnabled = s.playing || s.busy
        b.tvPlayerStatus.text = when {
            s.error != null -> "朗读失败"
            s.paused -> "已暂停"
            s.playing && s.busy -> "正在朗读 · 预合成中"
            s.playing -> "正在朗读"
            s.finished -> "已读完"
            else -> "待朗读"
        }
        b.tvPlayerStatus.setTextColor(
            ContextCompat.getColor(ctx, if (s.error != null) R.color.danger else R.color.brand_primary)
        )

        val graph = app.graph
        val voice = graph.prefs.activeVoiceId?.let { graph.voiceStore.get(it) }
        val voiceName = s.voiceName.ifBlank { voice?.name ?: "未选择音色" }
        val engineLabel = s.engineLabel.ifBlank {
            if (graph.prefs.synthEngine == VoiceCompat.ENGINE_QWEN3) "Qwen3-TTS" else "VoxCPM 1.5"
        }
        b.tvReaderHint.text = "音色：$voiceName · 引擎：$engineLabel（切换请到「合成」页）\n点击段落可从该段开始朗读；拖动上方进度条可回跳本章。"
    }

    private fun rebuildParagraphs(paragraphs: List<ReaderParagraph>) {
        val b = _binding ?: return
        b.readerContent.removeAllViews()
        paragraphViews.clear()
        val ctx = requireContext()
        val serif = Typeface.create("serif", Typeface.NORMAL)
        for ((index, para) in paragraphs.withIndex()) {
            val tv = TextView(ctx).apply {
                text = para.text
                textSize = currentFontSize.toFloat()
                typeface = serif
                setLineSpacing(0f, 1.55f)
                setTextColor(ContextCompat.getColor(ctx, R.color.reader_ink))
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    controller.playFromParagraph(index)
                    renderedParagraphIndex = -2
                    render()
                }
            }
            paragraphViews.add(tv)
            b.readerContent.addView(tv)
        }
        b.readerScroll.scrollTo(0, 0)
    }

    private fun updateParagraphFontSize() {
        paragraphViews.forEach { it.textSize = currentFontSize.toFloat() }
    }

    private fun changeFontSize(delta: Int) {
        val app = requireContext().applicationContext as App
        val prefs = app.graph.prefs
        val next = (prefs.readerFontSize + delta).coerceIn(14, 26)
        if (next == prefs.readerFontSize) return
        prefs.readerFontSize = next
        currentFontSize = next
        updateParagraphFontSize()
        render()
    }

    private fun showChapterPicker() {
        val chapters = controller.chapters()
        if (chapters.isEmpty()) return
        val titles = chapters.mapIndexed { i, c ->
            val t = c.title.ifBlank { "第 ${i + 1} 章" }
            "${i + 1}. $t"
        }.toTypedArray()
        val current = controller.state.chapterIndex.coerceIn(0, chapters.lastIndex)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("目录 · 共 ${chapters.size} 章")
            .setSingleChoiceItems(titles, current) { dialog, which ->
                controller.selectChapter(which)
                resetReaderCache()
                dialog.dismiss()
                render()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun scrollToView(target: View) {
        val b = _binding ?: return
        val scroll = b.readerScroll
        val y = (target.top - scroll.height / 3).coerceAtLeast(0)
        scroll.post {
            if (_binding != null) scroll.smoothScrollTo(0, y)
        }
    }

    private fun formatMs(ms: Int): String {
        val totalSec = (ms.coerceAtLeast(0) / 1000)
        return String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60)
    }

    private fun relativeTime(ts: Long, now: Long): String {
        if (ts <= 0L) return ""
        val diff = (now - ts).coerceAtLeast(0L)
        val minutes = diff / 60000L
        return when {
            minutes < 1 -> "刚刚"
            minutes < 60 -> "$minutes 分钟前"
            minutes < 24 * 60 -> "${minutes / 60} 小时前"
            minutes < 48 * 60 -> "昨天"
            minutes < 7 * 24 * 60 -> "${minutes / (24 * 60)} 天前"
            else -> SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(ts))
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        private const val REQ_NOTIF = 1001
    }
}