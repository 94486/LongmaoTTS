package com.longmao.tts.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import kotlin.math.min

/**
 * 宽屏（平板/横屏）内容容器：背景铺满，内容限宽居中，避免超长文本行和横跨整屏的滑块/卡片。
 * 手机竖屏下宽度小于上限时行为与普通 FrameLayout 一致。
 */
class MaxWidthFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val maxWidthPx: Int = (resources.displayMetrics.density * 760f + 0.5f).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val contentWidth = if (widthMode == MeasureSpec.UNSPECIFIED) maxWidthPx else min(widthSize, maxWidthPx)
        val childWidthSpec = MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)

        var maxChildHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            measureChildWithMargins(child, childWidthSpec, 0, heightMeasureSpec, 0)
            val lp = child.layoutParams as MarginLayoutParams
            val h = child.measuredHeight + lp.topMargin + lp.bottomMargin
            if (h > maxChildHeight) maxChildHeight = h
        }
        val measuredHeight = if (heightMode == MeasureSpec.UNSPECIFIED) {
            maxChildHeight + paddingTop + paddingBottom
        } else {
            heightSize
        }
        setMeasuredDimension(
            if (widthMode == MeasureSpec.UNSPECIFIED) contentWidth + paddingLeft + paddingRight else widthSize,
            measuredHeight
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val contentWidth = right - left - paddingLeft - paddingRight
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val lp = child.layoutParams as MarginLayoutParams
            val childWidth = child.measuredWidth
            val offset = paddingLeft + ((contentWidth - childWidth) / 2).coerceAtLeast(0)
            val childLeft = offset + lp.leftMargin
            val childTop = paddingTop + lp.topMargin
            val childBottom = if (lp.height == LayoutParams.MATCH_PARENT) {
                bottom - top - paddingBottom - lp.bottomMargin
            } else {
                childTop + child.measuredHeight
            }
            child.layout(childLeft, childTop, childLeft + childWidth, childBottom)
        }
    }
}