package com.android.systemui.alaicapsule

import com.android.systemui.res.R
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.min

/**
 * Capsule and cards of HarmonyOS: a disc in the colour of the app at the end of a black capsule,
 * smoked glass with large type and round buttons below. [dp] is a 360th of the width of the screen,
 * [both] tells whether a drop hangs beside the capsule, and [apart] how far it has come.
 */
class HarmonyContent(context: Context, dp: Float, private val both: () -> Boolean, private val apart: () -> Float) : BarContent(context, dp, Style.HARMONY) {

    // region Capsule

    private fun holeHalf(p: BarPlace) = (BarView.cameraInCapsule(p)?.width() ?: (21.5f * dp)) / 2

    /** Where the text beside the symbol begins: always clear of it, however thick the capsule is. */
    private fun start(height: Float) = height + 5.7f * dp

    override fun capsuleHeight(p: BarPlace) =
        if (p.bottom) super.capsuleHeight(p) else max(27.8f * dp, eyeHigh(p) + 5 * dp)

    /** Alone it is centred on the camera; beside a drop only its right end is. */
    override fun capsuleWidth(item: LiveItem, p: BarPlace): Float {
        if (p.bottom) return super.capsuleWidth(item, p)
        val h = capsuleHeight(p)
        val trail = narrow { trailWidth(item, TEXT * dp) }
        val width = if (both()) start(h) + trail + 10.8f * dp + holeHalf(p) + h / 2
        else max(h + 5 * dp, trail + 19.5f * dp).let { (it + holeHalf(p)) * 2 }
        return (width + p.extraWidth).clampWidth(h * 2, widest(p, 0.6f))
    }

    override fun drawCapsule(c: Canvas, item: LiveItem, p: BarPlace, r: RectF, alpha: Float) {
        val h = r.height()
        if (!item.hideLead) coin(c, item, r.left + h / 2, r.centerY(), h / 2 - 1.5f * dp, alpha, rotationDeg = if (item.media != null) mediaArtRotation(item) else 0f)
        narrow {
            val w = trailWidth(item, TEXT * dp)
            // Beside the symbol when there is a drop, else at the far end.
            val right = lerp(r.right - 10 * dp, r.left + start(h) + w, apart().coerceIn(0f, 1f))
            val hole = BarView.cameraInCapsule(p)
            // It fades where it would go under the camera.
            val hidden = if (hole == null) 0f else {
                val x = hole.centerX() + p.shiftX
                val reach = holeHalf(p) + 3 * dp
                (min(right, x + reach) - max(right - w, x - reach)) / (7 * dp)
            }
            trail(c, item, right, r.centerY(), TEXT * dp, alpha * (1 - hidden.coerceIn(0f, 1f)))
        }
    }

    override fun trailColor(item: LiveItem) = if (item.kind == Kind.STATUS || item.kind == Kind.CALL) lighten(item.accent, 0.15f) else WHITE

    fun drawDrop(c: Canvas, item: LiveItem, x: Float, y: Float, r: Float, alpha: Float) = coin(c, item, x, y, r - 2 * dp, alpha)

    /** The picture of an activity, or its symbol on its colour, on a disc. */
    private fun coin(c: Canvas, item: LiveItem, x: Float, y: Float, r: Float, alpha: Float, rotationDeg: Float = 0f) {
        box.set(x - r, y - r, x + r, y + r)
        val picture = item.art?.cover ?: item.icon
        if (picture != null) return picture(c, picture, RectF(box), r, alpha, rotationDeg)
        disc(c, x, y, r, colorOf(item), alpha)
        symbol(c, item, x, y, r * 1.06f, alpha)
    }

    /** Clocks are blue here, music without a cover grey. */
    private fun colorOf(item: LiveItem) = when {
        item.recorder -> item.accent
        item.kind == Kind.TIMER -> 0xFF164BF5.toInt()
        item.media != null -> 0xFF63656D.toInt()
        else -> item.accent
    }

    private fun symbol(c: Canvas, item: LiveItem, x: Float, y: Float, size: Float, alpha: Float) = when {
        item.media != null -> glyph(c, R.drawable.g_notes, x, y, size * 1.3f, 0xFF1C1D21.toInt(), alpha)
        item.kind == Kind.TIMER && !item.recorder -> dial(c, x, y, size / 2, alpha)
        item.mark != null -> { val half = size * 0.6f; picture(c, item.mark, RectF(x - half, y - half, x + half, y + half), 0f, alpha) }
        else -> glyph(c, item.glyph, x, y, size * 1.2f, WHITE, alpha)
    }

    /** A ring open at the upper left, its end bent inwards, and a hand pointing at the gap. */
    private fun dial(c: Canvas, x: Float, y: Float, r: Float, alpha: Float) {
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = r * 0.2f
        paint.color = 0xFFCFE6FF.toInt().withAlpha(alpha)
        val m = r * 0.9f
        c.drawArc(x - m, y - m, x + m, y + m, -90f, 314f, false, paint)
        c.drawLine(x, y - m, x, y - m * 0.68f, paint)
        c.drawLine(x - m * 0.46f, y - m * 0.46f, x, y, paint)
        paint.style = Paint.Style.FILL
    }

    /** The figures of the original are narrower than those of the font used here. */
    private inline fun <T> narrow(write: () -> T): T {
        val own = context.isHarmony
        if (!own) text.textScaleX = 0.87f
        return write().also { text.textScaleX = 1f }
    }

    private val Context.isHarmony get() = android.os.Build.MANUFACTURER.equals("huawei", ignoreCase = true)

    // endregion
    // region Cards

    private fun rounds(item: LiveItem) = item.actions.filter { it.glyph != 0 }.take(2)
    private fun words(item: LiveItem) = item.actions.filter { it.glyph == 0 }.take(3)

    override fun cardHeight(item: LiveItem, w: Float): Float = when {
        item.kind == Kind.PANEL -> super.cardHeight(item, w)
        item.media != null -> 146 * dp
        else -> 66.5f * dp + extraLines(item, w) * 18 * dp + (if (item.progress != null) 22 * dp else 0f) + (if (item.slider != null) 38 * dp else 0f) + if (words(item).isNotEmpty()) 45 * dp else 0f
    }

    override fun drawCard(c: Canvas, item: LiveItem, w: Float, h: Float, alpha: Float) {
        if (item.kind == Kind.PANEL) return super.drawCard(c, item, w, h, alpha)
        spots.clear()
        drags.clear()
        if (item.media != null) music(c, item, item.media, w, alpha) else lineCard(c, item, w, h, alpha)
    }

    /** The app on a rounded square, lit from above. */
    private fun square(c: Canvas, item: LiveItem, r: RectF, alpha: Float) {
        val picture = item.art?.cover ?: item.icon
        if (picture != null) return picture(c, picture, r, 8 * dp, alpha)
        val color = colorOf(item)
        if (item.media != null) plain(WHITE, 0.12f * alpha) else {
            paint.shader = LinearGradient(0f, r.top, 0f, r.bottom, lighten(color, 0.14f).withAlpha(alpha), color.withAlpha(alpha), Shader.TileMode.CLAMP)
            paint.alpha = 255
        }
        c.drawRoundRect(r, 8 * dp, 8 * dp, paint)
        paint.shader = null
        symbol(c, item, r.centerX(), r.centerY(), 18.5f * dp, alpha)
    }

    private fun lineCard(c: Canvas, item: LiveItem, w: Float, h: Float, alpha: Float) {
        val cy = 33.3f * dp
        box.set(11.5f * dp, cy - 16.2f * dp, 44 * dp, cy + 16.2f * dp)
        if (item.progress == LiveItem.BUSY) rainbow(c, box.centerX(), box.centerY(), 14 * dp, 3.4f * dp, alpha) else square(c, item, RectF(box), alpha)
        val left = 57 * dp
        var right = w - 12 * dp
        val row = rounds(item)
        for (action in row.asReversed()) {
            round(c, item, action, right - 20 * dp, cy, alpha)
            right -= 52.5f * dp
        }
        item.toggle?.let { toggle ->
            box.set(right - 42 * dp, cy - 12 * dp, right - 2 * dp, cy + 12 * dp)
            plain(if (toggle.on) toggle.color else WHITE, (if (toggle.on) 1f else 0.26f) * alpha)
            c.drawRoundRect(box, 12 * dp, 12 * dp, paint)
            disc(c, if (toggle.on) box.right - 12 * dp else box.left + 12 * dp, cy, 9.5f * dp, WHITE, alpha)
            spots += Spot(RectF(box).apply { inset(-12 * dp, -18 * dp) }, toggle.flip)
            right -= 54 * dp
        }
        val label = trailText(item)
        val clock = item.clock
        if (clock != null && item.kind == Kind.TIMER) {
            narrow { time(c, clock, left, cy + 11 * dp, 30.4f * dp, WHITE, alpha) }
        } else {
            val told = item.kind == Kind.MESSAGE || item.kind == Kind.SYSTEM || (item.kind == Kind.CALL && clock == null)
            if (label.isNotEmpty() && !told && item.toggle == null && !item.headline) narrow {
                style(24 * dp, bold)
                val tw = min(steady(label), w * 0.34f)
                line(c, label, right - tw - 4 * dp, cy + 8.7f * dp, 24 * dp, WHITE, alpha, tw + dp, bold)
                right -= tw + 14 * dp
            }
            line(c, item.title, left, cy - 2.4f * dp, 16.5f * dp, if (item.alert) lighten(item.accent, 0.15f) else WHITE, alpha, right - left, bold)
            val layout = wrap(item, w)
            if (layout == null) line(c, item.text, left, cy + 15.5f * dp, 13.2f * dp, WHITE, alpha * 0.6f, right - left) else {
                layout.paint.color = WHITE.withAlpha(alpha * 0.6f)
                c.save()
                c.translate(left, cy + 4 * dp)
                layout.draw(c)
                c.restore()
            }
        }
        val below = h - (if (words(item).isNotEmpty()) 45 else 0) * dp
        val share = item.progress
        if (share != null && (share < 0 || item.stops.isNotEmpty())) stages(c, item, 14 * dp, w - 14 * dp, below - 19 * dp, alpha)
        else if (share != null) bar(c, 14 * dp, w - 14 * dp, below - 19 * dp, share, lighten(colorOf(item), 0.12f), alpha)
        item.slider?.let { slider -> controlSlider(c, slider, 14 * dp, w - 14 * dp, below - 20 * dp, lighten(colorOf(item), 0.12f), alpha) }
        val buttons = words(item)
        if (buttons.isEmpty()) return
        val gap = 8 * dp
        val bw = (w - 23 * dp - gap * (buttons.size - 1)) / buttons.size
        buttons.forEachIndexed { i, action ->
            box.set(11.5f * dp + i * (bw + gap), h - 46 * dp, 11.5f * dp + i * (bw + gap) + bw, h - 12 * dp)
            button(c, action, box, alpha)
        }
    }

    /** Dark for what goes on, a red ring for what ends it, solid colours for calls. */
    private fun round(c: Canvas, item: LiveItem, action: LiveAction, x: Float, y: Float, alpha: Float) {
        val ends = action.glyph == R.drawable.g_stop || action.glyph == R.drawable.g_close || action.color == LiveItem.CALL_RED
        when {
            item.kind == Kind.CALL -> { disc(c, x, y, 20 * dp, action.color.takeIf { it != 0 } ?: WHITE, alpha); glyph(c, action.glyph, x, y, 22 * dp, WHITE, alpha) }
            ends -> {
                disc(c, x, y, 20 * dp, 0xFF000000.toInt(), 0.4f * alpha)
                paint.style = Paint.Style.STROKE
                paint.shader = null
                paint.strokeWidth = 1.4f * dp
                paint.color = 0xFFE8606A.toInt().withAlpha(alpha)
                c.drawCircle(x, y, 19.3f * dp, paint)
                paint.style = Paint.Style.FILL
                if (action.glyph == R.drawable.g_stop || action.glyph == R.drawable.g_close) {
                    plain(RED, alpha)
                    c.drawRoundRect(x - 8.1f * dp, y - 8.1f * dp, x + 8.1f * dp, y + 8.1f * dp, 2.6f * dp, 2.6f * dp, paint)
                } else glyph(c, action.glyph, x, y, 21 * dp, RED, alpha)
            }
            else -> {
                disc(c, x, y, 20 * dp, 0xFF000000.toInt(), 0.4f * alpha)
                when (action.glyph) {
                    R.drawable.g_pause -> bars(c, x, y, 5.1f * dp, 4.7f * dp, 14.8f * dp, 1.2f * dp, alpha)
                    R.drawable.g_play -> arrow(c, x - 5 * dp, y, 12.5f * dp, 14.5f * dp, 1.2f * dp, alpha)
                    else -> glyph(c, action.glyph, x, y, 21 * dp, WHITE, alpha)
                }
            }
        }
        spots += Spot(RectF(x - 25 * dp, y - 28 * dp, x + 25 * dp, y + 28 * dp), action.run)
    }

    private fun bars(c: Canvas, x: Float, y: Float, apart: Float, wide: Float, high: Float, soft: Float, alpha: Float) {
        plain(WHITE, alpha)
        for (side in BarView.SIDES) c.drawRoundRect(x + side * apart - wide / 2, y - high / 2, x + side * apart + wide / 2, y + high / 2, soft, soft, paint)
    }

    private fun bar(c: Canvas, from: Float, to: Float, y: Float, share: Float, color: Int, alpha: Float) {
        val r = lerp(2.25f, 3.4f, seekHeight.value) * dp
        plain(WHITE, 0.13f * alpha)
        c.drawRoundRect(from, y - r, to, y + r, r, r, paint)
        plain(color, alpha)
        if (share > 0f) c.drawRoundRect(from, y - r, max(from + 2 * r, lerp(from, to, share)), y + r, r, r, paint)
    }

    private fun music(c: Canvas, item: LiveItem, media: Media, w: Float, alpha: Float) {
        follow(item)
        box.set(11.5f * dp, 13.5f * dp, 43.7f * dp, 45.7f * dp)
        val art = RectF(box)
        if (item.art?.cover != null) cover(c, item, alpha) else square(c, item, art, alpha)
        item.badge?.let {
            box.set(art.right - 13 * dp, art.bottom - 13 * dp, art.right + 0.7f * dp, art.bottom + 0.7f * dp)
            picture(c, it, box, 4 * dp, alpha)
        }
        val left = 55.5f * dp
        val right = w - (if (media.output != null) 50 else 14) * dp
        marquee(c, item.title, left, 30 * dp, 19.4f * dp, alpha, right - left)
        line(c, item.text, left, 51 * dp, 13.4f * dp, WHITE, alpha * 0.6f, right - left)
        media.output?.let {
            disc(c, w - 27.5f * dp, 23 * dp, 14 * dp, WHITE, 0.13f * alpha)
            glyph(c, R.drawable.g_output, w - 27.5f * dp, 23 * dp, 18.5f * dp, WHITE, alpha)
            spots += Spot(RectF(w - 52 * dp, 0f, w, 46 * dp), it)
        }

        val y = 73.5f * dp
        val total = media.durationMs
        val at = (scrub ?: if (total > 0) media.position().toFloat() / total else 0f).coerceIn(0f, 1f)
        val from = 45 * dp
        val to = w - 47.5f * dp
        narrow {
            style(11.4f * dp, normal)
            val label = text.measureText(formatClock(total))
            line(c, formatClock((at * total).toLong()), 12.5f * dp, y + 4.1f * dp, 11.4f * dp, WHITE, alpha * 0.55f, from)
            line(c, formatClock(total), w - 14.5f * dp - label, y + 4.1f * dp, 11.4f * dp, WHITE, alpha * 0.55f, label + dp)
        }
        bar(c, from, to, y, at, WHITE, alpha)
        if (total > 0) drags += Drag(RectF(from, y - 13 * dp, to, y + 13 * dp))

        val cy = 117.5f * dp
        val near = 66.5f * dp
        val far = 128.5f * dp
        fun own(extra: MediaExtra, x: Float) {
            if (extra.icon != null) {
                box.set(x - 11 * dp, cy - 11 * dp, x + 11 * dp, cy + 11 * dp)
                picture(c, extra.icon, box, 0f, alpha)
            } else glyph(c, extra.glyph, x, cy, 25 * dp, WHITE, alpha)
            spot(x, cy, extra.run)
        }
        media.extra2?.let { own(it, w / 2 - far) }
        media.extra?.let { own(it, w / 2 + far) }
        skip(c, w / 2 - near, cy, -1f, alpha)
        spot(w / 2 - near, cy) { media.controls.previous() }
        if (media.playing) bars(c, w / 2, cy, 6.6f * dp, 7 * dp, 22 * dp, 2 * dp, alpha) else arrow(c, w / 2 - 7 * dp, cy, 18 * dp, 21 * dp, 1.8f * dp, alpha)
        spot(w / 2, cy) { media.controls.toggle() }
        skip(c, w / 2 + near, cy, 1f, alpha)
        spot(w / 2 + near, cy) { media.controls.next() }
    }

    private fun skip(c: Canvas, x: Float, y: Float, way: Float, alpha: Float) {
        arrow(c, x - way * 10.2f * dp, y, way * 14.5f * dp, 17 * dp, 1.4f * dp, alpha)
        c.drawRoundRect(x + way * 8.6f * dp - 1.6f * dp, y - 8.5f * dp, x + way * 8.6f * dp + 1.6f * dp, y + 8.5f * dp, 1.4f * dp, 1.4f * dp, paint)
    }

    // endregion

    private companion object {
        /** Size of the text in the capsule. */
        const val TEXT = 12.7f
        val RED = 0xFFF2303E.toInt()
    }
}
