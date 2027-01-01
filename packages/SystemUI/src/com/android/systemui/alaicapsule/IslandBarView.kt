package com.android.systemui.alaicapsule

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The look of the iPhone. The island swells under a finger that stays, springs open around the
 * camera and lets the second activity go as a drop on its right. Sizes are those of Apple's
 * guidelines; the springs were fitted to the pictures of its own session on the subject (WWDC23,
 * 10194), where they meet the film to within half a percent.
 */
class IslandBarView(context: Context, host: Host) : BarView(context, host) {

    /** A point of the original, whose screen is 393 of them wide. */
    private val pt get() = u * 360 / 393

    /** 0 inside the island, 1 afloat beside it. */
    private val drop = Spring(0f, 0.73f, 0.5f).also { springs += it }
    /** How far a finger has made it grow, and how much thicker it is while something bursts out of it. */
    private val push = Spring(0f, 0.3f, 0f).also { springs += it }
    private val swell = Spring(0f, 0.4f, 0f).also { springs += it }
    /** The same to both sides, while the drop is on its way out. */
    private val broad = Spring(0f, 0.4f, 0f).also { springs += it }
    /** What still ties the drop to the island: 1 as thick as they are, thinner until it tears. */
    private val tie = Spring(1f, 0.3f, 0f).also { springs += it }
    /** Soft aurora mist bridging a closing media card into the black companion pill. */
    private val seamMist = Spring(0f, 0.56f, 0f).also { springs += it }
    private var second: LiveItem? = null
    private var opened: String? = null
    private val home = RectF()
    private val seamClip = Path()

    private val both get() = items.size > 1 && !small && place?.bottom == false

    override fun newContent() = IslandContent(context, pt) { both }
    override val glassy = false
    override val corner = 44f

    // region Places

    private fun camera(p: BarPlace) = super.capsuleX(p)

    /** With a second one the island grows only to the left; its right end stays by the camera. */
    override fun capsuleX(p: BarPlace): Float {
        val item = coming ?: shown ?: items.firstOrNull()
        if (!both || item == null) return camera(p)
        return camera(p) + idle(p) / 2 - content.capsuleWidth(item, p) / 2
    }

    private fun idle(p: BarPlace) = (content as IslandContent).idle(p)

    /** The island with nothing in it. */
    private fun idleRect(p: BarPlace) = around(camera(p), capsuleY(p), idle(p), content.capsuleHeight(p))

    private fun dropRect(p: BarPlace) =
        around(camera(p) + idle(p) / 2 + (GAP_TO_DROP + DROP / 2) * pt, capsuleY(p), DROP * pt, content.capsuleHeight(p))

    override fun stays(p: BarPlace) = if (p.still && !p.bottom) idleRect(p) else null

    override fun shapes(p: BarPlace) = when {
        both -> listOf(capsuleRect(p), dropRect(p))
        small && p.still -> listOf(idleRect(p))
        else -> listOf(capsuleRect(p))
    }

    override fun itemAt(x: Float): LiveItem? {
        val p = place ?: return shown
        return if (both && x > dropRect(p).left - GAP_TO_DROP / 2 * pt) items[1] else shown
    }

    override fun onPopupFocus(id: String?) {
        opened = id
    }

    /** One at a time, around the camera; at the bottom, as on the lock screen, there is room for all. */
    override fun stack(): List<LiveItem> {
        autoExpandedId?.let { id ->
            items.firstOrNull { it.id == id }?.let { return listOf(it) }
        }
        return if (place?.bottom == true) super.stack() else listOfNotNull(items.firstOrNull { it.id == opened } ?: shown)
    }

    override fun cardWidth(p: BarPlace) = if (p.bottom) super.cardWidth(p) else min(CARD * pt, 440 * dp)
    override fun cardEdge(p: BarPlace) = if (p.bottom) super.cardEdge(p) else capsuleY(p) - content.capsuleHeight(p) / 2

    /** A closing card is the island itself on its way, so it goes only once it has come to rest. */
    override val absorbed get() = if (place?.bottom == true) super.absorbed else if (sheets.any { it.closing && it.size.atRest }) 0.5f else -1f

    // endregion
    // region Movements

    override fun rest() {
        second = items.getOrNull(1) ?: second
        swell.to(0f, FALL, 0f)
        broad.to(0f, FALL, 0f)
        if (!both || expanded) seamMist.to(0f, 0.24f, 0f)
        if (!both || expanded) merge(0.35f)
        super.rest()
        val p = place ?: return
        val item = shown
        if (item == null || items.isEmpty() || expanded || small || p.bottom) return
        centerX.to(capsuleX(p), OUT, BOUNCE)
        width.to(content.capsuleWidth(item, p), OUT, BOUNCE)
        // Another one has joined without taking the place of the first.
        if (both) {
            if (drop.target == 0f) {
                play(*split(0f, whole = false), 1.3f to ::rest)
            } else if (script.isEmpty() && (drop.target > 1.01f || tie.target > TORN)) {
                // Recover cleanly if a split was interrupted before detaching the companion circle.
                drop.to(1f, 0.42f, 0.2f)
                tie.to(-0.4f, 0.36f, 0f)
                publish()
            } else {
                publish()
            }
        } else {
            publish()
        }
    }

    override fun pulseArrival() {
        if (expanded || leaving || script.isNotEmpty()) return
        if (both) {
            swell.to(0.08f, 0.16f, 0f)
            play(0.18f to { swell.to(0f, FALL, 0f) })
            return
        }
        super.pulseArrival()
    }

    /** Back into the island. */
    private fun merge(seconds: Float) {
        drop.to(0f, seconds, 0f)
        tie.to(1f, 0.2f, 0f)
    }

    /**
     * The drop lets go, starting [after] so many seconds. The island swells, reaches out to the
     * right much further than it has to, and on the way back the tie between them wears thin and
     * tears. A [whole] one starts from the empty island, which grows to the left meanwhile.
     */
    private fun split(after: Float, whole: Boolean): Array<Pair<Float, () -> Unit>> = arrayOf(
        after to {
            second = items.getOrNull(1)
            if (whole) { swell.to(0.231f, 0.367f, 0f); broad.to(0.231f, 0.367f, 0f) }
        },
        after + 0.12f to { if (both) { tie.snap(1f); drop.to(1.686f, 0.791f, 0.18f) } },
        after + 0.346f to { if (whole) grow(0.549f, 0.076f, far = 1.341f) },
        after + 0.404f to {
            drop.to(if (both) 1f else 0f, 0.787f, 0.255f)
            swell.to(0f, FALL, 0f)
            broad.to(0f, FALL, 0f)
        },
        after + 0.486f to { if (both) tie.to(-0.4f, 0.68f, 0f) },
        after + 0.662f to { if (whole) grow(0.867f, 0.394f) },
    )

    /** From the empty island to the size of what is shown, or [far] beyond it. */
    private fun grow(response: Float, bounce: Float, far: Float = 1f) {
        val p = place ?: return
        val item = shown ?: return
        centerX.to(lerp(camera(p), capsuleX(p), far), response, bounce)
        width.to(lerp(idle(p), content.capsuleWidth(item, p), far), response, bounce)
    }

    /** Out of the empty island: to both sides, further than it needs to be, thicker for a moment. */
    private fun burst(after: Float, first: () -> Unit = {}): Array<Pair<Float, () -> Unit>> {
        val start = after to {
            first()
            place?.let { height.to(content.capsuleHeight(it), 0.3f, 0f) }
            if (!both) { swell.to(0.12f, 0.4f, 0f); grow(OUT, BOUNCE) }
            Unit
        }
        val ink = after + 0.13f to { ink.to(1f, 0.26f) }
        return if (both) arrayOf(start, ink, *split(after, whole = true), after + 1.3f to ::rest)
        else arrayOf(start, ink, after + 0.2f to { swell.to(0f, OUT, 0f) }, after + 0.6f to ::rest)
    }

    override fun appear(item: LiveItem) {
        drop.snap(0f)
        tie.snap(1f)
        seamMist.snap(0f)
        super.appear(item)
        val p = place ?: return
        if (p.bottom || small) return
        centerX.snap(camera(p))
        if (p.still) { width.snap(idle(p)); height.snap(content.capsuleHeight(p)) }
        play(*burst(0f))
    }

    override fun vanish() {
        merge(0.3f)
        seamMist.to(0f, 0.2f, 0f)
        super.vanish()
        val p = place ?: return
        if (p.bottom) return
        centerX.to(camera(p), BACK, 0.22f)
        if (!p.still) return
        // What is left is the empty island, which lies there anyway.
        width.to(idle(p), BACK, 0.22f)
        height.to(content.capsuleHeight(p), BACK, 0f)
        play(0.7f to { body.to(0f) })
    }

    override fun change(to: LiveItem) {
        val p = place ?: return
        if (p.bottom || small) return super.change(to)
        coming = to
        ink.to(0f, 0.12f)
        merge(0.32f)
        seamMist.to(0f, 0.2f, 0f)
        swell.to(0f, 0.4f, 0f)
        broad.to(0f, 0.4f, 0f)
        centerX.to(camera(p), 0.5f, 0.2f)
        width.to(idle(p), 0.5f, 0.2f)
        play(*burst(0.28f) { shown = coming ?: to; coming = null; content.waitForTick() })
    }

    override fun expand() {
        val p = place ?: return
        if (p.bottom || items.isEmpty() || expanded) return super.expand()
        coming?.let { shown = it }
        opened = autoExpandedId ?: (items.firstOrNull()?.takeIf { it.kind == Kind.PANEL } ?: target ?: shown)?.id
        val empty = body.value < 0.5f
        expanded = true
        leaving = false
        reduced = false
        coming = null
        // Touched again on its way back, the same card turns round.
        val again = sheets.firstOrNull { it.closing && it.item.id == opened }
        sheets.retainAll { it === again }
        again?.closing = false
        if (again == null) stack().forEach { sheets += Sheet(it).apply { open(0f) } }
        sheets.forEach { it.size.to(1f, if (empty) 0.645f else OPEN, if (empty) 0.3f else 0.23f) }
        arrange(snap = again == null)
        tiny.to(0f, 0.2f)
        hint.to(0f)
        ink.to(0f, 0.18f)
        merge(0.24f)
        seamMist.to(0f, 0.16f, 0f)
        swell.to(0f, 0.3f, 0f)
        broad.to(0f, 0.3f, 0f)
        push.to(0f, 0.5f, 0f)
        play(0.2f to { body.snap(0f) })
    }

    override fun collapse() {
        val p = place
        if (!expanded || p == null || p.bottom || shown?.kind == Kind.PANEL) return super.collapse()
        expanded = false
        notifyAutoPopupDismissed()
        opened = null
        for (sheet in sheets) if (!sheet.closing) sheet.apply { close(0f); size.to(0f, BACK, 0.22f) }
        content.scrub = null
        // The card draws the shape until it has arrived; only the writing comes back meanwhile.
        body.snap(1f)
        ink.snap(0f)
        drop.snap(0f)
        centerX.snap(capsuleX(p))
        shown?.let { width.snap(content.capsuleWidth(it, p)) }
        height.snap(content.capsuleHeight(p))
        val aurora = both && shown?.media != null && p.mediaBackground != MEDIA_BG_NONE
        if (aurora) {
            seamMist.snap(0f)
            comeBack(
                0.16f to { seamMist.to(1f, 0.18f, 0f) },
                0.2f to { ink.to(1f, 0.26f) },
                *split(0.2f, whole = false),
                0.36f to { seamMist.to(0f, 0.54f, 0f) },
                1.5f to ::rest,
            )
        } else {
            seamMist.snap(0f)
            comeBack(
                0.2f to { ink.to(1f, 0.26f) },
                *split(0.2f, whole = false),
                1.5f to ::rest,
            )
        }
    }

    // endregion
    // region Drawing

    /** What the card grows out of and goes back to. */
    private fun home(p: BarPlace): RectF {
        val item = shown?.takeIf { it.kind != Kind.PANEL && items.isNotEmpty() }
        val h = content.capsuleHeight(p)
        when {
            item != null -> around(capsuleX(p), capsuleY(p), content.capsuleWidth(item, p), h, home)
            p.still -> home.set(idleRect(p))
            else -> hole(p).let { around(camera(p), capsuleY(p), it, it, home) }
        }
        val k = PRESS * push.value / 2
        home.inset(-home.width() * k, -home.height() * k)
        return home
    }

    /** The drop at [t], from inside the right end of an island that reaches to [right]. */
    private fun dropAt(p: BarPlace, right: Float, t: Float) = dropRect(p).apply { offsetTo(lerp(right - width(), left, t), top) }

    /** The empty island is always there, under everything else, and an opening card swallows the drop. */
    override fun drawBehind(canvas: Canvas, p: BarPlace, fade: Float) {
        val card = sheets.lastOrNull()
        if (expanded && !p.bottom && card != null && second != null && drop.value > 0.01f) {
            val oval = dropAt(p, card.box.right, drop.value)
            union(canvas, oval, p.onDark, fade) { c, more, paint -> pill(c, oval, more, paint) }
        }
        val idle = stays(p) ?: return
        if (sheets.any { it.size.value > 0.6f } || sheets.isEmpty() && body.value > 0.99f && tiny.value < 0.01f) return
        union(canvas, idle, p.onDark, fade) { c, more, paint -> pill(c, idle, more, paint) }
    }

    private val span = Path()

    /**
     * A bar, [half] as thick as its half, between two round ends centred at [x1] and [x2], flowing
     * into them in curves that are as wide as there is room for. Traces the exact outer end arcs so
     * no sharp wedge ever cuts inside a tinted pill.
     */
    private fun bridge(
        c: Canvas,
        x1: Float,
        r1: Float,
        x2: Float,
        r2: Float,
        y: Float,
        half: Float,
        paint: android.graphics.Paint,
        record: Path? = null,
        overlapCaps: Boolean = true,
    ) {
        if (x2 <= x1) return
        /** How far from the middle of an end of radius [r] a curve of radius [f] touches the bar. */
        fun reach(r: Float, f: Float) = sqrt(max(0f, (r + f) * (r + f) - (half + f) * (half + f)))
        if (half < min(r1, r2) && reach(r1, 0f) + reach(r2, 0f) >= x2 - x1) return
        var low = 0f
        var high = 14 * pt
        if (reach(r1, high) + reach(r2, high) > x2 - x1) repeat(12) {
            val f = (low + high) / 2
            if (reach(r1, f) + reach(r2, f) > x2 - x1) high = f else low = f
        } else low = high
        val f = max(low, 0.01f)
        val a = x1 + reach(r1, f)
        val b = x2 - reach(r2, f)
        val lean1 = Math.toDegrees(atan2(half + f, a - x1).toDouble()).toFloat()
        val lean2 = Math.toDegrees(atan2(half + f, x2 - b).toDouble()).toFloat()
        val below = y + half + f
        val above = y - half - f
        span.rewind()
        if (overlapCaps) {
            span.moveTo(x1, y)
            // Along the underside from the island to the drop, and back over the top.
            span.arcTo(a - f, below - f, a + f, below + f, 180 + lean1, 90 - lean1, false)
            span.arcTo(b - f, below - f, b + f, below + f, 270f, 90 - lean2, false)
            span.lineTo(x2, y)
            span.arcTo(b - f, above - f, b + f, above + f, lean2, 90 - lean2, false)
            span.arcTo(a - f, above - f, a + f, above + f, 90f, 90 - lean1, false)
        } else {
            val l1Rad = Math.toRadians(lean1.toDouble())
            val t1x = x1 + r1 * cos(l1Rad).toFloat()
            val t1y = r1 * sin(l1Rad).toFloat()
            span.moveTo(t1x, y + t1y)
            // Trace the exact outer end arcs so no sharp wedge ever cuts inside a tinted pill.
            span.arcTo(a - f, below - f, a + f, below + f, 180 + lean1, 90 - lean1, false)
            span.arcTo(b - f, below - f, b + f, below + f, 270f, 90 - lean2, false)
            span.arcTo(x2 - r2, y - r2, x2 + r2, y + r2, 180f - lean2, 2f * lean2, false)
            span.arcTo(b - f, above - f, b + f, above + f, lean2, 90 - lean2, false)
            span.arcTo(a - f, above - f, a + f, above + f, 90f, 90 - lean1, false)
            span.arcTo(x1 - r1, y - r1, x1 + r1, y + r1, -lean1, 2f * lean1, false)
        }
        span.close()
        record?.op(span, Path.Op.UNION)
        c.drawPath(span, paint)
    }

    private fun pill(c: Canvas, box: RectF, more: Float, paint: android.graphics.Paint) {
        val r = box.height() / 2 + more
        c.drawRoundRect(box.left - more, box.top - more, box.right + more, box.bottom + more, r, r, paint)
    }

    override fun drawCapsule(canvas: Canvas, p: BarPlace, item: LiveItem, fade: Float): Pane? {
        if (p.bottom || tiny.value > 0.01f) return super.drawCapsule(canvas, p, item, fade)
        push.to(if (grab == Grab.CAPSULE && !dragged && !held) 1f else 0f, 0.3f, 0f)
        val card = sheets.lastOrNull()
        val k = 1 + PRESS * push.value
        if (card != null) rect.set(card.box) else around(centerX.value, centerY.value, max(width.value, 1f) * k + idle(p) * broad.value, max(height.value, 1f) * (k + swell.value), rect)
        val end = rect.height() / 2

        val t = drop.value
        val other = second.takeIf { t > 0.01f && (card == null || card.closing) }
        val h = if (card == null) rect.height() else content.capsuleHeight(p)
        val oval = dropRect(p).apply {
            offsetTo(rect.right - width() + (GAP_TO_DROP + DROP) * pt * t, top)
            inset(0f, (height() - h) / 2)
            if (card != null && card.closing) offsetTo(left, rect.centerY() - height() / 2f)
        }
        val cardBgFade =
            if (card != null && card.closing && card.item.media != null && p.mediaBackground != MEDIA_BG_NONE) {
                mediaFade(card.size.value.coerceAtLeast(0f), closing = true)
            } else {
                0f
            }
        val drawRectInUnion = card == null || (card.closing && other != null && cardBgFade < 0.02f)
        val drawOutline = p.onDark && (card == null || (card.closing && other != null && cardBgFade < 0.02f))
        val mist = if (other != null) seamMist.value.coerceIn(0f, 1f) * fade else 0f
        if (mist > 0.01f) seamClip.rewind()
        // The card brings its own shape along until its fill has dissolved into chip black.
        if (card == null || other != null) union(canvas, RectF(rect).apply { if (other != null) union(oval) }, drawOutline, fade) { c, more, paint ->
            val rec = if (mist > 0.01f && more == 0f) seamClip else null
            rec?.addRoundRect(rect, end, end, Path.Direction.CW)
            if (other != null) {
                if (tie.value > TORN) bridge(c, rect.right - end, end + more, oval.left + h / 2, h / 2 + more, oval.centerY(), h / 2 * min(tie.value, 1f) + more, paint, rec, overlapCaps = drawRectInUnion)
                pill(c, oval, more, paint)
                rec?.addRoundRect(oval, oval.height() / 2f, oval.height() / 2f, Path.Direction.CW)
            }
            if (drawRectInUnion) pill(c, rect, more, paint)
        }
        if (mist > 0.01f && other != null && !seamClip.isEmpty) {
            canvas.save()
            canvas.clipPath(seamClip)
            val junction = lerp(rect.right - end * 0.18f, oval.left + h * 0.12f, t.coerceIn(0f, 1f) * 0.55f)
            drawSeamAurora(canvas, junction, oval.centerY(), h * 1.45f, tintOf(item), mist, towardRight = true)
            canvas.restore()
        }
        val alone = fade * ((t - 0.5f) / 0.4f).coerceIn(0f, 1f)
        if (other != null && alone > 0.01f) (content as IslandContent).drawMinimal(canvas, other, oval, alone)

        val written = ink.value.coerceIn(0f, 1f)
        if (written > 0.01f) {
            shape.rewind()
            shape.addRoundRect(rect, end, end, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(shape)
            blurred(canvas, rect, (1 - written) * 6 * pt) { c -> content.drawCapsule(c, item, p, rect, fade * written) }
            canvas.restore()
        }
        return null
    }

    override fun drawArcs(canvas: Canvas, p: BarPlace, fade: Float) = Unit

    override fun drawSheet(canvas: Canvas, p: BarPlace, sheet: Sheet, fade: Float): Pane? {
        if (p.bottom) return super.drawSheet(canvas, p, sheet, fade)
        val s = sheet.size.value
        // Prevent negative close-spring bounce from shrinking the card below the companion circle.
        val boxS = if (sheet.closing) s.coerceAtLeast(0f) else s
        val from = home(p)
        val full = cardWidth(p)
        val w = lerp(from.width(), full, boxS)
        val h = lerp(from.height(), sheet.tall.value, boxS)
        val x = lerp(from.centerX(), p.screenWidth / 2f, boxS)
        val top = lerp(from.top, sheet.top.value, boxS)
        val box = sheet.box.apply { set(x - w / 2, top, x + w / 2, top + h) }
        val squeeze = 0.01f * sheet.press.value
        box.inset(box.width() * squeeze, box.height() * squeeze)
        val radius = min(lerp(from.height() / 2, corner * pt, boxS.coerceIn(0f, 1f)), box.height() / 2)
        shape.rewind()
        shape.addSmoothRect(box, radius)
        fill.shader = null
        fill.color = chip.withAlpha(fade)
        canvas.drawPath(shape, fill)
        val bgFade =
            if (sheet.item.media != null && p.mediaBackground != MEDIA_BG_NONE) {
                mediaFade(boxS, sheet.closing)
            } else {
                0f
            }
        val hasBridge = sheet.closing && second != null && drop.value > 0.01f
        if (bgFade > 0.01f) {
            canvas.save()
            canvas.clipPath(shape)
            if (p.mediaBackground == MEDIA_BG_DEFAULT) {
                drawMediaGlassGlow(canvas, sheet, box, fade * bgFade)
            } else {
                drawMediaBackground(canvas, sheet, box, fade * bgFade)
            }
            if (hasBridge) {
                // Feather the trailing edge to chip black so a colored card never cuts sharply into the neck.
                val edge = min(box.height() * 1.4f, box.width() * 0.55f)
                shade.shader = LinearGradient(
                    box.right - edge, 0f, box.right, 0f,
                    intArrayOf(chip.withAlpha(0f), chip.withAlpha(0.72f * fade), chip.withAlpha(fade)),
                    floatArrayOf(0f, 0.62f, 1f),
                    Shader.TileMode.CLAMP,
                )
                shade.alpha = 255
                canvas.drawRect(box.right - edge, box.top, box.right, box.bottom, shade)
                shade.shader = null
            }
            canvas.restore()
        }
        // Out of focus and faint at first, in place and sharp a little before the shape is.
        val clear = ((boxS - 0.12f) / 0.8f).coerceIn(0f, 1f)
        if (clear > 0.01f) {
            canvas.save()
            canvas.clipPath(shape)
            blurred(canvas, box, (1 - clear) * 9 * pt, sheet.blurNode) { c ->
                c.translate(box.left, box.top)
                c.scale(box.width() / full, box.width() / full)
                sheet.content.drawCard(c, sheet.item, full, sheet.tall.value, fade * clear)
            }
            canvas.restore()
        }
        if (p.onDark && !(hasBridge && bgFade < 0.02f)) {
            outline(box, radius)
            border.shader = null
            border.color = 0xFF7A7A7A.toInt().withAlpha(0.3f * fade)
            canvas.drawPath(edgeLine, border)
        }
        return null
    }

    // endregion

    private companion object {
        /** In points: an open one, the drop and its distance. */
        const val CARD = 371f
        const val DROP = 46f
        const val GAP_TO_DROP = 7.5f

        /** How much it grows under a finger. */
        const val PRESS = 0.087f

        /** The tie tears before it has worn away. */
        const val TORN = 0.22f

        /** Springs: out of the empty island, open into a card, and back. */
        const val OUT = 0.733f
        const val BOUNCE = 0.5f
        const val FALL = 0.781f
        const val OPEN = 0.55f
        const val BACK = 0.639f
    }
}
