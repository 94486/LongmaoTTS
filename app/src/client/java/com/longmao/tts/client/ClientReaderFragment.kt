package com.longmao.tts.client

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.longmao.tts.databinding.FragmentClientReaderBinding
import com.longmao.tts.databinding.ItemClientBookBinding
import com.longmao.tts.reader.BookMeta
import com.longmao.tts.ui.Ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** 客户端阅读页：书架（导入 TXT / EPUB）+ 文章页连续朗读。 */
class ClientReaderFragment : Fragment() {

    private var _binding: FragmentClientReaderBinding? = null
    private val binding get() = _binding!!

    private val main = Handler(Looper.getMainLooper())
    private lateinit var controller: ClientReaderController
    private lateinit var adapter: BookAdapter
    private val books = ArrayList<BookMeta>()
    private var lastErrorShown: String? = null
    private var shownBookId: String? = null
    private var shownChapter = -1
    private var importing = false

    private val stateListener: (ClientReaderState) -> Unit = { state -> main.post { render(state) } }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importBook(uri)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentClientReaderBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        controller = ClientReaderController.get(requireContext().applicationContext)
        adapter = BookAdapter()
        binding.rvBooks.layoutManager = LinearLayoutManager(requireContext())
        binding.rvBooks.adapter = adapter

        binding.btnReaderImport.setOnClickListener {
            if (importing) {
                Ui.toast(context?.applicationContext, "正在导入，请稍候")
            } else {
                runCatching { importLauncher.launch(arrayOf("*/*")) }
                    .onFailure { Ui.toast(context?.applicationContext, "没有可用的文件选择器") }
            }
        }
        binding.btnReaderBack.setOnClickListener { backToShelf() }
        binding.btnReaderPlay.setOnClickListener { onPlayClicked() }
        binding.btnReaderStop.setOnClickListener { controller.stop() }
        binding.btnReaderPrev.setOnClickListener { controller.jumpChapter(-1) }
        binding.btnReaderNext.setOnClickListener { controller.jumpChapter(1) }
        controller.addListener(stateListener)
        reloadBooks()
        render(controller.state)
    }

    override fun onResume() {
        super.onResume()
        val act = activity as? ClientMainActivity
        if (act?.consumeOpenReaderToShelf() == true) {
            reloadBooks()
            render(controller.state)
        } else {
            reloadBooks()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) reloadBooks()
    }

    override fun onDestroyView() {
        if (::controller.isInitialized) controller.removeListener(stateListener)
        _binding = null
        super.onDestroyView()
    }

    private fun reloadBooks() {
        val c = controller
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { runCatching { c.books() }.getOrDefault(emptyList()) }
            books.clear()
            books.addAll(list)
            adapter?.notifyDataSetChanged()
            val b = _binding ?: return@launch
            b.tvShelfEmpty.visibility = if (books.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun importBook(uri: android.net.Uri) {
        val app = requireContext().applicationContext
        importing = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { controller.importBook(uri) }
            }
            importing = false
            result.onSuccess { meta ->
                Ui.toast(app, "已导入《${meta.title}》，共 ${meta.chapterCount} 章")
                reloadBooks()
            }.onFailure { e ->
                Ui.toast(app, "导入失败：${e.message ?: "未知错误"}")
            }
        }
    }

    private fun openBook(meta: BookMeta) {
        val app = requireContext().applicationContext
        controller.openBook(meta) { ok ->
            main.post {
                if (!ok) Ui.toast(app, "无法打开《${meta.title}》，文件可能已损坏")
                else render(controller.state)
            }
        }
    }

    private fun confirmDelete(meta: BookMeta) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("删除《${meta.title}》？")
            .setMessage("会同时删除本地书籍文件与阅读进度。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { runCatching { controller.deleteBook(meta) } }
                    reloadBooks()
                    render(controller.state)
                }
            }
            .show()
    }

    private fun onPlayClicked() {
        val state = controller.state
        if (state.playing) {
            // 首段音频到达前的“准备中”不响应暂停，避免出现假的已暂停状态
            if (state.busy && !state.paused) return
            controller.togglePause()
            return
        }
        // 若客户端重启后尚无连接，startPlayback() 会用保存的地址 + token 自动重连。
        controller.startPlayback()
    }

    private fun backToShelf() {
        controller.closeBook()
        reloadBooks()
        render(controller.state)
    }

    private fun render(state: ClientReaderState) {
        val b = _binding ?: return
        val inArticle = !state.bookId.isNullOrBlank()
        Ui.visible(b.containerShelf, !inArticle)
        Ui.visible(b.containerArticle, inArticle)
        if (!inArticle) {
            shownBookId = null
            shownChapter = -1
            return
        }
        b.tvReaderBook.text = state.bookTitle
        b.tvReaderChapter.text = buildString {
            if (state.chapterCount > 0) append("第 ${state.chapterIndex + 1} / ${state.chapterCount} 章")
            if (state.chapterTitle.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(state.chapterTitle)
            }
            if (state.engineLabel.isNotBlank()) append("  ·  ${state.engineLabel}")
        }
        b.tvReaderProgress.text = if (state.chapterTotalMs > 0) {
            "${clock(state.chapterPositionMs)} / ${clock(state.chapterTotalMs)}"
        } else ""
        val chapterChanged = shownBookId != state.bookId || shownChapter != state.chapterIndex
        if (chapterChanged) {
            shownBookId = state.bookId
            shownChapter = state.chapterIndex
            val content = controller.currentContent()
            b.tvReaderContent.text = content.ifBlank { "（本章没有可朗读的正文）" }
            b.scrollReader.post { b.scrollReader.scrollTo(0, 0) }
        }
        b.btnReaderPlay.text = when {
            state.playing && state.paused -> "继续"
            state.playing && state.busy -> "准备中…"
            state.playing -> "暂停"
            state.finished -> "重读"
            else -> "朗读"
        }
        b.btnReaderStop.isEnabled = state.playing
        b.btnReaderPrev.isEnabled = state.chapterCount > 1 && state.chapterIndex > 0
        b.btnReaderNext.isEnabled = state.chapterCount > 1 && state.chapterIndex < state.chapterCount - 1
        val err = state.error
        if (!err.isNullOrBlank() && err != lastErrorShown) {
            lastErrorShown = err
            Ui.toast(context?.applicationContext, err)
        } else if (err.isNullOrBlank()) {
            lastErrorShown = null
        }
    }

    private fun clock(ms: Int): String {
        val sec = ms / 1000
        return "%d:%02d".format(Locale.US, sec / 60, sec % 60)
    }

    private inner class BookAdapter : RecyclerView.Adapter<BookAdapter.Holder>() {
        inner class Holder(val b: ItemClientBookBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val b = ItemClientBookBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return Holder(b)
        }

        override fun getItemCount(): Int = books.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val meta = books[position]
            val b = holder.b
            b.itemBookTitle.text = meta.title
            val percent = (meta.progressFraction() * 100).toInt().coerceIn(0, 100)
            b.itemBookMeta.text = buildString {
                append(meta.format)
                append(" · ${meta.chapterCount} 章")
                if (meta.totalChars > 0) append(" · ${formatChars(meta.totalChars)}")
                if (meta.finished) append(" · 已读完") else if (percent > 0) append(" · 已读 $percent%")
            }
            b.root.setOnClickListener { openBook(meta) }
            b.itemBookDelete.contentDescription = "删除《${meta.title}》"
            b.itemBookDelete.setOnClickListener { confirmDelete(meta) }
        }
    }

    private fun formatChars(n: Int): String =
        if (n >= 10000) "%.1f 万字".format(Locale.US, n / 10000f) else "$n 字"
}