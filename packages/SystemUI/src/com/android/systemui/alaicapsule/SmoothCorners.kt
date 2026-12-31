package com.android.systemui.alaicapsule

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Adds a rectangle whose sides flow into the corners instead of meeting an arc abruptly. Half of a
 * capsule leaves no room for that, so there it is a plain half circle.
 */
fun Path.addSmoothRect(box: RectF, radius: Float) {
    if (box.width() <= 0f || box.height() <= 0f) return
    val r = min(radius.coerceAtLeast(0f), min(box.width(), box.height()) / 2).coerceAtLeast(0.01f)
    // How far along each side the corner begins.
    val reach = min(r * (1 + SMOOTHNESS), min(box.width(), box.height()) / 2)
    val turn = (reach / r - 1) * PI.toFloat() / 4
    val arc = sin(PI.toFloat() / 4 - turn) * r * sqrt(2f)
    val c = r * tan(turn / 2) * cos(turn)
    val d = c * tan(turn)
    val b = (reach - arc - c - d) / 3
    val a = 2 * b
    val handle = 4f / 3 * tan((PI.toFloat() / 2 - 2 * turn) / 4) * r

    /** One corner at ([x], [y]), arriving along ([ux], [uy]) and leaving a quarter turn clockwise. */
    fun corner(x: Float, y: Float, ux: Float, uy: Float) {
        val vx = -uy
        val vy = ux
        fun px(p: Float, q: Float) = x + ux * (p - reach) + vx * q
        fun py(p: Float, q: Float) = y + uy * (p - reach) + vy * q
        val s = a + b + c
        val e = s + arc
        val f = d + arc
        lineTo(px(0f, 0f), py(0f, 0f))
        cubicTo(px(a, 0f), py(a, 0f), px(a + b, 0f), py(a + b, 0f), px(s, d), py(s, d))
        val hx = handle * cos(turn)
        val hy = handle * sin(turn)
        cubicTo(px(s + hx, d + hy), py(s + hx, d + hy), px(e - hy, f - hx), py(e - hy, f - hx), px(e, f), py(e, f))
        cubicTo(px(e + d, f + c), py(e + d, f + c), px(e + d, f + b + c), py(e + d, f + b + c), px(reach, reach), py(reach, reach))
    }

    moveTo(box.left + reach, box.top)
    corner(box.right, box.top, 1f, 0f)
    corner(box.right, box.bottom, 0f, 1f)
    corner(box.left, box.bottom, -1f, 0f)
    corner(box.left, box.top, 0f, -1f)
    close()
}

/** 0 is a plain arc, 1 the longest approach. */
private const val SMOOTHNESS = 0.6f
