package com.longmao.tts.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.longmao.tts.R
import com.longmao.tts.audio.AudioPlayer
import com.longmao.tts.audio.TempAudio
import com.longmao.tts.audio.VoiceRecorder
import com.longmao.tts.core.AudioAnalyzer
import com.longmao.tts.core.AudioMath
import com.longmao.tts.databinding.SheetRecordBinding
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 录音面板：照着文本朗读 → 试听 → 使用 / 重录；试听满意后自动带入参考原文，试听不通过可直接重录。 */
class RecordSheet : BottomSheetDialogFragment() {

    private var _binding: SheetRecordBinding? = null
    private val binding get() = _binding!!

    private val recorder = VoiceRecorder()
    private val player by lazy { AudioPlayer(requireContext().applicationContext) }
    private var samples: FloatArray? = null
    private var state = State.IDLE
    private var ticker: Job? = null
    private var scriptIndex = 0

    private enum class State { IDLE, RECORDING, DONE }

    private val resultKey: String
        get() = arguments?.getString(SheetKeys.KEY_RESULT_KEY) ?: SheetKeys.REQ_RECORD_AUDIO

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetRecordBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        try {
            val d = dialog as? BottomSheetDialog ?: return
            d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            d.behavior.skipCollapsed = true
            val dm = resources.displayMetrics
            val maxDp = (540 * dm.density + 0.5f).toInt()
            val target = minOf((dm.heightPixels * 0.92f).toInt(), maxDp)
            val sheet = d.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.layoutParams = sheet?.layoutParams?.apply { height = target }
            Ui.constrainSheetWidth(d, 620)
        } catch (_: Throwable) {
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.tvRecTitle.text = if (resultKey == SheetKeys.REQ_EDIT_RECORD_AUDIO) "重录参考音频" else "录音新建音色"
        binding.waveformRec.setColors(
            ContextCompat.getColor(requireContext(), R.color.outline),
            ContextCompat.getColor(requireContext(), R.color.brand_primary)
        )
        binding.waveformRec.setLiveMode(44)
        if (savedInstanceState == null) {
            binding.etRecScript.setText(VoiceLibrary.recordScript(scriptIndex))
        }
        player.listener = object : AudioPlayer.Listener {
            override fun onPlayerStateChanged(playing: Boolean) {
                updatePreviewButton()
            }

            override fun onPlayerProgress(positionMs: Int, durationMs: Int) {
                if (state == State.DONE && durationMs > 0) {
                    _binding?.waveformRec?.setProgress(positionMs.toFloat() / durationMs)
                }
            }

            override fun onPlayerCompleted() {
                _binding?.waveformRec?.setProgress(1f)
                updatePreviewButton()
            }
        }
        binding.btnRecScript.setOnClickListener { nextScript() }
        binding.btnRecMain.setOnClickListener {
            if (state == State.RECORDING) stopRecording() else startRecording()
        }
        binding.btnRecRetry.setOnClickListener { resetToIdle() }
        binding.btnRecUse.setOnClickListener { useRecording() }
        binding.btnRecPreview.setOnClickListener { togglePreview() }
        showState(State.IDLE)
        updateTimer(0)
    }

    private fun nextScript() {
        scriptIndex = (scriptIndex + 1) % VoiceLibrary.recordScripts().size
        val text = VoiceLibrary.recordScript(scriptIndex)
        binding.etRecScript.setText(text)
        binding.etRecScript.setSelection(text.length)
        _binding?.tvRecHint?.text = "已换一句，点「开始录音」后照着上面的文字朗读。"
    }

    private fun startRecording() {
        player.stop()
        if (_binding?.etRecScript?.text.isNullOrBlank()) {
            binding.etRecScript.setText(VoiceLibrary.recordScript(scriptIndex))
        }
        Ui.hideKeyboard(binding.etRecScript)
        binding.etRecScript.clearFocus()
        if (!recorder.start()) {
            Ui.toast(view, "无法启动录音，请检查麦克风是否被占用")
            return
        }
        samples = null
        state = State.RECORDING
        updateTimer(0)
        binding.waveformRec.setLiveMode(44)
        showState(State.RECORDING)
        ticker?.cancel()
        ticker = viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                updateTimer(recorder.elapsedMs)
                binding.waveformRec.pushLevel(recorder.latestLevel)
                if (recorder.elapsedMs >= VoiceRecorder.MAX_MS) {
                    stopRecording()
                    break
                }
                delay(50)
            }
        }
    }

    private fun stopRecording() {
        if (state != State.RECORDING) return
        ticker?.cancel()
        ticker = null
        val raw = recorder.stop()
        binding.waveformRec.clearLive()
        val trimmed = AudioMath.trimSilence(raw, VoiceRecorder.SAMPLE_RATE, -45f, 120)
        val durMs = trimmed.size * 1000L / VoiceRecorder.SAMPLE_RATE
        if (durMs < 800) {
            Ui.toast(view, "录得太短了，至少说 2–3 秒")
            resetToIdle()
            return
        }
        samples = trimmed
        state = State.DONE
        binding.waveformRec.setEnvelope(AudioAnalyzer.envelope(trimmed, 96))
        binding.waveformRec.setProgress(0f)
        updateTimer(durMs.toInt())
        showState(State.DONE)
    }

    private fun resetToIdle() {
        player.stop()
        samples = null
        state = State.IDLE
        binding.waveformRec.setLiveMode(44)
        updateTimer(0)
        showState(State.IDLE)
        updatePreviewButton()
    }

    private fun useRecording() {
        val s = samples ?: return
        val durMs = s.size * 1000L / VoiceRecorder.SAMPLE_RATE
        if (durMs < VoiceCompat.MIN_AUDIO_MS) {
            Ui.toast(view, "录音不足 1.2 秒，再多说一点")
            return
        }
        val prompt = binding.etRecScript.text?.toString()?.trim().orEmpty()
            .ifEmpty { VoiceLibrary.recordScript(scriptIndex) }
        val ctx = context?.applicationContext ?: return
        val key = resultKey
        if (_binding?.btnRecUse?.isEnabled != true) return
        _binding?.btnRecUse?.isEnabled = false
        player.release()
        recorder.cancel()
        viewLifecycleOwner.lifecycleScope.launch {
            val path = withContext(Dispatchers.IO) {
                runCatching { TempAudio.write(ctx, s, VoiceRecorder.SAMPLE_RATE).absolutePath }
            }
            if (!isAdded) return@launch
            _binding?.btnRecUse?.isEnabled = true
            path.onSuccess { p ->
                val b = Bundle().apply {
                    putString(SheetKeys.KEY_AUDIO_PATH, p)
                    putInt(SheetKeys.KEY_SAMPLE_RATE, VoiceRecorder.SAMPLE_RATE)
                    putString(SheetKeys.KEY_ORIG_NAME, "录音")
                    putString(SheetKeys.KEY_PROMPT_TEXT, prompt)
                }
                setFragmentResult(key, b)
                dismissAllowingStateLoss()
            }.onFailure {
                Ui.toast(view, "保存录音失败：${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    private fun togglePreview() {
        val s = samples ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            if (!player.hasAudio) player.load(s, VoiceRecorder.SAMPLE_RATE)
            if (player.positionMs >= player.durationMs - 60) player.seekTo(0)
            player.play()
        }
        updatePreviewButton()
    }

    private fun updatePreviewButton() {
        val b = _binding ?: return
        b.btnRecPreview.text = if (player.isPlaying) "暂停试听" else "试听录音"
    }

    private fun showState(s: State) {
        val b = _binding ?: return
        Ui.visible(b.btnRecMain, s != State.DONE)
        b.btnRecMain.text = if (s == State.RECORDING) "停止录音" else "开始录音"
        b.btnRecMain.setIconResource(if (s == State.RECORDING) R.drawable.ic_stop else R.drawable.ic_mic)
        Ui.visible(b.btnRecRetry, s == State.DONE)
        Ui.visible(b.btnRecUse, s == State.DONE)
        Ui.visible(b.btnRecPreview, s == State.DONE)
        val locked = s == State.RECORDING
        b.etRecScript.isEnabled = !locked
        b.btnRecScript.isEnabled = !locked
        b.btnRecScript.alpha = if (locked) 0.4f else 1f
        b.tvRecHint.text = when (s) {
            State.IDLE -> "点「开始录音」，照着上面的文字自然朗读 3–10 秒。建议在安静环境、离麦克风一拳左右。"
            State.RECORDING -> "正在录音，读完上面的文字后点「停止录音」（最多 20 秒）。"
            State.DONE -> "听一下效果，满意就点「使用这段」；不满意可以重录。"
        }
        if (s != State.RECORDING) updateTimer(binding.tvRecTimer.tag as? Int ?: 0)
    }

    private fun updateTimer(ms: Int) {
        val b = _binding ?: return
        b.tvRecTimer.tag = ms
        val sec = ms / 1000
        b.tvRecTimer.text = "%02d:%02d".format(sec / 60, sec % 60)
    }

    override fun onDestroyView() {
        ticker?.cancel()
        ticker = null
        recorder.cancel()
        player.release()
        _binding = null
        super.onDestroyView()
    }

    companion object {
        fun newInstance(resultKey: String): RecordSheet = RecordSheet().apply {
            arguments = Bundle().apply { putString(SheetKeys.KEY_RESULT_KEY, resultKey) }
        }
    }
}