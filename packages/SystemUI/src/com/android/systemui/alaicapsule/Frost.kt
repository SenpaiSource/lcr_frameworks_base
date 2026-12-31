package com.android.systemui.alaicapsule

import com.android.systemui.res.R
import android.app.Dialog
import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * The frosted glass behind an open card and the lock screen pill: an empty window right below the
 * bar whose only job is the system's background blur, which follows the corners of its background.
 */
class Frost(context: Context, private val windows: WindowManager) {

    private val sheet = GradientDrawable().apply { setColor(0x01000000) }
    private val dialog: Dialog? =
        runCatching { Dialog(context, android.R.style.Theme_Translucent_NoTitleBar) }.getOrNull()
    private val window = dialog?.let { d ->
        d.window?.let { w ->
            runCatching {
                w.setType(WindowManager.LayoutParams.TYPE_STATUS_BAR_ADDITIONAL)
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                w.addFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                )
                w.setGravity(Gravity.TOP or Gravity.START)
                w.setWindowAnimations(0)
                w.attributes = w.attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    fitInsetsTypes = 0
                    title = "AlaiCapsuleFrost"
                }
                w.setBackgroundDrawable(sheet)
                w.setBackgroundBlurRadius((26 * context.resources.displayMetrics.density).toInt())
                d.setContentView(View(context))
                d.show()
                w.decorView.visibility = View.INVISIBLE
                w
            }.onFailure {
                runCatching { d.dismiss() }
            }.getOrNull()
        }
    }
    private val at = Rect()
    private var closed = false

    /** Puts the glass behind [area]. False when the phone does not blur now, as in battery saver. */
    fun follow(area: RectF, radius: Float): Boolean {
        val w = window ?: return false
        val d = dialog ?: return false
        if (closed || !d.isShowing || !runCatching { windows.isCrossWindowBlurEnabled }.getOrDefault(false)) {
            hide()
            return false
        }
        // Half a pixel inside, so that no blur shows past the smooth edge of the bar.
        val next = Rect((area.left + 1).toInt(), (area.top + 1).toInt(), area.right.toInt(), area.bottom.toInt())
        if (next.width() < 1 || next.height() < 1) {
            hide()
            return false
        }
        if (next != at) {
            at.set(next)
            sheet.cornerRadius = radius.coerceAtLeast(0f)
            runCatching {
                w.setBackgroundDrawable(sheet)
                w.attributes = w.attributes.apply { x = next.left; y = next.top; width = next.width(); height = next.height() }
            }.onFailure {
                hide()
                return false
            }
        }
        if (w.decorView.visibility != View.VISIBLE) w.decorView.visibility = View.VISIBLE
        return true
    }

    fun hide() {
        val w = window ?: return
        if (!closed && w.decorView.visibility == View.VISIBLE) {
            w.decorView.visibility = View.INVISIBLE
        }
    }

    fun close() {
        if (closed) return
        closed = true
        runCatching { dialog?.dismiss() }
    }
}
