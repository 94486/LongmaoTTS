package com.longmao.tts.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.longmao.tts.App
import com.longmao.tts.R
import com.longmao.tts.audio.AudioPlayer
import com.longmao.tts.audio.StreamingPlayer
import com.longmao.tts.core.AudioAnalyzer
import com.longmao.tts.core.Fmt
import com.longmao.tts.core.Plan
import com.longmao.tts.core.WavIo
import com.longmao.tts.databinding.FragmentStudioBinding
import com.longmao.tts.tts.SynthAudioPacket
import com.longmao.tts.tts.SynthException
import com.longmao.tts.tts.SynthOutput
import com.longmao.tts.tts.SynthUpdate
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class StudioFragment : Fragment(), AudioPlayer.Listener, StreamingPlayer.Listener {

    private enum class ErrorAction { NONE, VOICE_EDIT, OPEN_PACK }

    private var _binding: FragmentStudioBinding? = null
    private val binding get() = _binding!!

    private val graph get() = (requireActivity().application as App).graph
    private val main = Handler(Looper.getMainLooper())
    private val player = AudioPlayer()
    private var streamPlayer: StreamingPlayer? = null

    private var synthJob: Job? = null
    private var lastOutput: SynthOutput? = null
    private var pendingSaveOutput: SynthOutput? = null
    private var userSeeking = false
    private var progressTicker: Job? = null
    private var progressStartAt = 0L
    private var progressTitle = "准备合成"
    private var progressDetailBase = ""
    private var selectedEngine = VoiceCompat.ENGINE_ZIPVOICE
    private var updatingEngine = false
    private var errorAction = ErrorAction.NONE

    // ---- 流式边生成边播状态 ----
    // 合成结束后若流式播放还没收尾，结果暂存于此，等 onStreamCompleted 再展示结果卡
    private var pendingOutput: SynthOutput? = null
    @Volatile
    private var streamHadAudio = false
    @Volatile
    private var acceptStreamPackets = false
    @Volatile
    private var streamDisabled = false
    private var streamCompleted = true
    private var streamPaused = false
    private var streamPlaying = false
    private var streamPositionMs = 0
    private var streamTotalMs = 0
    private var streamFirstMs = 0L

    private val saveLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        val out = pendingSaveOutput
        pendingSaveOutput = null
        if (uri == null || out == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    requireContext().contentResolver.openOutputStream(uri)?.use { os ->
                        WavIo.writeMono16(os, out.samples, out.sampleRate)
                    }
                    true
                } catch (e: Exception) {
                    false
                }
            }
            Ui.toast(view, if (ok) "已保存为 WAV" else "保存失败，换个位置再试试")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        streamPlayer = StreamingPlayer(requireContext().applicationContext)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentStudioBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.planChip.text = Plan.displayName
        binding.noPackHint.text = if (Plan.supportsQwen) {
            "离线包：${Plan.packFileName}\n一个 zip 同时包含极速档与高质量档，导入一次即可"
        } else {
            "离线包：${Plan.packFileName}\n天玑专用包只含 ZipVoice 极速档，导入一次即可"
        }

        player.listener = this
        streamPlayer?.listener = this
        binding.waveformResult.setColors(
            androidx.core.content.ContextCompat.getColor(requireContext(), R.color.outline),
            androidx.core.content.ContextCompat.getColor(requireContext(), R.color.brand_primary)
        )

        // 先挂监听再回填草稿，否则 setText 发生在监听器注册之前，字数统计会停留在“0 字”
        binding.etText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val t = s?.toString() ?: ""
                binding.tvCharCount.text = "${t.length} 字 · 约 ${com.longmao.tts.tts.TextChunker.estimateSpeechSeconds(t)} 秒"
                graph.prefs.lastText = t
            }
        })
        binding.etText.setText(graph.prefs.lastText)

        val savedSpeed = graph.prefs.speed.coerceIn(0.7f, 1.3f)
        binding.sliderSpeed.value = savedSpeed
        renderSpeed(savedSpeed)
        binding.sliderSpeed.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                renderSpeed(value)
                graph.prefs.speed = value
            }
        }

        selectedEngine = graph.prefs.synthEngine.let {
            if (Plan.supportsQwen && it == VoiceCompat.ENGINE_QWEN3) VoiceCompat.ENGINE_QWEN3 else VoiceCompat.ENGINE_ZIPVOICE
        }
        binding.chipEngine.setOnCheckedStateChangeListener { _, ids ->
            if (updatingEngine) return@setOnCheckedStateChangeListener
            val next = when (ids.firstOrNull()) {
                R.id.chip_engine_qwen -> VoiceCompat.ENGINE_QWEN3
                R.id.chip_engine_zip -> VoiceCompat.ENGINE_ZIPVOICE
                else -> return@setOnCheckedStateChangeListener
            }
            if (next != selectedEngine) {
                selectedEngine = next
                graph.prefs.synthEngine = next
                applyEngineUi()
                refreshVoiceCard()
            }
        }

        binding.btnClear.setOnClickListener {
            val old = binding.etText.text?.toString().orEmpty()
            if (old.isEmpty()) return@setOnClickListener
            binding.etText.setText("")
            Snackbar.make(binding.root, "已清空草稿", Snackbar.LENGTH_LONG)
                .setAction("撤销") {
                    _binding?.let { b ->
                        b.etText.setText(old)
                        b.etText.setSelection(b.etText.text?.length ?: 0)
                    }
                }
                .show()
        }
        binding.btnSample.setOnClickListener {
            binding.etText.setText(SAMPLE_TEXT)
            binding.etText.setSelection(binding.etText.text?.length ?: 0)
        }
        binding.btnImportPack.setOnClickListener {
            (activity as? MainActivity)?.openPackPicker()
        }
        binding.cardVoice.setOnClickListener { showVoicePicker() }
        binding.btnGenerate.setOnClickListener { startSynth() }
        binding.btnCancel.setOnClickListener { cancelSynthOrPlayback() }
        binding.btnStreamToggle.setOnClickListener {
            val sp = streamPlayer ?: return@setOnClickListener
            if (sp.isActive) sp.togglePause()
        }
        binding.btnQwenOptions.setOnClickListener {
            if (synthJob?.isActive == true) return@setOnClickListener
            QwenAdvancedSheet.newInstance().show(childFragmentManager, "qwen_options")
        }
        binding.btnErrorAction.setOnClickListener {
            when (errorAction) {
                ErrorAction.VOICE_EDIT -> {
                    val id = graph.prefs.activeVoiceId ?: return@setOnClickListener
                    (activity as? MainActivity)?.openVoiceEditorFromStudio(id)
                }
                ErrorAction.OPEN_PACK -> (activity as? MainActivity)?.openPackTabFromStudio()
                ErrorAction.NONE -> Unit
            }
        }

        binding.sliderSeek.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                val dur = lastOutput?.audioMs ?: 0
                binding.tvTime.text = "${Fmt.clock((value / 100f * dur).toInt())} / ${Fmt.clock(dur)}"
                binding.waveformResult.setProgress(value / 100f)
            }
        }
        binding.sliderSeek.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                userSeeking = true
            }

            override fun onStopTrackingTouch(slider: Slider) {
                userSeeking = false
                val dur = lastOutput?.audioMs ?: 0
                player.seekTo((slider.value / 100f * dur).toInt())
            }
        })
        binding.btnPlay.setOnClickListener {
            if (player.hasAudio) player.toggle()
        }
        binding.btnSave.setOnClickListener {
            val out = lastOutput ?: return@setOnClickListener
            pendingSaveOutput = out
            saveLauncher.launch("longmao_${System.currentTimeMillis()}.wav")
        }
        binding.btnShare.setOnClickListener { shareResult() }

        childFragmentManager.setFragmentResultListener(REQ_VOICE_PICK, viewLifecycleOwner) { _, bundle ->
            val id = bundle.getString("id") ?: return@setFragmentResultListener
            val usable = bundle.getBoolean("usable", true)
            if (usable) {
                refresh()
            } else {
                (activity as? MainActivity)?.openVoiceEditorFromStudio(id)
            }
        }
        childFragmentManager.setFragmentResultListener(SheetKeys.REQ_QWEN_OPTIONS_DONE, viewLifecycleOwner) { _, _ ->
            updateQwenOptionsUi()
        }

        refresh()
        val restoringSynth = synthJob?.isActive == true
        val restoringDrain = pendingOutput != null
        if (restoringSynth || restoringDrain) {
            // 旋转/重建后回到进行中的合成或等待播放收尾：恢复进度卡片与计时
            applyEngineUi()
            setSynthRunning(true)
            binding.tvProgressTitle.text = progressTitle
            binding.tvProgressDetail.text = progressDetailBase
            if (restoringSynth) {
                startProgressTicker()
            } else {
                binding.btnCancel.text = "停止播放"
            }
            if (streamHadAudio) {
                Ui.visible(binding.rowStream, true)
                updateStreamRowUi()
                scrollToProgressCard()
            }
        } else {
            lastOutput?.let { bindResult(binding, it, autoPlay = false, scrollToResult = false) }
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) refresh()
    }

    private fun renderSpeed(v: Float) {
        val text = if (kotlin.math.abs(v * 10f - kotlin.math.round(v * 10f)) < 0.001f) "%.1f×".format(v) else "%.2f×".format(v)
        _binding?.tvSpeed?.text = text
    }

    private fun refresh() {
        val b = _binding ?: return
        val supportsQwen = Plan.supportsQwen
        val zipReady = graph.packManager.hasZipVoice()
        val qwenReady = supportsQwen && graph.packManager.hasQwen()
        val anyPack = zipReady || qwenReady
        Ui.visible(b.cardNoPack, !anyPack)
        Ui.visible(b.contentStudio, anyPack)
        if (!anyPack) {
            Ui.visible(b.cardProgress, false)
            return
        }
        if (synthJob?.isActive != true && pendingOutput == null) {
            // 当前引擎对应的引擎不在时，自动切到可用的那个；天玑方案固定 ZipVoice
            val pref = if (supportsQwen) graph.prefs.synthEngine else VoiceCompat.ENGINE_ZIPVOICE
            val corrected = when {
                !supportsQwen -> VoiceCompat.ENGINE_ZIPVOICE
                pref == VoiceCompat.ENGINE_QWEN3 && qwenReady -> VoiceCompat.ENGINE_QWEN3
                pref != VoiceCompat.ENGINE_QWEN3 && zipReady -> VoiceCompat.ENGINE_ZIPVOICE
                qwenReady -> VoiceCompat.ENGINE_QWEN3
                else -> VoiceCompat.ENGINE_ZIPVOICE
            }
            if (corrected != graph.prefs.synthEngine) graph.prefs.synthEngine = corrected
            selectedEngine = corrected
            applyEngineUi()
            Ui.visible(b.cardProgress, false)
        }
        refreshVoiceCard()
    }

    private fun applyEngineUi() {
        val b = _binding ?: return
        val supportsQwen = Plan.supportsQwen
        if (!supportsQwen) selectedEngine = VoiceCompat.ENGINE_ZIPVOICE
        updatingEngine = true
        b.chipEngineZip.isChecked = selectedEngine == VoiceCompat.ENGINE_ZIPVOICE
        b.chipEngineQwen.isChecked = supportsQwen && selectedEngine == VoiceCompat.ENGINE_QWEN3
        updatingEngine = false
        Ui.visible(b.rowEngine, supportsQwen)
        val qwen = supportsQwen && selectedEngine == VoiceCompat.ENGINE_QWEN3
        Ui.visible(b.rowSpeed, !qwen)
        val zipReady = graph.packManager.hasZipVoice()
        val qwenReady = supportsQwen && graph.packManager.hasQwen()
        // 离线包缺少某个引擎时（如旧版单档包或未导入），对应引擎按钮置灰
        b.chipEngineZip.isEnabled = zipReady
        b.chipEngineQwen.isEnabled = qwenReady
        b.tvEngineNote.text = when {
            !supportsQwen && zipReady -> "ZipVoice-Distill：CPU 推理，出声快，支持语速调节；需要参考原文。"
            !supportsQwen && !zipReady -> "当前离线包不含 ZipVoice，去「离线包」页导入天玑专用包 ${Plan.packFileName}。"
            qwen && qwenReady -> "高质量档 · Qwen3-TTS-0.6B：更贴近原声，参考原文可选，自动识别语种；支持 seed 与采样参数；首次合成需加载约 1.3 GB 权重，不支持语速调节。"
            !qwen && zipReady -> "极速档 · ZipVoice-Distill：CPU 推理，出声快，支持语速调节；需要参考原文。"
            !qwen && !zipReady -> "当前离线包不含极速档，去「离线包」页导入完整离线包 ${Plan.packFileName}。"
            else -> "当前离线包不含高质量档 Qwen3-TTS-0.6B，去「离线包」页导入新版完整离线包 ${Plan.packFileName}。"
        }
        updateQwenOptionsUi()
    }

    private fun updateQwenOptionsUi() {
        val b = _binding ?: return
        val qwen = Plan.supportsQwen && selectedEngine == VoiceCompat.ENGINE_QWEN3
        Ui.visible(b.rowQwenAdvanced, qwen)
        if (!qwen) return
        val opts = graph.prefs.qwenOptions
        b.btnQwenOptions.text = "高级参数：${opts.summaryLabel()}"
        val summary = graph.qwenEngine.accelerationSummary()
        b.tvQwenAccel.text = if (graph.qwenEngine.isLoaded) "当前加速：$summary" else "当前加速：尚未加载"
        b.tvQwenAccel.contentDescription = "当前 Qwen3 加速状态：$summary"
    }

    private fun currentVoice(): VoiceProfile? {
        val store = graph.voiceStore
        val active = graph.prefs.activeVoiceId?.let { store.get(it) }
        if (active != null && store.hasAudio(active)) return active
        val fallback = store.list().firstOrNull { store.hasAudio(it) }
        if (fallback != null) graph.prefs.activeVoiceId = fallback.id
        return fallback
    }

    private fun refreshVoiceCard() {
        val b = _binding ?: return
        val v = currentVoice()
        val engine = if (Plan.supportsQwen) selectedEngine else VoiceCompat.ENGINE_ZIPVOICE
        if (v == null) {
            Ui.bindAvatar(b.voiceAvatar, "＋")
            b.voiceName.text = "还没有音色"
            b.voiceMeta.text = "去「音色」页导入一段人声或直接录音"
            Ui.visible(b.voiceBadge, false)
            return
        }
        Ui.bindAvatar(b.voiceAvatar, v.name)
        b.voiceName.text = v.name
        b.voiceMeta.text = v.metaLine
        Ui.visible(b.voiceBadge, true)
        val usable = VoiceCompat.isUsableFor(engine, true, v.durationMs, v.promptText)
        Ui.bindBadge(b.voiceBadge, VoiceCompat.badgeTextFor(engine, true, v.durationMs, v.promptText), usable)
    }

    private fun showVoicePicker() {
        if (graph.packManager.installed() == null) return
        val engine = if (Plan.supportsQwen) selectedEngine else VoiceCompat.ENGINE_ZIPVOICE
        VoicePickerSheet.newInstance(engine).show(childFragmentManager, "voice_picker")
    }

    private fun setSynthRunning(running: Boolean) {
        val b = _binding ?: return
        b.btnGenerate.isEnabled = !running
        b.btnGenerate.alpha = if (running) 0.5f else 1f
        b.btnGenerate.text = if (running) "合成中…" else "开始合成"
        Ui.visible(b.cardProgress, running)
        b.cardVoice.isEnabled = !running
        b.etText.isEnabled = !running
        b.btnQwenOptions.isEnabled = !running
        b.chipEngineZip.isEnabled = !running
        b.chipEngineQwen.isEnabled = !running
        if (running) {
            Ui.visible(b.cardError, false)
            Ui.visible(b.cardResult, false)
            Ui.visible(b.rowStream, false)
            player.stop()
        }
        if (!running) {
            progressTicker?.cancel()
            progressTicker = null
            b.btnCancel.text = "停止"
            Ui.visible(b.rowStream, false)
            // 恢复按离线包实际包含的引擎置灰（旧版单档包缺的引擎不能点）
            applyEngineUi()
        }
    }

    private fun renderProgress(u: SynthUpdate) {
        val b = _binding ?: return
        progressTitle = when (u.stage) {
            "load" -> "加载模型"
            "prepare" -> "准备参考音频"
            else -> if (Plan.supportsQwen && selectedEngine == VoiceCompat.ENGINE_QWEN3) "Qwen3 高质量合成" else "正在合成"
        }
        progressDetailBase = u.detail
        b.tvProgressTitle.text = progressTitle
        b.tvProgressDetail.text = progressDetailBase
        // Qwen3 加载完成后尽早把加速状态显示出来
        if (Plan.supportsQwen && selectedEngine == VoiceCompat.ENGINE_QWEN3) updateQwenOptionsUi()
    }

    private fun startProgressTicker() {
        progressTicker?.cancel()
        progressTicker = lifecycleScope.launch {
            while (true) {
                val b = _binding
                if (b != null) {
                    val sec = (System.currentTimeMillis() - progressStartAt) / 1000f
                    b.tvProgressDetail.text = "%s · 已用 %.1f 秒".format(progressDetailBase, sec)
                }
                delay(200)
            }
        }
    }

    private fun scrollToProgressCard() {
        val b = _binding ?: return
        b.studioScroll.post {
            _binding?.let { cur -> cur.studioScroll.smoothScrollTo(0, cur.cardProgress.top) }
        }
    }

    private fun resetStreamFlags() {
        acceptStreamPackets = false
        streamDisabled = false
        streamHadAudio = false
        streamCompleted = true
        streamPaused = false
        streamPlaying = false
        streamPositionMs = 0
        streamTotalMs = 0
        streamFirstMs = 0L
        pendingOutput = null
    }

    private fun stopStreamSession() {
        acceptStreamPackets = false
        streamPlayer?.stop()
        resetStreamFlags()
    }

    private fun startSynth() {
        val b = _binding ?: return
        if (synthJob?.isActive == true || pendingOutput != null) return
        val text = b.etText.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            Ui.toast(view, "先输入要朗读的文字")
            return
        }
        val eng = if (Plan.supportsQwen) selectedEngine else VoiceCompat.ENGINE_ZIPVOICE
        if (eng == VoiceCompat.ENGINE_QWEN3 && !(Plan.supportsQwen && graph.packManager.hasQwen())) {
            showError("当前离线包不含高质量档 Qwen3-TTS-0.6B。去「离线包」页导入完整离线包 ${Plan.packFileName}。", ErrorAction.OPEN_PACK, "去导入离线包")
            return
        }
        if (eng == VoiceCompat.ENGINE_ZIPVOICE && !graph.packManager.hasZipVoice()) {
            showError("当前离线包不含极速档 ZipVoice。去「离线包」页导入离线包 ${Plan.packFileName}。", ErrorAction.OPEN_PACK, "去导入离线包")
            return
        }
        val voice = currentVoice()
        if (voice == null) {
            Ui.toast(view, "先添加一个音色")
            (activity as? MainActivity)?.openVoicesTab()
            return
        }
        Ui.hideKeyboard(b.etText)
        val speed = b.sliderSpeed.value
        stopStreamSession()
        streamPlayer?.start(StreamingPlayer.SAMPLE_RATE)
        acceptStreamPackets = true
        progressStartAt = System.currentTimeMillis()
        progressTitle = "准备合成"
        progressDetailBase = if (eng == VoiceCompat.ENGINE_QWEN3) "正在准备 Qwen3…" else "正在准备…"
        b.tvProgressTitle.text = progressTitle
        b.tvProgressDetail.text = progressDetailBase
        setSynthRunning(true)
        startProgressTicker()
        // 合成任务挂在 Fragment 的 lifecycleScope，旋转重建视图时不中断；结果通过 lastOutput 恢复
        synthJob = lifecycleScope.launch {
            try {
                val out = graph.synth.synthesize(
                    text = text,
                    voice = voice,
                    speed = speed,
                    engineId = eng,
                    onUpdate = { u ->
                        main.post {
                            if (isAdded && synthJob?.isActive == true) renderProgress(u)
                        }
                    },
                    stream = true,
                    onAudio = { pkt -> onStreamPacket(pkt) },
                    onFirstAudio = { ms -> onFirstAudio(ms) }
                )
                if (!isAdded) return@launch
                if (streamHadAudio) {
                    // 结果先暂存，等已缓冲的流式音频播完后再展示结果卡，避免进度卡与结果卡同时抢播放
                    pendingOutput = out
                    progressTicker?.cancel()
                    progressTicker = null
                    progressTitle = "边生成边播"
                    progressDetailBase = "正在播放剩余音频…"
                    _binding?.let { cur ->
                        cur.btnCancel.text = "停止播放"
                        cur.tvProgressTitle.text = "合成完成"
                        cur.tvProgressDetail.text = progressDetailBase
                    }
                    streamPlayer?.markFinished()
                } else {
                    acceptStreamPackets = false
                    streamPlayer?.stop()
                    setSynthRunning(false)
                    renderResult(out, autoPlay = true, scrollToResult = true)
                }
            } catch (e: CancellationException) {
                // 取消由 cancelSynthOrPlayback 处理界面
            } catch (e: SynthException) {
                if (!isAdded) return@launch
                stopStreamSession()
                setSynthRunning(false)
                when {
                    e.needQwenPack || e.needZipPack -> showError(
                        e.message ?: "当前离线包不完整",
                        ErrorAction.OPEN_PACK,
                        "去导入离线包"
                    )
                    e.needVoiceText -> showError(e.message ?: "缺少参考原文", ErrorAction.VOICE_EDIT, "去补充原文")
                    else -> showError(e.message ?: "合成失败", ErrorAction.NONE, "")
                }
            } catch (e: Exception) {
                if (!isAdded) return@launch
                stopStreamSession()
                setSynthRunning(false)
                showError("合成出错：${e.message ?: e.javaClass.simpleName}", ErrorAction.NONE, "")
            }
        }
    }

    private fun onStreamPacket(pkt: SynthAudioPacket) {
        if (!acceptStreamPackets || streamDisabled) return
        val sp = streamPlayer ?: return
        if (pkt.samples.isEmpty()) return
        if (!streamHadAudio) {
            streamHadAudio = true
            streamCompleted = false
        }
        sp.append(pkt.samples, pkt.gapBeforeMs)
        main.post {
            if (_binding == null || !streamHadAudio) return@post
            val b = _binding ?: return@post
            if (b.rowStream.visibility != View.VISIBLE && (synthJob?.isActive == true || pendingOutput != null)) {
                Ui.visible(b.rowStream, true)
                updateStreamRowUi()
                scrollToProgressCard()
            }
        }
    }

    private fun onFirstAudio(ms: Long) {
        if (!acceptStreamPackets || streamDisabled) return
        streamFirstMs = ms
        main.post {
            if (_binding != null && streamHadAudio) updateStreamRowUi()
        }
    }

    private fun updateStreamRowUi() {
        val b = _binding ?: return
        b.btnStreamToggle.setImageResource(if (streamPaused) R.drawable.ic_play else R.drawable.ic_pause)
        b.btnStreamToggle.contentDescription = if (streamPaused) "继续播放" else "暂停"
        val base = if (streamPaused) "已暂停" else "边生成边播"
        b.tvStreamLabel.text = if (streamFirstMs > 0) "%s · 首音 %.2f 秒".format(base, streamFirstMs / 1000f) else base
        b.tvStreamTime.text = "${Fmt.clock(streamPositionMs)} / ${Fmt.clock(streamTotalMs)}"
    }

    private fun cancelSynthOrPlayback() {
        val jobActive = synthJob?.isActive == true
        val pending = pendingOutput
        if (!jobActive && pending == null) return
        if (jobActive) {
            synthJob?.cancel()
            synthJob = null
            stopStreamSession()
            setSynthRunning(false)
            Ui.toast(view, "已停止合成")
        } else if (pending != null) {
            streamPlayer?.stop()
            resetStreamFlags()
            lastOutput = pending
            setSynthRunning(false)
            renderResult(pending, autoPlay = false, scrollToResult = true)
            Ui.toast(view, "已停止播放，结果已保留")
        }
    }

    private fun showError(message: String, action: ErrorAction, actionText: String) {
        val b = _binding ?: return
        errorAction = action
        b.tvError.text = message
        b.btnErrorAction.text = actionText
        Ui.visible(b.btnErrorAction, action != ErrorAction.NONE)
        Ui.visible(b.cardError, true)
        Ui.visible(b.cardResult, lastOutput != null)
    }

    private fun renderResult(out: SynthOutput, autoPlay: Boolean = true, scrollToResult: Boolean = autoPlay) {
        lastOutput = out
        val b = _binding ?: return
        bindResult(b, out, autoPlay, scrollToResult)
    }

    private fun bindResult(
        b: FragmentStudioBinding,
        out: SynthOutput,
        autoPlay: Boolean,
        scrollToResult: Boolean = autoPlay
    ) {
        Ui.visible(b.cardError, false)
        Ui.visible(b.cardResult, true)
        b.tvResultTitle.text = "合成完成"
        b.tvResultStats.text = "%s · RTF %.2f · %s%s".format(
            Fmt.duration(out.audioMs), out.rtf, out.engineTag,
            if (out.chunkCount > 1) " · ${out.chunkCount} 段" else ""
        )
        val meta = ArrayList<String>(2)
        if (out.firstPcmMs > 0) meta.add("首音 %.2f 秒".format(out.firstPcmMs / 1000f))
        if (out.backend.isNotBlank()) meta.add(out.backend)
        b.tvResultMeta.text = meta.joinToString(" · ")
        Ui.visible(b.tvResultMeta, meta.isNotEmpty())
        b.waveformResult.setEnvelope(AudioAnalyzer.envelope(out.samples, 96))
        b.waveformResult.setProgress(0f)
        b.sliderSeek.value = 0f
        b.tvTime.text = "0:00 / ${Fmt.clock(out.audioMs)}"
        player.stop()
        player.load(out.samples, out.sampleRate)
        if (autoPlay) player.play()
        if (scrollToResult) {
            // 结果卡在页面底部，合成完成自动滚过去，避免“先听到声音却看不到进度条”
            b.studioScroll.post {
                _binding?.let { cur ->
                    cur.studioScroll.smoothScrollTo(0, cur.cardResult.top)
                }
            }
        }
        updateQwenOptionsUi()
    }

    private fun shareResult() {
        val out = lastOutput ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val uri: Uri? = withContext(Dispatchers.IO) {
                try {
                    val dir = File(requireContext().cacheDir, "share").apply { mkdirs() }
                    val f = File(dir, "longmao_tts.wav")
                    WavIo.writeMono16(f, out.samples, out.sampleRate)
                    FileProvider.getUriForFile(requireContext(), requireContext().packageName + ".fileprovider", f)
                } catch (e: Exception) {
                    null
                }
            }
            if (uri == null) {
                Ui.toast(view, "分享文件准备失败")
                return@launch
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                startActivity(Intent.createChooser(intent, "分享合成音频"))
            } catch (e: Exception) {
                Ui.toast(view, "没有可用的分享应用")
            }
        }
    }

    // ---- AudioPlayer.Listener ----

    override fun onPlayerStateChanged(playing: Boolean) {
        val b = _binding ?: return
        b.btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        b.btnPlay.contentDescription = if (playing) "暂停" else "播放"
    }

    override fun onPlayerProgress(positionMs: Int, durationMs: Int) {
        val b = _binding ?: return
        val dur = lastOutput?.audioMs ?: durationMs
        if (!userSeeking && dur > 0) {
            val p = (positionMs.toFloat() / dur * 100f).coerceIn(0f, 100f)
            b.sliderSeek.value = p
            b.waveformResult.setProgress(p / 100f)
        }
        b.tvTime.text = "${Fmt.clock(positionMs)} / ${Fmt.clock(dur)}"
    }

    override fun onPlayerCompleted() {
        val b = _binding ?: return
        b.btnPlay.setImageResource(R.drawable.ic_play)
    }

    // ---- StreamingPlayer.Listener（主线程回调） ----

    override fun onStreamStateChanged(playing: Boolean, paused: Boolean) {
        streamPlaying = playing
        streamPaused = paused
        if (streamHadAudio) updateStreamRowUi()
    }

    override fun onStreamProgress(positionMs: Int, totalMs: Int) {
        streamPositionMs = positionMs
        streamTotalMs = totalMs
        if (streamHadAudio) updateStreamRowUi()
    }

    override fun onStreamCompleted() {
        acceptStreamPackets = false
        streamPaused = false
        streamPlaying = false
        streamCompleted = true
        val out = pendingOutput ?: return
        pendingOutput = null
        lastOutput = out
        streamHadAudio = false
        if (_binding == null) return
        setSynthRunning(false)
        renderResult(out, autoPlay = false, scrollToResult = true)
    }

    override fun onStreamFailed(message: String) {
        // 音频输出失败不能让合成卡住：停止流式兜底，合成完成后直接展示结果卡
        acceptStreamPackets = false
        streamDisabled = true
        streamPaused = false
        streamPlaying = false
        streamCompleted = true
        val pending = pendingOutput
        pendingOutput = null
        if (pending != null) {
            lastOutput = pending
            streamHadAudio = false
            if (_binding != null) {
                setSynthRunning(false)
                renderResult(pending, autoPlay = false, scrollToResult = true)
            }
        } else if (synthJob?.isActive == true) {
            streamHadAudio = false
            _binding?.let { Ui.visible(it.rowStream, false) }
        }
        if (_binding != null) Ui.toast(view, "流式播放不可用（$message），合成完成后显示结果")
    }

    override fun onDestroyView() {
        // 只取消计时器和普通播放器；合成任务与流式播放器挂在 Fragment 上，旋转重建后可恢复
        progressTicker?.cancel()
        progressTicker = null
        player.release()
        _binding = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        streamPlayer?.close()
        streamPlayer = null
        super.onDestroy()
    }

    companion object {
        const val REQ_VOICE_PICK = SheetKeys.REQ_VOICE_PICK
        private const val SAMPLE_TEXT = "傍晚的风从窗边吹进来，屋里一下子安静了。你好，我是你的离线声音助手，很高兴在这里和你聊天。"
    }
}