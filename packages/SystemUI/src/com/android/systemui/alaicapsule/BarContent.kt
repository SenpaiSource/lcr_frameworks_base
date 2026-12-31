package com.android.systemui.alaicapsule

import com.android.systemui.res.R
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PathMeasure
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Draws what is inside the capsule, the lock screen pill and the card. Sizes follow OPPO's own
 * ColorOS 17 pictures, measured against a 328 dp wide card.
 */
open class BarContent(protected val context: Context, protected val dp: Float, style: Style = Style.COLOR) {

    protected val fonts = Fonts.get(context, style)
    protected val normal = fonts.regular
    protected val bold = fonts.bold
    protected val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    protected val glow = Paint(Paint.FILTER_BITMAP_FLAG).apply { blendMode = BlendMode.PLUS }
    protected val matrix = Matrix()
    protected val box = RectF()
    protected val glyphs = HashMap<Int, Drawable>()
    protected val coneMask by lazy(::paintCone)

    // region Motion that belongs to the content

    /** Position under the finger while the user drags the progress bar. */
    var scrub: Float? = null
    protected val seekHeight = Spring(0f, 0.3f, 0.2f)
    protected val light = Spring(0f, 0.5f, 0f)
    protected val wave = Spring(0f, 0.4f, 0f)
    protected val head = Spring(0f, 0.3f, 0f)

    /** Turns the cover over when the song changes, from 0 to 1. */
    protected val flip = Spring(1f, 0.75f, 0f)
    protected var cover: Bitmap? = null
    protected var oldCover: Bitmap? = null
    protected var coverOf: String? = null
    protected val moves = listOf(seekHeight, light, wave, head, flip)

    val moving get() = moves.any { !it.atRest }

    /** Where the band of light that comes with a new song is, or null when there is none. */
    val sweep get() = flip.value.takeIf { it < 0.99f }

    /** Set while drawing when something in the picture moves by itself. */
    protected var alive = false
    protected var equalizerEnabled = true
    protected var rotateArtwork = true
    private var artAngle = 0f
    private var artLastMs = 0L
    private var artOf: String? = null

    fun applyPlace(p: BarPlace) {
        equalizerEnabled = p.equalizer
        rotateArtwork = p.rotateArtwork
        if (!rotateArtwork) {
            artAngle = 0f
            artLastMs = 0L
        }
    }

    fun keepAlive() {
        alive = true
    }

    protected fun mediaArtRotation(item: LiveItem): Float {
        val media = item.media
        if (!rotateArtwork || media == null || item.art?.cover == null) {
            artAngle = 0f
            artLastMs = 0L
            return 0f
        }
        if (artOf != item.id) {
            artOf = item.id
            artAngle = 0f
            artLastMs = 0L
        }
        if (media.playing) {
            val now = SystemClock.uptimeMillis()
            if (artLastMs != 0L) {
                val dt = (now - artLastMs).coerceIn(0L, 100L) / 1000f
                artAngle = (artAngle + dt * 18f) % 360f
            }
            artLastMs = now
            alive = true
        } else {
            artLastMs = 0L
        }
        return artAngle
    }

    fun touchSeek(down: Boolean) = seekHeight.to(if (down) 1f else 0f)

    fun step(seconds: Float) {
        alive = false
        moves.forEach { it.step(seconds) }
    }

    /** How long the picture stays true, or null when nothing in it runs by itself. */
    fun nextTick(item: LiveItem): Long? = when {
        alive -> 33L
        item.clock != null && item.clock.paused == null -> item.clock.millis().let { if (item.clock.countDown) it % 1000 else 1000 - it % 1000 } + 5
        item.media?.playing == true -> 500L
        else -> null
    }?.coerceIn(16, 1000)

    protected fun follow(item: LiveItem) {
        val now = item.art?.cover
        if (coverOf != item.id) {
            coverOf = item.id
            cover = now
            flip.snap(1f)
        } else if (cover !== now) {
            oldCover = cover
            cover = now
            flip.snap(0f)
            flip.to(1f)
        }
    }

    // endregion
    // region Capsule and pill

    open fun capsuleHeight(p: BarPlace) = if (p.bottom) 48 * dp else max(30 * dp, eyeHigh(p) + 6 * dp)

    protected fun eyeHigh(p: BarPlace) = (BarView.cameraInCapsule(p)?.height() ?: 0f).coerceAtMost(56 * dp)

    /** As wide as a capsule may get: a [share] of the screen, or more where the camera leaves no other way. */
    protected fun widest(p: BarPlace, share: Float) = max(p.screenWidth * share, min(p.screenWidth - 6 * dp, (BarView.cameraInCapsule(p)?.width() ?: 0f) + 128 * dp))

    open fun capsuleWidth(item: LiveItem, p: BarPlace): Float {
        // The pill fits between the two lock screen shortcuts.
        if (p.bottom) return (min(176 * dp, p.screenWidth - 2 * 88 * dp) + p.extraWidth).clampWidth(150 * dp, p.screenWidth - 24 * dp)
        val lead = 25 * dp
        val trail = trailWidth(item, 13 * dp) + 10.4f * dp
        val hole = BarView.cameraInCapsule(p)?.width() ?: (22 * dp)
        return ((max(lead, trail) + hole / 2 + 4 * dp) * 2 + p.extraWidth).clampWidth(106 * dp, widest(p, 0.62f))
    }

    open fun drawCapsule(c: Canvas, item: LiveItem, p: BarPlace, r: RectF, alpha: Float) {
        val h = r.height()
        val lead = 20 * dp
        val inset = (h - lead) / 2
        if (!item.hideLead) {
            box.set(r.left + inset, r.centerY() - lead / 2, r.left + inset + lead, r.centerY() + lead / 2)
            lead(c, item, box, alpha, round = item.media != null, rotationDeg = if (item.media != null) mediaArtRotation(item) else 0f)
        }
        trail(c, item, r.right - 10.4f * dp, r.centerY(), 13 * dp, alpha)
    }

    /** Size of the bar when it is reduced to a ring. */
    fun ringSize(p: BarPlace) = if (p.bottom) 38 * dp else (BarView.cameraInCapsule(p)?.let { min(it.width(), it.height()) } ?: 0f).let { max(30 * dp, it + 8 * dp) }

    /** A camera wider than high needs a ring as wide. */
    fun ringWidth(p: BarPlace): Float {
        val eye = BarView.cameraInCapsule(p)?.takeIf { it.width() > it.height() * 1.25f } ?: return ringSize(p)
        return eye.width() + 10 * dp
    }

    /** A ring that tells how far along the activity is, around the camera or around its symbol. */
    open fun drawRing(c: Canvas, item: LiveItem, r: RectF, camera: RectF?, alpha: Float) {
        val outer = r.height() / 2 - 2.2f * dp
        if (outer <= 0f) return
        if (r.width() > r.height() * 1.15f) {
            // All the way round the capsule, beginning at the top.
            val whole = Path().apply { val x = r.centerX(); moveTo(x, r.top + 2.2f * dp); lineTo(r.right - r.height() / 2, r.top + 2.2f * dp); arcTo(r.right - 2.2f * dp - 2 * outer, r.top + 2.2f * dp, r.right - 2.2f * dp, r.bottom - 2.2f * dp, -90f, 180f, false); lineTo(r.left + r.height() / 2, r.bottom - 2.2f * dp); arcTo(r.left + 2.2f * dp, r.top + 2.2f * dp, r.left + 2.2f * dp + 2 * outer, r.bottom - 2.2f * dp, 90f, 180f, false); close() }
            val measure = PathMeasure(whole, false)
            if (measure.length <= 0f) return
            val part = Path().also { measure.getSegment(0f, measure.length * (item.share() ?: 1f).coerceIn(0f, 1f), it, true) }
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 2.4f * dp
            val color = item.art?.accent ?: item.accent
            paint.color = color.withAlpha(0.28f * alpha)
            c.drawPath(whole, paint)
            paint.color = color.withAlpha(alpha)
            c.drawPath(part, paint)
            paint.style = Paint.Style.FILL
            return
        }
        ring(c, r.centerX(), r.centerY(), outer, item.share() ?: 1f, item.art?.accent ?: item.accent, alpha)
        if (camera != null) return
        val inner = outer - 3.4f * dp
        box.set(r.centerX() - inner, r.centerY() - inner, r.centerX() + inner, r.centerY() + inner)
        lead(c, item, box, alpha, round = true)
    }

    /** Whether [x], measured from the left edge of the pill, is on its round button. */
    fun onPillButton(item: LiveItem, x: Float, width: Float) = item.media != null && x > width - 48 * dp

    fun drawPill(c: Canvas, item: LiveItem, r: RectF, alpha: Float) {
        val art = 28 * dp
        box.set(r.left + 14 * dp, r.centerY() - art / 2, r.left + 14 * dp + art, r.centerY() + art / 2)
        lead(c, item, box, alpha, round = item.kind == Kind.CALL)
        val left = box.right + 10 * dp
        val end = if (item.media != null) {
            val x = r.right - 25 * dp
            disc(c, x, r.centerY(), 17 * dp, WHITE, 0.42f * alpha)
            glyph(c, if (item.media.playing) R.drawable.g_pause else R.drawable.g_play, x, r.centerY(), 20 * dp, WHITE, alpha)
            x - 23 * dp
        } else {
            val size = 15 * dp
            trail(c, item, r.right - 16 * dp, r.centerY(), size, alpha)
            r.right - 16 * dp - trailWidth(item, size) - 8 * dp
        }
        val under = item.text
        if (under.isBlank()) {
            marquee(c, item.title, left, r.centerY() + 5 * dp, 14 * dp, alpha, end - left)
        } else {
            marquee(c, item.title, left, r.centerY() - 3 * dp, 13.5f * dp, alpha, end - left)
            line(c, under, left, r.centerY() + 14 * dp, 13 * dp, WHITE, alpha * 0.85f, end - left)
        }
    }

    /** The cover, the app's icon, or a symbol in the colour of the activity. */
    protected open fun lead(c: Canvas, item: LiveItem, r: RectF, alpha: Float, round: Boolean, rotationDeg: Float = 0f) {
        if (item.hideLead) return
        val picture = item.art?.cover ?: item.icon
        when {
            picture != null -> picture(c, picture, r, if (round) r.width() / 2 else r.width() * 0.24f, alpha, rotationDeg)
            item.mark != null -> {
                image.colorFilter = PorterDuffColorFilter(item.accent, PorterDuff.Mode.SRC_IN)
                picture(c, item.mark, r, 0f, alpha)
                image.colorFilter = null
            }
            item.kind == Kind.CALL -> {
                // In the capsule there is no name yet, so the symbol says it is a call.
                val capsule = r.width() < 24 * dp
                disc(c, r.centerX(), r.centerY(), r.width() / 2, if (capsule) item.accent else 0xFF4A4D55.toInt(), alpha)
                glyph(c, if (capsule) R.drawable.g_call else R.drawable.g_person, r.centerX(), r.centerY(), r.width() * 0.62f, WHITE, alpha)
            }
            item.glyph == R.drawable.g_stopwatch -> stopwatch(c, item.clock, r.centerX(), r.centerY(), r.width() / 2, solid = r.width() < 24 * dp, alpha)
            else -> glyph(c, item.glyph, r.centerX(), r.centerY(), r.width() * 0.96f, item.accent, alpha)
        }
    }

    /** After a change of activity the hand stands at the top until the next second begins. */
    fun waitForTick() { waiting = Long.MAX_VALUE }
    protected var waiting = -1L

    /**
     * A blue disc on the capsule, a ring of glass on the card. The hand goes round once a second,
     * backwards when the time is running out.
     */
    protected fun stopwatch(
        c: Canvas, clock: Clock?, x: Float, y: Float, half: Float, solid: Boolean, alpha: Float,
        body: Int = 0xFF3D95FF.toInt(), metal: Int = 0xFF8CC1FF.toInt(), needle: Int = WHITE,
    ) {
        val r = half * if (solid) 0.8f else 0.84f
        val cy = y + half * 0.1f
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = metal.withAlpha(alpha)
        paint.strokeWidth = r * if (solid) 0.27f else 0.2f
        val cap = r * if (solid) 0.26f else 0.24f
        c.drawLine(x - cap, cy - r * 1.3f, x + cap, cy - r * 1.3f, paint)
        val side = r * 0.86f
        c.drawLine(x + side, cy - side, x + side + r * 0.07f, cy - side + r * 0.07f, paint)

        paint.style = Paint.Style.FILL
        if (solid) paint.color = body.withAlpha(alpha) else {
            paint.shader = LinearGradient(0f, cy - r, 0f, cy + r, 0x0A7DB9FF.scaled(alpha), 0x4D6FB2E8.scaled(alpha), Shader.TileMode.CLAMP)
        }
        c.drawCircle(x, cy, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = r * if (solid) 0.13f else 0.085f
        paint.shader = LinearGradient(0f, cy - r, 0f, cy + r, metal.withAlpha(alpha), (if (solid) metal else 0xFFA9DCF2.toInt()).withAlpha(alpha), Shader.TileMode.CLAMP)
        c.drawCircle(x, cy, r, paint)
        paint.shader = null

        val running = clock != null && clock.paused == null
        if (running) alive = true
        val since = if (running && clock != null) clock.sinceTick() else 0L
        if (waiting >= 0) waiting = if (waiting != Long.MAX_VALUE && since < waiting) -1 else since
        val turn = if (running && clock != null && waiting < 0) since / 1000f * 360 * (if (clock.countDown) -1 else 1) else 0f
        c.save()
        c.rotate(turn, x, cy)
        paint.color = needle.withAlpha(alpha)
        paint.strokeWidth = r * if (solid) 0.23f else 0.18f
        c.drawLine(x, cy, x, cy - r * if (solid) 0.5f else 0.52f, paint)
        c.restore()
        paint.style = Paint.Style.FILL
    }

    protected fun Int.scaled(alpha: Float) = withAlpha((this ushr 24) / 255f * alpha)

    /** How this look writes a time. */
    protected open fun told(clock: Clock, ticksAgo: Int = 0) = formatClock(clock, ticksAgo)

    protected fun trailText(item: LiveItem) = item.clock?.let { told(it) } ?: item.short

    /** Digits are measured on a fixed grid so that nothing twitches every second. */
    protected fun steady(value: String) = text.measureText(value.replace(DIGIT, "0"))

    protected fun trailWidth(item: LiveItem, size: Float): Float = when {
        item.hideTrail -> 0f
        item.media != null -> ((WAVE.size - 1) * WAVE_PITCH + WAVE_BAR) * dp
        trailText(item).isNotEmpty() -> { style(size, bold); steady(trailText(item)).coerceAtMost(96 * dp) }
        item.progress != null -> size * 1.25f
        item.kind == Kind.ALARM -> size
        else -> 0f
    }

    protected open fun trailColor(item: LiveItem) = when (item.kind) {
        Kind.STATUS, Kind.CALL -> lighten(item.accent, 0.12f)
        Kind.TIMER, Kind.ALARM -> if (item.recorder) WHITE else TIME
        else -> WHITE
    }

    protected fun trail(c: Canvas, item: LiveItem, right: Float, cy: Float, size: Float, alpha: Float) {
        if (item.hideTrail) return
        val label = trailText(item)
        when {
            item.media != null -> waveform(c, item.media, right, cy, alpha)
            label.isNotEmpty() -> {
                val w = trailWidth(item, size)
                val color = trailColor(item)
                if (item.clock != null) time(c, item.clock, right - w, cy + size * 0.36f, size, color, alpha)
                else line(c, label, right - w, cy + size * 0.36f, size, color, alpha, w + dp, bold)
            }
            item.progress != null -> ring(c, right - size * 0.62f, cy, size * 0.56f, item.progress, item.accent, alpha)
            item.kind == Kind.ALARM -> glyph(c, R.drawable.g_bell, right - size / 2, cy, size * 1.2f, item.accent, alpha)
        }
    }

    /** A running time. The digits that change melt into the new ones, sliding a little upwards. */
    protected fun time(c: Canvas, clock: Clock, x: Float, baseline: Float, size: Float, color: Int, alpha: Float, face: Typeface = bold, tight: Float = 1f) {
        val now = told(clock)
        val into = clock.sinceTick()
        val t = (into / ROLL).coerceIn(0f, 1f)
        val before = if (t < 1f) told(clock, ticksAgo = 1) else now
        if (t < 1f) alive = true
        style(size, face)
        val digit = text.measureText("0")
        var at = x
        now.forEachIndexed { i, char ->
            val old = if (before.length == now.length) before[i] else char
            val room = tight * if (char.isDigit()) digit else text.measureText(char.toString())
            if (old == char) character(c, char, at, room, baseline, color, alpha) else {
                character(c, old, at, room, baseline - size * 0.28f * t, color, alpha * (1 - t))
                character(c, char, at, room, baseline + size * 0.28f * (1 - t), color, alpha * t)
            }
            at += room
        }
    }

    protected fun character(c: Canvas, char: Char, x: Float, room: Float, baseline: Float, color: Int, alpha: Float) {
        val value = char.toString()
        text.color = color.withAlpha(alpha)
        c.drawText(value, x + (room - text.measureText(value)) / 2, baseline, text)
    }

    /** Six solid bars; whatever is loud at the moment stands out among them. */
    protected fun waveform(c: Canvas, media: Media, right: Float, cy: Float, alpha: Float) {
        if (!equalizerEnabled) {
            wave.snap(if (media.playing) 1f else 0f)
            val bar = WAVE_BAR * dp
            plain(WHITE, alpha)
            WAVE.forEachIndexed { i, share ->
                val h = lerp(4f, 4f + 7.4f * share * 0.55f, if (media.playing) 1f else 0f) * dp
                val x = right - bar - (WAVE.size - 1 - i) * WAVE_PITCH * dp
                c.drawRoundRect(x, cy - h / 2, x + bar, cy + h / 2, bar / 2, bar / 2, paint)
            }
            return
        }
        wave.to(if (media.playing) 1f else 0f)
        if (media.playing) alive = true
        val time = SystemClock.uptimeMillis() / 1000.0
        val bar = WAVE_BAR * dp
        plain(WHITE, alpha)
        WAVE.forEachIndexed { i, share ->
            val swing = 0.5 + 0.32 * sin(time * (6.1 + i * 1.3) + i * 1.9) + 0.18 * sin(time * (11.3 - i * 0.9) + i * 0.7)
            val h = lerp(4f, 4f + 7.4f * share * swing.toFloat(), wave.value) * dp
            val x = right - bar - (WAVE.size - 1 - i) * WAVE_PITCH * dp
            c.drawRoundRect(x, cy - h / 2, x + bar, cy + h / 2, bar / 2, bar / 2, paint)
        }
    }

    // endregion
    // region Card

    protected class Spot(val area: RectF, val run: () -> Unit)
    protected val spots = ArrayList<Spot>()
    protected val drags = ArrayList<Drag>()

    /** A bar that follows the finger. [live] hears every move; without it only the end counts. */
    class Drag(private val area: RectF, val live: ((Float) -> Unit)? = null) {
        fun contains(x: Float, y: Float) = area.contains(x, y)
        fun at(x: Float) = if (area.width() <= 0f) 0f else ((x - area.left) / area.width()).coerceIn(0f, 1f)
    }

    fun actionAt(x: Float, y: Float) = spots.lastOrNull { it.area.contains(x, y) }?.run
    fun dragAt(x: Float, y: Float) = drags.lastOrNull { it.contains(x, y) }

    /** Actions with a symbol are round buttons in the first row. */
    protected fun discs(item: LiveItem) = item.actions.filter { it.glyph != 0 }.take(3)

    /** A single labelled action sits in the first row, two or more get a row of their own. */
    protected fun labels(item: LiveItem) = item.actions.filter { it.glyph == 0 }.take(3)
    protected fun hasRow(item: LiveItem) = labels(item).size > (if (item.kind == Kind.MESSAGE) 0 else 1)

    open fun cardHeight(item: LiveItem, w: Float): Float = dp * when {
        item.media != null -> 143f
        item.kind == Kind.PANEL -> 156f + (if (item.slider != null) 48 else 0) + if (item.apps.isNotEmpty()) 62 else 0
        else -> 86f + (extraLines(item, w) * 18) + (if (item.progress != null) 30 else 0) + (if (item.slider != null) 42 else 0) + if (hasRow(item)) 48 else 0
    }

    open fun drawCard(c: Canvas, item: LiveItem, w: Float, h: Float, alpha: Float) {
        spots.clear()
        drags.clear()
        when {
            item.media != null -> musicCard(c, item, item.media, w, alpha)
            item.kind == Kind.PANEL -> panelCard(c, item, w, alpha)
            else -> plainCard(c, item, w, h, alpha)
        }
    }

    protected fun musicCard(c: Canvas, item: LiveItem, media: Media, w: Float, alpha: Float) {
        follow(item)
        val pad = 15 * dp
        box.set(pad, pad, pad + 44 * dp, pad + 44 * dp)
        cover(c, item, alpha)
        val left = box.right + 9 * dp
        val badge = item.badge
        if (badge != null) {
            box.set(w - pad - 24 * dp, pad, w - pad, pad + 24 * dp)
            picture(c, badge, box, 6 * dp, alpha)
        }
        marquee(c, item.title, left, 33.5f * dp, 17.5f * dp, alpha, w - pad - 34 * dp - left)
        line(c, item.text, left, 54 * dp, 14 * dp, WHITE, alpha * 0.58f, w - pad - left)

        seekBar(c, item, media, w, pad, 74 * dp, alpha)

        val y = 107 * dp
        val near = w * 0.201f
        val far = w * 0.394f
        media.extra?.let { extra ->
            box.set(w / 2 + far - 11 * dp, y - 11 * dp, w / 2 + far + 11 * dp, y + 11 * dp)
            if (extra.icon != null) picture(c, extra.icon, box, 0f, alpha) else glyph(c, extra.glyph, box.centerX(), y, 25 * dp, WHITE, alpha)
            spot(w / 2 + far, y, extra.run)
        }
        glyph(c, R.drawable.g_prev, w / 2 - near, y, 27 * dp, WHITE, alpha)
        spot(w / 2 - near, y) { media.controls.previous() }
        disc(c, w / 2, y, 20 * dp, 0xFFF4F4F7.toInt(), alpha)
        glyph(c, if (media.playing) R.drawable.g_pause else R.drawable.g_play, w / 2, y, 25 * dp, 0xFF2C2D33.toInt(), alpha)
        spot(w / 2, y) { media.controls.toggle() }
        glyph(c, R.drawable.g_next, w / 2 + near, y, 27 * dp, WHITE, alpha)
        spot(w / 2 + near, y) { media.controls.next() }
        media.output?.let {
            glyph(c, R.drawable.g_output, w / 2 - far, y, 25 * dp, WHITE, alpha)
            spot(w / 2 - far, y, it)
        }
    }

    protected fun spot(x: Float, y: Float, run: () -> Unit) {
        spots += Spot(RectF(x - 31 * dp, y - 24 * dp, x + 31 * dp, y + 28 * dp), run)
    }

    /** In [box]. Halfway through a change of song it is seen edge on, and the picture is swapped. */
    protected fun cover(c: Canvas, item: LiveItem, alpha: Float, radius: Float = 8 * dp) {
        val turn = flip.value.coerceIn(0f, 1f)
        val shown = (if (turn < 0.5f) oldCover else cover) ?: item.icon
        c.save()
        c.scale(abs(cos(turn * Math.PI)).toFloat().coerceAtLeast(0.02f), 1f, box.centerX(), box.centerY())
        if (shown != null) picture(c, shown, box, radius, alpha) else {
            plain(WHITE, 0.14f * alpha)
            c.drawRoundRect(box, radius, radius, paint)
            glyph(c, R.drawable.g_play, box.centerX(), box.centerY(), 24 * dp, WHITE, alpha)
        }
        c.restore()
    }

    /** Time, date and battery over a row of switches. A switch without a symbol shows its label inside. */
    protected fun panelCard(c: Canvas, item: LiveItem, w: Float, alpha: Float) {
        val pad = 18 * dp
        style(17 * dp, bold)
        val battery = text.measureText(item.short)
        line(c, item.short, w - pad - battery, 37 * dp, 17 * dp, WHITE, alpha, battery + dp, bold)
        ring(c, w - pad - battery - 15 * dp, 31 * dp, 7.5f * dp, item.progress ?: 0f, item.accent, alpha)
        line(c, item.title, pad, 40 * dp, 26 * dp, WHITE, alpha, w * 0.6f, bold)
        line(c, item.text, pad, 58 * dp, 13 * dp, WHITE, alpha * 0.58f, w * 0.7f)

        if (item.actions.isNotEmpty()) {
            val step = (w - 2 * 14 * dp) / item.actions.size
            item.actions.forEachIndexed { i, action ->
            val x = 14 * dp + step * (i + 0.5f)
            val y = 98 * dp
            disc(c, x, y, 21 * dp, WHITE, (if (action.active) 1f else 0.16f) * alpha)
            val ink = if (action.active) 0xFF1677FF.toInt() else WHITE
            if (action.glyph != 0) {
                glyph(c, action.glyph, x, y, 22 * dp, ink, alpha)
                centered(c, action.label, x, 136 * dp, 11 * dp, alpha * 0.7f, step - 4 * dp)
            } else {
                centered(c, action.label.substringBefore(' '), x, y + 6 * dp, 17 * dp, alpha, 40 * dp)
                centered(c, action.label.substringAfter(' '), x, 136 * dp, 11 * dp, alpha * 0.7f, step - 4 * dp)
            }
                spots += Spot(RectF(x - step / 2, 74 * dp, x + step / 2, 148 * dp), action.run)
            }
        }

        var y = 152 * dp
        item.slider?.let { slider ->
            val at = scrub ?: slider.value
            box.set(pad, y + 2 * dp, w - pad, y + 34 * dp)
            drags += Drag(RectF(box), slider.set)
            val r = box.height() / 2
            plain(WHITE, 0.16f * alpha)
            c.drawRoundRect(box, r, r, paint)
            c.save()
            // The level is cut straight, inside the round ends of the track.
            c.clipRect(box.left, box.top, lerp(box.left, box.right, at), box.bottom)
            plain(WHITE, 0.94f * alpha)
            c.drawRoundRect(box, r, r, paint)
            c.restore()
            val covered = box.width() * at > 26 * dp
            glyph(c, if (at <= 0.001f) R.drawable.g_mute else R.drawable.g_volume, box.left + 20 * dp, box.centerY(), 20 * dp, if (covered) 0xFF1677FF.toInt() else WHITE, alpha)
            y += 48 * dp
        }
        val wide = (w - 2 * 14 * dp) / max(5, item.apps.size)
        item.apps.forEachIndexed { i, app ->
            val x = 14 * dp + wide * (i + 0.5f)
            box.set(x - 21 * dp, y, x + 21 * dp, y + 42 * dp)
            if (app.icon != null) picture(c, app.icon, box, 12 * dp, alpha) else {
                plain(WHITE, 0.12f * alpha)
                c.drawRoundRect(box, 12 * dp, 12 * dp, paint)
                glyph(c, app.glyph, x, box.centerY(), 22 * dp, WHITE, alpha * 0.8f)
            }
            spots += Spot(RectF(x - wide / 2, y - 6 * dp, x + wide / 2, y + 48 * dp), app.run)
        }
    }

    protected var wrapped: StaticLayout? = null
    protected var wrappedText: String? = null

    /** The text of a message over up to four lines. */
    protected fun wrap(item: LiveItem, w: Float): StaticLayout? {
        if (item.kind != Kind.MESSAGE || item.text.isBlank()) return null
        val room = (w - 66 * dp - 50 * dp).toInt()
        if (room <= 0) return null
        val old = wrapped
        if (old != null && wrappedText == item.text && old.width == room) return old
        val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textSize = 14 * dp; color = WHITE; typeface = normal }
        return StaticLayout.Builder.obtain(item.text, 0, item.text.length, ink, room)
            .setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(1.5f * dp, 1f).setIncludePad(false).build()
            .also { wrapped = it; wrappedText = item.text }
    }

    protected fun extraLines(item: LiveItem, w: Float) = ((wrap(item, w)?.lineCount ?: 1) - 1).coerceAtLeast(0)

    protected fun centered(c: Canvas, value: String, x: Float, baseline: Float, size: Float, alpha: Float, room: Float) {
        style(size, bold)
        line(c, value, x - min(text.measureText(value), room) / 2, baseline, size, WHITE, alpha, room + dp, bold)
    }

    protected fun plainCard(c: Canvas, item: LiveItem, w: Float, h: Float, alpha: Float) {
        val pad = 16 * dp
        val cy = 43 * dp
        box.set(12 * dp, cy - 22 * dp, 56 * dp, cy + 22 * dp)
        if (item.icon == null && item.art == null && item.kind != Kind.CALL) box.inset(5 * dp, 5 * dp)
        when {
            item.recorder -> recorderWave(c, item, 14 * dp, cy, alpha)
            item.progress == LiveItem.BUSY -> rainbow(c, box.centerX(), box.centerY(), 19 * dp, 4 * dp, alpha)
            else -> lead(c, item, box, alpha, round = item.kind == Kind.CALL)
        }
        val left = (if (item.recorder) 78 else 66) * dp
        var right = w - pad

        item.toggle?.let { toggle ->
            box.set(right - 42 * dp, cy - 12.5f * dp, right, cy + 12.5f * dp)
            plain(if (toggle.on) toggle.color else WHITE, (if (toggle.on) 1f else 0.26f) * alpha)
            c.drawRoundRect(box, 12.5f * dp, 12.5f * dp, paint)
            disc(c, if (toggle.on) box.right - 12.5f * dp else box.left + 12.5f * dp, cy, 10 * dp, WHITE, alpha)
            spots += Spot(RectF(box).apply { inset(-12 * dp, -20 * dp) }, toggle.flip)
            right -= 54 * dp
        }

        for (action in discs(item).reversed()) {
            val x = right - 21 * dp
            val colored = action.color != 0
            disc(c, x, cy, 21 * dp, if (colored) action.color else WHITE, (if (colored) 1f else 0.18f) * alpha)
            if (!colored) outline(c, x, cy, 21 * dp, 0.24f * alpha)
            glyph(c, action.glyph, x, cy, 24 * dp, if (action.color == WHITE) 0xFF17181C.toInt() else WHITE, alpha)
            spots += Spot(RectF(x - 26 * dp, cy - 30 * dp, x + 26 * dp, cy + 30 * dp), action.run)
            right = x - 33 * dp
        }
        labels(item).singleOrNull()?.takeIf { !hasRow(item) }?.let { action ->
            style(14 * dp, normal)
            val bw = (text.measureText(action.label) + 28 * dp).coerceAtMost(w * 0.36f)
            box.set(right - bw, cy - 17 * dp, right, cy + 17 * dp)
            button(c, action, box, alpha)
            right -= bw + 10 * dp
        }

        val clock = item.clock
        val label = trailText(item)
        if (label.isNotEmpty() && item.kind == Kind.TIMER) {
            val base = cy + (if (item.recorder) 9f else 1.5f) * dp
            if (clock != null) time(c, clock, left, base, 28 * dp, WHITE, alpha) else line(c, label, left, base, 28 * dp, WHITE, alpha, right - left, bold)
            if (!item.recorder) line(c, item.title, left, cy + 24 * dp, 14.5f * dp, WHITE, alpha * 0.78f, right - left)
        } else {
            if (label.isNotEmpty() && item.kind != Kind.MESSAGE && item.kind != Kind.SYSTEM && discs(item).isEmpty() && item.toggle == null && !item.headline && (item.badge == null || item.kind == Kind.NAVIGATION || item.progress != null)) {
                style(22 * dp, bold)
                val tw = steady(label).coerceAtMost(w * 0.4f)
                line(c, label, right - tw, cy + 8 * dp, 22 * dp, lighten(item.accent, 0.2f), alpha, tw + dp, bold)
                right -= tw + 10 * dp
            } else if (item.badge != null) {
                box.set(right - 24 * dp, cy - 12 * dp, right, cy + 12 * dp)
                picture(c, item.badge, box, 6 * dp, alpha)
                right -= 34 * dp
            }
            val under = if (clock != null) formatClock(clock) else item.text
            if (under.isBlank()) {
                line(c, item.title, left, cy + 6 * dp, 17 * dp, WHITE, alpha, right - left, bold)
            } else {
                line(c, item.title, left, cy - 1 * dp, 17 * dp, if (item.headline) lighten(item.accent, 0.15f) else WHITE, alpha, right - left, bold)
                val layout = wrap(item, w)
                if (layout == null) line(c, under, left, cy + 19 * dp, 14 * dp, if (item.alert) item.accent else WHITE, alpha * (if (item.alert) 1f else 0.58f), right - left) else {
                    layout.paint.alpha = (255 * alpha * 0.66f).toInt()
                    c.save()
                    c.translate(left, cy + 7 * dp)
                    layout.draw(c)
                    c.restore()
                }
            }
        }

        if (item.progress != null) stages(c, item, pad, w - pad, 92 * dp, alpha)
        item.slider?.let { slider -> controlSlider(c, slider, pad, w - pad, (if (item.progress != null) 122 else 92) * dp, item.accent, alpha) }

        if (hasRow(item)) {
            val row = labels(item)
            val gap = 8 * dp
            val bw = (w - 2 * pad - gap * (row.size - 1)) / row.size
            row.forEachIndexed { i, action ->
                box.set(pad + i * (bw + gap), h - 50 * dp, pad + i * (bw + gap) + bw, h - 14 * dp)
                button(c, action, box, alpha)
            }
        }
    }

    protected fun controlSlider(c: Canvas, slider: Slider, left: Float, right: Float, cy: Float, accent: Int, alpha: Float, trackColor: Int = WHITE) {
        if (right <= left) return
        val at = (scrub ?: slider.value).coerceIn(0f, 1f)
        val halfH = 11 * dp
        box.set(left, cy - halfH, right, cy + halfH)
        drags += Drag(RectF(box), slider.set)
        plain(trackColor, 0.16f * alpha)
        c.drawRoundRect(box, halfH, halfH, paint)
        val fillRight = lerp(left + halfH * 2, right, at).coerceIn(left, right)
        if (fillRight > left + 1f) {
            c.save()
            c.clipRect(left, box.top, fillRight, box.bottom)
            plain(accent, 0.94f * alpha)
            c.drawRoundRect(box, halfH, halfH, paint)
            c.restore()
        }
    }

    protected fun button(c: Canvas, action: LiveAction, r: RectF, alpha: Float) {
        val colored = action.color != 0
        plain(if (colored) action.color else WHITE, (if (colored) 1f else 0.18f) * alpha)
        c.drawRoundRect(r, r.height() / 2, r.height() / 2, paint)
        style(14 * dp, normal)
        val tw = min(text.measureText(action.label), r.width() - 16 * dp)
        line(c, action.label, r.centerX() - tw / 2, r.centerY() + 5 * dp, 14 * dp, WHITE, alpha, tw + dp)
        spots += Spot(RectF(r), action.run)
    }

    /** Sound so far, the red line where it is being recorded, and silence still to come. */
    protected fun recorderWave(c: Canvas, item: LiveItem, left: Float, cy: Float, alpha: Float) {
        val running = item.clock?.paused == null
        if (running) alive = true
        val time = SystemClock.uptimeMillis() / 1000.0
        plain(WHITE, alpha)
        for (i in 0..4) {
            val swing = if (running) 0.75f + 0.25f * sin(time * (6 + i) + i * 2.1).toFloat() else 0.6f
            val h = max(3 * dp, (4 + i * 4.2f) * dp * swing)
            c.drawRoundRect(left + i * 7 * dp, cy - h / 2, left + i * 7 * dp + 3 * dp, cy + h / 2, 1.5f * dp, 1.5f * dp, paint)
        }
        plain(LiveItem.CALL_RED, alpha)
        c.drawRoundRect(left + 35 * dp, cy - 14 * dp, left + 38 * dp, cy + 14 * dp, 1.5f * dp, 1.5f * dp, paint)
        disc(c, left + 44.5f * dp, cy, 1.6f * dp, LiveItem.CALL_RED, alpha * 0.7f)
        disc(c, left + 51.5f * dp, cy, 1.6f * dp, WHITE, alpha * 0.4f)
    }

    /** The ring of colours that ColorOS turns while it is working on something. */
    protected fun rainbow(c: Canvas, x: Float, y: Float, r: Float, thick: Float, alpha: Float) {
        alive = true
        c.save()
        c.rotate(SystemClock.uptimeMillis() / 3.2f % 360, x, y)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = thick
        paint.strokeCap = Paint.Cap.ROUND
        paint.shader = SweepGradient(x, y, intArrayOf(0x00302A6B, 0xFF5B4CC9.toInt(), 0xFFB25BD0.toInt(), 0xFFF0708A.toInt(), 0xFFFFC24A.toInt(), 0xFFFFC24A.toInt()), floatArrayOf(0f, 0.2f, 0.42f, 0.62f, 0.84f, 1f))
        paint.alpha = (255 * alpha).toInt()
        c.drawArc(x - r, y - r, x + r, y + r, 8f, 306f, false, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL
        c.restore()
    }

    /** Progress of a delivery or a download: a bar between two ring stops, lit up to where it is. */
    protected fun stages(c: Canvas, item: LiveItem, left: Float, right: Float, y: Float, alpha: Float) {
        val share = item.progress ?: return
        if (share == LiveItem.BUSY) return shuttle(c, item, left, right, y, alpha)
        val at = lerp(left, right, share.coerceIn(0f, 1f))
        val thick = 6 * dp
        plain(WHITE, 0.16f * alpha)
        c.drawRoundRect(left, y - thick / 2, right, y + thick / 2, thick / 2, thick / 2, paint)
        paint.shader = LinearGradient(left, 0f, max(at, left + 1), 0f, intArrayOf(item.accent, item.accent, lighten(item.accent, 0.8f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        paint.alpha = (255 * alpha).toInt()
        c.drawRoundRect(left, y - thick / 2, max(at, left + thick), y + thick / 2, thick / 2, thick / 2, paint)
        paint.shader = null

        val r = 7 * dp
        for (stop in listOf(0f) + item.stops + 1f) {
            val x = lerp(left + r, right - r, stop)
            if (stop <= share) disc(c, x, y, r, item.accent, alpha) else disc(c, x, y, r, 0xFF3A3A40.toInt(), alpha)
            disc(c, x, y, 3 * dp, 0xFF15130F.toInt(), alpha)
        }
        cone(c, max(at, left + 14 * dp), y, left, item.accent, 0.7f * alpha)
        item.tracker?.let {
            val x = at.clampWidth(left + 14 * dp, right - 14 * dp)
            box.set(x - 14 * dp, y - 14 * dp, x + 14 * dp, y + 14 * dp)
            picture(c, it, box, 0f, alpha)
        }
    }

    /** A light going back and forth while nobody knows how long it will take. */
    protected fun shuttle(c: Canvas, item: LiveItem, left: Float, right: Float, y: Float, alpha: Float) {
        alive = true
        val r = 3 * dp
        plain(WHITE, 0.16f * alpha)
        c.drawRoundRect(left, y - r, right, y + r, r, r, paint)
        val reach = (right - left) * 0.16f
        val x = lerp(left + reach, right - reach, 0.5f + 0.5f * sin(SystemClock.uptimeMillis() / 520.0).toFloat())
        paint.shader = LinearGradient(x - reach, 0f, x + reach, 0f, intArrayOf(item.accent, lighten(item.accent, 0.7f), item.accent), null, Shader.TileMode.CLAMP)
        paint.alpha = (255 * alpha).toInt()
        c.drawRoundRect(x - reach, y - r, x + reach, y + r, r, r, paint)
        paint.shader = null
    }

    /** Thin track that thickens under the finger, white hot at the playing position with a cone of light behind it. */
    protected fun seekBar(c: Canvas, item: LiveItem, media: Media, w: Float, pad: Float, y: Float, alpha: Float) {
        val accent = item.art?.accent ?: lighten(item.accent, 0.3f)
        val total = media.durationMs
        val real = if (total > 0) media.position().toFloat() / total else 0f
        val wanted = scrub ?: real
        // Small steps are followed exactly, jumps glide.
        if (scrub != null || abs(wanted - head.value) < 0.01f) head.snap(wanted) else head.to(wanted)

        style(10.5f * dp, normal)
        val label = text.measureText(if (total >= 3_600_000) "0:00:00" else "00:00")
        val left = pad + label + 4 * dp
        val right = w - pad - label - 4 * dp
        line(c, formatClock((wanted * total).toLong()), pad, y + 3.8f * dp, 10.5f * dp, WHITE, alpha * 0.6f, label + dp)
        line(c, formatClock(total), w - pad - label, y + 3.8f * dp, 10.5f * dp, WHITE, alpha * 0.6f, label + dp)
        if (total > 0) drags += Drag(RectF(left, y - 14 * dp, right, y + 11 * dp))

        val thick = lerp(4f, 6f, seekHeight.value) * dp
        plain(WHITE, 0.17f * alpha)
        c.drawRoundRect(left, y - thick / 2, right, y + thick / 2, thick / 2, thick / 2, paint)
        val x = lerp(left, right, head.value.coerceIn(0f, 1f))
        if (x - left < 0.5f) return
        plain(accent, alpha)
        c.drawRoundRect(left, y - thick / 2, max(x, left + thick), y + thick / 2, thick / 2, thick / 2, paint)

        light.to(if (media.playing || scrub != null) 1f else 0f)
        val power = light.value * alpha
        if (power < 0.01f) return
        val tail = min((right - left) / 6, x - left).coerceAtLeast(1f)
        paint.shader = LinearGradient(x - tail, 0f, x, 0f, 0x00FFFFFF, WHITE.withAlpha(power), Shader.TileMode.CLAMP)
        paint.alpha = 255
        c.drawRoundRect(x - tail, y - thick / 2, x, y + thick / 2, thick / 2, thick / 2, paint)
        paint.shader = null
        cone(c, x, y, left, accent, power)
    }

    /** Light opening backwards from the playing position at [x]. */
    protected fun cone(c: Canvas, x: Float, y: Float, left: Float, color: Int, power: Float) {
        val reach = min(64 * dp, x - left + 6 * dp)
        glow.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
        glow.alpha = (255 * power).toInt()
        box.set(x - reach, y - 15 * dp, x, y + 15 * dp)
        c.drawBitmap(coneMask, null, box, glow)
    }

    /** White on nothing, its tip in the middle of the right edge. */
    protected fun paintCone(): Bitmap {
        val w = 160
        val h = 80
        val pixels = IntArray(w * h) { i ->
            val back = 1 - (i % w + 0.5f) / w
            val across = abs((i / w + 0.5f) / h * 2 - 1)
            val spread = 0.12f + 0.95f * back
            val body = exp(-(across * across) / (spread * spread) * 2.2f)
            val along = (back / 0.08f).coerceAtMost(1f) * (1 - back) * sqrt(1 - back)
            WHITE.withAlpha(body * along * 0.95f)
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    /** The slow green light that crosses an incoming call. Returns its place from 0 to 1. */
    fun callLight(): Float {
        alive = true
        return 0.3f + 0.16f * sin(SystemClock.uptimeMillis() / 1100.0).toFloat()
    }

    // endregion
    // region Primitives

    protected fun plain(color: Int, alpha: Float) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = color.withAlpha(alpha)
    }

    protected fun disc(c: Canvas, x: Float, y: Float, r: Float, color: Int, alpha: Float) {
        plain(color, alpha)
        c.drawCircle(x, y, r, paint)
    }

    protected fun outline(c: Canvas, x: Float, y: Float, r: Float, alpha: Float) {
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 0.8f * dp
        paint.color = WHITE.withAlpha(alpha)
        c.drawCircle(x, y, r, paint)
        paint.style = Paint.Style.FILL
    }

    protected fun ring(c: Canvas, x: Float, y: Float, r: Float, progress: Float, color: Int, alpha: Float) {
        if (progress == LiveItem.BUSY) return rainbow(c, x, y, r, 2.2f * dp, alpha)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f * dp
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = WHITE.withAlpha(0.22f * alpha)
        c.drawCircle(x, y, r, paint)
        paint.color = color.withAlpha(alpha)
        c.drawArc(x - r, y - r, x + r, y + r, -90f, 360 * progress.coerceIn(0f, 1f), false, paint)
        paint.style = Paint.Style.FILL
    }

    protected fun picture(c: Canvas, bitmap: Bitmap, r: RectF, radius: Float, alpha: Float, rotationDeg: Float = 0f) {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0 || r.width() <= 0f || r.height() <= 0f) return
        val k =
            if (rotationDeg != 0f) hypot(r.width(), r.height()) / min(bitmap.width, bitmap.height)
            else max(r.width() / bitmap.width, r.height() / bitmap.height)
        matrix.setScale(k, k)
        matrix.postTranslate(r.centerX() - bitmap.width * k / 2, r.centerY() - bitmap.height * k / 2)
        if (rotationDeg != 0f) matrix.postRotate(rotationDeg, r.centerX(), r.centerY())
        image.shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(matrix) }
        image.alpha = (alpha * 255).toInt()
        c.drawRoundRect(r, radius, radius, image)
    }

    protected fun glyph(c: Canvas, id: Int, x: Float, y: Float, size: Float, color: Int, alpha: Float) {
        if (id == 0) return
        val d = glyphs[id] ?: context.getDrawable(id)?.mutate()?.also { glyphs[id] = it } ?: return
        d.setTint(color)
        d.alpha = (alpha * 255).toInt()
        d.setBounds((x - size / 2).toInt(), (y - size / 2).toInt(), (x + size / 2).toInt(), (y + size / 2).toInt())
        d.draw(c)
    }

    protected fun style(size: Float, face: Typeface) {
        text.shader = null
        text.textSize = size
        text.typeface = face
        text.fontFeatureSettings = "tnum"
    }

    protected fun line(
        c: Canvas, value: String, x: Float, baseline: Float, size: Float, color: Int, alpha: Float, room: Float,
        face: Typeface = normal,
    ) {
        if (room <= 0 || value.isEmpty()) return
        style(size, face)
        text.color = color.withAlpha(alpha)
        val fitted = if (text.measureText(value) <= room) value else TextUtils.ellipsize(value, text, room, TextUtils.TruncateAt.END).toString()
        c.drawText(fitted, x, baseline, text)
    }

    private val triangle = Path()

    /** A triangle [wide] and [high] with soft corners, pointing right, or left for a negative width. */
    protected fun arrow(c: Canvas, x: Float, y: Float, wide: Float, high: Float, soft: Float, alpha: Float) {
        val s = if (wide < 0) -soft else soft
        plain(WHITE, alpha)
        triangle.rewind()
        triangle.moveTo(x + s, y - high / 2 + soft)
        triangle.lineTo(x + wide - s, y)
        triangle.lineTo(x + s, y + high / 2 - soft)
        triangle.close()
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = 2 * soft
        c.drawPath(triangle, paint)
        paint.style = Paint.Style.FILL
    }

    /** When a scrolling title came into sight, and when it was last drawn. */
    private class Lap(val since: Long, val last: Long)
    private val laps = HashMap<String, Lap>()

    /** A title that does not fit scrolls by, fading at both ends, with a rest before each lap. */
    protected fun marquee(c: Canvas, value: String, x: Float, baseline: Float, size: Float, alpha: Float, room: Float) {
        style(size, bold)
        val width = text.measureText(value)
        if (width <= room || room <= 0) return line(c, value, x, baseline, size, WHITE, alpha, room, bold)
        alive = true
        val lap = width + 34 * dp
        val seconds = lap / (30 * dp)
        val now = SystemClock.uptimeMillis()
        val seen = laps[value]
        // Out of sight for a while: it starts over, so that a title is first read from its beginning.
        val since = if (seen == null || now - seen.last > 400) now else seen.since
        if (laps.size > 6) laps.clear()
        laps[value] = Lap(since, now)
        val time = (now - since) / 1000f % (seconds + 1.5f)
        val shift = max(0f, time - 1.5f) * 30 * dp
        val edge = (10 * dp / room).coerceIn(0.001f, 0.49f)
        val start = if (shift == 0f) WHITE else 0x00FFFFFF
        text.shader = LinearGradient(x, 0f, x + room, 0f, intArrayOf(start, WHITE, WHITE, 0x00FFFFFF), floatArrayOf(0f, edge, 1 - edge, 1f), Shader.TileMode.CLAMP)
        text.color = OPAQUE
        text.alpha = (255 * alpha).toInt()
        c.save()
        c.clipRect(x, baseline - size * 1.2f, x + room, baseline + size * 0.4f)
        c.drawText(value, x - shift, baseline, text)
        c.drawText(value, x - shift + lap, baseline, text)
        c.restore()
        text.shader = null
    }

    // endregion

    protected companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val OPAQUE = 0xFF000000.toInt()
        val WAVE = floatArrayOf(0.8f, 1f, 0.72f, 0.66f, 0.62f, 0.5f)
        const val WAVE_BAR = 1.9f
        const val WAVE_PITCH = 3.05f

        /** Time on the capsule, a blue on its way to lilac. */
        val TIME = 0xFFA6BAFF.toInt()

        /** How long a digit takes to give way to the next, in milliseconds. */
        const val ROLL = 260f
        val DIGIT = Regex("[0-9]")
    }
}

/** Mixes a colour with white. */
fun lighten(color: Int, share: Float): Int {
    fun mix(shift: Int) = lerp((color shr shift and 255).toFloat(), 255f, share).toInt() shl shift
    return 0xFF000000.toInt() or mix(16) or mix(8) or mix(0)
}
