package com.longmao.tts.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.longmao.tts.R
import kotlin.math.abs

object Ui {
    fun toast(v: View?, msg: String) {
        val ctx = v?.context ?: return
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
    }

    fun toast(ctx: Context?, msg: String) {
        if (ctx == null) return
        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
    }

    fun avatarColors(ctx: Context, key: String): Pair<Int, Int> {
        val idx = abs((key.ifEmpty { "音" }).hashCode()) % 8
        val ta = ctx.resources.obtainTypedArray(R.array.avatar_bg)
        val fa = ctx.resources.obtainTypedArray(R.array.avatar_fg)
        val bg = ta.getColor(idx, ContextCompat.getColor(ctx, R.color.brand_primary_container))
        val fg = fa.getColor(idx, ContextCompat.getColor(ctx, R.color.brand_on_primary_container))
        ta.recycle()
        fa.recycle()
        return bg to fg
    }

    fun bindAvatar(tv: TextView, name: String) {
        val (bg, fg) = avatarColors(tv.context, name)
        tv.text = name.trim().firstOrNull()?.toString() ?: "音"
        tv.backgroundTintList = ColorStateList.valueOf(bg)
        tv.setTextColor(fg)
    }

    fun bindBadge(tv: TextView, text: String, ok: Boolean) {
        val ctx = tv.context
        tv.text = text
        tv.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(ctx, if (ok) R.color.good_bg else R.color.warn_bg)
        )
        tv.setTextColor(ContextCompat.getColor(ctx, if (ok) R.color.good else R.color.warn))
    }

    fun hideKeyboard(v: View) {
        try {
            val imm = v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(v.windowToken, 0)
        } catch (_: Throwable) {
        }
    }

    fun visible(v: View, show: Boolean) {
        v.visibility = if (show) View.VISIBLE else View.GONE
    }

    /** 平板/横屏下底部弹层限宽居中，避免内容横跨整屏。 */
    fun constrainSheetWidth(dialog: BottomSheetDialog, maxWidthDp: Int = 640) {
        try {
            val dm = dialog.context.resources.displayMetrics
            val target = minOf(dm.widthPixels, (maxWidthDp * dm.density + 0.5f).toInt())
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
            val lp = sheet.layoutParams ?: return
            if (lp.width == target) return
            lp.width = target
            val side = ((dm.widthPixels - target) / 2).coerceAtLeast(0)
            when (lp) {
                // 保留 BottomSheetBehavior 的默认 gravity，只用左右 margin 居中，避免与展开偏移叠加把底部按钮顶出屏幕
                is androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams -> {
                    lp.leftMargin = side
                    lp.rightMargin = side
                }
                is android.widget.FrameLayout.LayoutParams -> {
                    lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                }
            }
            sheet.layoutParams = lp
        } catch (_: Throwable) {
        }
    }
}