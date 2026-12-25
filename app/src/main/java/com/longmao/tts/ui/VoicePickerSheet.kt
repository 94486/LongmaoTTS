package com.longmao.tts.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.setFragmentResult
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.longmao.tts.App
import com.longmao.tts.databinding.ItemPickerVoiceBinding
import com.longmao.tts.databinding.SheetVoicePickerBinding
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceLibrary

/** 合成页的快速音色切换面板：按当前引擎判定可用性，点可用音色立即设为当前；不可用的音色直接去编辑补全。 */
class VoicePickerSheet : BottomSheetDialogFragment() {

    private var _binding: SheetVoicePickerBinding? = null
    private val binding get() = _binding!!

    private val graph get() = (requireActivity().application as App).graph

    private fun engineId(): String =
        arguments?.getString(ARG_ENGINE)?.takeIf { it == VoiceCompat.ENGINE_QWEN3 } ?: VoiceCompat.ENGINE_VOXCPM

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetVoicePickerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        val d = dialog as? BottomSheetDialog ?: return
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        Ui.constrainSheetWidth(d, 620)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val store = graph.voiceStore
        val activeId = graph.prefs.activeVoiceId
        val voices = VoiceLibrary.sortForDisplay(store.list(), activeId)
        val engine = engineId()
        binding.pickerList.removeAllViews()
        Ui.visible(binding.tvPickerEmpty, voices.isEmpty())
        val inflater = LayoutInflater.from(requireContext())
        for (v in voices) {
            val row = ItemPickerVoiceBinding.inflate(inflater, binding.pickerList, false)
            Ui.bindAvatar(row.pickAvatar, v.name)
            row.pickName.text = v.name
            row.pickMeta.text = v.metaLine
            val hasAudio = store.hasAudio(v)
            val usable = hasAudio && VoiceCompat.isUsableFor(engine, true, v.durationMs, v.promptText)
            Ui.bindBadge(row.pickBadge, VoiceCompat.badgeTextFor(engine, hasAudio, v.durationMs, v.promptText), usable)
            Ui.visible(row.pickCheck, v.id == activeId)
            row.root.setOnClickListener {
                if (usable) {
                    graph.prefs.activeVoiceId = v.id
                }
                val b = Bundle().apply {
                    putString("id", v.id)
                    putBoolean("usable", usable)
                }
                parentFragmentManager.setFragmentResult(SheetKeys.REQ_VOICE_PICK, b)
                if (!usable) {
                    val badge = VoiceCompat.badgeTextFor(engine, hasAudio, v.durationMs, v.promptText)
                    val msg = when (badge) {
                        "音频太短" -> "「${v.name}」音频太短，去换一段 3–10 秒的"
                        "待补原文" -> "「${v.name}」还缺参考原文，VoxCPM 需要这段音频的逐字原文"
                        else -> "「${v.name}」还缺可用音频，去补充一下"
                    }
                    Ui.toast(view, msg)
                }
                dismissAllowingStateLoss()
            }
            binding.pickerList.addView(row.root)
        }
        binding.btnPickNewVoice.setOnClickListener {
            dismissAllowingStateLoss()
            (activity as? MainActivity)?.openVoicesTab()
        }
        binding.btnManageVoices.setOnClickListener {
            dismissAllowingStateLoss()
            (activity as? MainActivity)?.openVoicesTab()
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val ARG_ENGINE = "engine"

        fun newInstance(engineId: String): VoicePickerSheet = VoicePickerSheet().apply {
            arguments = Bundle().apply { putString(ARG_ENGINE, engineId) }
        }
    }
}