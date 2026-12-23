package com.longmao.tts.ui

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.longmao.tts.App
import com.longmao.tts.R
import com.longmao.tts.audio.AudioDecoder
import com.longmao.tts.audio.AudioPlayer
import com.longmao.tts.core.AudioAnalyzer
import com.longmao.tts.core.QualityLevel
import com.longmao.tts.core.WavIo
import com.longmao.tts.databinding.SheetVoiceEditBinding
import com.longmao.tts.voice.EngineStatus
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceLibrary
import com.longmao.tts.voice.VoiceProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 音色编辑面板：试听 / 换音频 / 重录、参考原文、标签、质量评估与各引擎适配状态。 */
class VoiceEditSheet : BottomSheetDialogFragment() {

    private var _binding: SheetVoiceEditBinding? = null
    private val binding get() = _binding!!

    private val graph get() = (requireActivity().application as App).graph

    private var existing: VoiceProfile? = null
    private var pendingAudioPath: String? = null
    private var pendingSamples: FloatArray? = null
    private var pendingRate: Int = 24000
    private var pendingOrigName: String? = null
    private var pendingPromptText: String? = null
    private var origSamples: FloatArray? = null
    private var origRate: Int = 24000

    private val player by lazy { AudioPlayer(requireContext().applicationContext) }
    private var previewLoaded = false

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importReplacement(uri)
    }

    private val recordPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            RecordSheet.newInstance(SheetKeys.REQ_EDIT_RECORD_AUDIO).show(childFragmentManager, "edit_record")
        } else {
            Ui.toast(view, "需要麦克风权限才能录音")
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetVoiceEditBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        try {
            val d = dialog as? BottomSheetDialog ?: return
            d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            d.behavior.skipCollapsed = true
            val sheet = d.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            val height = (resources.displayMetrics.heightPixels * 0.92f).toInt()
            sheet?.layoutParams = sheet?.layoutParams?.apply { this.height = height }
            Ui.constrainSheetWidth(d, 720)
        } catch (_: Throwable) {
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val args = requireArguments()
        existing = args.getString(KEY_ID)?.let { graph.voiceStore.get(it) }
        if (existing == null) {
            pendingAudioPath = args.getString(KEY_AUDIO_PATH)
            pendingRate = args.getInt(KEY_SAMPLE_RATE, 24000)
            pendingOrigName = args.getString(KEY_ORIG_NAME)
            pendingPromptText = args.getString(KEY_PROMPT_TEXT)
        }

        player.listener = object : AudioPlayer.Listener {
            override fun onPlayerStateChanged(playing: Boolean) {
                _binding?.btnEditPreview?.text = if (playing) "暂停" else "试听"
            }

            override fun onPlayerCompleted() {
                _binding?.btnEditPreview?.text = "试听"
            }
        }
        binding.waveformEdit.setColors(
            ContextCompat.getColor(requireContext(), R.color.outline),
            ContextCompat.getColor(requireContext(), R.color.brand_primary)
        )

        binding.editTitle.text = if (existing != null) "编辑音色" else "新建音色"
        Ui.visible(binding.btnEditDelete, existing != null && !existing!!.builtIn)
        Ui.visible(binding.compatCard, true)
        binding.tilText.hint = "参考原文（ZipVoice 必填，Qwen3 选填）"
        binding.tvCompatTitle.text = "各引擎适配"
        Ui.visible(binding.tvCompatQwen, true)

        // 预填字段
        if (existing != null) {
            val v = existing!!
            binding.etName.setText(v.name)
            binding.etPromptText.setText(v.promptText)
            binding.etStyle.setText(v.style)
            selectGender(v.gender)
            selectLanguage(v.language)
        } else {
            selectGender("不指定")
            selectLanguage("中文")
            val defaultName = uniqueDefaultName(pendingOrigName)
            binding.etName.setText(defaultName)
            if (!pendingPromptText.isNullOrBlank()) {
                binding.etPromptText.setText(pendingPromptText)
            }
        }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateCompat()
        }
        binding.etPromptText.addTextChangedListener(watcher)

        binding.btnEditPreview.setOnClickListener { togglePreview() }
        binding.btnEditReplace.setOnClickListener {
            try {
                filePicker.launch(arrayOf("audio/*"))
            } catch (e: Exception) {
                Ui.toast(view, "没有可用的文件选择器")
            }
        }
        binding.btnEditRecord.setOnClickListener { requestRecord() }
        binding.btnEditCancel.setOnClickListener { dismissAllowingStateLoss() }
        binding.btnEditSave.setOnClickListener { save() }
        binding.btnEditDelete.setOnClickListener { confirmDelete() }

        childFragmentManager.setFragmentResultListener(SheetKeys.REQ_EDIT_RECORD_AUDIO, viewLifecycleOwner) { _, b ->
            val path = b.getString(SheetKeys.KEY_AUDIO_PATH) ?: return@setFragmentResultListener
            val prompt = b.getString(SheetKeys.KEY_PROMPT_TEXT).orEmpty()
            viewLifecycleOwner.lifecycleScope.launch {
                val pcm = withContext(Dispatchers.IO) { runCatching { WavIo.read(File(path)) }.getOrNull() }
                if (!isAdded || _binding == null) return@launch
                if (pcm != null) {
                    applyNewAudio(pcm.samples, pcm.sampleRate, "录音", prompt, replacePrompt = prompt.isNotBlank())
                } else {
                    Ui.toast(view, "读取录音失败，请重录")
                }
            }
        }

        renderAudio()
        updateCompat()
        if (currentAudio() == null && (existing != null || pendingAudioPath != null)) {
            binding.tvAudioInfo.text = "正在加载音频…"
        }
        loadAudioAsync()
    }

    private fun loadAudioAsync() {
        val ctx = context?.applicationContext ?: return
        val profile = existing
        if (profile != null) {
            val f = graph.voiceStore.audioFile(profile)
            if (!f.isFile) return
            viewLifecycleOwner.lifecycleScope.launch {
                val pcm = withContext(Dispatchers.IO) { runCatching { WavIo.read(f) }.getOrNull() }
                if (!isAdded || _binding == null) return@launch
                if (pcm != null) {
                    origSamples = pcm.samples
                    origRate = pcm.sampleRate
                    renderAudio()
                    updateCompat()
                }
            }
        } else {
            val path = pendingAudioPath ?: return
            val file = File(path)
            viewLifecycleOwner.lifecycleScope.launch {
                val pcm = withContext(Dispatchers.IO) { runCatching { WavIo.read(file) }.getOrNull() }
                if (!isAdded || _binding == null || pendingAudioPath != path) return@launch
                if (pcm != null) {
                    pendingSamples = pcm.samples
                    pendingRate = pcm.sampleRate
                    renderAudio()
                    updateCompat()
                } else {
                    Ui.toast(view, "读取临时音频失败，请重新导入或录制")
                }
            }
        }
    }

    private fun currentAudio(): Pair<FloatArray, Int>? {
        val s = pendingSamples ?: origSamples ?: return null
        if (s.isEmpty()) return null
        return s to (if (pendingSamples != null) pendingRate else origRate)
    }

    private fun selectGender(g: String) {
        binding.chipFemale.isChecked = g == "女声"
        binding.chipMale.isChecked = g == "男声"
        binding.chipChild.isChecked = g == "童声"
        binding.chipUnspecified.isChecked = g != "女声" && g != "男声" && g != "童声"
    }

    private fun selectedGender(): String = when (binding.chipGender.checkedChipId) {
        R.id.chip_female -> "女声"
        R.id.chip_male -> "男声"
        R.id.chip_child -> "童声"
        else -> "不指定"
    }

    private fun selectLanguage(l: String) {
        binding.chipLangZh.isChecked = l == "中文"
        binding.chipLangEn.isChecked = l == "英文"
        binding.chipLangMix.isChecked = l == "中英混读"
        if (!binding.chipLangZh.isChecked && !binding.chipLangEn.isChecked && !binding.chipLangMix.isChecked) {
            binding.chipLangZh.isChecked = true
        }
    }

    private fun selectedLanguage(): String = when (binding.chipLanguage.checkedChipId) {
        R.id.chip_lang_en -> "英文"
        R.id.chip_lang_mix -> "中英混读"
        else -> "中文"
    }

    private fun uniqueDefaultName(origName: String?): String {
        val names = graph.voiceStore.list().filter { it.id != existing?.id }.map { it.name }
        return VoiceLibrary.uniqueName(VoiceLibrary.defaultNameFrom(origName), names)
    }

    private fun renderAudio() {
        val b = _binding ?: return
        val audio = currentAudio()
        if (audio == null) {
            b.waveformEdit.setEnvelope(FloatArray(0))
            b.tvAudioInfo.text = "还没有音频"
            b.tvAudioSource.text = "来源：—"
            Ui.visible(b.cardQuality, false)
            return
        }
        val (samples, rate) = audio
        val st = AudioAnalyzer.analyze(samples, rate)
        val q = AudioAnalyzer.evaluate(st)
        b.waveformEdit.setEnvelope(st.envelope)
        b.waveformEdit.setProgress(1f)
        b.tvAudioInfo.text = "%.1f 秒 · %.1f kHz · 单声道".format(st.durationMs / 1000f, rate / 1000f)
        val source = (if (pendingSamples != null) pendingOrigName else existing?.origFileName).orEmpty().trim()
        b.tvAudioSource.text = when {
            source.isEmpty() -> "来源：未知"
            source == "录音" -> "来源：麦克风录音"
            else -> "来源：$source"
        }
        Ui.visible(b.cardQuality, true)
        b.tvQualityTitle.text = q.title
        b.tvQualityHints.text = q.hints.joinToString("\n")
        val ctx = requireContext()
        val (bgRes, fgRes) = when (q.level) {
            QualityLevel.GOOD -> R.color.good_bg to R.color.good
            QualityLevel.WARN -> R.color.warn_bg to R.color.warn
            QualityLevel.BAD -> R.color.danger_bg to R.color.danger
        }
        b.cardQuality.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, bgRes))
        b.tvQualityTitle.setTextColor(ContextCompat.getColor(ctx, fgRes))
    }

    private fun updateCompat() {
        val b = _binding ?: return
        val ctx = context ?: return
        val audio = currentAudio()
        val hasAudio = audio != null
        val dur = if (audio != null) (audio.first.size.toLong() * 1000L / audio.second.coerceAtLeast(1)).toInt() else 0
        val text = b.etPromptText.text?.toString().orEmpty()
        val statuses = VoiceCompat.check(hasAudio, dur, text)
        val zip = statuses[0]
        val zipOk = zip.status == EngineStatus.Status.READY
        b.tvCompatZip.text = "ZipVoice-Distill：${if (zipOk) "✓" else "✗"} ${zip.detail}"
        b.tvCompatZip.setTextColor(ContextCompat.getColor(ctx, if (zipOk) R.color.good else R.color.warn))
        b.tvCompatQwen.text = "Qwen3-TTS-0.6B：${if (statuses[1].status == EngineStatus.Status.READY) "✓" else "✗"} ${statuses[1].detail}"
        b.tvCompatQwen.setTextColor(
            ContextCompat.getColor(ctx, if (statuses[1].status == EngineStatus.Status.READY) R.color.good else R.color.warn)
        )

        val issues = AudioAnalyzer.checkPromptText(text, dur)
        when {
            text.isBlank() -> {
                b.tvTextTip.text = "ZipVoice 必须填写与这段音频逐字对应的原文；Qwen3 可留空（只取音色特征），填写后克隆更贴近原声。"
                b.tvTextTip.setTextColor(ContextCompat.getColor(ctx, R.color.text_tertiary))
            }
            issues.isNotEmpty() -> {
                b.tvTextTip.text = "原文提示：" + issues.joinToString("；")
                b.tvTextTip.setTextColor(ContextCompat.getColor(ctx, R.color.warn))
            }
            else -> {
                val chars = text.count { !it.isWhitespace() }
                b.tvTextTip.text = "原文已填写（$chars 字），与音频时长基本匹配。"
                b.tvTextTip.setTextColor(ContextCompat.getColor(ctx, R.color.good))
            }
        }
    }

    private fun togglePreview() {
        val audio = currentAudio() ?: return
        if (!previewLoaded) {
            player.load(audio.first, audio.second)
            previewLoaded = true
        }
        if (player.isPlaying) {
            player.pause()
        } else {
            if (player.positionMs >= player.durationMs - 60) player.seekTo(0)
            player.play()
        }
    }

    private fun applyNewAudio(
        samples: FloatArray,
        rate: Int,
        origName: String,
        promptText: String?,
        replacePrompt: Boolean
    ) {
        val b = _binding ?: return
        player.stop()
        pendingAudioPath = null
        pendingSamples = samples
        pendingRate = rate
        pendingOrigName = origName
        previewLoaded = false
        if (replacePrompt && !promptText.isNullOrBlank()) {
            b.etPromptText.setText(promptText.trim())
            pendingPromptText = promptText.trim()
        }
        if (b.etName.text.isNullOrBlank()) {
            b.etName.setText(uniqueDefaultName(origName))
        }
        renderAudio()
        updateCompat()
        b.btnEditPreview.text = "试听"
    }

    private fun requestRecord() {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            RecordSheet.newInstance(SheetKeys.REQ_EDIT_RECORD_AUDIO).show(childFragmentManager, "edit_record")
        } else {
            recordPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun importReplacement(uri: Uri) {
        val ctx = context?.applicationContext ?: return
        val origName = queryDisplayName(uri) ?: "导入音频"
        binding.btnEditReplace.isEnabled = false
        Ui.toast(view, "正在解析音频…")
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { AudioDecoder.decode(ctx, uri) }
            }
            if (!isAdded) return@launch
            _binding?.btnEditReplace?.isEnabled = true
            result.onSuccess { d ->
                applyNewAudio(d.samples, d.sampleRate, origName, null, replacePrompt = false)
                val hasPrompt = !_binding?.etPromptText?.text.isNullOrBlank()
                val msg = if (hasPrompt) "已更换音频，记得核对参考原文是否与新音频一致" else "已更换音频（%s）".format(com.longmao.tts.core.Fmt.duration(d.usedDurationMs))
                Ui.toast(view, msg)
            }.onFailure { e ->
                val msg = (e as? AudioDecoder.DecodeException)?.message
                    ?: "解析失败：${e.message ?: e.javaClass.simpleName}"
                Ui.toast(view, msg)
            }
        }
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

    private fun save() {
        val b = _binding ?: return
        val audio = currentAudio()
        if (audio == null) {
            Ui.toast(view, "先导入或录制一段参考音频")
            return
        }
        val (samples, rate) = audio
        val durMs = (samples.size.toLong() * 1000L / rate.coerceAtLeast(1)).toInt()
        if (durMs < VoiceCompat.MIN_AUDIO_MS) {
            Ui.toast(view, "音频太短（不足 1.2 秒），请换一段 3–10 秒的朗读")
            return
        }
        val name = b.etName.text?.toString()?.trim().orEmpty().ifEmpty { "未命名音色" }
        val prompt = b.etPromptText.text?.toString()?.trim().orEmpty()
        val style = b.etStyle.text?.toString()?.trim().orEmpty()
        val gender = selectedGender()
        val language = selectedLanguage()
        val store = graph.voiceStore

        val wasNew = existing == null
        val saved = try {
            if (existing == null) {
                store.create(name, prompt, gender, style, language, samples, rate, pendingOrigName ?: "导入音频")
            } else {
                store.update(
                    existing!!.copy(name = name, promptText = prompt, gender = gender, language = language, style = style),
                    newSamples = pendingSamples,
                    sampleRate = pendingRate,
                    newOrigFileName = pendingOrigName
                )
            }
        } catch (e: Exception) {
            Ui.toast(view, "保存失败：${e.message ?: e.javaClass.simpleName}")
            return
        }

        val savedUsable = usableNow(store.hasAudio(saved), saved.durationMs, saved.promptText)
        val currentActive = graph.prefs.activeVoiceId?.let { store.get(it) }
        val activeUsable = currentActive != null && usableNow(store.hasAudio(currentActive), currentActive.durationMs, currentActive.promptText)
        if (savedUsable && (wasNew || !activeUsable || graph.prefs.activeVoiceId == null)) {
            graph.prefs.activeVoiceId = saved.id
        }
        // 临时录音/导入文件已落库，删除缓存副本
        pendingAudioPath?.let { path ->
            runCatching { File(path).delete() }
        }
        pendingAudioPath = null

        setFragmentResult(SheetKeys.REQ_VOICE_EDIT_DONE, Bundle())
        if (prompt.isBlank()) {
            Ui.toast(view, "已保存「$name」；高质量档可直接用，极速档需补原文")
        } else {
            Ui.toast(view, "已保存「$name」")
        }
        dismissAllowingStateLoss()
    }

    private fun usableNow(hasAudio: Boolean, durationMs: Int, promptText: String): Boolean {
        val pm = graph.packManager
        return VoiceCompat.isUsableForInstalled(pm.hasZipVoice(), pm.hasQwen(), hasAudio, durationMs, promptText)
    }

    private fun confirmDelete() {
        val v = existing ?: return
        if (v.builtIn) return
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("删除音色")
            .setMessage("将删除「${v.name}」的参考音频和原文，无法恢复。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                val store = graph.voiceStore
                store.delete(v.id)
                if (graph.prefs.activeVoiceId == v.id) {
                    val next = store.list().firstOrNull {
                        usableNow(store.hasAudio(it), it.durationMs, it.promptText)
                    }
                    graph.prefs.activeVoiceId = next?.id
                }
                setFragmentResult(SheetKeys.REQ_VOICE_EDIT_DONE, Bundle())
                Ui.toast(view, "已删除「${v.name}」")
                dismissAllowingStateLoss()
            }
            .show()
    }

    override fun onDestroyView() {
        player.release()
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val KEY_ID = "id"
        private const val KEY_MODE_NEW = "mode_new"
        private const val KEY_AUDIO_PATH = "audio_path"
        private const val KEY_SAMPLE_RATE = "sample_rate"
        private const val KEY_ORIG_NAME = "orig_name"
        private const val KEY_PROMPT_TEXT = "prompt_text"

        fun newInstance(id: String): VoiceEditSheet = VoiceEditSheet().apply {
            arguments = Bundle().apply { putString(KEY_ID, id) }
        }

        fun newAudio(audioPath: String, sampleRate: Int, origName: String, promptText: String = ""): VoiceEditSheet = VoiceEditSheet().apply {
            arguments = Bundle().apply {
                putBoolean(KEY_MODE_NEW, true)
                putString(KEY_AUDIO_PATH, audioPath)
                putInt(KEY_SAMPLE_RATE, sampleRate)
                putString(KEY_ORIG_NAME, origName)
                if (promptText.isNotBlank()) putString(KEY_PROMPT_TEXT, promptText)
            }
        }
    }
}