package com.android.systemui.alaicapsule

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * The look of OriginOS 7. The second activity floats beside the capsule as a drop of its own, and
 * whenever something changes the two run together like water. Cards are the capsule itself, grown
 * around the camera.
 */
class OriginBarView(context: Context, host: Host) : BarView(context, host) {

    override fun newContent() = OriginContent(context, dp)
    override val glassy = false
    override val corner = 34f

    /** 0 inside the capsule, 1 afloat beside it. */
    private val drop = Spring(0f, 0.3f, 0.20f).also { springs += it }
    /** Soft aurora mist bridging a closing media card into the black companion drop. */
    private val seamMist = Spring(0f, 0.50f, 0f).also { springs += it }
    private val seamClip = Path()
    private var second: LiveItem? = null
    private var opened: String? = null

    private val both get() = items.size > 1 && !small && place?.bottom == false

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

    override fun cardWidth(p: BarPlace) = if (p.bottom) super.cardWidth(p) else min(p.screenWidth - 22 * dp, 420 * dp)

    /** The camera ends up inside the card, near its top. */
    override fun cardEdge(p: BarPlace) = if (p.bottom) super.cardEdge(p) else max(7 * dp, capsuleY(p) - 16 * dp)

    /** Capsule and drop are centred on the camera together. */
    override fun capsuleX(p: BarPlace) = super.capsuleX(p) + if (both) (2 * RADIUS + GAP_TO_DROP) * dp / 2 else 0f

    override val absorbed get() = if (place?.bottom == true) super.absorbed else 0.02f

    private fun camera(p: BarPlace) = super.capsuleX(p)

    private fun dropRect(p: BarPlace, capsule: RectF): RectF {
        val r = RADIUS * dp
        return around(capsule.left - GAP_TO_DROP * dp - r, capsule.centerY(), 2 * r, 2 * r)
    }

    override fun shapes(p: BarPlace): List<RectF> {
        val capsule = capsuleRect(p)
        return if (both) listOf(capsule, dropRect(p, capsule)) else listOf(capsule)
    }

    override fun itemAt(x: Float): LiveItem? {
        val p = place ?: return shown
        return if (both && x < capsuleRect(p).left - GAP_TO_DROP / 2 * dp) items[1] else shown
    }

    override fun rest() {
        second = items.getOrNull(1) ?: second
        drop.to(if (both && !expanded) 1f else 0f, 0.3f, 0.20f)
        super.rest()
    }

    override fun appear(item: LiveItem) {
        drop.snap(0f)
        seamMist.snap(0f)
        super.appear(item)
        place?.let { if (!it.bottom && !small) centerX.snap(capsuleX(it)) }
    }

    override fun vanish() {
        drop.to(0f, 0.2f, 0f)
        seamMist.to(0f, 0.18f, 0f)
        super.vanish()
        place?.let { if (!it.bottom) centerX.to(camera(it), 0.34f, 0f) }
    }

    /** Everything flows into one small capsule around the camera. */
    private fun gather(p: BarPlace) {
        ink.to(0f, 0.12f)
        drop.to(0f, 0.24f, 0f)
        centerX.to(camera(p), 0.26f, 0f)
        width.to(COMPACT * dp, 0.27f, 0f)
        height.to(content.capsuleHeight(p), 0.24f, 0f)
    }

    /** And out of it again, the drop letting go last. */
    private fun part(p: BarPlace) {
        val item = shown ?: return
        second = items.getOrNull(1)
        centerX.to(capsuleX(p), 0.28f, 0.12f)
        width.to(content.capsuleWidth(item, p) + 4 * dp, 0.22f, 0.14f)
        drop.to(if (both) 1f else 0f, 0.3f, 0.22f)
    }

    override fun change(to: LiveItem) {
        val p = place ?: return
        if (p.bottom || small) return super.change(to)
        coming = to
        seamMist.to(0f, 0.18f, 0f)
        gather(p)
        play(
            0.27f to { shown = coming ?: to; coming = null; part(p) },
            0.31f to { ink.to(1f, 0.17f) },
            0.45f to ::rest,
        )
    }

    override fun expand() {
        val p = place ?: return
        if (p.bottom || items.isEmpty() || expanded) return super.expand()
        opened = autoExpandedId ?: (items.firstOrNull()?.takeIf { it.kind == Kind.PANEL } ?: target ?: shown)?.id
        expanded = true
        leaving = false
        reduced = false
        coming = null
        sheets.clear()
        // It rests for a moment as a small capsule before it grows.
        val wait = if (body.value > 0.5f) 0.29f else 0.02f
        stack().forEach { item -> sheets += Sheet(item).apply { open(wait); size.to(1f, 0.28f, 0.12f) } }
        arrange(snap = true)
        tiny.to(0f, 0.2f)
        hint.to(0f)
        seamMist.to(0f, 0.16f, 0f)
        gather(p)
        play(wait to { body.snap(0f) })
    }

    override fun collapse() {
        val p = place
        if (!expanded || p == null || p.bottom || shown?.kind == Kind.PANEL) return super.collapse()
        expanded = false
        notifyAutoPopupDismissed()
        for (sheet in sheets) if (!sheet.closing) sheet.apply { close(0f); size.to(0f, 0.27f, 0f) }
        drop.snap(0f)
        val aurora = both && shown?.media != null && p.mediaBackground != MEDIA_BG_NONE
        seamMist.snap(0f)
        comeBack(
            0.25f to {
                body.snap(1f)
                ink.snap(0f)
                centerX.snap(camera(p))
                width.snap(COMPACT * dp)
                height.snap(content.capsuleHeight(p))
                if (aurora) seamMist.snap(0.78f)
            },
            0.33f to {
                part(p)
                if (aurora) seamMist.to(0f, 0.48f, 0f)
            },
            0.38f to { ink.to(1f, 0.17f) },
            0.52f to ::rest,
        )
    }

    override fun drawCapsule(canvas: Canvas, p: BarPlace, item: LiveItem, fade: Float): Pane? {
        if (p.bottom || tiny.value > 0.01f) return super.drawCapsule(canvas, p, item, fade)
        around(centerX.value, centerY.value, max(width.value, 1f), max(height.value, 1f), rect)
        val written = fade * ink.value.coerceIn(0f, 1f)
        val haze = (1 - ink.value.coerceIn(0f, 1f)) * 5 * dp
        val t = drop.value
        val other = second.takeIf { t > 0.01f }
        val r = RADIUS * dp
        val end = rect.height() / 2
        val x = lerp(rect.left + r, rect.left - GAP_TO_DROP * dp - r, t)
        val around = RectF(x - r, rect.centerY() - r, x + r, rect.centerY() + r)
        val mist = if (other != null) seamMist.value.coerceIn(0f, 1f) * fade else 0f
        if (mist > 0.01f) seamClip.rewind()
        union(canvas, RectF(rect).apply { if (other != null) union(around) }, p.onDark, fade) { c, more, paint ->
            val rec = if (mist > 0.01f && more == 0f) seamClip else null
            if (other != null) {
                if (t < 0.97f) goo(c, x, r * 0.98f + more, rect.left + end, end + more, rect.centerY(), paint, rec)
                c.drawCircle(x, rect.centerY(), r + more, paint)
                rec?.addCircle(x, rect.centerY(), r, Path.Direction.CW)
            }
            shape.rewind()
            shape.addSmoothRect(RectF(rect).apply { inset(-more, -more) }, end + more)
            c.drawPath(shape, paint)
            rec?.addPath(shape)
        }
        if (mist > 0.01f && other != null && !seamClip.isEmpty) {
            canvas.save()
            canvas.clipPath(seamClip)
            val junction = lerp(rect.left + end * 0.15f, x, t.coerceIn(0f, 1f) * 0.35f)
            drawSeamAurora(canvas, junction, rect.centerY(), rect.height() * 1.4f, tintOf(item), mist, towardRight = false)
            canvas.restore()
        }
        if (other != null) {
            val alpha = written * ((t - 0.45f) / 0.45f).coerceIn(0f, 1f)
            if (alpha > 0.01f) blurred(canvas, around, haze, dropLayer) { c -> (content as OriginContent).drawDrop(c, other, around, alpha) }
        }
        if (written > 0.01f) {
            canvas.save()
            canvas.clipPath(shape)
            blurred(canvas, rect, haze, layer) { c -> content.drawCapsule(c, item, p, rect, written) }
            canvas.restore()
        }
        return null
    }

    override fun drawCardFill(canvas: Canvas, sheet: Sheet, tint: Int, fade: Float) {
        fill.shader = null
        fill.color = chip.withAlpha(fade)
        canvas.drawPath(shape, fill)
    }

    override fun drawLights(canvas: Canvas, sheet: Sheet, strength: Float) {
        val customMediaBg = sheet.item.media != null && (place?.mediaBackground ?: MEDIA_BG_DEFAULT) != MEDIA_BG_DEFAULT
        if (!customMediaBg && place?.glow != false) (sheet.content as OriginContent).aurora(canvas, sheet.item, sheet.box, strength)
    }

    override fun drawSheet(canvas: Canvas, p: BarPlace, sheet: Sheet, fade: Float): Pane? {
        if (p.bottom) return super.drawSheet(canvas, p, sheet, fade)
        if (sheet.wait > 0f && !sheet.closing) return null
        val item = sheet.item
        val size = sheet.size.value
        val full = cardWidth(p)
        val low = content.capsuleHeight(p)
        val w = lerp(COMPACT * dp, full, size)
        val h = lerp(low, sheet.tall.value, size)
        val x = lerp(camera(p), p.screenWidth / 2f, size)
        val top = lerp(centerY.value - low / 2, sheet.top.value, size)
        val box = sheet.box.apply { set(x - w / 2, top, x + w / 2, top + h) }
        val squeeze = 0.012f * sheet.press.value
        box.inset(box.width() * squeeze, box.height() * squeeze)
        val radius = min(lerp(15f, 38f, size.coerceIn(0f, 1f)) * dp, box.height() / 2)
        shape.rewind()
        shape.addSmoothRect(box, radius)
        fill.shader = null
        fill.color = 0xFF000000.toInt().withAlpha(fade)
        canvas.drawPath(shape, fill)
        canvas.save()
        canvas.clipPath(shape)
        val own = sheet.content as OriginContent
        val bgFade = mediaFade(size, sheet.closing, closeStart = 0.14f, closeSpan = 0.54f)
        if (item.media != null && p.mediaBackground != MEDIA_BG_DEFAULT) {
            if (p.mediaBackground != MEDIA_BG_NONE && bgFade > 0.01f) {
                drawMediaBackground(canvas, sheet, box, fade * bgFade)
            }
        } else if (item.media != null && !p.glow) {
            if (bgFade > 0.01f) drawMediaGlassGlow(canvas, sheet, box, fade * bgFade)
        } else {
            drawLights(canvas, sheet, fade * ((size - 0.4f) / 0.6f).coerceIn(0f, 1f))
        }
        val clear = ((size - 0.72f) / 0.24f).coerceIn(0f, 1f)
        if (clear > 0.01f) {
            blurred(canvas, box, (1 - clear) * 10 * dp, sheet.blurNode) { c ->
                c.translate(box.left, box.top)
                c.scale(box.width() / full, box.width() / full)
                own.drawCard(c, item, full, sheet.tall.value, fade * clear)
            }
        }
        canvas.restore()
        if (p.onDark) {
            outline(box, radius)
            border.shader = null
            border.color = 0xFF7A7A7A.toInt().withAlpha(0.3f * fade)
            canvas.drawPath(edgeLine, border)
        }
        return null
    }

    private companion object {
        /** Radius of the drop, its distance from the capsule, and the width of both when gathered, in dp. */
        const val RADIUS = 14.5f
        const val GAP_TO_DROP = 6f
        const val COMPACT = 80f
    }
}
