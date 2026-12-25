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
import com.longmao.tts.core.PlaybackTuning
import com.longmao.tts.core.WavIo
import com.longmao.tts.databinding.FragmentStudioBinding
import com.longmao.tts.tts.SynthAudioPacket
import com.longmao.tts.tts.SynthException
import com.longmao.tts.tts.VoxEngine
import com.longmao.tts.tts.SynthOutput
import com.longmao.tts.tts.SynthUpdate
import com.longmao.tts.voice.EngineSelector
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
    private val player by lazy { AudioPlayer(requireContext().applicationContext) }
    private var streamPlayer: StreamingPlayer? = null

    private var synthJob: Job? = null
    private var lastOutput: SynthOutput? = null
    private var pendingSaveOutput: SynthOutput? = null
    private var userSeeking = false
    private var progressTicker: Job? = null
    private var progressStartAt = 0L
    private var progressTitle = "准备合成"
    private var progressDetailBase = ""
    private var selectedEngine = VoiceCompat.ENGINE_VOXCPM
    /** 本次合成实际使用的引擎（可能与 selectedEngine 不同：VoxCPM 不可用时自动回退 Qwen3）。 */
    private var activeRunEngine: String? = null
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
        binding.noPackHint.text = "离线包：${Plan.packFileName}\n同时包含 VoxCPM 1.5（默认）与 Qwen3-TTS-0.6B，导入一次即可使用。"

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

        selectedEngine = VoiceCompat.normalizeEngine(graph.prefs.synthEngine)
        binding.chipEngine.setOnCheckedStateChangeListener { _, ids ->
            if (updatingEngine) return@setOnCheckedStateChangeListener
            val next = when (ids.firstOrNull()) {
                R.id.chip_engine_qwen -> VoiceCompat.ENGINE_QWEN3
                R.id.chip_engine_vox -> VoiceCompat.ENGINE_VOXCPM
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
        // 合成与播放状态只在当前视图生命周期内有效；旋转/重建会取消进行中的任务（见 onDestroyView）
        lastOutput?.let { bindResult(binding, it, autoPlay = false, scrollToResult = false) }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) refresh()
    }

    private fun isVoxReady(): Boolean = graph.packManager.hasVox() && VoxEngine.isRuntimeSupported()

    private fun refresh() {
        val b = _binding ?: return
        val voxReady = isVoxReady()
        val qwenReady = graph.packManager.hasQwen()
        val anyPack = voxReady || qwenReady
        Ui.visible(b.cardNoPack, !anyPack)
        Ui.visible(b.contentStudio, anyPack)
        if (!anyPack) {
            Ui.visible(b.cardProgress, false)
            return
        }
        if (synthJob?.isActive != true && pendingOutput == null) {
            // 当前引擎对应的模型不在时，自动切到可用的那个（默认主引擎 VoxCPM 优先）
            val pref = graph.prefs.synthEngine
            val corrected = when {
                pref == VoiceCompat.ENGINE_QWEN3 && qwenReady -> VoiceCompat.ENGINE_QWEN3
                pref == VoiceCompat.ENGINE_VOXCPM && voxReady -> VoiceCompat.ENGINE_VOXCPM
                voxReady -> VoiceCompat.ENGINE_VOXCPM
                else -> VoiceCompat.ENGINE_QWEN3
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
        updatingEngine = true
        b.chipEngineVox.isChecked = selectedEngine == VoiceCompat.ENGINE_VOXCPM
        b.chipEngineQwen.isChecked = selectedEngine == VoiceCompat.ENGINE_QWEN3
        updatingEngine = false
        Ui.visible(b.rowEngine, true)
        val qwen = selectedEngine == VoiceCompat.ENGINE_QWEN3
        val voxReady = isVoxReady()
        val qwenReady = graph.packManager.hasQwen()
        // 离线包缺少某个引擎、或系统版本不满足（VoxCPM 需 Android 12+）时，对应引擎按钮置灰
        b.chipEngineVox.isEnabled = voxReady
        b.chipEngineQwen.isEnabled = qwenReady
        b.tvEngineNote.text = when {
            !qwen && voxReady -> "VoxCPM 1.5 · 默认主引擎\n参考原文必填 · 仅支持中英文 · 44.1 kHz · 不支持语速调节"
            qwen && qwenReady -> "Qwen3-TTS-0.6B · 兜底引擎\n参考原文可选 · 支持 10 种语言 · 不支持语速调节"
            !qwen && !voxReady && graph.packManager.hasVox() -> "当前设备无法运行 VoxCPM 1.5（需要 Android 12 及以上、arm64-v8a），可改用 Qwen3。"
            !qwen && !voxReady -> "当前离线包不含 VoxCPM 1.5，去「离线包」页导入新版完整离线包 ${Plan.packFileName}。"
            else -> "当前离线包不含 Qwen3-TTS-0.6B，去「离线包」页导入新版完整离线包 ${Plan.packFileName}。"
        }
        updateQwenOptionsUi()
    }

    private fun updateQwenOptionsUi() {
        val b = _binding ?: return
        val qwen = selectedEngine == VoiceCompat.ENGINE_QWEN3
        Ui.visible(b.rowQwenAdvanced, qwen)
        if (!qwen) return
        val opts = graph.prefs.qwenOptions
        b.btnQwenOptions.text = "高级参数：${opts.summaryLabel()}"
        val summary = graph.qwenEngine.accelerationSummary()
        b.tvQwenAccel.text = if (graph.qwenEngine.isLoaded) "运行方式：$summary" else "运行方式：尚未加载"
        b.tvQwenAccel.contentDescription = "当前 Qwen3 运行方式：$summary"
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
        val engine = selectedEngine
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
        val engine = selectedEngine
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
        b.chipEngineVox.isEnabled = !running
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
            activeRunEngine = null
            // 恢复按离线包实际包含的引擎置灰（旧版单档包缺的引擎不能点）
            applyEngineUi()
        }
    }

    private fun renderProgress(u: SynthUpdate) {
        val b = _binding ?: return
        val runEng = activeRunEngine ?: selectedEngine
        progressTitle = when (u.stage) {
            "load" -> "加载模型"
            "prepare" -> "准备参考音频"
            else -> if (runEng == VoiceCompat.ENGINE_QWEN3) "Qwen3 合成中" else "VoxCPM 合成中"
        }
        progressDetailBase = u.detail
        b.tvProgressTitle.text = progressTitle
        b.tvProgressDetail.text = progressDetailBase
        // Qwen3 加载完成后尽早把加速状态显示出来
        if (runEng == VoiceCompat.ENGINE_QWEN3) updateQwenOptionsUi()
    }

    private fun startProgressTicker() {
        progressTicker?.cancel()
        progressTicker = viewLifecycleOwner.lifecycleScope.launch {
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
        val eng = selectedEngine
        val voice = currentVoice()
        if (voice == null) {
            Ui.toast(view, "先添加一个音色")
            (activity as? MainActivity)?.openVoicesTab()
            return
        }
        // 默认主引擎 VoxCPM 不可用于本次请求（缺原文 / 非中英文 / 缺包）时自动回退 Qwen3
        val choice = EngineSelector.resolve(
            preferred = eng,
            voxReady = isVoxReady(),
            qwenReady = graph.packManager.hasQwen(),
            voice = voice,
            text = text
        )
        val runEng = choice.engineId
        if (runEng == VoiceCompat.ENGINE_QWEN3 && !graph.packManager.hasQwen()) {
            showError("当前离线包不含 Qwen3-TTS-0.6B。去「离线包」页导入完整离线包 ${Plan.packFileName}。", ErrorAction.OPEN_PACK, "去导入离线包")
            return
        }
        if (runEng == VoiceCompat.ENGINE_VOXCPM && !graph.packManager.hasVox()) {
            showError("当前离线包不含 VoxCPM 1.5。去「离线包」页导入新版完整离线包 ${Plan.packFileName}。", ErrorAction.OPEN_PACK, "去导入离线包")
            return
        }
        if (choice.fellBack) {
            val why = choice.fallbackReason.orEmpty()
            main.post {
                if (isAdded && _binding != null) {
                    Snackbar.make(binding.root, "$why，本次改用 Qwen3-TTS 合成。", Snackbar.LENGTH_LONG).show()
                }
            }
        }
        Ui.hideKeyboard(b.etText)
        val speed = 1.0f
        stopStreamSession()
        activeRunEngine = runEng
        // VoxCPM 原生分片约 0.6 秒，先攒 1.2 秒（2 片）再出声；Qwen3 首帧约 80ms 到达，先攒 1.5 秒避免开头几个词卡顿
        val vox = runEng == VoiceCompat.ENGINE_VOXCPM
        val prebufferMs = if (vox) {
            PlaybackTuning.VOX_STUDIO_PREBUFFER_MS
        } else {
            PlaybackTuning.QWEN_STUDIO_PREBUFFER_MS
        }
        val bufferMs = if (vox) {
            PlaybackTuning.VOX_STREAM_BUFFER_MS
        } else {
            PlaybackTuning.QWEN_STREAM_BUFFER_MS
        }
        val outRate = if (vox) VoxEngine.SAMPLE_RATE else StreamingPlayer.SAMPLE_RATE
        streamPlayer?.start(outRate, prebufferMs, bufferMs)
        acceptStreamPackets = true
        progressStartAt = System.currentTimeMillis()
        progressTitle = "准备合成"
        progressDetailBase = if (vox) "正在准备 VoxCPM…" else "正在准备 Qwen3…"
        b.tvProgressTitle.text = progressTitle
        b.tvProgressDetail.text = progressDetailBase
        setSynthRunning(true)
        startProgressTicker()
        // 任务挂在当前视图生命周期：旋转/视图销毁即取消并停止流式播放，重新进入合成页后需要重新开始
        synthJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val out = graph.synth.synthesize(
                    text = text,
                    voice = voice,
                    speed = speed,
                    engineId = runEng,
                    onUpdate = { u ->
                        main.post {
                            if (isAdded && _binding != null && synthJob?.isActive == true) renderProgress(u)
                        }
                    },
                    stream = true,
                    onAudio = { pkt -> onStreamPacket(pkt) },
                    onFirstAudio = { ms -> onFirstAudio(ms) }
                )
                if (!isAdded || _binding == null) return@launch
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
                // 取消由 cancelSynthOrPlayback / onDestroyView 处理界面
            } catch (e: SynthException) {
                if (!isAdded || _binding == null) return@launch
                stopStreamSession()
                setSynthRunning(false)
                when {
                    e.needQwenPack || e.needVoxPack -> showError(
                        e.message ?: "当前离线包不完整",
                        ErrorAction.OPEN_PACK,
                        "去导入离线包"
                    )
                    e.needVoiceText -> showError(e.message ?: "缺少参考原文", ErrorAction.VOICE_EDIT, "去补充原文")
                    else -> showError(e.message ?: "合成失败", ErrorAction.NONE, "")
                }
            } catch (e: Exception) {
                if (!isAdded || _binding == null) return@launch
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
        // 视图销毁（含旋转）会结束合成、流式播放与结果播放，避免旧任务/播放器持有已销毁视图；
        // 重新创建视图后由用户重新发起合成。
        synthJob?.cancel()
        synthJob = null
        streamPlayer?.let { sp ->
            sp.stop()
            sp.listener = null
        }
        resetStreamFlags()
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
        private const val SAMPLE_TEXT = "傍晚的风从窗边吹进来，屋里一下子安静了。远处的灯一盏一盏亮起来，街上的人慢慢往家走。"
    }
}