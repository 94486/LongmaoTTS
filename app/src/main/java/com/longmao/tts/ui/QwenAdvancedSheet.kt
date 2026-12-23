package com.longmao.tts.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.fragment.app.setFragmentResult
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.longmao.tts.App
import com.longmao.tts.databinding.SheetQwenOptionsBinding
import com.longmao.tts.tts.QwenOptions

/**
 * Qwen3 高级推理参数面板：随机种子、Talker/Subtalker 采样参数与最大生成长度。
 * 输入校验由 QwenOptions.fromFields 统一处理，错误在面板内用中文提示，不合法时不会关闭。
 */
class QwenAdvancedSheet : BottomSheetDialogFragment() {

    private var _binding: SheetQwenOptionsBinding? = null
    private val binding get() = _binding!!

    private val graph get() = (requireActivity().application as App).graph

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetQwenOptionsBinding.inflate(inflater, container, false)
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
        val b = binding
        renderFields(graph.prefs.qwenOptions)
        b.switchDoSample.setOnCheckedChangeListener { _, checked ->
            setGroupEnabled(checked, b.tilTemperature, b.tilTopK, b.tilTopP)
            b.etTemperature.isEnabled = checked
            b.etTopK.isEnabled = checked
            b.etTopP.isEnabled = checked
        }
        b.switchSubDoSample.setOnCheckedChangeListener { _, checked ->
            setGroupEnabled(checked, b.tilSubTemperature, b.tilSubTopK, b.tilSubTopP)
            b.etSubTemperature.isEnabled = checked
            b.etSubTopK.isEnabled = checked
            b.etSubTopP.isEnabled = checked
        }
        b.btnQwenReset.setOnClickListener {
            renderFields(QwenOptions.DEFAULT)
            Ui.visible(b.tvQwenError, false)
            Ui.toast(view, "已填入默认值，点「应用」保存")
        }
        b.btnQwenCancel.setOnClickListener { dismissAllowingStateLoss() }
        b.btnQwenApply.setOnClickListener { apply() }
    }

    private fun renderFields(o: QwenOptions) {
        val b = _binding ?: return
        b.etSeed.setText(o.seed.toString())
        b.switchDoSample.isChecked = o.doSample
        b.etTemperature.setText(fmtFloat(o.temperature))
        b.etTopK.setText(o.topK.toString())
        b.etTopP.setText(fmtFloat(o.topP))
        b.etPenalty.setText(fmtFloat(o.repetitionPenalty))
        b.switchSubDoSample.isChecked = o.subTalkerDoSample
        b.etSubTemperature.setText(fmtFloat(o.subTalkerTemperature))
        b.etSubTopK.setText(o.subTalkerTopK.toString())
        b.etSubTopP.setText(fmtFloat(o.subTalkerTopP))
        b.etMaxTokens.setText(o.maxNewTokens.toString())
        setGroupEnabled(o.doSample, b.tilTemperature, b.tilTopK, b.tilTopP)
        b.etTemperature.isEnabled = o.doSample
        b.etTopK.isEnabled = o.doSample
        b.etTopP.isEnabled = o.doSample
        setGroupEnabled(o.subTalkerDoSample, b.tilSubTemperature, b.tilSubTopK, b.tilSubTopP)
        b.etSubTemperature.isEnabled = o.subTalkerDoSample
        b.etSubTopK.isEnabled = o.subTalkerDoSample
        b.etSubTopP.isEnabled = o.subTalkerDoSample
    }

    private fun setGroupEnabled(enabled: Boolean, vararg views: View) {
        for (v in views) v.isEnabled = enabled
    }

    private fun fmtFloat(v: Float): String {
        if (!v.isFinite()) return "0"
        val rounded = kotlin.math.round(v).toInt()
        return if (kotlin.math.abs(v - rounded) < 0.0001f) "$rounded.0" else v.toString()
    }

    private fun apply() {
        val b = _binding ?: return
        val options = try {
            QwenOptions.fromFields(
                seedText = b.etSeed.text?.toString().orEmpty(),
                doSample = b.switchDoSample.isChecked,
                temperatureText = b.etTemperature.text?.toString().orEmpty(),
                topKText = b.etTopK.text?.toString().orEmpty(),
                topPText = b.etTopP.text?.toString().orEmpty(),
                penaltyText = b.etPenalty.text?.toString().orEmpty(),
                subDoSample = b.switchSubDoSample.isChecked,
                subTemperatureText = b.etSubTemperature.text?.toString().orEmpty(),
                subTopKText = b.etSubTopK.text?.toString().orEmpty(),
                subTopPText = b.etSubTopP.text?.toString().orEmpty(),
                maxTokensText = b.etMaxTokens.text?.toString().orEmpty()
            )
        } catch (e: IllegalArgumentException) {
            b.tvQwenError.text = e.message ?: "参数不合法"
            Ui.visible(b.tvQwenError, true)
            return
        } catch (e: Exception) {
            b.tvQwenError.text = "参数格式有误：${e.message ?: e.javaClass.simpleName}"
            Ui.visible(b.tvQwenError, true)
            return
        }
        Ui.visible(b.tvQwenError, false)
        graph.prefs.qwenOptions = options
        setFragmentResult(
            SheetKeys.REQ_QWEN_OPTIONS_DONE,
            Bundle().apply { putString(SheetKeys.KEY_QWEN_SUMMARY, options.summaryLabel()) }
        )
        Ui.toast(view, if (options.isDefault) "已恢复默认参数" else "已保存 Qwen3 参数（${options.summaryLabel()}）")
        dismissAllowingStateLoss()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        fun newInstance(): QwenAdvancedSheet = QwenAdvancedSheet()
    }
}