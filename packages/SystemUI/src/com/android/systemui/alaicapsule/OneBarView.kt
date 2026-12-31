package com.dynamicbar.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin

/**
 * The look of One UI 9.5. The neighbour of an activity stays in sight as a sliver, and swiping
 * pushes one capsule in as the other goes out. One card opens at a time; the others are reached by
 * swiping it up or down, like the cards of a deck.
 */
class OneBarView(context: Context, host: Host) : BarView(context, host) {

    override fun newContent() = OneContent(context, u) { place?.cards ?: 0 }
    override val chip get() = if (place?.grey == true) 0xFF494A4E.toInt() else 0xFF000000.toInt()
    override val glassy = false
    override val corner = 35f
    override val absorbed get() = if (place?.bottom == true) super.absorbed else 0.03f
    override fun capsuleRadius(p: BarPlace) = if (p.bottom) super.capsuleRadius(p) else lerp(ROUND * u, super.capsuleRadius(p), tiny.value.coerceIn(0f, 1f))

    /** From the capsule that goes to the one that comes. */
    private val divide = Spring(1f, 0.34f, 0f, epsilon = 0.002f).also { springs += it }
    private var gone: LiveItem? = null
    /** 1 when the new capsule comes in from the right, -1 from the left. */
    private var side = 1f
    private var flung = 0f
    private var opened: String? = null

    /** Always the same row, so that every activity keeps its side. */
    private fun row() = items.sortedByDescending { it.kind.rank }

    /** At the bottom, as on the lock screen, there is room for all of them. */
    override fun stack() = if (place?.bottom == true) super.stack() else listOfNotNull(items.firstOrNull { it.id == opened } ?: shown)

    override fun cardWidth(p: BarPlace) = min(p.screenWidth - 25 * u, 420 * dp)

    override fun cardEdge(p: BarPlace) = if (p.bottom) super.cardEdge(p) else max(p.statusBottom.toFloat(), capsuleY(p) + 25 * u)

    override fun swipe(forward: Boolean) {
        flung = if (forward) 1f else -1f
        super.swipe(forward)
    }

    override fun change(to: LiveItem) {
        val p = place ?: return
        if (p.bottom || small) return super.change(to)
        val row = row()
        side = if (flung != 0f) flung else sign((row.indexOfFirst { it.id == to.id } - row.indexOfFirst { it.id == shown?.id }).toFloat()).takeIf { it != 0f } ?: 1f
        flung = 0f
        gone = shown
        shown = to
        coming = null
        ink.to(1f)
        // First the sliver swells and pushes, then it sweeps across.
        divide.snap(0f)
        divide.to(0.1f, 0.13f, 0f)
        width.to(content.capsuleWidth(to, p), 0.42f, 0f)
        play(0.09f to { divide.to(1f, 0.34f, 0f) }, 0.52f to { gone = null; rest() })
    }

    override fun drawCapsule(canvas: Canvas, p: BarPlace, item: LiveItem, fade: Float): Pane? {
        if (p.bottom || tiny.value > 0.01f) return super.drawCapsule(canvas, p, item, fade)
        around(centerX.value, centerY.value, max(width.value, 1f), max(height.value, 1f), rect)
        val t = divide.value.coerceIn(0f, 1f)
        val old = gone
        val sliver = 2.9f * u
        val gap = 2.4f * u
        if (old == null || t >= 1f) {
            piece(canvas, p, rect, fade) { c, box -> content.drawCapsule(c, item, p, box, fade * ink.value.coerceIn(0f, 1f)) }
            // Who comes before stands on the left, who comes after on the right.
            val at = row().indexOfFirst { it.id == item.id }
            val seen = hint.value.coerceIn(0f, 1f) * fade
            if (seen > 0.01f && !small) {
                if (at > 0) edgeOf(canvas, p, rect.left - gap - sliver, rect.left - gap, -1f, seen)
                if (at < items.size - 1) edgeOf(canvas, p, rect.right + gap, rect.right + gap + sliver, 1f, seen)
            }
            return null
        }
        // The two share the place of one and the line between them runs across it.
        val full = RectF(rect)
        // On its way the line between them is wider.
        val apart = gap + 5 * u * sin(PI.toFloat() * t)
        val out = RectF(full)
        val into = RectF(full)
        if (side > 0) {
            out.left = lerp(full.left, full.left - gap - sliver, t)
            out.right = lerp(full.right, full.left - gap, t) - apart + gap
            into.left = lerp(full.right + gap, full.left, t)
            into.right = lerp(full.right + gap + sliver, full.right, t)
        } else {
            out.left = lerp(full.left, full.right + gap, t)
            out.right = lerp(full.right, full.right + gap + sliver, t)
            into.left = lerp(full.left - gap - sliver, full.left, t)
            into.right = lerp(full.left - gap, full.right, t) - apart + gap
        }
        // What stands at an end of a capsule goes where that end goes.
        piece(canvas, p, out, fade) { c, box -> content.drawCapsule(c, old, p, box, fade * (1 - t * 4.2f).coerceIn(0f, 1f)) }
        piece(canvas, p, into, fade) { c, box -> content.drawCapsule(c, item, p, box, fade * ((t - 0.7f) / 0.22f).coerceIn(0f, 1f)) }
        return null
    }

    /** A capsule, or as much of it as there is room for: the narrower it gets, the lower it is. */
    private fun piece(canvas: Canvas, p: BarPlace, box: RectF, fade: Float, write: (Canvas, RectF) -> Unit) {
        if (box.width() < 6 * u) return edgeOf(canvas, p, box.left, box.right, if (box.centerX() < centerX.value) -1f else 1f, fade)
        val h = lerp(19 * u, rect.height(), ((box.width() - 6 * u) / (22 * u)).coerceIn(0f, 1f))
        val at = RectF(box.left, box.centerY() - h / 2, box.right, box.centerY() + h / 2)
        val radius = min(ROUND * u, at.width() / 2)
        shape.rewind()
        shape.addRoundRect(at, radius, radius, Path.Direction.CW)
        fill.shader = null
        fill.color = chip.withAlpha(fade)
        canvas.drawPath(shape, fill)
        if (p.onDark) {
            val half = border.strokeWidth / 2
            border.shader = null
            border.color = 0xFF7A7A7A.toInt().withAlpha(0.4f * fade)
            canvas.drawRoundRect(at.left + half, at.top + half, at.right - half, at.bottom - half, radius - half, radius - half, border)
        }
        canvas.save()
        canvas.clipPath(shape)
        write(canvas, at)
        canvas.restore()
    }

    /** All that is seen of a neighbour: a slim, nearly straight line. */
    private fun edgeOf(canvas: Canvas, p: BarPlace, left: Float, right: Float, side: Float, alpha: Float) {
        val r = 36 * u
        val cy = centerY.value
        val cx = (left + right) / 2 - side * r
        val from = (if (side < 0) 180f else 0f) - 13
        fun stroke(wide: Float, color: Int) {
            arc.strokeWidth = wide
            arc.color = color
            canvas.drawArc(cx - r, cy - r, cx + r, cy + r, from, 26f, false, arc)
        }
        val wide = (right - left).coerceIn(2.9f * u, 6 * u)
        if (p.onDark) stroke(wide + 1.2f * dp, 0xFF7A7A7A.toInt().withAlpha(0.4f * alpha))
        stroke(wide, chip.withAlpha(alpha))
    }

    /** On its way to a ring the capsule has no neighbours. */
    override fun drawArcs(canvas: Canvas, p: BarPlace, fade: Float) {
        if (p.bottom) super.drawArcs(canvas, p, fade)
    }

    override fun expand() {
        val p = place ?: return
        if (p.bottom || items.isEmpty() || expanded) return super.expand()
        expanded = true
        reduced = false
        gone = null
        divide.finish()
        opened = (if (items.first().kind == Kind.PANEL) items.first() else shown)?.id
        sheets.clear()
        // First a bar as wide as the capsule falls out of it, then that grows into the card.
        stack().forEach { item -> sheets += Sheet(item).apply { open(0.102f); size.snap(0.02f); size.to(1f, 0.178f, 0f) } }
        arrange(snap = true)
        ink.to(0f, 0.08f)
        play(0.03f to { body.to(0f, 0.05f) })
    }

    override fun collapse() {
        val p = place
        if (!expanded || p == null || p.bottom || shown?.kind == Kind.PANEL) return super.collapse()
        expanded = false
        dropRest()
        for (sheet in sheets) if (!sheet.closing) sheet.apply { close(0f); size.to(0f, 0.15f, 0f) }
        hint.snap(0f)
        comeBack(
            0.125f to {
                // The bar that is left rises into the place of the capsule.
                body.snap(1f)
                ink.snap(0f)
                shown?.let { width.snap(content.capsuleWidth(it, p)) }
                centerY.snap(capsuleY(p) + 13 * u)
                centerY.to(capsuleY(p), 0.17f, 0f)
                height.snap(20 * u)
                height.to(content.capsuleHeight(p), 0.13f, 0f)
                ink.to(1f, 0.14f)
            },
            0.5f to ::rest,
        )
    }

    /** The card in front follows the finger, the further the less. */
    override fun cardDragged(sheet: Sheet, dy: Float) {
        if (place?.bottom != false || items.size < 2) return
        val pull = 40 * u
        sheet.arriving = false
        sheet.shift.snap(sign(dy) * pull * (1 - 1 / (1 + abs(dy) / (2 * pull))))
    }

    /** Cards still sliding away do not outlast what comes next. */
    private fun dropRest() = sheets.forEach { if (it.away != 0f) it.solid.to(0f, 0.08f, 0f).also { _ -> it.age = 0f } }

    override fun release() {
        sheet?.takeIf { it.away == 0f && it.shift.target == it.shift.value }?.shift?.to(0f, 0.3f, 0f)
        super.release()
    }

    /** The card in front slides away and back under the next one. */
    override fun cardFlung(towardEdge: Float) {
        val p = place ?: return
        val row = row()
        if (p.bottom || row.size < 2) return super.cardFlung(towardEdge)
        if (abs(towardEdge) < 24 * dp) return
        val old = sheets.firstOrNull { !it.closing } ?: return
        val at = row.indexOfFirst { it.id == old.item.id }
        val next = row[(at + (if (towardEdge < 0) -1 else 1) + row.size) % row.size]
        val down = -sign(towardEdge)
        dropRest()
        if (ValueAnimator.areAnimatorsEnabled()) old.putAway(down) else sheets.remove(old)
        opened = next.id
        Sheet(next).let { sheet ->
            sheet.size.snap(1f)
            sheet.drop.snap(1f)
            sheet.solid.snap(0f)
            sheet.solid.to(1f, 0.07f, 0f)
            sheet.arriving = true
            sheet.shift.snap(down * 21 * u)
            sheet.shift.to(0f, 0.54f, 0f)
            sheets.add(0, sheet)
        }
        arrange()
        // The capsule goes along, so that it shows this one when the card closes.
        host.swipe(items.first(), next, forward = true)
        repeat(row.size) { if (items.first().id != next.id) host.swipe(items.first(), next, forward = true) }
        shown = items.firstOrNull { it.id == next.id } ?: shown
        buzz(HapticFeedbackConstants.CONTEXT_CLICK)
        invalidate()
    }

    override fun drawCardFill(canvas: Canvas, sheet: Sheet, tint: Int, fade: Float) {
        canvas.save()
        canvas.clipPath(shape)
        (sheet.content as OneContent).background(canvas, sheet.item, sheet.box, fade)
        canvas.restore()
    }

    override fun drawLights(canvas: Canvas, sheet: Sheet, strength: Float) = Unit

    override fun vanish() {
        gone = null
        dropRest()
        super.vanish()
    }

    override fun drawSheet(canvas: Canvas, p: BarPlace, sheet: Sheet, fade: Float): Pane? {
        if (p.bottom) return super.drawSheet(canvas, p, sheet, fade)
        val size = sheet.size.value
        if (size < 0.01f) return null
        val item = sheet.item
        // Nothing until the capsule has made room.
        if (sheet.wait > 0.067f && !sheet.closing) return null
        val solid = sheet.solid.value.coerceIn(0f, 1f) * fade
        // The card behind is a little smaller, like the next one in a deck.
        val zoom = if (sheet.away != 0f) lerp(1f, 0.93f, (sheet.age / 0.5f).coerceIn(0f, 1f)) else if (sheet.arriving) 1 - 0.07f * min(1f, abs(sheet.shift.value) / (21 * u)) else 1f
        val full = cardWidth(p)
        val w = lerp(content.capsuleWidth(shown ?: item, p), full, size) * zoom
        val h = lerp(18 * u, sheet.tall.value, size) * zoom
        val top = lerp(centerY.value + 14 * u, sheet.top.value, size) + sheet.shift.value
        val x = lerp(centerX.value, p.screenWidth / 2f, size)
        val box = sheet.box.apply { set(x - w / 2, top, x + w / 2, top + h) }
        val squeeze = 0.012f * sheet.press.value
        box.inset(box.width() * squeeze, box.height() * squeeze)
        val radius = min(lerp(9f, 35f, size.coerceIn(0f, 1f)) * u, box.height() / 2)
        val one = sheet.content as OneContent
        hazy(canvas, box, (1 - size) * 1.5f * u) { c ->
            shape.rewind()
            shape.addRoundRect(box, radius, radius, Path.Direction.CW)
            c.save()
            c.clipPath(shape)
            one.background(c, item, box, solid)
            // As a bar it still has the colour of the capsule.
            val veil = 1 - ((size - 0.3f) / 0.4f).coerceIn(0f, 1f)
            if (veil > 0.01f) c.drawColor(chip.withAlpha(veil * solid))
            val clear = ((size - 0.5f) / 0.35f).coerceIn(0f, 1f)
            if (clear > 0.01f) {
                // The card uncovers what is on it, which already has its size.
                c.translate(box.left, box.top)
                c.scale(zoom, zoom)
                one.drawCard(c, item, full, sheet.tall.value, solid * clear)
            }
            c.restore()
        }
        return null
    }

    private companion object {
        /** Radius of the ends of the capsule. */
        const val ROUND = 12.5f
    }
}
