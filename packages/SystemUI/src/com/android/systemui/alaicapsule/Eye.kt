package com.dynamicbar.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/**
 * The shapes front cameras come in, for phones that do not tell Android the truth about theirs.
 * Sizes in dp were read from the system files of real phones: a dot is that of a POCO F3, the hole
 * that of a Galaxy A52, the large one that of a Fairphone 5, the notches those of a Mi 9, a
 * Redmi Note 7, a OnePlus 6 and a Mi 8.
 */
enum class Eye(val key: String, val title: Int, val wide: Float, val high: Float, val hangs: Boolean = false, val side: Int = 0) {
    AUTO("auto", R.string.eye_auto, 22f, 22f),
    DOT("dot", R.string.eye_dot, 14.5f, 14.5f),
    HOLE("hole", R.string.eye_hole, 21f, 21f),
    LARGE("large", R.string.eye_large, 30f, 30f),
    HUGE("huge", R.string.eye_huge, 41f, 41f),
    PILL("pill", R.string.eye_pill, 50f, 22f),
    LONG("long", R.string.eye_long, 78f, 27f),
    LEFT("left", R.string.eye_left, 21f, 21f, side = -1),
    RIGHT("right", R.string.eye_right, 21f, 21f, side = 1),
    LEFT_PILL("left_pill", R.string.eye_left_pill, 50f, 22f, side = -1),
    RIGHT_PILL("right_pill", R.string.eye_right_pill, 50f, 22f, side = 1),
    DROP("drop", R.string.eye_drop, 36f, 27f, hangs = true),
    WIDE_DROP("wide_drop", R.string.eye_wide_drop, 60f, 29f, hangs = true),
    TALL("tall", R.string.eye_tall, 60f, 46f, hangs = true),
    NOTCH("notch", R.string.eye_notch, 130f, 30f, hangs = true),
    WIDE("wide", R.string.eye_wide, 214f, 32f, hangs = true),
    NONE("none", R.string.eye_none, 0f, 0f);

    /**
     * Where the camera is on a screen [width] wide whose status bar ends at [status]. [found] is
     * what the phone says; its middle is usually right even when its size is not. [dw] and [dh]
     * are what the user added.
     */
    fun place(found: RectF?, width: Float, status: Float, dp: Float, dw: Int = 0, dh: Int = 0): RectF? {
        if (this == NONE) return null
        if (this == AUTO) return found?.let { RectF(it).apply { inset(-dw * dp / 2, -dh * dp / 2) } }?.takeIf { it.width() > 4 * dp && it.height() > 4 * dp }
        val w = max(6f, wide + dw) * dp
        val h = max(6f, high + dh) * dp
        val near = found?.centerX()?.takeIf { if (side == 0) abs(it - width / 2) < width * 0.08f else (it - width / 2) * side > width * 0.08f }
        val x = near ?: when (side) { 0 -> width / 2; -1 -> max(w / 2 + 12 * dp, width * 0.09f); else -> width - max(w / 2 + 12 * dp, width * 0.09f) }
        val y = if (hangs) h / 2 else max(found?.centerY() ?: (status / 2), h / 2 + 3 * dp)
        return RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2)
    }

    /** Draws the camera itself, for pictures of a phone. */
    fun draw(canvas: Canvas, r: RectF, paint: Paint) {
        if (!hangs) return canvas.drawRoundRect(r, r.height() / 2, r.height() / 2, paint)
        val round = minOf(r.height() * 0.62f, r.width() / 2)
        path.rewind()
        path.addRoundRect(r.left, r.top - 1, r.right, r.bottom, floatArrayOf(0f, 0f, 0f, 0f, round, round, round, round), Path.Direction.CW)
        canvas.drawPath(path, paint)
    }

    companion object {
        private val path = Path()
        fun of(prefs: Prefs) = prefs.store.getString(Prefs.EYE, null).let { key -> entries.firstOrNull { it.key == key } } ?: AUTO
    }
}

/** The top of a phone with one kind of camera, to choose from. */
@android.annotation.SuppressLint("ViewConstructor")
class EyePicture(context: Context, private val eye: Eye) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    var chosen = false
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 13 * dp
        path.rewind()
        path.addRoundRect(0f, 0f, w, h, floatArrayOf(r, r, r, r, 4 * dp, 4 * dp, 4 * dp, 4 * dp), Path.Direction.CW)
        paint.color = context.getColor(if (chosen) R.color.accent else R.color.line)
        canvas.drawPath(path, paint)
        canvas.save()
        canvas.clipPath(path)
        paint.color = if (chosen) context.getColor(R.color.on_accent) else context.getColor(R.color.ink)
        if (eye == Eye.AUTO) {
            paint.textSize = 17 * dp
            paint.isFakeBoldText = true
            canvas.drawText("A", (w - paint.measureText("A")) / 2, h / 2 + 6 * dp, paint)
        } else {
            // A phone 320 wide, small.
            val scale = w / 320f
            eye.place(null, w, 34 * scale * 1.5f, scale * 1.15f)?.let { eye.draw(canvas, it, paint) }
        }
        canvas.restore()
    }
}
