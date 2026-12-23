package com.longmao.tts.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.longmao.tts.R
import com.longmao.tts.databinding.ItemVoiceBinding
import com.longmao.tts.voice.EngineStatus
import com.longmao.tts.voice.VoiceCompat
import com.longmao.tts.voice.VoiceProfile

class VoiceAdapter(private val callbacks: Callbacks) : RecyclerView.Adapter<VoiceAdapter.Holder>() {

    interface Callbacks {
        fun onCardClick(voice: VoiceProfile)
        fun onPreviewClick(voice: VoiceProfile)
        fun onMoreClick(voice: VoiceProfile, anchor: View)
    }

    private var items: List<VoiceProfile> = emptyList()
    private var activeId: String? = null
    private var playingId: String? = null

    fun submit(list: List<VoiceProfile>, activeId: String?, playingId: String?) {
        items = list
        this.activeId = activeId
        this.playingId = playingId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val b = ItemVoiceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(b)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class Holder(private val b: ItemVoiceBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(v: VoiceProfile) {
            val ctx = b.root.context
            val pm = (ctx.applicationContext as? com.longmao.tts.App)?.graph?.packManager
            val supportsQwen = com.longmao.tts.core.Plan.supportsQwen
            val zipInstalled = pm?.hasZipVoice() == true
            val qwenInstalled = supportsQwen && pm?.hasQwen() == true
            // 还没导入离线包时按通用规则展示；已导入则按包内实际包含的引擎展示
            val hasAnyPack = zipInstalled || qwenInstalled
            val showZip = if (hasAnyPack) zipInstalled else true
            val showQwen = supportsQwen && (if (hasAnyPack) qwenInstalled else true)
            Ui.bindAvatar(b.itemAvatar, v.name)
            b.itemName.text = v.name
            b.itemMeta.text = v.metaLine
            val usable = VoiceCompat.isUsableForInstalled(zipInstalled, qwenInstalled, true, v.durationMs, v.promptText)
            val badge = when {
                showZip && VoiceCompat.isUsable(true, v.durationMs, v.promptText) -> "可用"
                showQwen && VoiceCompat.qwenStatus(true, v.durationMs) == EngineStatus.Status.READY -> "可用 · 免原文"
                else -> VoiceCompat.badgeText(true, v.durationMs, v.promptText)
            }
            Ui.bindBadge(b.itemBadge, badge, usable)
            Ui.visible(b.itemDemo, v.builtIn)
            val isActive = v.id == activeId
            Ui.visible(b.itemActive, isActive)
            val promptBlank = v.promptText.isBlank()
            b.itemPrompt.text = if (promptBlank) {
                if (supportsQwen) "未填写参考原文 · 极速档需要，点此补充" else "未填写参考原文 · 点此补充"
            } else {
                "“" + v.promptText.replace("\n", " ") + "”"
            }
            b.itemPrompt.setTextColor(
                ContextCompat.getColor(ctx, if (promptBlank) R.color.warn else R.color.text_tertiary)
            )
            b.root.strokeColor = ContextCompat.getColor(
                ctx, if (isActive) R.color.brand_primary else R.color.outline
            )
            b.root.strokeWidth = if (isActive) dp(ctx, 1.6f) else dp(ctx, 1f)
            val isPlaying = v.id == playingId
            b.itemPreview.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            b.itemPreview.contentDescription = if (isPlaying) "停止试听" else "试听"
            b.itemPreview.backgroundTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(ctx, if (isPlaying) R.color.brand_primary else R.color.surface_variant)
            )
            b.itemPreview.imageTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(ctx, if (isPlaying) R.color.on_brand_primary else R.color.text_primary)
            )
            b.root.setOnClickListener { callbacks.onCardClick(v) }
            b.itemPreview.setOnClickListener { callbacks.onPreviewClick(v) }
            b.itemMore.setOnClickListener { callbacks.onMoreClick(v, it) }
        }

        private fun dp(ctx: android.content.Context, v: Float): Int = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
    }
}