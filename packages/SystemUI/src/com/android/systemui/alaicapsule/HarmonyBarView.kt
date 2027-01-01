package com.android.systemui.alaicapsule

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * The look of HarmonyOS. The right end of the capsule is centred on the camera and the second
 * activity hangs beside it as a drop. Everything withdraws into the camera, the cards drip out of
 * it, and on their way back they melt into one black mass with it. Measured on film of a Pura 80.
 */
class HarmonyBarView(context: Context, host: Host) : BarView(context, host) {

    /** 0 on the camera, 1 afloat beside the capsule; and the picture on the drop, which comes last. */
    private val drop = Spring(0f, 0.24f, 0.18f).also { springs += it }
    private val picture = Spring(0f, 0.3f, 0f).also { springs += it }
    /** Soft aurora mist bridging a closing media card into the black companion drop. */
    private val seamMist = Spring(0f, 0.50f, 0f).also { springs += it }
    private val seamClip = Path()
    private var second: LiveItem? = null

    /** 0 while the text stands at the far end of the capsule, 1 beside the symbol. */
    private val slot = Spring(0f, 0.3f, 0f).also { springs += it }

    private val both get() = items.size > 1 && !small && place?.bottom == false

    override fun newContent() = HarmonyContent(context, u, both = { both }, apart = { slot.value })
    override val rimmed get() = false
    override val corner = 17.5f
    override val gap get() = 8 * u
    override val absorbed get() = if (place?.bottom == true) super.absorbed else 0.05f

    override fun cardWidth(p: BarPlace) = min(p.screenWidth - 28 * u, 420 * dp)

    override fun cardEdge(p: BarPlace) = if (p.bottom) super.cardEdge(p) else max(p.statusBottom.toFloat() - 4 * u, capsuleY(p) + 22.6f * u)

    // region Places

    private fun camera(p: BarPlace) = super.capsuleX(p)

    override fun capsuleX(p: BarPlace): Float {
        val item = coming ?: shown ?: items.firstOrNull()
        if (!both || item == null) return camera(p)
        return camera(p) + (content.capsuleHeight(p) - content.capsuleWidth(item, p)) / 2
    }

    private fun dropRect(p: BarPlace): RectF {
        val h = content.capsuleHeight(p)
        return around(camera(p) + h + GAP_TO_DROP * u, capsuleY(p), h, h)
    }

    override fun shapes(p: BarPlace) = if (both) listOf(capsuleRect(p), dropRect(p)) else listOf(capsuleRect(p))

    override fun itemAt(x: Float): LiveItem? {
        val p = place ?: return shown
        return if (both && x > dropRect(p).left - GAP_TO_DROP / 2 * u) items[1] else shown
    }

    // endregion
    // region Movements

    override fun rest() {
        second = items.getOrNull(1) ?: second
        val afloat = if (both && !expanded) 1f else 0f
        drop.to(afloat, 0.3f, 0.18f)
        picture.to(afloat)
        super.rest()
        val p = place ?: return
        val item = shown
        if (item == null || items.isEmpty() || expanded || small || p.bottom) return
        // Together, so that the right end does not leave the camera on the way.
        centerX.to(capsuleX(p), 0.36f, 0.12f)
        width.to(content.capsuleWidth(item, p), 0.36f, 0.14f)
        publish()
    }

    /** A pill on the camera first, whatever it is going to be. */
    override fun appear(item: LiveItem) {
        drop.snap(0f)
        picture.snap(0f)
        seamMist.snap(0f)
        super.appear(item)
        val p = place ?: return
        if (p.bottom || small) return
        centerX.snap(camera(p))
        width.to(50 * u, 0.2f, 0f)
        play(
            0.12f to { part(p) },
            0.2f to { ink.to(1f, 0.17f) },
            0.36f to { picture.to(if (both) 1f else 0f) },
            0.52f to ::rest,
        )
    }

    override fun vanish() {
        drop.to(0f, 0.16f, 0f)
        picture.to(0f, 0.1f)
        seamMist.to(0f, 0.18f, 0f)
        super.vanish()
        place?.let { if (!it.bottom) centerX.to(camera(it), 0.2f, 0f) }
    }

    /** Everything flows into a small pill on the camera. */
    private fun gather(p: BarPlace) {
        ink.to(0f, 0.12f)
        picture.to(0f, 0.12f)
        drop.to(0f, 0.2f, 0f)
        centerX.to(camera(p), 0.2f, 0f)
        width.to(58 * u, 0.2f, 0f)
        height.to(SWOLLEN * u, 0.24f, 0f)
    }

    /** And out of it to both sides, the drop letting go last. */
    private fun part(p: BarPlace) {
        val item = shown ?: return
        second = items.getOrNull(1)
        centerX.to(capsuleX(p), 0.28f, 0.12f)
        width.to(content.capsuleWidth(item, p), 0.28f, 0.14f)
        height.to(content.capsuleHeight(p), 0.24f, 0.10f)
        drop.to(if (both) 1f else 0f, 0.28f, 0.20f)
    }

    override fun change(to: LiveItem) {
        val p = place ?: return
        if (p.bottom || small) return super.change(to)
        coming = to
        seamMist.to(0f, 0.18f, 0f)
        gather(p)
        play(
            0.2f to { shown = coming ?: to; coming = null; part(p) },
            0.26f to { ink.to(1f, 0.17f) },
            0.42f to { picture.to(if (both) 1f else 0f) },
            0.56f to ::rest,
        )
    }

    override fun expand() {
        val p = place ?: return
        if (p.bottom || items.isEmpty() || expanded) return super.expand()
        expanded = true
        leaving = false
        reduced = false
        coming?.let { shown = it }
        coming = null
        sheets.clear()
        val wait = if (body.value > 0.5f) 0.365f else 0.02f
        // The lower a card belongs, the faster it falls.
        stack().forEachIndexed { i, item -> sheets += Sheet(item).apply { open(wait); size.to(1f, 0.36f - 0.035f * i, 0.12f) } }
        arrange(snap = true)
        tiny.to(0f, 0.2f)
        hint.to(0f)
        ink.to(0f, 0.12f)
        seamMist.to(0f, 0.16f, 0f)
        // It gathers at once, lingers as a pill and only then closes around the camera.
        play(
            0.03f to { gather(p); width.to(62 * u, 0.2f, 0f) },
            0.18f to { width.to(48 * u, 0.26f, 0f) },
            0.28f to { width.to(SWOLLEN * u, 0.13f, 0f) },
            wait to { width.to(hole(p), 0.34f, 0f); height.to(hole(p), 0.34f, 0f) },
            wait + 0.26f to { body.to(0f, 0.08f) },
        )
    }

    override fun collapse() {
        val p = place
        if (!expanded || p == null || p.bottom || shown?.kind == Kind.PANEL) return super.collapse()
        expanded = false
        notifyAutoPopupDismissed()
        sheets.filter { !it.closing }.forEachIndexed { i, sheet -> sheet.close(0f); sheet.size.to(0f, 0.33f + 0.03f * i, 0f) }
        drop.snap(0f)
        picture.snap(0f)
        val aurora = both && shown?.media != null && p.mediaBackground != MEDIA_BG_NONE
        seamMist.snap(0f)
        comeBack(
            0.24f to {
                body.snap(1f)
                ink.snap(0f)
                centerX.snap(camera(p))
                width.snap(SWOLLEN * u)
                height.snap(SWOLLEN * u)
                width.to(52 * u, 0.2f, 0f)
                if (aurora) seamMist.snap(0.78f)
            },
            0.36f to {
                part(p)
                if (aurora) seamMist.to(0f, 0.48f, 0f)
            },
            0.44f to { ink.to(1f, 0.17f) },
            0.6f to { picture.to(if (both) 1f else 0f) },
            0.78f to ::rest,
        )
    }

    // endregion
    // region Drawing

    /** Where a card is now. All of them grow out of one point right below the camera. */
    private fun frame(p: BarPlace, sheet: Sheet): RectF {
        val s = sheet.size.value
        val from = centerY.value + 7 * u
        // Going back they sink into the camera itself.
        val rise = if (sheet.closing) 11 * u * (1 - s / 0.5f).coerceIn(0f, 1f) else 0f
        val w = cardWidth(p) * s
        val x = lerp(camera(p), p.screenWidth / 2f, s.coerceIn(0f, 1f))
        val top = from + (sheet.top.value - from) * s - rise
        return sheet.box.apply { set(x - w / 2, top, x + w / 2, top + sheet.tall.value * s) }
    }

    private fun roundness(box: RectF, s: Float) = min(lerp(32f, corner, ((s - 0.45f) / 0.5f).coerceIn(0f, 1f)) * u, box.height() / 2)

    /** While they are small, camera and cards are one mass. */
    override fun drawBehind(canvas: Canvas, p: BarPlace, fade: Float) {
        if (p.bottom || fade < 0.99f) return
        val young = sheets.filter { (it.wait <= 0f || it.closing) && it.size.value in 0.02f..SOLID }
        if (young.isEmpty()) return
        val back = young.any { it.closing }
        val area = RectF()
        val r = max(hole(p), if (body.value > 0.5f) height.value else 0f) / 2
        val x = camera(p)
        area.set(x - r, centerY.value - r, x + r, centerY.value + r)
        young.forEach { area.union(frame(p, it)) }
        fill.shader = null
        fill.color = chip
        melt(canvas, area, (if (back) 7 else 4) * u) { c ->
            c.drawCircle(x, centerY.value, r, fill)
            for (sheet in young) {
                val round = roundness(sheet.box, sheet.size.value)
                c.drawRoundRect(sheet.box, round, round, fill)
            }
        }
    }

    override fun drawCapsule(canvas: Canvas, p: BarPlace, item: LiveItem, fade: Float): Pane? {
        if (p.bottom || tiny.value > 0.01f) return super.drawCapsule(canvas, p, item, fade)
        around(centerX.value, centerY.value, max(width.value, 1f), max(height.value, 1f), rect)
        val written = fade * ink.value.coerceIn(0f, 1f)
        val t = drop.value.coerceIn(0f, 1f)
        val end = rect.height() / 2
        val other = second.takeIf { t > 0.01f }
        val r = lerp(end, content.capsuleHeight(p) / 2, t)
        val x = lerp(rect.right - end, camera(p) + content.capsuleHeight(p) + GAP_TO_DROP * u, t)
        val area = RectF(rect).apply { if (other != null) union(x - r, rect.centerY() - r, x + r, rect.centerY() + r) }
        val mist = if (other != null) seamMist.value.coerceIn(0f, 1f) * fade else 0f
        if (mist > 0.01f) seamClip.rewind()
        union(canvas, area, p.onDark, fade) { c, more, paint ->
            val rec = if (mist > 0.01f && more == 0f) seamClip else null
            if (other != null) {
                if (t < 0.992f) goo(c, rect.right - end, end + more, x, r + more, rect.centerY(), paint, rec)
                c.drawCircle(x, rect.centerY(), r + more, paint)
                rec?.addCircle(x, rect.centerY(), r, Path.Direction.CW)
            }
            c.drawRoundRect(rect.left - more, rect.top - more, rect.right + more, rect.bottom + more, end + more, end + more, paint)
            rec?.addRoundRect(rect, end, end, Path.Direction.CW)
        }
        if (mist > 0.01f && other != null && !seamClip.isEmpty) {
            canvas.save()
            canvas.clipPath(seamClip)
            val junction = lerp(rect.right - end * 0.15f, x, t * 0.35f)
            drawSeamAurora(canvas, junction, rect.centerY(), content.capsuleHeight(p) * 1.4f, tintOf(item), mist, towardRight = true)
            canvas.restore()
        }
        val alpha = fade * picture.value.coerceIn(0f, 1f) * ((t - 0.7f) / 0.25f).coerceIn(0f, 1f)
        if (other != null && alpha > 0.01f) (content as HarmonyContent).drawDrop(canvas, other, x, rect.centerY(), r, alpha)

        // Out of sight the text moves at once to where it belongs.
        val beside = if (both) 1f else 0f
        if (written < 0.05f) slot.snap(beside) else if (slot.target != beside) slot.to(beside, 0.3f, 0f)
        if (written > 0.01f) {
            shape.rewind()
            shape.addRoundRect(rect, end, end, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(shape)
            content.drawCapsule(canvas, item, p, rect, written)
            canvas.restore()
        }
        return null
    }

    override fun drawArcs(canvas: Canvas, p: BarPlace, fade: Float) {
        if (p.bottom) super.drawArcs(canvas, p, fade)
    }

    /** Smoked glass over the blurred wallpaper; darker where there is no blur. */
    private fun material(grown: Float) = lerp(1f, lerp(0.93f, 0.7f, glass.value.coerceIn(0f, 1f)), grown)

    override fun drawCardFill(canvas: Canvas, sheet: Sheet, tint: Int, fade: Float) {
        fill.shader = null
        fill.color = GLASS.withAlpha(material(1f) * fade)
        canvas.drawPath(shape, fill)
    }

    override fun drawLights(canvas: Canvas, sheet: Sheet, strength: Float) = Unit

    override fun drawSheet(canvas: Canvas, p: BarPlace, sheet: Sheet, fade: Float): Pane? {
        if (p.bottom) return super.drawSheet(canvas, p, sheet, fade)
        val s = sheet.size.value
        if ((sheet.wait > 0f && !sheet.closing) || s < 0.02f) return null
        val box = frame(p, sheet)
        val squeeze = 0.012f * sheet.press.value
        box.inset(box.width() * squeeze, box.height() * squeeze)
        val round = roundness(box, s)
        shape.rewind()
        shape.addSmoothRect(box, round)
        fill.shader = null
        fill.color = GLASS.withAlpha(material(((s - 0.5f) / 0.45f).coerceIn(0f, 1f)) * fade)
        val customMediaBg = sheet.item.media != null && p.mediaBackground != MEDIA_BG_DEFAULT
        // The mass underneath is this card as long as it is small; fade media fills into it before SOLID.
        if (s > SOLID || fade < 0.99f) {
            canvas.drawPath(shape, fill)
            if (sheet.item.media != null && p.mediaBackground != MEDIA_BG_NONE) {
                val bgFade = mediaFade(s, sheet.closing, closeStart = SOLID, closeSpan = 0.30f)
                if (bgFade > 0.01f) {
                    canvas.save()
                    canvas.clipPath(shape)
                    if (customMediaBg) {
                        drawMediaBackground(canvas, sheet, box, fade * bgFade)
                    } else {
                        drawMediaGlassGlow(canvas, sheet, box, fade * bgFade)
                    }
                    canvas.restore()
                }
            }
        }
        val clear = ((s - 0.22f) / 0.55f).coerceIn(0f, 1f)
        if (clear > 0.01f) {
            canvas.save()
            canvas.clipPath(shape)
            canvas.translate(box.left, box.top)
            val k = box.width() / cardWidth(p)
            canvas.scale(k, k)
            sheet.content.drawCard(canvas, sheet.item, cardWidth(p), sheet.tall.value, fade * clear)
            canvas.restore()
        }
        return if (!customMediaBg && expanded && !sheet.closing && s > 0.985f && fade > 0.98f) Pane(RectF(box), round) else null
    }

    // endregion

    private companion object {
        /** Between capsule and drop, and how thick the pill is while everything is inside it. */
        const val GAP_TO_DROP = 4.5f
        const val SWOLLEN = 31.5f

        /** Up to this size a card is black and part of the mass. */
        const val SOLID = 0.5f
        val GLASS = 0xFF0B0B0D.toInt()
    }
}
