package com.android.systemui.alaicapsule

import com.android.systemui.res.R
import android.content.Context
import android.graphics.Canvas
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Capsule and cards of OriginOS 7: black, with a glow in the colour of the activity rising from below. */
class OriginContent(context: Context, dp: Float) : BarContent(context, dp, Style.ORIGIN) {

    /** Clocks are orange here. */
    private fun tint(item: LiveItem) = if (item.glyph == R.drawable.g_stopwatch || item.kind == Kind.ALARM) ORANGE else item.art?.accent ?: item.accent

    // region Capsule

    override fun capsuleWidth(item: LiveItem, p: BarPlace): Float {
        if (p.bottom) return super.capsuleWidth(item, p)
        val trail = trailWidth(item, 13.5f * dp) + 12 * dp
        val hole = BarView.cameraInCapsule(p)?.width() ?: (22 * dp)
        return ((max(29 * dp, trail) + hole / 2 + 6 * dp) * 2 + p.extraWidth).clampWidth(116 * dp, widest(p, 0.58f))
    }

    override fun drawCapsule(c: Canvas, item: LiveItem, p: BarPlace, r: RectF, alpha: Float) {
        val side = 18.5f * dp
        val inset = (r.height() - side) / 2 + 3 * dp
        if (!item.hideLead) {
            box.set(r.left + inset, r.centerY() - side / 2, r.left + inset + side, r.centerY() + side / 2)
            tile(c, item, box, 5 * dp, alpha, rotationDeg = if (item.media != null) mediaArtRotation(item) else 0f)
        }
        trail(c, item, r.right - 12 * dp, r.centerY(), 13.5f * dp, alpha)
    }

    override fun trailColor(item: LiveItem) = if (item.kind == Kind.STATUS || item.kind == Kind.CALL) lighten(item.accent, 0.12f) else WHITE

    fun drawDrop(c: Canvas, item: LiveItem, r: RectF, alpha: Float) {
        val inset = r.width() * 0.17f
        tile(c, item, RectF(r).apply { inset(inset, inset) }, 6 * dp, alpha)
    }

    /** Pictures as they are; symbols in their colour on a darker square of the same. */
    private fun tile(c: Canvas, item: LiveItem, r: RectF, radius: Float, alpha: Float, rotationDeg: Float = 0f) {
        val picture = item.art?.cover ?: item.icon
        if (picture != null) return picture(c, picture, r, radius, alpha, rotationDeg)
        val color = tint(item)
        plain(color, 0.2f * alpha)
        c.drawRoundRect(r, radius, radius, paint)
        val size = r.height() * 0.66f
        when {
            item.glyph == R.drawable.g_stopwatch ->
                stopwatch(c, item.clock, r.centerX(), r.centerY(), size / 2, solid = true, alpha, body = color, metal = color, needle = 0xFF4A2A08.toInt())
            item.mark != null -> lead(c, item, RectF(r.centerX() - size / 2, r.centerY() - size / 2, r.centerX() + size / 2, r.centerY() + size / 2), alpha, round = false)
            else -> glyph(c, item.glyph, r.centerX(), r.centerY(), size, color, alpha)
        }
    }

    // endregion
    // region Cards

    private fun rounds(item: LiveItem) = item.actions.filter { it.glyph != 0 }.take(2)
    private fun words(item: LiveItem) = item.actions.filter { it.glyph == 0 }.take(3)

    override fun cardHeight(item: LiveItem, w: Float): Float = when {
        item.kind == Kind.PANEL -> super.cardHeight(item, w) + 22 * dp
        item.media != null -> 151 * dp
        else -> 85 * dp + extraLines(item, w) * 18 * dp + (if (item.progress != null) 24 * dp else 0f) + (if (item.slider != null) 38 * dp else 0f) + if (words(item).isNotEmpty()) 48 * dp else 0f
    }

    /** Two slow lights below the lower edge. */
    fun aurora(c: Canvas, item: LiveItem, r: RectF, alpha: Float) {
        if (alpha <= 0.01f) return
        val color = tint(item)
        val time = SystemClock.uptimeMillis() / 1000f
        val strong = if (item.media != null) 0.78f else 0.13f
        if (item.media?.playing == true) alive = true
        fun light(x: Float, y: Float, reach: Float, share: Float) {
            paint.shader = RadialGradient(x, y, max(reach, 1f), intArrayOf(color.withAlpha(share * alpha), color.withAlpha(share * 0.45f * alpha), color.withAlpha(0f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            paint.alpha = 255
            c.drawRect(r, paint)
        }
        val sway = 0.05f * sin(time * 0.7f)
        light(r.left + r.width() * (0.86f + sway), r.bottom + r.height() * 0.22f, r.width() * 0.62f, strong)
        light(r.left + r.width() * (0.2f - sway), r.bottom + r.height() * 0.42f, r.width() * 0.5f, strong * 0.8f)
        paint.shader = null
    }

    override fun drawCard(c: Canvas, item: LiveItem, w: Float, h: Float, alpha: Float) {
        if (item.kind == Kind.PANEL) {
            // Below the camera.
            c.translate(0f, 16 * dp)
            return super.drawCard(c, item, w, h, alpha)
        }
        spots.clear()
        drags.clear()
        if (item.media != null) music(c, item, item.media, w, alpha) else lineCard(c, item, w, h, alpha)
    }

    private fun music(c: Canvas, item: LiveItem, media: Media, w: Float, alpha: Float) {
        follow(item)
        box.set(22 * dp, 24.5f * dp, 70.5f * dp, 73 * dp)
        val art = RectF(box)
        cover(c, item, alpha)
        item.badge?.takeIf { item.art != null }?.let {
            box.set(art.right - 14 * dp, art.bottom - 14 * dp, art.right + dp, art.bottom + dp)
            picture(c, it, box, 4.5f * dp, alpha)
        }
        val left = art.right + 10 * dp
        val right = w - (if (media.output != null) 56 else 22) * dp
        marquee(c, item.title, left, 47 * dp, 15 * dp, alpha, right - left)
        line(c, item.text, left, 65 * dp, 12.5f * dp, WHITE, alpha * 0.72f, right - left)
        media.output?.let {
            glyph(c, R.drawable.g_output, w - 35 * dp, 40 * dp, 21 * dp, WHITE, alpha * 0.9f)
            spots += Spot(RectF(w - 58 * dp, 18 * dp, w - 12 * dp, 64 * dp), it)
        }

        val y = 87 * dp
        val total = media.durationMs
        val at = (scrub ?: if (total > 0) media.position().toFloat() / total else 0f).coerceIn(0f, 1f)
        style(11.5f * dp, normal)
        val label = text.measureText(if (total >= 3_600_000) "0:00:00" else "00:00")
        val from = 22 * dp + label + 10 * dp
        val to = w - from
        line(c, formatClock((at * total).toLong()), 22 * dp, y + 4.2f * dp, 11.5f * dp, WHITE, alpha * 0.72f, label + dp)
        line(c, formatClock(total), w - 22 * dp - label, y + 4.2f * dp, 11.5f * dp, WHITE, alpha * 0.72f, label + dp)
        val r = lerp(2f, 3.2f, seekHeight.value) * dp
        plain(WHITE, 0.2f * alpha)
        c.drawRoundRect(from, y - r, to, y + r, r, r, paint)
        plain(WHITE, 0.96f * alpha)
        c.drawRoundRect(from, y - r, max(from + 2 * r, lerp(from, to, at)), y + r, r, r, paint)
        if (total > 0) drags += Drag(RectF(from, y - 14 * dp, to, y + 13 * dp))

        val cy = 121 * dp
        glyph(c, R.drawable.g_prev, w / 2 - 58 * dp, cy, 30 * dp, WHITE, alpha)
        spot(w / 2 - 58 * dp, cy) { media.controls.previous() }
        glyph(c, if (media.playing) R.drawable.g_pause else R.drawable.g_play, w / 2, cy, 31 * dp, WHITE, alpha)
        spot(w / 2, cy) { media.controls.toggle() }
        glyph(c, R.drawable.g_next, w / 2 + 58 * dp, cy, 30 * dp, WHITE, alpha)
        spot(w / 2 + 58 * dp, cy) { media.controls.next() }
    }

    private fun lineCard(c: Canvas, item: LiveItem, w: Float, h: Float, alpha: Float) {
        val cy = 46 * dp
        box.set(20 * dp, cy - 20 * dp, 60 * dp, cy + 20 * dp)
        if (item.progress == LiveItem.BUSY) rainbow(c, box.centerX(), box.centerY(), 17 * dp, 4 * dp, alpha) else tile(c, item, RectF(box), 11 * dp, alpha)
        val left = 71 * dp
        var right = w - 17 * dp
        // The main button is last here and wears the colour; the other one is light.
        rounds(item).forEachIndexed { i, action ->
            val x = right - 21 * dp
            val color = when {
                item.kind == Kind.CALL || action.color == LiveItem.CALL_RED || action.color == WHITE -> action.color
                i == 0 && !item.recorder -> tint(item)
                else -> 0xFFDCDCE6.toInt()
            }.let { if (it == 0) 0xFFDCDCE6.toInt() else it }
            disc(c, x, cy, 21 * dp, color, alpha)
            glyph(c, action.glyph, x, cy, 23 * dp, if (color == 0xFFDCDCE6.toInt() || color == WHITE) 0xFF2C2A3A.toInt() else WHITE, alpha)
            spots += Spot(RectF(x - 24 * dp, cy - 28 * dp, x + 24 * dp, cy + 28 * dp), action.run)
            right -= 50 * dp
        }
        item.toggle?.let { toggle ->
            box.set(right - 42 * dp, cy - 12.5f * dp, right, cy + 12.5f * dp)
            plain(if (toggle.on) toggle.color else WHITE, (if (toggle.on) 1f else 0.26f) * alpha)
            c.drawRoundRect(box, 12.5f * dp, 12.5f * dp, paint)
            disc(c, if (toggle.on) box.right - 12.5f * dp else box.left + 12.5f * dp, cy, 10 * dp, WHITE, alpha)
            spots += Spot(RectF(box).apply { inset(-12 * dp, -20 * dp) }, toggle.flip)
            right -= 54 * dp
        }
        val label = trailText(item)
        val clock = item.clock
        if (clock != null && (item.kind == Kind.TIMER || item.kind == Kind.CALL)) {
            val name = item.kind == Kind.CALL
            if (name) line(c, item.title, left, cy - 1 * dp, 16 * dp, WHITE, alpha, right - left, bold) else time(c, clock, left, cy + 1 * dp, 18 * dp, WHITE, alpha)
            line(c, if (name) formatClock(clock) else item.title, left, cy + 17 * dp, 12.5f * dp, WHITE, alpha * 0.72f, right - left)
        } else {
            if (label.isNotEmpty() && item.kind != Kind.MESSAGE && item.kind != Kind.SYSTEM && item.toggle == null && !item.headline && rounds(item).isEmpty()) {
                style(20 * dp, bold)
                val tw = min(steady(label), w * 0.34f)
                line(c, label, right - tw - 5 * dp, cy + 7 * dp, 20 * dp, lighten(tint(item), 0.2f), alpha, tw + dp, bold)
                right -= tw + 15 * dp
            }
            line(c, item.title, left, cy - 1 * dp, 16 * dp, if (item.headline || item.alert) lighten(item.accent, 0.15f) else WHITE, alpha, right - left, bold)
            val layout = wrap(item, w)
            if (layout == null) line(c, item.text, left, cy + 17 * dp, 13 * dp, WHITE, alpha * 0.72f, right - left) else {
                layout.paint.color = WHITE.withAlpha(alpha * 0.72f)
                c.save()
                c.translate(left, cy + 6 * dp)
                layout.draw(c)
                c.restore()
            }
        }
        if (item.progress != null) stages(c, item, 22 * dp, w - 22 * dp, 90 * dp, alpha)
        item.slider?.let { slider -> controlSlider(c, slider, 22 * dp, w - 22 * dp, (if (item.progress != null) 118 else 92) * dp, tint(item), alpha) }
        val row = words(item)
        if (row.isEmpty()) return
        val gap = 8 * dp
        val bw = (w - 36 * dp - gap * (row.size - 1)) / row.size
        row.forEachIndexed { i, action ->
            box.set(18 * dp + i * (bw + gap), h - 52 * dp, 18 * dp + i * (bw + gap) + bw, h - 14 * dp)
            button(c, action, box, alpha)
        }
    }

    // endregion

    private companion object {
        val ORANGE = 0xFFFF9A2E.toInt()
    }
}
