package com.android.systemui.alaicapsule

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
    override val absorbed get() = if (place?.bottom == true) super.absorbed else 0.02f
    override fun capsuleRadius(p: BarPlace) = if (p.bottom) super.capsuleRadius(p) else lerp(ROUND * u, super.capsuleRadius(p), tiny.value.coerceIn(0f, 1f))

    /** From the capsule that goes to the one that comes. */
    private val divide = Spring(1f, 0.34f, 0.10f, epsilon = 0.002f).also { springs += it }
    private var gone: LiveItem? = null
    /** 1 when the new capsule comes in from the right, -1 from the left. */
    private var side = 1f
    private var flung = 0f
    private var opened: String? = null
    private var openFromEmpty = false

    /** Always the same row, so that every activity keeps its side. */
    private fun row() = items.sortedByDescending { it.kind.rank }

    override fun onPopupFocus(id: String?) {
        opened = id
    }

    /** At the bottom, as on the lock screen, there is room for all of them. */
    override fun stack(): List<LiveItem> {
        autoExpandedId?.let { id ->
            items.firstOrNull { it.id == id }?.let { return listOf(it) }
        }
        return if (place?.bottom == true) super.stack() else listOfNotNull(items.firstOrNull { it.id == opened } ?: shown)
    }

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
        val toIdx = row.indexOfFirst { it.id == to.id }.coerceAtLeast(0)
        val fromIdx = row.indexOfFirst { it.id == shown?.id }.coerceAtLeast(0)
        side = if (flung != 0f) flung else sign((toIdx - fromIdx).toFloat()).takeIf { it != 0f } ?: 1f
        flung = 0f
        gone = shown
        shown = to
        coming = null
        ink.to(1f)
        // First the sliver swells and pushes, then it sweeps across.
        divide.snap(0f)
        divide.to(0.1f, 0.13f, 0f)
        width.to(content.capsuleWidth(to, p), 0.40f, 0.14f)
        play(0.09f to { divide.to(1f, 0.34f, 0.10f) }, 0.52f to { gone = null; rest() })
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
            val innerR = (radius - half).coerceAtLeast(0f)
            canvas.drawRoundRect(at.left + half, at.top + half, at.right - half, at.bottom - half, innerR, innerR, border)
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
        openFromEmpty = body.value < 0.5f
        expanded = true
        leaving = false
        reduced = false
        gone = null
        divide.finish()
        opened = autoExpandedId ?: (items.firstOrNull()?.takeIf { it.kind == Kind.PANEL } ?: shown)?.id
        // Mid-close re-open turns the same card round without a blank frame.
        val again = sheets.firstOrNull { it.closing && it.item.id == opened }
        sheets.retainAll { it === again }
        if (again != null) {
            again.closing = false
            again.wait = 0f
            again.solid.to(1f, 0.14f, 0f)
            again.size.to(1f, 0.34f, 0.12f)
        } else {
            stack().forEach { item ->
                sheets += Sheet(item).apply {
                    wait = 0f
                    closing = false
                    solid.snap(1f)
                    size.snap(0f)
                    size.to(1f, 0.34f, 0.12f)
                }
            }
        }
        arrange(snap = again == null)
        // Swap straight into the card sheet (whose start frame matches the capsule) with zero blank gap.
        script.clear()
        body.snap(0f)
        ink.snap(0f)
        hint.snap(0f)
        publish()
        invalidate()
    }

    override fun collapse() {
        val p = place
        if (!expanded || p == null || p.bottom || shown?.kind == Kind.PANEL) return super.collapse()
        expanded = false
        notifyAutoPopupDismissed()
        dropRest()
        for (sheet in sheets) if (!sheet.closing) sheet.apply { close(0f); size.to(0f, 0.26f, 0f) }
        hint.snap(0f)
        comeBack(
            0.21f to {
                // Hand back at the exact capsule position and size for a seamless close.
                body.snap(1f)
                ink.snap(0f)
                centerX.snap(capsuleX(p))
                centerY.snap(capsuleY(p))
                shown?.let { width.snap(content.capsuleWidth(it, p)) }
                height.snap(content.capsuleHeight(p))
                ink.to(1f, 0.14f)
            },
            0.38f to ::rest,
        )
    }

    /** The card in front follows the finger, the further the less. */
    override fun cardDragged(sheet: Sheet, dy: Float) {
        if (place?.bottom != false || items.size < 2 || autoExpandedId != null) return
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
        if (p.bottom || row.size < 2 || autoExpandedId != null) return super.cardFlung(towardEdge)
        if (abs(towardEdge) < 24 * dp) return
        val old = sheets.firstOrNull { !it.closing } ?: return
        val at = row.indexOfFirst { it.id == old.item.id }.coerceAtLeast(0)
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
        items.firstOrNull()?.let { host.swipe(it, next, forward = true) }
        repeat(row.size) { val head = items.firstOrNull() ?: return@repeat; if (head.id != next.id) host.swipe(head, next, forward = true) }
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
        if (size < 0.01f && !sheet.closing) {
            if (sheet.wait > 0f) return null
        } else if (size < 0.01f) {
            return null
        }
        val item = sheet.item
        val solid = sheet.solid.value.coerceIn(0f, 1f) * fade
        // The card behind is a little smaller, like the next one in a deck.
        val zoom = if (sheet.away != 0f) lerp(1f, 0.93f, (sheet.age / 0.5f).coerceIn(0f, 1f)) else if (sheet.arriving) 1 - 0.07f * min(1f, abs(sheet.shift.value) / (21 * u)) else 1f
        val full = cardWidth(p)
        val capH = content.capsuleHeight(p)
        val capW = if (openFromEmpty && !sheet.closing) hole(p) else content.capsuleWidth(shown ?: item, p)
        val fromH = if (openFromEmpty && !sheet.closing) hole(p) else capH
        val fromX = capsuleX(p)
        val fromY = capsuleY(p) - fromH / 2f
        val w = max(1f, lerp(capW, full, size) * zoom)
        val h = max(1f, lerp(fromH, sheet.tall.value, size) * zoom)
        val top = lerp(fromY, sheet.top.value, size) + sheet.shift.value
        val x = lerp(fromX, p.screenWidth / 2f, size)
        val box = sheet.box.apply { set(x - w / 2, top, x + w / 2, top + h) }
        val squeeze = 0.012f * sheet.press.value
        box.inset(box.width() * squeeze, box.height() * squeeze)
        val t = size.coerceIn(0f, 1f)
        val radius = min(lerp(if (openFromEmpty && !sheet.closing) fromH / 2f else ROUND * u, 35f * u, t), max(box.height(), 0f) / 2f)
        val one = sheet.content as OneContent
        // Morph directly with no per-frame RenderNode/RenderEffect blur pass for smooth 120Hz frames.
        shape.rewind()
        shape.addRoundRect(box, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(shape)
        if (!drawMediaBackground(canvas, sheet, box, solid)) one.background(canvas, item, box, solid)
        // Starts in the exact colour of the capsule and dissolves smoothly into the card.
        val veil = 1 - ((t - 0.12f) / 0.38f).coerceIn(0f, 1f)
        if (veil > 0.01f) canvas.drawColor(chip.withAlpha(veil * solid))
        val clear = ((t - 0.28f) / 0.42f).coerceIn(0f, 1f)
        if (clear > 0.01f) {
            val k = (box.width() / full).coerceAtLeast(0.01f)
            canvas.translate(box.left, box.top)
            canvas.scale(k, k)
            one.drawCard(canvas, item, full, sheet.tall.value, solid * clear)
        }
        canvas.restore()
        return null
    }

    private companion object {
        /** Radius of the ends of the capsule. */
        const val ROUND = 12.5f
    }
}
