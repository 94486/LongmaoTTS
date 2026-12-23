package com.longmao.tts.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.longmao.tts.R
import kotlin.math.log10
import kotlin.math.max

/** 自绘波形：支持静态包络 + 播放进度，也支持录音时的实时电平滚动。 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var values: FloatArray = FloatArray(0)
    private var progress: Float = 0f
    private var liveMode = false
    private var liveBars = 44
    private val rolling = ArrayDeque<Float>()
    private var idleColor = ContextCompat.getColor(context, R.color.outline)
    private var playedColor = ContextCompat.getColor(context, R.color.brand_primary)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gapPx = 2.6f * resources.displayMetrics.density

    fun setEnvelope(envelope: FloatArray) {
        liveMode = false
        values = envelope
        invalidate()
    }

    fun setProgress(p: Float) {
        progress = p.coerceIn(0f, 1f)
        invalidate()
    }

    fun setColors(idle: Int, played: Int) {
        idleColor = idle
        playedColor = played
        invalidate()
    }

    fun setLiveMode(bars: Int = 44) {
        liveMode = true
        liveBars = bars
        rolling.clear()
        values = FloatArray(0)
        invalidate()
    }

    fun pushLevel(level: Float) {
        if (!liveMode) return
        // 把 RMS 电平映射到 -60dB..0dB → 0.06..1
        val db = if (level <= 1e-5f) -60f else 20f * log10(level)
        val norm = ((db + 60f) / 60f).coerceIn(0.06f, 1f)
        rolling.addLast(norm)
        while (rolling.size > liveBars) rolling.removeFirst()
        invalidate()
    }

    fun clearLive() {
        rolling.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = (width - paddingLeft - paddingRight).toFloat()
        val h = (height - paddingTop - paddingBottom).toFloat()
        if (w <= 0f || h <= 0f) return

        val n: Int
        if (liveMode) {
            n = liveBars
        } else {
            val target = (w / (gapPx * 2.4f)).toInt().coerceIn(28, 120)
            n = if (values.isEmpty()) target else minOf(target, max(values.size, 28))
        }
        val gap = gapPx
        val barW = ((w - gap * (n - 1)) / n).coerceAtLeast(1f)
        val cy = paddingTop + h / 2f
        val minH = h * 0.07f
        val liveList = if (liveMode) rolling.toList() else emptyList()
        val liveStart = n - liveList.size

        for (i in 0 until n) {
            val v = when {
                liveMode -> {
                    if (i < liveStart) 0.035f else liveList[i - liveStart]
                }
                values.isEmpty() -> 0.05f
                else -> {
                    val idx = ((i.toLong() * values.size) / n).toInt().coerceIn(0, values.size - 1)
                    values[idx]
                }
            }.coerceIn(0f, 1f)
            val bh = max(minH, (h - 2f) * v)
            val left = paddingLeft + i * (barW + gap)
            val played = !liveMode && (i + 0.5f) / n <= progress
            paint.color = if (played) playedColor else idleColor
            canvas.drawRoundRect(left, cy - bh / 2f, left + barW, cy + bh / 2f, barW / 2f, barW / 2f, paint)
        }
    }
}