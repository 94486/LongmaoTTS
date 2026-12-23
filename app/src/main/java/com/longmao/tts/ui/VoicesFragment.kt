package com.longmao.tts.ui

import android.Manifest
import android.content.DialogInterface
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputFilter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupMenu
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.longmao.tts.App
import com.longmao.tts.R
import com.longmao.tts.audio.AudioDecoder
import com.longmao.tts.audio.AudioPlayer
import com.longmao.tts.audio.TempAudio
import com.longmao.tts.core.Fmt
import com.longmao.tts.core.WavIo
import com.longmao.tts.databinding.FragmentVoicesBinding
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceFilter
import com.longmao.tts.voice.VoiceLibrary
import com.longmao.tts.voice.VoiceProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class VoicesFragment : Fragment(), VoiceAdapter.Callbacks {

    private var _binding: FragmentVoicesBinding? = null
    private val binding get() = _binding!!

    private val graph get() = (requireActivity().application as App).graph
    private val adapter = VoiceAdapter(this)
    private val previewPlayer by lazy { AudioPlayer(requireContext().applicationContext) }

    private var previewingId: String? = null
    private var filter = VoiceFilter.ALL
    private var query = ""
    private var allVoices: List<VoiceProfile> = emptyList()
    private var audioPresence: Map<String, Boolean> = emptyMap()
    private var totalBytesCache = 0L
    private var cachedZipInstalled = false
    private var cachedQwenInstalled = false
    private var decodeJob: Job? = null
    private var refreshJob: Job? = null
    private var searchJob: Job? = null
    private var previewJob: Job? = null
    private var progressDialog: AlertDialog? = null

    private data class Snapshot(
        val voices: List<VoiceProfile>,
        val presence: Map<String, Boolean>,
        val zipInstalled: Boolean,
        val qwenInstalled: Boolean,
        val totalBytes: Long,
        val items: List<VoiceProfile>,
        val usableCount: Int
    )

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            showRecordSheet(SheetKeys.REQ_RECORD_AUDIO)
        } else {
            Ui.toast(view, "需要麦克风权限才能录音")
        }
    }

    private val pickAudio = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importAudio(uri)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentVoicesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.rvVoices.layoutManager = LinearLayoutManager(requireContext())
        binding.rvVoices.adapter = adapter
        binding.rvVoices.itemAnimator = null

        binding.chipFilter.setOnCheckedStateChangeListener { _, ids ->
            filter = when (ids.firstOrNull()) {
                R.id.chip_ready -> VoiceFilter.READY
                R.id.chip_todo -> VoiceFilter.TODO
                else -> VoiceFilter.ALL
            }
            refresh()
        }
        binding.etSearch.doAfterTextChanged { text ->
            query = text?.toString().orEmpty()
            searchJob?.cancel()
            searchJob = viewLifecycleOwner.lifecycleScope.launch {
                delay(150)
                refresh()
            }
        }

        binding.btnNewImport.setOnClickListener { launchAudioPicker() }
        binding.btnNewRecord.setOnClickListener { requestRecord() }
        binding.btnEmptyImport.setOnClickListener { launchAudioPicker() }
        binding.btnEmptyRecord.setOnClickListener { requestRecord() }
        binding.btnClearFilter.setOnClickListener { clearSearchAndFilter() }

        previewPlayer.listener = object : AudioPlayer.Listener {
            override fun onPlayerCompleted() {
                previewingId = null
                rebind()
            }
        }

        val fm = childFragmentManager
        fm.setFragmentResultListener(SheetKeys.REQ_RECORD_AUDIO, viewLifecycleOwner) { _, b ->
            val path = b.getString(SheetKeys.KEY_AUDIO_PATH) ?: return@setFragmentResultListener
            val sr = b.getInt(SheetKeys.KEY_SAMPLE_RATE, 24000)
            val orig = b.getString(SheetKeys.KEY_ORIG_NAME) ?: "录音"
            val prompt = b.getString(SheetKeys.KEY_PROMPT_TEXT).orEmpty()
            openNewEditor(path, sr, orig, prompt)
        }
        fm.setFragmentResultListener(SheetKeys.REQ_VOICE_EDIT_DONE, viewLifecycleOwner) { _, _ ->
            refresh()
            // 从合成页跳来补充原文/换音色时，保存/删除后自动回到合成页
            val act = activity as? MainActivity
            if (act?.consumeReturnToStudio() == true) {
                act.showTab(MainActivity.TAG_STUDIO)
            }
        }
        fm.setFragmentResultListener(SheetKeys.REQ_VOICE_EDIT_REQUEST, viewLifecycleOwner) { _, b ->
            val id = b.getString(SheetKeys.KEY_VOICE_ID) ?: return@setFragmentResultListener
            editVoice(id)
        }

        refresh()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            refresh()
        } else {
            stopPreview()
        }
    }

    private fun stopPreview() {
        previewJob?.cancel()
        previewJob = null
        if (previewingId != null || previewPlayer.isPlaying || previewPlayer.hasAudio) {
            previewPlayer.stop()
            previewingId = null
        }
    }

    private fun usableNow(hasAudio: Boolean, durationMs: Int, promptText: String): Boolean {
        val pm = graph.packManager
        return VoiceCompat.isUsableForInstalled(pm.hasZipVoice(), pm.hasQwen(), hasAudio, durationMs, promptText)
    }

    private fun rebind() {
        adapter.submit(currentItems(), graph.prefs.activeVoiceId, previewingId)
    }

    private fun currentItems(): List<VoiceProfile> {
        val zip = cachedZipInstalled
        val qwen = cachedQwenInstalled
        val presence = audioPresence
        return VoiceLibrary.organize(
            voices = allVoices,
            query = query,
            filter = filter,
            activeId = graph.prefs.activeVoiceId,
            hasAudio = { presence[it.id] == true },
            usable = { VoiceCompat.isUsableForInstalled(zip, qwen, presence[it.id] == true, it.durationMs, it.promptText) }
        )
    }

    /** 在后台线程读取音色元数据/文件存在性与占用空间，避免搜索输入与切页时主线程读盘。 */
    private fun refresh() {
        if (_binding == null) return
        refreshJob?.cancel()
        val graphRef = graph
        val queryNow = query
        val filterNow = filter
        val activeNow = graphRef.prefs.activeVoiceId
        refreshJob = viewLifecycleOwner.lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val store = graphRef.voiceStore
                val voices = store.list()
                val presence = HashMap<String, Boolean>(voices.size)
                for (v in voices) presence[v.id] = store.hasAudio(v)
                val zip = graphRef.packManager.hasZipVoice()
                val qwen = graphRef.packManager.hasQwen()
                val items = VoiceLibrary.organize(
                    voices = voices,
                    query = queryNow,
                    filter = filterNow,
                    activeId = activeNow,
                    hasAudio = { presence[it.id] == true },
                    usable = { VoiceCompat.isUsableForInstalled(zip, qwen, presence[it.id] == true, it.durationMs, it.promptText) }
                )
                val usableCount = voices.count {
                    presence[it.id] == true && VoiceCompat.isUsableForInstalled(zip, qwen, true, it.durationMs, it.promptText)
                }
                Snapshot(voices, presence, zip, qwen, store.totalBytes(), items, usableCount)
            }
            if (!isAdded || _binding == null) return@launch
            allVoices = snapshot.voices
            audioPresence = snapshot.presence
            cachedZipInstalled = snapshot.zipInstalled
            cachedQwenInstalled = snapshot.qwenInstalled
            totalBytesCache = snapshot.totalBytes
            render(snapshot.items, snapshot.usableCount, queryNow, filterNow)
        }
    }

    private fun render(items: List<VoiceProfile>, usableCount: Int, renderedQuery: String, renderedFilter: VoiceFilter) {
        val b = _binding ?: return
        val hasAny = allVoices.isNotEmpty()
        val filtering = renderedQuery.isNotBlank() || renderedFilter != VoiceFilter.ALL
        b.tvVoiceSubtitle.text = if (filtering) {
            "显示 ${items.size} 个 / 共 ${allVoices.size} 个 · $usableCount 个可用"
        } else {
            "${allVoices.size} 个音色 · $usableCount 个可用 · 共 ${Fmt.mb(totalBytesCache)}"
        }
        adapter.submit(items, graph.prefs.activeVoiceId, previewingId)
        Ui.visible(b.tilSearch, hasAny)
        Ui.visible(b.emptyVoices, !hasAny)
        Ui.visible(b.noMatchVoices, hasAny && items.isEmpty())
        Ui.visible(b.rvVoices, items.isNotEmpty())
    }

    private fun clearSearchAndFilter() {
        query = ""
        filter = VoiceFilter.ALL
        binding.etSearch.setText("")
        binding.chipAll.isChecked = true
        refresh()
    }

    private fun launchAudioPicker() {
        stopPreview()
        clearSearchFocus()
        try {
            pickAudio.launch(arrayOf("audio/*"))
        } catch (e: Exception) {
            Ui.toast(view, "没有可用的文件选择器")
        }
    }

    private fun clearSearchFocus() {
        _binding?.etSearch?.let {
            Ui.hideKeyboard(it)
            it.clearFocus()
        }
    }

    private fun importAudio(uri: Uri) {
        val ctx = context?.applicationContext ?: return
        val origName = queryDisplayName(uri) ?: "导入音频"
        showDecodeProgress()
        decodeJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val d = AudioDecoder.decode(ctx, uri)
                    d to TempAudio.write(ctx, d.samples, d.sampleRate)
                }
            }
            dismissDecodeProgress()
            if (!isAdded) return@launch
            result.onSuccess { (d, tmp) ->
                openNewEditor(tmp.absolutePath, d.sampleRate, origName, "")
            }.onFailure { e ->
                val msg = (e as? AudioDecoder.DecodeException)?.message
                    ?: "解析失败：${e.message ?: e.javaClass.simpleName}"
                Ui.toast(view, msg)
            }
        }
    }

    private fun showDecodeProgress() {
        dismissDecodeProgress()
        if (!isAdded) return
        progressDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("正在解析音频")
            .setMessage("正在转成 24 kHz 单声道，随后可以试听并补全原文…")
            .setCancelable(false)
            .create()
        progressDialog?.show()
    }

    private fun dismissDecodeProgress() {
        try {
            progressDialog?.dismiss()
        } catch (_: Exception) {
        }
        progressDialog = null
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            requireContext().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun requestRecord() {
        stopPreview()
        clearSearchFocus()
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            showRecordSheet(SheetKeys.REQ_RECORD_AUDIO)
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun showRecordSheet(resultKey: String) {
        stopPreview()
        if (childFragmentManager.findFragmentByTag("record") != null) return
        RecordSheet.newInstance(resultKey).show(childFragmentManager, "record")
    }

    private fun openNewEditor(audioPath: String, sampleRate: Int, origName: String, promptText: String) {
        if (childFragmentManager.findFragmentByTag("edit") != null) return
        VoiceEditSheet.newAudio(audioPath, sampleRate, origName, promptText).show(childFragmentManager, "edit")
    }

    fun editVoice(id: String) {
        if (childFragmentManager.findFragmentByTag("edit") != null) return
        VoiceEditSheet.newInstance(id).show(childFragmentManager, "edit")
    }

    // ---- VoiceAdapter.Callbacks ----

    override fun onCardClick(voice: VoiceProfile) {
        stopPreview()
        editVoice(voice.id)
    }

    override fun onPreviewClick(voice: VoiceProfile) {
        if (previewingId == voice.id) {
            stopPreview()
            rebind()
            return
        }
        val file = graph.voiceStore.audioFile(voice)
        if (!file.isFile) {
            Ui.toast(view, "参考音频文件不存在")
            return
        }
        stopPreview()
        previewingId = voice.id
        rebind()
        previewJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { WavIo.read(file) } }
            if (!isAdded || previewingId != voice.id) return@launch
            result.onSuccess { pcm ->
                previewPlayer.stop()
                previewPlayer.load(pcm.samples, pcm.sampleRate)
                previewPlayer.play()
                rebind()
            }.onFailure {
                previewingId = null
                rebind()
                Ui.toast(view, "无法读取这段参考音频")
            }
        }
    }

    override fun onMoreClick(voice: VoiceProfile, anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        if (voice.id == graph.prefs.activeVoiceId) {
            popup.menu.add(0, 1, 0, "当前使用中").isEnabled = false
        } else {
            popup.menu.add(0, 1, 0, "设为当前")
        }
        popup.menu.add(0, 2, 1, "编辑")
        popup.menu.add(0, 3, 2, "重命名")
        popup.menu.add(0, 4, 3, "复制一份")
        if (!voice.builtIn) popup.menu.add(0, 5, 4, "删除")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> setActive(voice)
                2 -> {
                    stopPreview()
                    editVoice(voice.id)
                }
                3 -> showRenameDialog(voice)
                4 -> duplicate(voice)
                5 -> confirmDelete(voice)
            }
            true
        }
        popup.show()
    }

    private fun setActive(voice: VoiceProfile) {
        if (!usableNow(audioPresence[voice.id] == true, voice.durationMs, voice.promptText)) {
            Ui.toast(view, "先换一段 1.2 秒以上的可用音频并补全当前引擎需要的信息，才能设为当前音色")
            return
        }
        graph.prefs.activeVoiceId = voice.id
        Ui.toast(view, "已设为当前音色：「${voice.name}」")
        refresh()
    }

    private fun showRenameDialog(voice: VoiceProfile) {
        val ctx = requireContext()
        val edit = EditText(ctx).apply {
            setText(voice.name)
            setSelection(text.length)
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(VoiceLibrary.MAX_NAME_LENGTH))
            hint = "音色名称"
        }
        val box = FrameLayout(ctx)
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(dp(24), dp(8), dp(24), 0) }
        box.addView(edit, lp)

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle("重命名音色")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val newName = edit.text?.toString()?.trim().orEmpty()
                when {
                    newName.isEmpty() -> edit.error = "请输入名称"
                    allVoices.any { it.id != voice.id && it.name.equals(newName, ignoreCase = true) } ->
                        edit.error = "已有同名音色"
                    else -> {
                        graph.voiceStore.update(voice.copy(name = newName))
                        Ui.toast(view, "已重命名为「$newName」")
                        dialog.dismiss()
                        refresh()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun duplicate(voice: VoiceProfile) {
        viewLifecycleOwner.lifecycleScope.launch {
            val copy = withContext(Dispatchers.IO) { graph.voiceStore.duplicate(voice.id) }
            if (!isAdded) return@launch
            if (copy == null) {
                Ui.toast(view, "复制失败：参考音频不存在")
            } else {
                Ui.toast(view, "已复制为「${copy.name}」")
                refresh()
            }
        }
    }

    private fun confirmDelete(voice: VoiceProfile) {
        if (voice.builtIn) {
            Ui.toast(view, "示例音色不能删除")
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("删除音色")
            .setMessage("将删除「${voice.name}」的参考音频和原文，无法恢复。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                if (previewingId == voice.id) stopPreview()
                val wasActive = graph.prefs.activeVoiceId == voice.id
                val graphRef = graph
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val store = graphRef.voiceStore
                        store.delete(voice.id)
                        if (wasActive) {
                            val pm = graphRef.packManager
                            val zip = pm.hasZipVoice()
                            val qwen = pm.hasQwen()
                            val next = VoiceLibrary.sortForDisplay(store.list(), null)
                                .firstOrNull {
                                    store.hasAudio(it) &&
                                        VoiceCompat.isUsableForInstalled(zip, qwen, true, it.durationMs, it.promptText)
                                }
                            graphRef.prefs.activeVoiceId = next?.id
                        }
                    }
                    if (!isAdded) return@launch
                    Ui.toast(view, "已删除")
                    refresh()
                }
            }
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onDestroyView() {
        decodeJob?.cancel()
        decodeJob = null
        refreshJob?.cancel()
        refreshJob = null
        searchJob?.cancel()
        searchJob = null
        previewJob?.cancel()
        previewJob = null
        previewingId = null
        dismissDecodeProgress()
        previewPlayer.release()
        _binding = null
        super.onDestroyView()
    }
}