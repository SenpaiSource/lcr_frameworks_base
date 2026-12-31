package com.android.systemui.alaicapsule

import android.graphics.RectF
import android.view.DisplayCutout
import kotlin.math.min

/**
 * Where the camera really is. The box a phone reports is meant for keeping text away from it and
 * often has a wide margin, or reaches up to the edge of the screen; the outline it reports
 * separately is usually exact.
 */
fun cameraOf(cutout: DisplayCutout?, density: Float): RectF? {
    val box = cutout?.boundingRectTop?.takeIf { !it.isEmpty }?.let(::RectF) ?: return null
    val outline = cutout.cutoutPath?.let { path -> RectF().also { path.computeBounds(it, true) } }
    return trueHole(box, outline, density)
}

fun trueHole(box: RectF, outline: RectF?, density: Float): RectF {
    // An outline of several holes, or of a whole edge, does not lie inside this box.
    val safeOutline = outline?.takeIf { !it.isEmpty && RectF(box).apply { inset(-2f, -2f) }.contains(it) }
    val hole = RectF(safeOutline ?: box)
    if (hole.top <= 1 && hole.height() > hole.width() * 1.2f) hole.top = hole.bottom - hole.width()
    // No camera is as large as this: there is still a margin around it.
    val side = min(hole.width(), hole.height())
    if (side > 30 * density) ((side - 24 * density) / 2).let { hole.inset(it, it) }
    return hole
}
