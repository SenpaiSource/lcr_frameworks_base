package com.android.systemui.alaicapsule

import com.android.systemui.res.R
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * What the iPhone writes on its island and on the card it opens into. [dp] is a point of the
 * original; every place and size was read off Apple's own pictures. [both] tells whether a second
 * activity floats beside it, which leaves only the symbol on the island itself.
 */
class IslandContent(context: Context, dp: Float, private val both: () -> Boolean) : BarContent(context, dp, Style.IOS) {

    /** Every kind has a colour of its own, which its symbol and its figures wear. */
    private fun tint(item: LiveItem) = when {
        item.media != null -> item.art?.accent ?: WHITE
        item.recorder -> RED
        item.kind == Kind.TIMER || item.kind == Kind.ALARM -> ORANGE
        item.kind == Kind.CALL -> GREEN
        item.kind == Kind.NAVIGATION -> BLUE
        else -> lighten(item.accent, 0.12f)
    }

    /** Minutes without a leading zero. */
    override fun told(clock: Clock, ticksAgo: Int) = super.told(clock, ticksAgo).let { if (it.length == 5 && it[0] == '0') it.substring(1) else it }

    // region Island

    override fun capsuleHeight(p: BarPlace) =
        if (p.bottom) super.capsuleHeight(p) else max(HIGH * dp, eyeHigh(p) + 6 * dp)

    /** The empty island, wide enough for any camera. */
    fun idle(p: BarPlace) = max(IDLE * dp, (BarView.cameraInCapsule(p)?.width() ?: 0f) + 12 * dp)

    private fun inCall(item: LiveItem) = item.kind == Kind.CALL && item.clock != null

    /** Percent are told by a ring. */
    private fun ringed(item: LiveItem) = item.progress != null && (item.short.isEmpty() || item.short.endsWith("%"))

    private fun trailing(item: LiveItem): Float = when {
        item.media != null || inCall(item) -> 23 * dp
        ringed(item) -> RING * dp
        item.clock != null -> { style(TEXT * dp, bold); steady(told(item.clock)) * TIGHT }
        else -> trailWidth(item, TEXT * dp)
    }

    override fun capsuleWidth(item: LiveItem, p: BarPlace): Float {
        if (p.bottom) return super.capsuleWidth(item, p)
        if (both()) return idle(p) + 25 * dp + p.extraWidth
        style(TEXT * dp, bold)
        val lead = if (inCall(item)) 31 * dp + steady(trailText(item)) else 40.5f * dp
        val trail = trailing(item)
        val whole = idle(p) + 2 * max(lead, trail + 11.5f * dp)
        // Beyond the width of the original longer words move in towards the camera, which is smaller here.
        val hole = BarView.cameraInCapsule(p)?.width() ?: (22 * dp)
        return max(min(whole, WIDE * dp), hole + 2 * (max(trail, lead - 11.5f * dp) + 18 * dp)) + p.extraWidth
    }

    override fun drawCapsule(c: Canvas, item: LiveItem, p: BarPlace, r: RectF, alpha: Float) {
        val cy = r.centerY()
        if (inCall(item)) {
            glyph(c, R.drawable.g_call, r.left + 17 * dp, cy, 18 * dp, GREEN, alpha)
            if (!both()) {
                item.clock?.let { time(c, it, r.left + 27.5f * dp, cy + 5.8f * dp, TEXT * dp, GREEN, alpha) }
                bars(c, item, r.right - 12 * dp - 23 * dp, cy, 23 * dp, 15 * dp, ORANGE, alpha)
            }
            return
        }
        if (!item.hideLead) symbol(c, item, r.left + 18.5f * dp, cy, alpha, rotationDeg = if (item.media != null) mediaArtRotation(item) else 0f)
        if (both() || item.hideTrail) return
        val right = r.right - 11.5f * dp
        when {
            item.media != null -> bars(c, item, right - 21 * dp, cy, 21 * dp, 15 * dp, tint(item), alpha, animate = equalizerEnabled)
            ringed(item) -> progress(c, right - RING / 2 * dp, cy, (RING - 2.7f) / 2 * dp, 2.7f * dp, item, alpha)
            item.clock != null -> time(c, item.clock, right - trailing(item), cy + 5.8f * dp, TEXT * dp, trailColor(item), alpha, tight = TIGHT)
            else -> trail(c, item, right, cy, TEXT * dp, alpha)
        }
    }

    override fun trailColor(item: LiveItem) = if (item.kind == Kind.MESSAGE || item.kind == Kind.SYSTEM) WHITE else tint(item)

    /** The second activity, on its own small oval. */
    fun drawMinimal(c: Canvas, item: LiveItem, r: RectF, alpha: Float) =
        if (ringed(item)) progress(c, r.centerX(), r.centerY(), 10 * dp, 2.7f * dp, item, alpha) else symbol(c, item, r.centerX(), r.centerY(), alpha)

    private fun symbol(c: Canvas, item: LiveItem, x: Float, y: Float, alpha: Float, rotationDeg: Float = 0f) {
        val picture = item.art?.cover ?: item.icon
        when {
            picture != null -> { val half = 12 * dp; picture(c, picture, RectF(x - half, y - half, x + half, y + half), 6.5f * dp, alpha, rotationDeg) }
            item.recorder -> disc(c, x, y, 6 * dp, RED, alpha)
            item.kind == Kind.TIMER -> dial(c, item, x, y, 8.55f * dp, 2.2f * dp, alpha)
            item.mark != null -> { val half = 10.5f * dp; lead(c, item, RectF(x - half, y - half, x + half, y + half), alpha, round = false) }
            item.progress == LiveItem.BUSY && item.glyph == 0 && item.kind != Kind.CALL -> progress(c, x, y, 8.55f * dp, 2.4f * dp, item, alpha)
            else -> glyph(c, if (item.kind == Kind.CALL) R.drawable.g_call else item.glyph, x, y, 21 * dp, tint(item), alpha)
        }
    }

    /** On the island of the lock screen. */
    override fun lead(c: Canvas, item: LiveItem, r: RectF, alpha: Float, round: Boolean, rotationDeg: Float) {
        if (item.hideLead) return
        val x = r.centerX()
        val y = r.centerY()
        when {
            item.art?.cover != null || item.icon != null || item.mark != null || item.kind == Kind.CALL -> super.lead(c, item, r, alpha, round, rotationDeg)
            item.recorder -> disc(c, x, y, r.width() * 0.28f, RED, alpha)
            item.kind == Kind.TIMER -> dial(c, item, x, y, r.width() * 0.42f, r.width() * 0.105f, alpha)
            else -> glyph(c, item.glyph, x, y, r.width() * 0.96f, tint(item), alpha)
        }
    }

    /** What is left of a timer, with a short hand at its end; a stopwatch goes round once a minute. */
    private fun dial(c: Canvas, item: LiveItem, x: Float, y: Float, r: Float, thick: Float, alpha: Float) {
        val clock = item.clock
        val share = if (clock?.countDown == true && item.total > 0) (clock.millis().toFloat() / item.total).coerceIn(0f, 1f) else (clock?.millis() ?: 0) % 60_000 / 60_000f
        stroke(thick, ORANGE, 0.32f * alpha)
        c.drawCircle(x, y, r, paint)
        paint.color = ORANGE.withAlpha(alpha)
        c.drawArc(x - r, y - r, x + r, y + r, -90f, 360 * share, false, paint)
        c.save()
        c.rotate(360 * share, x, y)
        paint.strokeWidth = thick * 1.25f
        c.drawLine(x, y - r * 0.18f, x, y - r * 0.46f, paint)
        c.restore()
        paint.style = Paint.Style.FILL
    }

    private fun stroke(thick: Float, color: Int, alpha: Float) {
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = thick
        paint.color = color.withAlpha(alpha)
    }

    /** A ring that fills up, or a piece of one going round while nobody knows how long it takes. */
    private fun progress(c: Canvas, x: Float, y: Float, r: Float, thick: Float, item: LiveItem, alpha: Float) {
        val share = item.progress ?: 0f
        val color = tint(item)
        stroke(thick, color, 0.3f * alpha)
        c.drawCircle(x, y, r, paint)
        paint.color = color.withAlpha(alpha)
        if (share == LiveItem.BUSY) {
            alive = true
            c.drawArc(x - r, y - r, x + r, y + r, SystemClock.uptimeMillis() / 2.6f % 360, 100f, false, paint)
        } else c.drawArc(x - r, y - r, x + r, y + r, -90f, 360 * share.coerceIn(0f, 1f), false, paint)
        paint.style = Paint.Style.FILL
    }

    /** Sound as it is heard, in the colour of the cover. */
    private fun bars(c: Canvas, item: LiveItem, left: Float, cy: Float, wide: Float, high: Float, color: Int, alpha: Float, animate: Boolean = true) {
        val playing = item.media?.playing ?: (item.clock?.paused == null)
        val n = LOUD.size
        val bar = wide / (n * 1.9f - 0.9f)
        plain(lighten(color, 0.1f), alpha)
        if (!animate) {
            wave.snap(if (playing) 1f else 0f)
            LOUD.forEachIndexed { i, share ->
                val h = max(bar, lerp(0.2f, share * 0.55f, if (playing) 1f else 0f) * high)
                val x = left + i * bar * 1.9f
                c.drawRoundRect(x, cy - h / 2, x + bar, cy + h / 2, bar / 2, bar / 2, paint)
            }
            return
        }
        wave.to(if (playing) 1f else 0f)
        if (playing) alive = true
        val time = SystemClock.uptimeMillis() / 1000.0
        LOUD.forEachIndexed { i, share ->
            val swing = 0.55 + 0.3 * sin(time * (5.7 + i * 1.1) + i * 2.2) + 0.15 * sin(time * (10.9 - i * 0.8) + i * 0.9)
            val h = max(bar, lerp(0.2f, share * swing.toFloat(), wave.value) * high)
            val x = left + i * bar * 1.9f
            c.drawRoundRect(x, cy - h / 2, x + bar, cy + h / 2, bar / 2, bar / 2, paint)
        }
    }

    // endregion
    // region Cards

    private fun rounds(item: LiveItem) = item.actions.filter { it.glyph != 0 }.take(2)
    private fun words(item: LiveItem) = item.actions.filter { it.glyph == 0 }.take(3)

    /** A journey or a delivery is a line with stops, a download a ring. */
    private fun lined(item: LiveItem) = item.progress != null && (item.stops.isNotEmpty() || item.tracker != null || item.headline)
    private fun clocked(item: LiveItem) = item.kind == Kind.TIMER && item.clock != null && !item.recorder

    override fun cardHeight(item: LiveItem, w: Float): Float = when {
        item.kind == Kind.PANEL -> super.cardHeight(item, w) + 26 * dp
        item.media != null -> 211 * dp
        item.kind == Kind.NAVIGATION -> 105 * dp + row(item)
        else -> 84 * dp + extraLines(item, w) * 18 * dp + (if (lined(item)) 30 * dp else 0f) + (if (item.slider != null) 38 * dp else 0f) + row(item)
    }

    private fun row(item: LiveItem) = if (words(item).isNotEmpty()) 54 * dp else 0f

    override fun drawCard(c: Canvas, item: LiveItem, w: Float, h: Float, alpha: Float) {
        if (item.kind == Kind.PANEL) {
            // Clear of the camera.
            c.translate(0f, 16 * dp)
            return super.drawCard(c, item, w, h, alpha)
        }
        spots.clear()
        drags.clear()
        when {
            item.media != null -> music(c, item, item.media, w, alpha)
            item.recorder -> recorder(c, item, w, alpha)
            clocked(item) -> item.clock?.let { timer(c, item, it, w, alpha) }
            item.kind == Kind.NAVIGATION -> route(c, item, w, alpha)
            else -> plain(c, item, w, alpha)
        }
        if (lined(item)) line(c, item, w, 96 * dp, alpha)
        item.slider?.let { slider -> controlSlider(c, slider, 25 * dp, w - 25 * dp, (if (lined(item)) 124 else 96) * dp, tint(item), alpha) }
        val row = words(item)
        val gap = 8 * dp
        val bw = (w - 40 * dp - gap * (row.size - 1)) / max(1, row.size)
        row.forEachIndexed { i, action ->
            box.set(20 * dp + i * (bw + gap), h - 58 * dp, 20 * dp + i * (bw + gap) + bw, h - 18 * dp)
            val color = if (action.color != 0) action.color else GREY
            plain(color, (if (action.color != 0) 0.3f else 1f) * alpha)
            c.drawRoundRect(box, 20 * dp, 20 * dp, paint)
            style(16 * dp, bold)
            val tw = min(text.measureText(action.label), bw - 20 * dp)
            line(c, action.label, box.centerX() - tw / 2, box.centerY() + 5.6f * dp, 16 * dp, if (action.color != 0) lighten(color, 0.35f) else WHITE, alpha, tw + dp, bold)
            spots += Spot(RectF(box), action.run)
        }
    }

    private fun music(c: Canvas, item: LiveItem, media: Media, w: Float, alpha: Float) {
        follow(item)
        box.set(25 * dp, 25.5f * dp, 91.4f * dp, 91.9f * dp)
        cover(c, item, alpha, 14 * dp)
        val left = 106 * dp
        val room = w - 76 * dp - left
        marquee(c, item.title, left, 55.7f * dp, 18 * dp, alpha, room)
        line(c, item.text, left, 78.7f * dp, 18 * dp, WHITE, alpha * 0.55f, room, bold)
        bars(c, item, w - 58 * dp, 43 * dp, 33 * dp, 22 * dp, tint(item), alpha, animate = equalizerEnabled)

        // Time gone by on the left, time still to come on the right.
        val y = 118.7f * dp
        val total = media.durationMs
        val at = (scrub ?: if (total > 0) media.position().toFloat() / total else 0f).coerceIn(0f, 1f)
        fun short(ms: Long) = formatClock(ms).let { if (it.length == 5 && it[0] == '0') it.substring(1) else it }
        style(14 * dp, normal)
        val label = max(text.measureText(short(total).replace(DIGIT, "0")), 28 * dp)
        val from = 25 * dp + label + 12 * dp
        val to = w - 27.5f * dp - label - text.measureText("-") - 12 * dp
        val rest = "-" + short(total - (at * total).toLong())
        line(c, short((at * total).toLong()), 25 * dp, y + 5.1f * dp, 14 * dp, WHITE, alpha * 0.55f, label + dp)
        line(c, rest, w - 27.5f * dp - text.measureText(rest), y + 5.1f * dp, 14 * dp, WHITE, alpha * 0.55f, label + 12 * dp)
        val held = seekHeight.value
        val r = lerp(3.7f, 5.5f, held) * dp
        if (to > from) {
            plain(WHITE, 0.24f * alpha)
            c.drawRoundRect(from, y - r, to, y + r, r, r, paint)
            c.save()
            // Cut straight where it has got to.
            c.clipRect(from, y - r, lerp(from, to, at), y + r)
            plain(WHITE, lerp(0.55f, 1f, held.coerceIn(0f, 1f)) * alpha)
            c.drawRoundRect(from, y - r, to, y + r, r, r, paint)
            c.restore()
            if (total > 0) drags += Drag(RectF(from, y - 16 * dp, to, y + 14 * dp))
        }

        val cy = 162.4f * dp
        for (side in intArrayOf(-1, 1)) {
            val x = w / 2 + side * 69.7f * dp
            for (k in 0..1) arrow(c, x + side * (k - 1) * 16.5f * dp, cy, side * 16.5f * dp, 19 * dp, 1.8f * dp, alpha)
            spot(x, cy) { if (side < 0) media.controls.previous() else media.controls.next() }
        }
        if (media.playing) {
            plain(WHITE, alpha)
            for (side in intArrayOf(-1, 1)) { val x = w / 2 + side * 7 * dp; c.drawRoundRect(x - 5 * dp, cy - 15.3f * dp, x + 5 * dp, cy + 15.3f * dp, 2.6f * dp, 2.6f * dp, paint) }
        } else arrow(c, w / 2 - 11 * dp, cy, 26 * dp, 31 * dp, 2.6f * dp, alpha)
        spot(w / 2, cy) { media.controls.toggle() }
        media.output?.let {
            glyph(c, R.drawable.g_output, w - 48 * dp, cy, 29 * dp, WHITE, alpha)
            spot(w - 48 * dp, cy, it)
        }
        media.extra?.let { extra ->
            box.set(35 * dp, cy - 13 * dp, 61 * dp, cy + 13 * dp)
            if (extra.icon != null) picture(c, extra.icon, box, 0f, alpha) else glyph(c, extra.glyph, box.centerX(), cy, 27 * dp, WHITE, alpha)
            spot(48 * dp, cy, extra.run)
        }
    }

    /** A round button: the first one in the colour of the activity, the others grey. */
    private fun button(c: Canvas, action: LiveAction, x: Float, color: Int, strong: Boolean, alpha: Float) {
        disc(c, x, MID * dp, 24.7f * dp, color, (if (strong) 1f else if (color == GREY) 1f else 0.31f) * alpha)
        glyph(c, action.glyph, x, MID * dp, (if (action.glyph == R.drawable.g_pause) 33 else 30) * dp, if (strong || color == GREY) WHITE else color, alpha)
        spots += Spot(RectF(x - 29 * dp, 6 * dp, x + 29 * dp, 78 * dp), action.run)
    }

    private fun timer(c: Canvas, item: LiveItem, clock: Clock, w: Float, alpha: Float) {
        var x = 41.9f * dp
        rounds(item).forEachIndexed { i, action ->
            button(c, action, x, if (i == 0) ORANGE else GREY, strong = false, alpha)
            x += 59.3f * dp
        }
        val size = 48 * dp
        style(size, fonts.light)
        val tw = steady(told(clock)) * TIGHTER
        val left = w - 25 * dp - tw
        time(c, clock, left, 59.2f * dp, size, ORANGE, alpha, fonts.light, TIGHTER)
        val from = x - 26 * dp
        style(17 * dp, bold)
        val named = min(text.measureText(item.title), left - 9 * dp - from)
        if (named > 26 * dp) line(c, item.title, left - 9 * dp - named, 59.2f * dp, 17 * dp, ORANGE, alpha, named + dp, bold)
    }

    private fun recorder(c: Canvas, item: LiveItem, w: Float, alpha: Float) {
        disc(c, 38 * dp, 28.5f * dp, 7 * dp, RED, alpha)
        item.clock?.let { time(c, it, 51 * dp, 34.6f * dp, 17 * dp, RED, alpha) }
        var right = w - 42 * dp
        for (action in rounds(item).sortedBy { it.glyph != R.drawable.g_stop }) {
            if (action.glyph == R.drawable.g_stop) {
                stroke(3 * dp, WHITE, alpha)
                c.drawCircle(right, MID * dp, 23.5f * dp, paint)
                plain(RED, alpha)
                c.drawRoundRect(right - 11 * dp, 31 * dp, right + 11 * dp, 53 * dp, 5 * dp, 5 * dp, paint)
                spots += Spot(RectF(right - 29 * dp, 6 * dp, right + 29 * dp, 78 * dp), action.run)
            } else button(c, action, right, GREY, strong = false, alpha)
            right -= 59.3f * dp
        }
        line(c, item.title, 30.5f * dp, 57 * dp, 17 * dp, WHITE, alpha, right + 18 * dp - 30.5f * dp, bold)
    }

    private fun route(c: Canvas, item: LiveItem, w: Float, alpha: Float) {
        if (item.icon != null) { box.set(20 * dp, 28 * dp, 62 * dp, 70 * dp); picture(c, item.icon, box, 10 * dp, alpha) }
        else glyph(c, item.glyph, 42 * dp, 49 * dp, 40 * dp, WHITE, alpha)
        val left = 73 * dp
        val room = w - 24 * dp - left
        val far = item.short.ifBlank { item.title }
        val told = listOf(item.title, item.text).filter { it.isNotBlank() && it != far }
        if (told.size < 2) {
            line(c, far, left, 50 * dp, 24 * dp, WHITE, alpha, room, fonts.heavy)
            line(c, told.firstOrNull().orEmpty(), left, 79 * dp, 22 * dp, WHITE, alpha * 0.55f, room)
        } else {
            line(c, far, left, 42 * dp, 24 * dp, WHITE, alpha, room, fonts.heavy)
            line(c, told[0], left, 65 * dp, 17 * dp, WHITE, alpha, room, bold)
            line(c, told[1], left, 86 * dp, 15 * dp, WHITE, alpha * 0.55f, room)
        }
    }

    private fun plain(c: Canvas, item: LiveItem, w: Float, alpha: Float) {
        val cy = MID * dp
        val picture = item.art?.cover ?: item.icon
        val x = 42 * dp
        val color = tint(item)
        val ring = ringed(item) && !lined(item)
        when {
            picture != null -> { box.set(x - 24 * dp, cy - 24 * dp, x + 24 * dp, cy + 24 * dp); picture(c, picture, RectF(box), 12.5f * dp, alpha) }
            item.kind == Kind.CALL -> { disc(c, x, cy, 25 * dp, 0xFF8E8E93.toInt(), alpha); glyph(c, R.drawable.g_person, x, cy, 32 * dp, WHITE, alpha) }
            else -> {
                disc(c, x, cy, 25 * dp, color, 0.26f * alpha)
                if (item.mark != null) lead(c, item, RectF(x - 15 * dp, cy - 15 * dp, x + 15 * dp, cy + 15 * dp), alpha, round = false) else glyph(c, item.glyph, x, cy, 29 * dp, color, alpha)
            }
        }
        val left = 80 * dp
        var right = w - 17.2f * dp
        rounds(item).asReversed().forEach { action ->
            button(c, action, right - 24.7f * dp, if (action.color != 0) action.color else GREY, strong = action.color != 0, alpha)
            right -= 60.5f * dp
        }
        item.toggle?.let { toggle ->
            box.set(right - 56 * dp, cy - 15.5f * dp, right - 5 * dp, cy + 15.5f * dp)
            plain(if (toggle.on) GREEN else GREY, alpha)
            c.drawRoundRect(box, 15.5f * dp, 15.5f * dp, paint)
            disc(c, if (toggle.on) box.right - 15.5f * dp else box.left + 15.5f * dp, cy, 13.5f * dp, WHITE, alpha)
            spots += Spot(RectF(box).apply { inset(-12 * dp, -20 * dp) }, toggle.flip)
            right -= 66 * dp
        }
        val label = trailText(item)
        if (ring) {
            progress(c, right - 25.5f * dp, cy, 23.4f * dp, 5.2f * dp, item, alpha)
            // The figure fits inside the ring.
            if (label.isNotEmpty()) centered(c, label, right - 25.5f * dp, cy + 4.4f * dp, 12 * dp, alpha, 36 * dp)
            right -= 60 * dp
        } else if (label.isNotEmpty() && item.clock == null && item.toggle == null && !item.headline && rounds(item).isEmpty() && item.kind != Kind.MESSAGE && item.kind != Kind.SYSTEM) {
            style(18 * dp, bold)
            val tw = min(steady(label), w * 0.34f)
            line(c, label, right - 9 * dp - tw, cy + 6.3f * dp, 18 * dp, color, alpha, tw + dp, bold)
            right -= tw + 19 * dp
        }
        val room = right - 6 * dp - left
        val under = item.clock?.let { told(it) } ?: item.text
        val calls = item.kind == Kind.CALL
        when {
            under.isBlank() -> line(c, item.title, left, cy + 6.3f * dp, 18 * dp, WHITE, alpha, room, bold)
            // Who is calling stands below what it is about.
            calls -> {
                line(c, under, left, 35.5f * dp, 14.5f * dp, if (item.clock != null) GREEN else WHITE, alpha * (if (item.clock != null) 1f else 0.55f), room, bold)
                line(c, item.title, left, 57 * dp, 18 * dp, WHITE, alpha, room, bold)
            }
            else -> {
                line(c, item.title, left, 39 * dp, 17 * dp, if (item.headline || item.alert) color else WHITE, alpha, room, bold)
                val layout = wrap(item, w)
                if (layout == null) line(c, under, left, 59.5f * dp, 15 * dp, WHITE, alpha * 0.55f, room) else {
                    layout.paint.color = WHITE.withAlpha(alpha * 0.6f)
                    c.save()
                    c.translate(left, 47 * dp)
                    layout.draw(c)
                    c.restore()
                }
            }
        }
    }

    /** The way so far, thick and round, with a dot at every stop. */
    private fun line(c: Canvas, item: LiveItem, w: Float, y: Float, alpha: Float) {
        val left = 25 * dp
        val right = w - 25 * dp
        val r = 4.5f * dp
        val color = tint(item)
        plain(color, 0.32f * alpha)
        c.drawRoundRect(left, y - r, right, y + r, r, r, paint)
        val share = item.progress ?: 0f
        if (share == LiveItem.BUSY) return shuttle(c, item, left, right, y, alpha)
        val at = lerp(left + r, right - r, share.coerceIn(0f, 1f))
        plain(color, alpha)
        c.drawRoundRect(left, y - r, at + r, y + r, r, r, paint)
        for (stop in listOf(0f) + item.stops + 1f) disc(c, lerp(left + r, right - r, stop), y, 2.4f * dp, 0xFF0B0B0D.toInt(), alpha)
        val tracker = item.tracker
        if (tracker != null) { box.set(at - 13 * dp, y - 13 * dp, at + 13 * dp, y + 13 * dp); picture(c, tracker, box, 0f, alpha) }
        else { disc(c, at, y, 8 * dp, color, alpha); disc(c, at, y, 5 * dp, WHITE, alpha) }
    }

    // endregion

    companion object {
        /** Width and height of the empty island, and what is written on it. */
        const val IDLE = 126f
        const val HIGH = 36.67f
        private const val WIDE = 230.67f
        private const val TEXT = 16.2f
        private const val RING = 20f
        /** Apple sets its digits closer than ours are. */
        private const val TIGHT = 0.94f
        private const val TIGHTER = 0.89f
        /** Middle of a low card. */
        private const val MID = 42f
        private val LOUD = floatArrayOf(0.45f, 0.8f, 1f, 0.62f, 0.95f, 0.55f)

        private val ORANGE = 0xFFFF9F0A.toInt()
        private val RED = 0xFFFF453A.toInt()
        private val GREEN = 0xFF30D158.toInt()
        private val BLUE = 0xFF6CC4FF.toInt()
        private val GREY = 0xFF3A3A3C.toInt()
    }
}
