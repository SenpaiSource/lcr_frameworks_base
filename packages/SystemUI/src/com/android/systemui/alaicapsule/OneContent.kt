package com.android.systemui.alaicapsule

import com.android.systemui.res.R
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Capsule and cards of One UI 9.5: cards follow the light or dark theme, music lies on its cover.
 * All sizes were measured on straightened film; [dp] is a 360th of the width of the screen.
 */
class OneContent(context: Context, dp: Float, private val cards: () -> Int) : BarContent(context, dp, Style.ONE) {

    private val night get() = when (cards()) { 1 -> false; 2 -> true; else -> darkTheme }
    private val darkTheme get() = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val paper get() = if (night) 0xFF242528.toInt() else 0xFFF6F7F9.toInt()
    private val words get() = if (night) 0xFFF6F6F8.toInt() else 0xFF17181C.toInt()
    private val path = Path()
    private val place = Matrix()

    // region Capsule

    override fun capsuleHeight(p: BarPlace) =
        if (p.bottom) super.capsuleHeight(p) else max(29.2f * dp, eyeHigh(p) + 5 * dp)

    private fun leadWidth(item: LiveItem) = (if (item.media != null && item.art != null) 43.5f else 25.2f) * dp
    private fun holeHalf(p: BarPlace) = (BarView.cameraInCapsule(p)?.width() ?: (21 * dp)) / 2

    override fun capsuleWidth(item: LiveItem, p: BarPlace): Float {
        if (p.bottom) return super.capsuleWidth(item, p)
        val trail = if (item.media != null) TITLE * dp else trailWidth(item, TEXT * dp)
        return ((max(leadWidth(item) + 8 * dp, trail + (7.5f + END) * dp) + holeHalf(p)) * 2 + p.extraWidth).clampWidth(104 * dp, widest(p, 0.62f))
    }

    /** Symbol and text belong to the ends of [r], wherever these are while the capsule moves. */
    override fun drawCapsule(c: Canvas, item: LiveItem, p: BarPlace, r: RectF, alpha: Float) {
        if (alpha <= 0.01f) return
        val half = (if (item.media != null && item.art != null) 12.7f else 12.2f) * dp
        if (!item.hideLead) {
            box.set(r.left + 2 * dp, r.centerY() - half, r.left + 2 * dp + leadWidth(item), r.centerY() + half)
            tile(c, item, RectF(box), 11 * dp, alpha, rim = true, rotationDeg = if (item.media != null) mediaArtRotation(item) else 0f)
        }
        if (item.media == null) return trail(c, item, r.right - END * dp, r.centerY(), TEXT * dp, alpha)
        if (item.hideTrail) return
        val room = (capsuleWidth(item, p) / 2 - holeHalf(p) - (7.5f + END) * dp).coerceAtLeast(TITLE * dp)
        ticker(c, null, item.title, r.right - END * dp - room, r.centerY() + TEXT * 0.36f * dp, TEXT * dp, alpha, room)
    }

    override fun trailColor(item: LiveItem) = if (item.kind == Kind.STATUS || item.kind == Kind.CALL) lighten(item.accent, 0.2f) else WHITE

    /** The picture of an activity on a rounded square; symbols are white on grey. */
    private fun tile(c: Canvas, item: LiveItem, r: RectF, radius: Float, alpha: Float, rim: Boolean = false, rotationDeg: Float = 0f) {
        val picture = item.art?.cover ?: item.icon
        if (picture != null) return picture(c, picture, r, radius, alpha, rotationDeg)
        // Clocks and what the system itself reports are grey.
        val grey = !item.recorder && (item.kind == Kind.TIMER || item.kind == Kind.SYSTEM)
        val color = if (grey) GREY else item.accent
        fun layer(box: RectF, corner: Float, color: Int) {
            plain(color, alpha)
            path.rewind()
            path.addSmoothRect(box, corner)
            c.drawPath(path, paint)
        }
        if (rim) {
            layer(r, radius, lighten(color, 0.2f))
            layer(RectF(r).apply { inset(1.7f * dp, 1.7f * dp) }, radius - 1.7f * dp, color)
        } else layer(r, radius, color)
        val size = r.height() * 0.6f
        when {
            item.glyph == R.drawable.g_stopwatch -> watch(c, r.centerX(), r.centerY(), if (rim) 14.5f * dp else 17 * dp, color, alpha)
            item.mark != null -> { box.set(r.centerX() - size / 2, r.centerY() - size / 2, r.centerX() + size / 2, r.centerY() + size / 2); picture(c, item.mark, RectF(box), 0f, alpha) }
            else -> glyph(c, item.glyph, r.centerX(), r.centerY(), size, WHITE, alpha)
        }
    }

    /** A solid white stopwatch [d] wide: a lid on top, a button at its shoulder, a short hand. */
    private fun watch(c: Canvas, x: Float, y: Float, d: Float, ground: Int, alpha: Float) {
        val cy = y + d * 0.11f
        plain(WHITE, alpha)
        c.drawCircle(x, cy, d / 2, paint)
        c.drawRoundRect(x - d * 0.24f, cy - d * 0.67f, x + d * 0.24f, cy - d * 0.535f, d * 0.05f, d * 0.05f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = d * 0.17f
        c.drawLine(x + d * 0.30f, cy - d * 0.30f, x + d * 0.40f, cy - d * 0.40f, paint)
        paint.color = blend(ground, 0xFF000000.toInt(), 0.25f).withAlpha(alpha)
        paint.strokeWidth = d * 0.07f
        c.drawLine(x, cy - d * 0.04f, x, cy - d * 0.27f, paint)
        paint.style = Paint.Style.FILL
    }

    private class Lap(val since: Long, val last: Long)
    private val laps = HashMap<String, Lap>()

    /**
     * One line, with [badge] as its first letter. What does not fit is first cut off, and after a
     * moment the whole line begins to pass by.
     */
    private fun ticker(c: Canvas, badge: Bitmap?, whole: String, x: Float, baseline: Float, size: Float, alpha: Float, room: Float) {
        if (room <= 0f) return
        val value = whole
        style(size, bold)
        text.letterSpacing = -0.011f
        val lead = if (badge == null) 0f else size * 1.25f
        val width = lead + text.measureText(value)
        fun write(at: Float, value: String = whole) {
            badge?.let {
                box.set(at, baseline - size * 0.86f, at + size, baseline + size * 0.14f)
                picture(c, it, RectF(box), size * 0.51f, alpha)
            }
            style(size, bold)
            text.color = WHITE.withAlpha(alpha)
            c.drawText(value, at + lead, baseline, text)
        }
        if (width <= room) { write(x); text.letterSpacing = 0f; return }
        alive = true
        val now = SystemClock.uptimeMillis()
        val seen = laps[value]
        val since = if (seen == null || now - seen.last > 400) now else seen.since
        if (laps.size > 6) laps.clear()
        laps[value] = Lap(since, now)
        val speed = 22 * dp
        val lap = width + 40 * dp
        val shift = max(0f, (now - since) / 1000f % (lap / speed + 1.4f) - 1.4f) * speed
        if (shift == 0f && badge != null) {
            write(x, android.text.TextUtils.ellipsize(value, text, room - lead, android.text.TextUtils.TruncateAt.END).toString())
            text.letterSpacing = 0f
            return
        }
        c.saveLayer(x - dp, baseline - size * 1.3f, x + room, baseline + size * 0.5f, null)
        write(x - shift)
        if (shift > 0f) write(x - shift + lap)
        text.letterSpacing = 0f
        // Both ends fade within a letter.
        val edge = (5 * dp / room).coerceIn(0.001f, 0.49f)
        fade.shader = LinearGradient(x, 0f, x + room, 0f, intArrayOf(if (shift == 0f) OPAQUE else 0, OPAQUE, OPAQUE, 0), floatArrayOf(0f, edge, 1 - edge, 1f), Shader.TileMode.CLAMP)
        c.drawRect(x - dp, baseline - size * 1.3f, x + room, baseline + size * 0.5f, fade)
        c.restore()
    }

    private val fade = Paint().apply { blendMode = android.graphics.BlendMode.DST_IN }

    // endregion
    // region Cards

    private fun rowOf(item: LiveItem) = item.actions.isNotEmpty() && item.media == null

    override fun cardHeight(item: LiveItem, w: Float): Float = when {
        item.kind == Kind.PANEL -> super.cardHeight(item, w)
        item.media != null -> 140 * dp
        else -> (if (rowOf(item)) 105 else 69) * dp + (if ((item.progress ?: -1f) >= 0) 19 * dp else 0f) + (if (item.slider != null) 38 * dp else 0f) + extraLines(item, w) * 18 * dp
    }

    /** Paper for most; for music the cover on black, sinking into it where the buttons are. */
    fun background(c: Canvas, item: LiveItem, r: RectF, alpha: Float) {
        val cover = item.art?.cover
        if (item.media == null) {
            plain(if (item.kind == Kind.PANEL) 0xFF17171B.toInt() else paper, alpha)
            c.drawRect(r, paint)
            return
        }
        plain(NIGHT, alpha)
        c.drawRect(r, paint)
        if (cover == null || cover.isRecycled || cover.width <= 0 || cover.height <= 0 || r.width() <= 0f || r.height() <= 0f) return
        val k = max(r.width() / cover.width, r.height() / cover.height)
        place.setScale(k, k)
        place.postTranslate(r.centerX() - cover.width * k / 2, r.centerY() - cover.height * k / 2)
        image.shader = null
        image.alpha = (255 * alpha).toInt()
        c.drawBitmap(cover, place, image)
        image.alpha = 255
        fun veil(share: Float) = NIGHT.withAlpha(share * alpha)
        paint.shader = LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(veil(0.46f), veil(0.56f), veil(0.86f), veil(0.96f), veil(1f)), floatArrayOf(0f, 0.4f, 0.62f, 0.82f, 1f), Shader.TileMode.CLAMP)
        paint.alpha = 255
        c.drawRect(r, paint)
        paint.shader = null
    }

    override fun drawCard(c: Canvas, item: LiveItem, w: Float, h: Float, alpha: Float) {
        if (item.kind == Kind.PANEL) return super.drawCard(c, item, w, h, alpha)
        spots.clear()
        drags.clear()
        if (item.media != null) music(c, item, item.media, w, alpha) else paperCard(c, item, w, h, alpha)
    }

    private fun say(
        c: Canvas, value: String, x: Float, baseline: Float, size: Float, face: Typeface, color: Int, alpha: Float, room: Float,
        spacing: Float = 0f,
    ) {
        text.letterSpacing = spacing
        line(c, value, x, baseline, size, color, alpha, room, face)
        text.letterSpacing = 0f
    }

    private fun music(c: Canvas, item: LiveItem, media: Media, w: Float, alpha: Float) {
        val pad = 25 * dp
        // Where it plays on the first line, what and by whom on the second.
        say(c, media.device ?: context.getString(R.string.this_phone), pad, 25 * dp, 10.6f * dp, fonts.semi, WHITE, alpha, w - pad - 58 * dp, -0.03f)
        media.output?.let {
            sound(c, w - 33.2f * dp, 20.5f * dp, alpha)
            spots += Spot(RectF(w - 62 * dp, 0f, w, 34 * dp), it)
        }
        ticker(c, item.badge, if (item.text.isBlank()) item.title else "${item.title}  •  ${item.text}", pad, 47.6f * dp, 12.9f * dp, alpha, w - pad - 28 * dp)
        wave(c, item, media, 23 * dp, w - 23.5f * dp, 68.8f * dp, alpha)

        val y = 111 * dp
        val far = 104.3f * dp
        val near = 56.5f * dp
        fun button(glyph: Int, x: Float, size: Float, run: () -> Unit) {
            glyph(c, glyph, w / 2 + x, y, size, WHITE, alpha)
            spot(w / 2 + x, y, run)
        }
        fun own(extra: MediaExtra, x: Float) {
            if (extra.icon == null) return button(extra.glyph, x, 21 * dp, extra.run)
            box.set(w / 2 + x - 9.5f * dp, y - 9.5f * dp, w / 2 + x + 9.5f * dp, y + 9.5f * dp)
            picture(c, extra.icon, box, 0f, alpha)
            spot(w / 2 + x, y, extra.run)
        }
        media.extra?.let { own(it, -far) }
        media.extra2?.let { own(it, far) }
        skip(c, w / 2 - near, y, -1f, alpha)
        spot(w / 2 - near, y) { media.controls.previous() }
        if (media.playing) pause(c, w / 2, y, alpha) else play(c, w / 2 + 0.6f * dp, y, alpha)
        spot(w / 2, y) { media.controls.toggle() }
        skip(c, w / 2 + near, y, 1f, alpha)
        spot(w / 2 + near, y) { media.controls.next() }
    }

    private fun play(c: Canvas, x: Float, y: Float, alpha: Float) = arrow(c, x - 4.9f * dp, y, 10.4f * dp, 12.2f * dp, 0.9f * dp, alpha)

    private fun pause(c: Canvas, x: Float, y: Float, alpha: Float) {
        plain(WHITE, alpha)
        for (side in BarView.SIDES) c.drawRoundRect(x + side * 3 * dp - 1.8f * dp, y - 6 * dp, x + side * 3 * dp + 1.8f * dp, y + 6 * dp, 1.1f * dp, 1.1f * dp, paint)
    }

    private fun skip(c: Canvas, x: Float, y: Float, way: Float, alpha: Float) {
        arrow(c, x - way * 4.8f * dp, y, way * 8 * dp, 11.4f * dp, 0.9f * dp, alpha)
        c.drawRoundRect(x + way * 3.9f * dp - 1.05f * dp, y - 5.7f * dp, x + way * 3.9f * dp + 1.05f * dp, y + 5.7f * dp, 0.9f * dp, 0.9f * dp, paint)
    }

    /** A speaker inside two waves that nearly close around it. */
    private fun sound(c: Canvas, x: Float, y: Float, alpha: Float) {
        plain(WHITE, alpha)
        path.rewind()
        path.moveTo(x - 6.6f * dp, y - 3.4f * dp)
        path.lineTo(x - 0.8f * dp, y)
        path.lineTo(x - 6.6f * dp, y + 3.4f * dp)
        path.close()
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = 1.1f * dp
        c.drawPath(path, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 1.5f * dp
        c.drawArc(x - 7 * dp, y - 7 * dp, x + 7 * dp, y + 7 * dp, -116f, 232f, false, paint)
        c.drawArc(x - 3.7f * dp, y - 3.7f * dp, x + 3.7f * dp, y + 3.7f * dp, -75f, 150f, false, paint)
        paint.style = Paint.Style.FILL
    }

    /** Played music swells into two waves in the colours of the cover, up to a round handle. */
    private fun wave(c: Canvas, item: LiveItem, media: Media, left: Float, right: Float, y: Float, alpha: Float) {
        val color = item.art?.accent ?: lighten(item.accent, 0.3f)
        val total = media.durationMs
        val at = scrub ?: if (total > 0) media.position().toFloat() / total else 0f
        val x = lerp(left, right, at.coerceIn(0f, 1f))
        wave.to(if (media.playing) 1f else 0f)
        if (media.playing) alive = true

        plain(WHITE, 0.5f * alpha)
        if (x + 13 * dp < right) c.drawRoundRect(x + 11 * dp, y - 2.1f * dp, right, y + 2.1f * dp, 2.1f * dp, 2.1f * dp, paint)
        val time = SystemClock.uptimeMillis() / 1000f
        fun swell(high: Float, humps: Float, pace: Float, from: Float, color: Int, share: Float) {
            path.rewind()
            path.moveTo(left, y)
            for (i in 0..36) {
                val u = i / 36f
                val hump = 0.5f + 0.5f * sin(u * humps * 2 * PI.toFloat() - time * pace + from)
                path.lineTo(lerp(left, x, u), y - max(0f, sin(PI.toFloat() * u)).pow(0.7f) * hump * high * dp * wave.value)
            }
            path.lineTo(x, y)
            path.close()
            plain(color, share * alpha)
            c.drawPath(path, paint)
        }
        swell(8f, 1.9f, 1.3f, PI.toFloat() + 0.5f, turned(color), 1f)
        swell(9.5f, 1.9f, 1.3f, 0f, lighten(color, 0.72f), 0.92f)
        // Lit from above.
        paint.shader = LinearGradient(0f, y - 2.6f * dp, 0f, y + 2.6f * dp, lighten(color, 0.08f).withAlpha(alpha), blend(color, 0xFF7A0038.toInt(), 0.2f).withAlpha(alpha), Shader.TileMode.CLAMP)
        paint.alpha = 255
        c.drawRoundRect(left, y - 2.5f * dp, max(x, left + 5 * dp), y + 2.5f * dp, 2.5f * dp, 2.5f * dp, paint)
        paint.shader = null
        disc(c, x, y, 8 * dp, WHITE, alpha)
        disc(c, x, y, 5.5f * dp, color, alpha)

        val past = formatClock((at * total).toLong())
        val all = formatClock(total)
        style(10.5f * dp, normal)
        val label = text.measureText(all)
        say(c, past, 25 * dp, 88 * dp, 10.5f * dp, normal, WHITE, alpha * 0.75f, 80 * dp, -0.02f)
        say(c, all, right - 0.4f * dp - label, 88 * dp, 10.5f * dp, normal, WHITE, alpha * 0.75f, label + dp, -0.02f)
        if (total > 0) drags += Drag(RectF(left - 8 * dp, y - 15 * dp, right + 8 * dp, y + 13 * dp))
    }

    /** The neighbour of [color] on the colour wheel, towards violet for a pink. */
    private fun turned(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + 330) % 360
        return Color.HSVToColor(hsv)
    }

    private fun paperCard(c: Canvas, item: LiveItem, w: Float, h: Float, alpha: Float) {
        val tile = RectF(13.2f * dp, 13.9f * dp, 53.8f * dp, 53.9f * dp)
        if (item.progress == LiveItem.BUSY) rainbow(c, tile.centerX(), tile.centerY(), 17 * dp, 4 * dp, alpha) else tile(c, item, tile, 15.5f * dp, alpha)
        val left = 68 * dp
        var right = w - 22 * dp
        item.toggle?.let { toggle ->
            val y = tile.centerY()
            box.set(right - 40 * dp, y - 12 * dp, right, y + 12 * dp)
            plain(if (toggle.on) toggle.color else 0xFF9A9CA3.toInt(), alpha)
            c.drawRoundRect(box, 12 * dp, 12 * dp, paint)
            disc(c, if (toggle.on) box.right - 12 * dp else box.left + 12 * dp, y, 9.5f * dp, WHITE, alpha)
            spots += Spot(RectF(box).apply { inset(-12 * dp, -14 * dp) }, toggle.flip)
            right -= 52 * dp
        }
        val label = trailText(item)
        val clock = item.clock
        if (clock != null && item.kind == Kind.TIMER) {
            // One UI counts the hundredths too, in light figures.
            if (clock.paused == null) alive = true
            val hundredths = if (clock.countDown) "" else "." + (clock.millis() / 10 % 100).toString().padStart(2, '0')
            say(c, formatClock(clock) + hundredths, left - 0.6f * dp, 34 * dp, 23.8f * dp, fonts.light, words, alpha, right - left)
            say(c, item.title, left, 55 * dp, 12.8f * dp, normal, words, alpha * 0.74f, right - left, 0.035f)
        } else {
            val told = item.kind == Kind.MESSAGE || item.kind == Kind.SYSTEM || (item.kind == Kind.CALL && clock == null)
            if (label.isNotEmpty() && !told && item.toggle == null && !item.headline) {
                style(18 * dp, fonts.regular)
                val tw = min(steady(label), w * 0.34f)
                line(c, label, right - tw, 41 * dp, 18 * dp, words, alpha, tw + dp, fonts.regular)
                right -= tw + 10 * dp
            }
            say(c, item.title, left, 32 * dp, 14.6f * dp, fonts.semi, if (item.alert) item.accent else words, alpha, right - left)
            val layout = wrap(item, w)
            if (layout == null) say(c, item.text, left, 50 * dp, 12.3f * dp, normal, words, alpha * 0.74f, right - left, 0.02f) else {
                layout.paint.color = words.withAlpha(alpha * 0.74f)
                c.save()
                c.translate(left, 38 * dp)
                layout.draw(c)
                c.restore()
            }
        }
        val base = h - (if (rowOf(item)) 38 else 4) * dp
        item.progress?.takeIf { it >= 0 }?.let { share ->
            if (w - 24 * dp > left) {
                val y = base - 11 * dp
                plain(words, 0.14f * alpha)
                c.drawRoundRect(left, y - 2.1f * dp, w - 24 * dp, y + 2.1f * dp, 2.1f * dp, 2.1f * dp, paint)
                plain(item.accent, alpha)
                c.drawRoundRect(left, y - 2.1f * dp, max(left + 5 * dp, lerp(left, w - 24 * dp, share)), y + 2.1f * dp, 2.1f * dp, 2.1f * dp, paint)
            }
        }
        item.slider?.let { slider -> controlSlider(c, slider, left, w - 24 * dp, base - 20 * dp, item.accent, alpha, words) }
        if (!rowOf(item)) return
        // Plain words for buttons, a hairline between them.
        val row = item.actions.take(3)
        val side = 9.4f * dp
        if (row.isEmpty()) return
        val step = (w - 2 * side) / row.size
        row.forEachIndexed { i, action ->
            val x = side + step * (i + 0.5f)
            val y = h - 19 * dp
            style(13.4f * dp, fonts.medium)
            text.letterSpacing = 0.018f
            val tw = min(text.measureText(action.label), step - 12 * dp)
            val color = if (item.kind == Kind.CALL || action.color == LiveItem.CALL_RED) action.color.takeIf { it != 0 } ?: words else words
            say(c, action.label, x - tw / 2, y, 13.4f * dp, fonts.medium, color, alpha, tw + dp, 0.018f)
            if (i > 0) {
                plain(words, 0.08f * alpha)
                c.drawRect(side + step * i - dp / 2, y - 9 * dp, side + step * i + dp / 2, y + dp, paint)
            }
            spots += Spot(RectF(side + step * i, h - 40 * dp, side + step * (i + 1), h), action.run)
        }
    }

    // endregion

    private companion object {
        /** Size of the text in the capsule and the room of a title there. */
        const val TEXT = 12.8f
        const val TITLE = 40.5f
        /** From the end of the text to the end of the capsule. */
        const val END = 7f
        val GREY = 0xFF989BA2.toInt()
        val NIGHT = 0xFF08080A.toInt()
    }
}
