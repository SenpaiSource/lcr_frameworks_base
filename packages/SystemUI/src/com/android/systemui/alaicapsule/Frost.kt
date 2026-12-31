package com.dynamicbar.app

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
    private val dialog = Dialog(context, android.R.style.Theme_Translucent_NoTitleBar)
    private val window = dialog.window!!.also { w ->
        w.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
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
            title = "DynamicBarFrost"
        }
        w.setBackgroundDrawable(sheet)
        w.setBackgroundBlurRadius((26 * context.resources.displayMetrics.density).toInt())
        dialog.setContentView(View(context))
        dialog.show()
        w.decorView.visibility = View.INVISIBLE
    }
    private val at = Rect()

    /** Puts the glass behind [area]. False when the phone does not blur now, as in battery saver. */
    fun follow(area: RectF, radius: Float): Boolean {
        if (!windows.isCrossWindowBlurEnabled) {
            hide()
            return false
        }
        // Half a pixel inside, so that no blur shows past the smooth edge of the bar.
        val next = Rect((area.left + 1).toInt(), (area.top + 1).toInt(), area.right.toInt(), area.bottom.toInt())
        if (next != at) {
            at.set(next)
            sheet.cornerRadius = radius
            window.setBackgroundDrawable(sheet)
            window.attributes = window.attributes.apply { x = next.left; y = next.top; width = next.width(); height = next.height() }
        }
        window.decorView.visibility = View.VISIBLE
        return true
    }

    fun hide() {
        if (window.decorView.visibility == View.VISIBLE) window.decorView.visibility = View.INVISIBLE
    }

    fun close() = dialog.dismiss()
}
