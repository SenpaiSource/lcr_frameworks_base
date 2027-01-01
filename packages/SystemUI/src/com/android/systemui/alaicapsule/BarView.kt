package com.android.systemui.alaicapsule

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Point
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin

/** Where the bar lives, in screen pixels. */
data class BarPlace(
    val screenWidth: Int,
    val screenHeight: Int,
    /** Bottom of the status bar: cards open below it. */
    val statusBottom: Int,
    /** Height the gesture area takes at the bottom. */
    val navigationTop: Int,
    val camera: RectF?,
    /** Anchored to the bottom edge, like the lock screen island. */
    val bottom: Boolean,
    val locked: Boolean = false,
    val extraWidth: Float = 0f,
    val shiftX: Float = 0f,
    val shiftY: Float = 0f,
    val haptics: Boolean = true,
    /** A tap opens the app and a long press the cards, instead of the other way round. */
    val tapOpensApp: Boolean = false,
    /** With nothing to show, the place of the capsule still takes a tap. */
    val spot: Boolean = false,
    /** Incoming calls and alarms open their card by themselves. */
    val autoOpen: Boolean = false,
    /** What the bar lies on is dark, so that a black shape needs an outline to be seen. */
    val onDark: Boolean = true,
    /** One UI: cards follow the theme of the phone (0), or are always light (1) or dark (2). */
    val cards: Int = 0,
    /** One UI: the capsule as grey as reflections make it on film, instead of black. */
    val grey: Boolean = false,
    /** OriginOS: light in the colour of the activity rises from below the cards. */
    val glow: Boolean = true,
    /** iOS: the empty island stays when there is nothing to show. */
    val still: Boolean = false,
    /** Siri can be called by holding the empty centre. */
    val call: Boolean = false,
    /** Music card background mode from Alai Capsule settings (-1=native default, 0=none, 1=cover, 2=blurred cover, 3=waves, 4=gradient). */
    val mediaBackground: Int = BarView.MEDIA_BG_DEFAULT,
    val equalizer: Boolean = true,
    val rotateArtwork: Boolean = true,
)

/**
 * Draws the capsule and the cards that fall out of it, one for each activity, the way ColorOS 17
 * does; [OneBarView] and [OriginBarView] change what is different elsewhere. The timing of every
 * movement was taken frame by frame from film of the real phones. Everything is in screen
 * coordinates; [origin] is where the window starts.
 */
open class BarView(context: Context, protected val host: Host) : View(context) {

    /** A piece of glass that wants what is behind it blurred. */
    class Pane(val area: RectF, val radius: Float)

    interface Host {
        /** [from] is the shape the app should grow out of. */
        fun open(item: LiveItem, from: RectF)
        /** A passing message or the quick panel was put away. */
        fun dismiss(item: LiveItem)
        /** A tap on the empty place of the capsule. */
        fun onSpot()
        /** A finger that stays there. */
        fun onHoldSpot() = Unit
        /** A pull downwards from there, which is meant for the notification shade. */
        fun onPullDown()
        /** The user swiped from [from] to [to], the one after it or, if not [forward], before it. */
        fun swipe(from: LiveItem, to: LiveItem, forward: Boolean)
        /** [areas] take touches. [settled] is false while something may still draw outside them. */
        fun onAreas(areas: List<Rect>, settled: Boolean)
        /** Blurs what is behind [panes], or nothing for none. Returns whether the blur is there. */
        fun onGlass(panes: List<Pane>): Boolean
        /** User closed a host-driven popup card (outside tap, swipe away, or open app). */
        fun onPopupDismissed(id: String) = Unit
        /** User is touching/holding an open host-driven popup card. */
        fun onPopupTouched(id: String, touching: Boolean) = Unit
    }

    /** One open card. [size] and [drop] go from 0, inside the capsule, to 1, in its place. */
    protected inner class Sheet(var item: LiveItem) {
        val content = newContent().also { place?.let(it::applyPlace) }
        val blurNode = RenderNode("card")
        val size = Spring(0f, epsilon = 0.002f)
        val drop = Spring(0f, epsilon = 0.002f)
        val top = Spring(0f, 0.34f, 0f, epsilon = 0.3f)
        val tall = Spring(0f, 0.34f, 0f, epsilon = 0.3f)
        val press = Spring(0f, 0.22f, 0.1f)
        /** For cards that change places: how far from its own a card is, and how solid. */
        val shift = Spring(0f, 0.4f, 0f, epsilon = 0.3f)
        val solid = Spring(1f, 0.3f, 0f)
        val springs = listOf(size, drop, top, tall, press, shift, solid)
        val box = RectF()
        var wait = 0f
        var closing = false

        /** Comes in from under another one, for which it is a little smaller at first. */
        var arriving = false

        /** Put away by hand, upwards (-1) or downwards (1), and for how long already. */
        var away = 0f
        var age = 0f
        val busy get() = wait > 0f || springs.any { !it.atRest } || content.moving

        fun step(seconds: Float) {
            content.step(seconds)
            press.step(seconds)
            top.step(seconds)
            tall.step(seconds)
            shift.step(seconds)
            solid.step(seconds)
            if (wait > 0f) wait -= seconds else { size.step(seconds); drop.step(seconds) }
            if (away == 0f) return
            // Out of the way of the next card, back behind it, and gone.
            age += seconds
            if (age > 0.07f) shift.to(away * 7 * dp, 0.4f, 0f)
            if (age > 0.46f) solid.to(0f, 0.2f, 0f)
        }

        fun putAway(direction: Float) {
            closing = true
            away = direction
            shift.to(direction * (if (direction > 0) 96 else 44) * dp, 0.09f, 0f)
        }

        fun open(delay: Float) {
            wait = delay
            closing = false
            size.to(1f, 0.32f, 0.12f)
            drop.to(1f, 0.22f, 0.10f)
        }

        fun close(delay: Float) {
            wait = delay
            closing = true
            size.to(0f, 0.50f, 0f)
            drop.to(0f, 0.36f, 0f)
        }
    }

    val origin = Point()
    protected val dp = resources.displayMetrics.density
    /** Draws what is inside; each look has its own. */
    protected open fun newContent() = BarContent(context, dp)
    protected val content by lazy(LazyThreadSafetyMode.NONE) { newContent() }
    protected var place: BarPlace? = null

    /** Looks measured on film as parts of the width of the screen keep these on every phone: a 360th of it, in px. */
    protected val u: Float get() {
        val p = place
        val safeDp = dp.coerceAtLeast(0.5f)
        return safeDp * ((if (p == null) 360f else min(p.screenWidth, p.screenHeight) / safeDp) / 360f).coerceIn(0.9f, 1.2f)
    }

    protected var items: List<LiveItem> = emptyList()
    /** What the capsule shows, and what it is about to show while it changes over. */
    protected var shown: LiveItem? = null
    protected var coming: LiveItem? = null
    protected val sheets = ArrayList<Sheet>()
    var expanded = false
        protected set

    /** The capsule is on its way back from under the cards, or on its way out for good. */
    private var returning = false
    protected var leaving = false
    /** Item id currently expanded automatically by the host (e.g. a notification popup). */
    protected var autoExpandedId: String? = null
    private var touchingPopupId: String? = null

    /** Swiped away: the bar stays as a small ring until it is tapped or something new begins. */
    protected var reduced = false
    protected var known = emptySet<String>()
    protected val small get() = reduced && !expanded && items.firstOrNull()?.kind?.let { it.transient || it == Kind.CALL || it == Kind.ALARM } == false

    // The capsule. Lengths are in px, the rest goes from 0 to 1.
    protected val centerX = Spring(0f, 0.36f, 0f, epsilon = 0.2f)
    protected val centerY = Spring(0f, 0.36f, 0f, epsilon = 0.2f)
    protected val width = Spring(0f, epsilon = 0.2f)
    protected val height = Spring(0f, epsilon = 0.2f)
    /** The black shape itself, and what is written on it. */
    protected val body = Spring(0f, 0.14f, 0f)
    protected val ink = Spring(0f, 0.16f, 0f)
    /** The arcs beside the capsule that tell there is more to swipe to. */
    protected val hint = Spring(0f, 0.24f, 0f)
    protected val tiny = Spring(0f, 0.34f, 0f)
    protected val quiet = Spring(0f, 0.3f, 0f)
    /** How much of the dark fill gives way to the blur behind it. */
    protected val glass = Spring(0f, 0.3f, 0f)
    protected val springs = arrayListOf(centerX, centerY, width, height, body, ink, hint, tiny, quiet, glass)
    protected var lastFrame = 0L

    protected val shape = Path()
    protected val edgeLine = Path()
    private val neck = Path()
    protected val rect = RectF()
    protected val skew = Matrix()
    protected val layer = RenderNode("content")
    protected val dropLayer = RenderNode("drop")
    protected val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bgMatrix = Matrix()
    private val bgWavePath = Path()
    protected val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = BORDER * dp }
    protected val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    init {
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    // region Script

    /** The steps of the movement under way, each with the time left until its turn. */
    protected class Step(var wait: Float, val run: () -> Unit)
    protected val script = ArrayList<Step>()

    protected fun play(vararg steps: Pair<Float, () -> Unit>) {
        script.clear()
        steps.mapTo(script) { Step(it.first, it.second) }
        if (!ValueAnimator.areAnimatorsEnabled()) advance(10f)
        publish()
        invalidate()
    }

    protected fun advance(seconds: Float) {
        for (step in script.toList()) {
            step.wait -= seconds
            // An earlier step may have started another script.
            if (step.wait <= 0f && script.remove(step)) step.run()
        }
    }

    // endregion
    // region State

    fun place(new: BarPlace) {
        val old = place
        if (old == new) return
        place = new
        content.applyPlace(new)
        sheets.forEach { it.content.applyPlace(new) }
        if (old == null || old.bottom != new.bottom || old.screenWidth != new.screenWidth) {
            clearPopupTouch()
            autoExpandedId = null
            onPopupFocus(null)
            script.clear()
            sheets.clear()
            expanded = false
            leaving = false
            shown = null
            coming = null
            body.snap(0f)
            centerX.snap(capsuleX(new))
            centerY.snap(capsuleY(new))
        }
        rest()
    }

    protected open fun onPopupFocus(id: String?) = Unit

    protected fun notifyAutoPopupDismissed() {
        clearPopupTouch()
        val dismissed = autoExpandedId ?: return
        autoExpandedId = null
        onPopupFocus(null)
        host.onPopupDismissed(dismissed)
    }

    private fun clearPopupTouch() {
        val id = touchingPopupId ?: return
        touchingPopupId = null
        host.onPopupTouched(id, false)
    }

    fun show(new: List<LiveItem>, autoPopupId: String? = null) {
        val arrived = new.filter { it.id !in known }
        if (arrived.any { !it.kind.transient }) reduced = false
        val head = new.firstOrNull()
        val rings = head != null && arrived.any { it === head && (it.kind == Kind.CALL || it.kind == Kind.ALARM) && it.actions.size > 1 }
        known = new.filter { !it.kind.transient }.map { it.id }.toSet()
        items = new
        val first = new.firstOrNull()
        val popupTarget = autoPopupId?.let { id -> new.firstOrNull { it.id == id } }
        contentDescription = (popupTarget ?: first)?.let { listOf(it.title, it.text, it.short).filter(String::isNotBlank).joinToString(", ") }
        when {
            place == null -> Unit
            first == null -> {
                clearPopupTouch()
                autoExpandedId = null
                onPopupFocus(null)
                vanish()
            }
            popupTarget != null && (!expanded || autoExpandedId != null) -> {
                if (!expanded || autoExpandedId != popupTarget.id) {
                    val switching = expanded && autoExpandedId != null
                    clearPopupTouch()
                    leaving = false
                    autoExpandedId = popupTarget.id
                    onPopupFocus(popupTarget.id)
                    reduced = false
                    shown = popupTarget
                    coming = null
                    if (switching) arrange() else expand()
                } else {
                    shown = popupTarget
                    arrange()
                }
            }
            autoExpandedId != null && popupTarget == null -> {
                clearPopupTouch()
                autoExpandedId = null
                onPopupFocus(null)
                if (expanded) {
                    collapse()
                } else {
                    shown = first
                    if (script.isEmpty()) rest()
                }
            }
            expanded -> {
                shown = first
                arrange()
            }
            shown == null || leaving -> appear(first)
            // The movement under way ends with whatever is current by then.
            returning -> shown = first
            body.target == 0f -> appear(first)
            coming != null -> if (first.id == shown?.id) {
                // Swiped back before the change was half way: nothing left to change.
                script.clear()
                coming = null
                shown = first
                rest()
            } else coming = first
            first.id != shown?.id -> change(first)
            else -> {
                shown = first
                if (script.isEmpty()) rest()
            }
        }
        if (rings && place?.autoOpen == true && !expanded) expand()
        invalidate()
    }

    /** Sends everything to where it belongs when nothing in particular is happening. */
    protected open fun rest() {
        val p = place ?: return
        returning = false
        centerX.to(capsuleX(p), 0.36f, 0.10f)
        centerY.to(capsuleY(p), 0.36f, 0.10f)
        val item = shown
        if (item != null && items.isNotEmpty() && !expanded) {
            val size = if (small) content.ringSize(p) else content.capsuleHeight(p)
            width.to(if (small) content.ringWidth(p) else content.capsuleWidth(item, p), 0.42f, 0.14f)
            height.to(size, 0.34f, 0.10f)
            body.to(1f)
            ink.to(1f)
            tiny.to(if (small) 1f else 0f)
            hint.to(if (!small && items.size > 1) 1f else 0f)
        }
        if (expanded) arrange()
        if (!ValueAnimator.areAnimatorsEnabled()) springs.forEach(Spring::finish)
        publish()
        invalidate()
    }

    /** Out of the camera, a little too far, and back. */
    protected open fun appear(item: LiveItem) {
        val p = place ?: return
        returning = false
        leaving = false
        shown = item
        coming = null
        width.snap(hole(p))
        height.snap(hole(p))
        ink.snap(0f)
        hint.snap(0f)
        tiny.snap(if (small) 1f else 0f)
        body.snap(1f)
        if (small) return rest()
        width.to(content.capsuleWidth(item, p) + 8 * dp, 0.26f, 0.14f)
        height.to(content.capsuleHeight(p), 0.26f, 0.10f)
        play(0.12f to { ink.to(1f, 0.17f) }, 0.24f to ::rest)
    }

    protected open fun vanish() {
        val p = place ?: return
        returning = false
        leaving = true
        expanded = false
        coming = null
        clearPopupTouch()
        autoExpandedId = null
        onPopupFocus(null)
        sheets.forEachIndexed { i, sheet -> if (!sheet.closing) sheet.close(i * 0.045f) }
        ink.to(0f, 0.12f)
        hint.to(0f, 0.16f)
        width.to(hole(p), 0.34f, 0f)
        height.to(hole(p), 0.34f, 0f)
        play(0.2f to { body.to(0f) })
    }

    /**
     * From one activity to another: what is written blurs away while the capsule draws together,
     * then it bursts open wider than it needs to be, with the arcs coming out from under its ends
     * a moment later, and takes its size.
     */
    protected open fun change(to: LiveItem) {
        val p = place ?: return
        if (small) {
            shown = to
            return rest()
        }
        coming = to
        ink.to(0f, 0.11f)
        val wide = content.capsuleWidth(shown ?: to, p)
        width.to(if (p.bottom) wide * 0.8f else min(wide, 85 * dp), 0.27f, 0f)
        play(
            0.23f to {
                val next = coming ?: to
                coming = null
                shown = next
                content.waitForTick()
                hint.snap(0f)
                width.to(content.capsuleWidth(next, p) + 10 * dp, 0.20f, 0.14f)
            },
            0.26f to { ink.to(1f, 0.17f) },
            0.33f to { if (items.size > 1) hint.to(1f, 0.24f) },
            0.44f to ::rest,
        )
    }

    /** Every activity falls out of the capsule on a card of its own, the lowest first. */
    protected open fun expand() {
        val p = place ?: return
        if (items.isEmpty() || expanded) return
        expanded = true
        leaving = false
        reduced = false
        coming?.let { shown = it }
        coming = null
        sheets.clear()
        val stack = stack()
        stack.forEachIndexed { i, item -> sheets += Sheet(item).apply { open(0.02f + (stack.size - 1 - i) * 0.04f) } }
        arrange(snap = true)
        ink.to(0f, 0.13f)
        hint.to(0f, 0.18f)
        tiny.to(0f, 0.2f)
        width.to(hole(p), 0.42f, 0f)
        height.to(hole(p), 0.42f, 0f)
        play(0.3f to { body.to(0f, 0.1f) })
    }

    fun openCard() = expand()

    /** Plays how the capsule comes back after the cards have closed. */
    protected fun comeBack(vararg steps: Pair<Float, () -> Unit>) {
        returning = true
        play(*steps)
    }

    /** The cards shrink back into the capsule, the highest first; the writing returns last. */
    open fun collapse() {
        if (!expanded) return
        expanded = false
        notifyAutoPopupDismissed()
        sheets.filter { !it.closing }.forEachIndexed { i, sheet -> sheet.close(i * 0.045f) }
        content.scrub = null
        val item = shown
        if (item?.kind == Kind.PANEL) return host.dismiss(item)
        val p = place ?: return
        comeBack(
            0.1f to {
                body.snap(1f)
                width.snap(max(hole(p), 26 * dp))
                height.snap(hole(p))
                shown?.let { width.to(content.capsuleWidth(it, p), 0.34f, 0.14f) }
                height.to(content.capsuleHeight(p), 0.24f, 0.10f)
            },
            0.2f to { if (items.size > 1) hint.to(1f) },
            0.32f to { ink.to(1f, 0.17f) },
            0.36f to ::rest,
        )
    }

    /** Always in the same order, whatever the capsule happens to show. */
    protected open fun stack(): List<LiveItem> {
        autoExpandedId?.let { id ->
            items.firstOrNull { it.id == id }?.let { return listOf(it) }
        }
        return items.sortedByDescending { it.kind.rank }.take(MAX_CARDS)
    }

    /** Gives each card its place, adds those that are new and lets go of those that are over. */
    protected fun arrange(snap: Boolean = false) {
        val p = place ?: return
        val stack = stack()
        for (sheet in sheets) if (!sheet.closing && stack.none { it.id == sheet.item.id }) sheet.close(0f)
        val open = stack.map { item ->
            sheets.firstOrNull { it.item.id == item.id && !it.closing }?.also { it.item = item } ?: Sheet(item).also { it.open(0f); sheets += it }
        }
        val w = cardWidth(p)
        val heights = open.map { it.content.cardHeight(it.item, w) }
        var top = if (p.bottom) p.screenHeight - cardEdge(p) - heights.sum() - gap * (open.size - 1) else cardEdge(p)
        open.forEachIndexed { i, sheet ->
            val fresh = snap || sheet.tall.target == 0f
            sheet.top.run { if (fresh) snap(top) else to(top) }
            sheet.tall.run { if (fresh) snap(heights[i]) else to(heights[i]) }
            top += heights[i] + gap
        }
        if (!ValueAnimator.areAnimatorsEnabled()) open.forEach { sheet -> sheet.wait = 0f; sheet.springs.forEach(Spring::finish) }
        publish()
    }

    protected fun reduce(small: Boolean) {
        reduced = small
        script.clear()
        rest()
    }

    /** On the lock screen the island steps aside while the user is busy with the PIN pad. */
    fun stepAside() {
        if (place?.locked != true) return
        clipBounds = null
        quiet.to(1f)
        removeCallbacks(speakAgain)
        postDelayed(speakAgain, 3000)
        invalidate()
    }

    private val speakAgain = Runnable { quiet.to(0f); invalidate() }

    protected fun moving() = script.isNotEmpty() || springs.any { !it.atRest } || content.moving || sheets.any { it.busy || it.closing }

    protected fun publish() {
        val p = place ?: return
        val settled = !expanded && !moving()
        val areas = when {
            expanded -> sheets.filter { !it.closing }.map { cardRect(p, it) }
            items.isNotEmpty() -> shapes(p)
            else -> listOfNotNull(stays(p) ?: spotRect(p).takeIf { p.spot || p.call })
        }.map { area ->
            val slop = if (expanded) 0 else (8 * dp).toInt()
            Rect().apply { area.roundOut(this); inset(-slop, -slop) }
        }
        // At rest only the bar itself is redrawn, not the whole window it may grow into.
        clipBounds = areas.singleOrNull()?.takeIf { settled }
            ?.let { Rect(it).apply { inset(-(6 * dp).toInt(), -(6 * dp).toInt()); offset(-origin.x, -origin.y) } }
        host.onAreas(areas, settled)
    }

    // endregion
    // region Places

    protected fun hole(p: BarPlace) = cameraInCapsule(p)?.let { max(it.width(), it.height()).coerceAtMost(30 * dp) } ?: (22 * dp)

    protected fun around(x: Float, y: Float, w: Float, h: Float, out: RectF = RectF()) = out.apply { set(x - w / 2, y - h / 2, x + w / 2, y + h / 2) }

    protected fun capsuleRect(p: BarPlace): RectF {
        val item = coming ?: shown ?: items.firstOrNull() ?: return RectF()
        val size = if (small) content.ringSize(p) else content.capsuleHeight(p)
        return around(capsuleX(p), capsuleY(p), if (small) content.ringWidth(p) else content.capsuleWidth(item, p), size)
    }

    /** Exact resting screen bounds for app-close-to-capsule targeting across all five styles. */
    fun restingTargetRect(item: LiveItem?): RectF? {
        val p = place ?: return null
        val idle = stays(p)
        if (item == null) {
            return idle ?: around(capsuleX(p), capsuleY(p), content.ringWidth(p), content.capsuleHeight(p))
        }
        val h = content.capsuleHeight(p)
        val w = content.capsuleWidth(item, p)
        return around(capsuleX(p), capsuleY(p), w, h)
    }

    /** Brief elastic absorb pulse when a closing app window lands inside the capsule. */
    open fun pulseArrival() {
        val p = place ?: return
        val item = shown ?: items.firstOrNull() ?: return
        if (expanded || leaving || script.isNotEmpty() || !ValueAnimator.areAnimatorsEnabled()) return
        val baseW = if (small) content.ringWidth(p) else content.capsuleWidth(item, p)
        val baseH = if (small) content.ringSize(p) else content.capsuleHeight(p)
        width.to(baseW + 14 * dp, 0.16f, 0.15f)
        height.to(baseH + 3.5f * dp, 0.16f, 0.15f)
        play(0.18f to ::rest)
    }

    /** Everything that takes a touch while nothing is open. */
    protected open fun shapes(p: BarPlace) = listOf(capsuleRect(p))

    protected fun spotRect(p: BarPlace) = around(capsuleX(p), capsuleY(p), 88 * dp, content.capsuleHeight(p))

    /** What Siri grows out of: the empty island where there is one, else the camera. */
    fun lair(): RectF? = place?.copy(bottom = false)?.let { p -> stays(p) ?: around(capsuleX(p), capsuleY(p), max(hole(p), cameraInCapsule(p)?.width() ?: 0f), hole(p)) }

    /** A shape that is there even without anything to show. */
    protected open fun stays(p: BarPlace): RectF? = null

    /** Space between two cards. */
    protected open val gap get() = GAP * dp

    /** How small a closing card gets before the capsule swallows it. */
    protected open val absorbed = 0.09f

    /** Where a card comes to rest. */
    protected fun cardRect(p: BarPlace, sheet: Sheet): RectF {
        val w = cardWidth(p)
        val left = (p.screenWidth - w) / 2
        return RectF(left, sheet.top.target, left + w, sheet.top.target + sheet.tall.target)
    }

    protected open fun capsuleX(p: BarPlace) = (cameraInCapsule(p)?.centerX() ?: (p.screenWidth / 2f)) + p.shiftX

    protected fun capsuleY(p: BarPlace): Float {
        val half = content.capsuleHeight(p) / 2
        if (p.bottom) return p.screenHeight - (if (p.locked) 34 * dp else p.navigationTop + 8 * dp) - half + p.shiftY
        return max((cameraInCapsule(p)?.centerY() ?: (p.statusBottom / 2f)) + p.shiftY, half + 2 * dp)
    }

    /** From the top of the screen to the first card, or from its bottom to the last one. */
    protected open fun cardEdge(p: BarPlace) = when {
        // Above the two shortcuts of the lock screen.
        p.locked -> 96 * dp
        p.bottom -> p.screenHeight - capsuleY(p) - content.capsuleHeight(p) / 2
        else -> max(p.statusBottom.toFloat(), capsuleY(p) + content.capsuleHeight(p) / 2) + 11 * dp
    }

    protected open fun cardWidth(p: BarPlace) = min(p.screenWidth - 32 * dp, 400 * dp)

    // endregion
    // region Drawing

    override fun onDraw(canvas: Canvas) {
        val p = place ?: return
        val now = drawingTime
        val seconds = (if (lastFrame == 0L) 16L else (now - lastFrame).coerceIn(1, 64)) / 1000f
        val before = moving()
        advance(seconds)
        springs.forEach { it.step(seconds) }
        content.step(seconds)
        sheets.forEach { it.step(seconds) }
        sheets.removeAll { it.closing && it.wait <= 0f && (it.size.value < absorbed || it.solid.value < 0.02f) }

        canvas.save()
        canvas.translate(-origin.x.toFloat(), -origin.y.toFloat())
        val fade = 1 - quiet.value.coerceIn(0f, 1f)
        val panes = ArrayList<Pane>()
        if (fade > 0.005f) {
            drawBehind(canvas, p, fade)
            // The capsule lies over the cards, the first card over the ones below.
            for (sheet in sheets.asReversed()) drawSheet(canvas, p, sheet, fade)?.let(panes::add)
            shown?.takeIf { body.value > 0.005f }?.let { item -> drawCapsule(canvas, p, item, fade * body.value.coerceIn(0f, 1f))?.let(panes::add) }
        }
        canvas.restore()
        val blurred = host.onGlass(panes)
        glass.to(if (blurred) 1f else 0f, if (blurred) 0.35f else 0.12f)

        val busy = moving()
        if (Build.VERSION.SDK_INT >= 35) requestedFrameRate = if (busy) REQUESTED_FRAME_RATE_CATEGORY_HIGH else REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE
        if (busy) {
            lastFrame = now
            postInvalidateOnAnimation()
        } else {
            lastFrame = 0L
            if (body.value == 0f && items.isEmpty()) shown = null
            if (before) publish()
            val ticks = if (expanded) sheets.mapNotNull { it.content.nextTick(it.item) } else listOfNotNull(shown?.let(content::nextTick))
            ticks.minOrNull()?.let { postInvalidateDelayed(it) }
        }
    }

    /** What lies under the cards. */
    protected open fun drawBehind(canvas: Canvas, p: BarPlace, fade: Float) = Unit

    /** Colour of the capsule, and how round [rect] is at its ends. */
    protected open val chip = 0xFF000000.toInt()
    protected open fun capsuleRadius(p: BarPlace) = min(rect.height(), rect.width()) / 2

    protected open fun drawCapsule(canvas: Canvas, p: BarPlace, item: LiveItem, fade: Float): Pane? {
        around(centerX.value, centerY.value, max(width.value, 1f), max(height.value, 1f), rect)
        val radius = capsuleRadius(p)
        if (hint.value > 0.01f) drawArcs(canvas, p, fade)

        shape.rewind()
        shape.addSmoothRect(rect, radius)
        val tint = tintOf(item)
        if (p.bottom) {
            // The lock screen pill is glass, with the colour of the activity gathering below.
            val g = glass.value.coerceIn(0f, 1f)
            fill.shader = null
            fill.color = 0xFF22222A.toInt().withAlpha(lerp(0.84f, 0.38f, g) * fade)
        } else {
            fill.shader = null
            fill.color = chip.withAlpha(fade)
        }
        canvas.drawPath(shape, fill)

        canvas.save()
        canvas.clipPath(shape)
        if (p.bottom && glassy) pool(canvas, rect, tint, 0.24f * fade)
        val written = ink.value.coerceIn(0f, 1f)
        val ring = tiny.value.coerceIn(0f, 1f)
        if (written > 0.01f) {
            blurred(canvas, rect, max((1 - written) * 6, 4 * ring * (1 - ring) * 5) * dp) { c ->
                if (ring > 0.01f) content.drawRing(c, item, rect, cameraInCapsule(p), fade * written * smooth(ring))
                val alpha = fade * written * smooth(1 - ring)
                if (alpha > 0.01f) if (p.bottom) content.drawPill(c, item, rect, alpha) else content.drawCapsule(c, item, p, rect, alpha)
            }
        }
        canvas.restore()

        if (p.bottom) rim(canvas, rect, radius, if (glassy) tint else 0xFFFFFFFF.toInt(), 0.34f, fade) else if (p.onDark) {
            outline(rect, radius)
            border.shader = null
            border.color = 0xFF7A7A7A.toInt().withAlpha(0.42f * fade)
            canvas.drawPath(edgeLine, border)
        }
        return if (p.bottom && !expanded && !moving() && fade > 0.98f) Pane(RectF(rect), radius) else null
    }

    /** Whether cards are glass, and how round they are, in dp. */
    protected open val glassy = true
    protected open val rimmed get() = glassy
    protected open val corner = CORNER

    protected open fun drawSheet(canvas: Canvas, p: BarPlace, sheet: Sheet, fade: Float): Pane? {
        val size = sheet.size.value
        if (size < 0.01f) return null
        val item = sheet.item
        val full = cardWidth(p)
        val w = lerp(full * 0.08f, full, size)
        val h = sheet.tall.value * w / full
        val x = lerp(centerX.value, p.screenWidth / 2f, size)
        // In at the top edge of the capsule, or at the bottom one where cards open upwards.
        val half = content.capsuleHeight(p) / 2
        val top = lerp(if (p.bottom) centerY.value + half - h else centerY.value - half, sheet.top.value, sheet.drop.value)
        val box = sheet.box
        box.set(x - w / 2, top, x + w / 2, top + h)
        // Shrinking would drag the blurring window along frame by frame, so glass only lights up.
        val squeeze = (1 - 0.055f * sheet.press.value * (1 - glass.value.coerceIn(0f, 1f))) / 2
        box.set(box.centerX() - box.width() * squeeze, box.centerY() - box.height() * squeeze, box.centerX() + box.width() * squeeze, box.centerY() + box.height() * squeeze)
        val radius = min(lerp(9f, corner, size.coerceIn(0f, 1f)) * dp, box.height() / 2)

        shape.rewind()
        shape.addSmoothRect(box, radius)
        val tint = tintOf(item)
        drawCardFill(canvas, sheet, tint, fade)

        canvas.save()
        canvas.clipPath(shape)
        drawLights(canvas, sheet, fade * size)
        // The writing comes into focus only once the card has nearly arrived.
        val clear = ((size - 0.8f) / 0.17f).coerceIn(0f, 1f)
        if (clear > 0.01f) {
            blurred(canvas, box, (1 - clear) * 10 * dp, sheet.blurNode) { c ->
                val k = box.width() / full
                c.translate(box.left, box.top)
                c.scale(k, k)
                sheet.content.drawCard(c, item, full, sheet.tall.value, fade * clear)
            }
        }
        canvas.restore()

        if (rimmed) rim(canvas, box, radius, tint, if (item.media != null) 0.5f else 0.3f, fade) else outline(box, radius)
        val touch = sheet.press.value.coerceIn(0f, 1f) * fade
        if (touch > 0.01f) {
            border.shader = RadialGradient(
                touchX,
                touchY,
                140 * dp,
                intArrayOf(
                    0xFFFFFFFF.toInt().withAlpha(0.24f * touch),
                    0xFFFFFFFF.toInt().withAlpha(0.08f * touch),
                    0x00FFFFFF,
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
            border.alpha = 255
            canvas.drawPath(edgeLine, border)
            border.shader = null
        }
        val nativeMediaBg = item.media == null || p.mediaBackground == MEDIA_BG_DEFAULT
        return if (glassy && nativeMediaBg && expanded && !sheet.closing && size > 0.985f && fade > 0.98f) Pane(RectF(box), radius) else null
    }

    protected fun tintOf(item: LiveItem) = item.art?.accent ?: item.accent

    protected fun smooth(x: Float) = ((x - 0.15f) / 0.85f).coerceIn(0f, 1f)

    /** Draws user-selected music card backgrounds (0..4) clipped to the current shape; returns false for style-native default (-1). */
    protected fun drawMediaBackground(canvas: Canvas, sheet: Sheet, box: RectF, fade: Float): Boolean {
        val media = sheet.item.media ?: return false
        val mode = place?.mediaBackground ?: MEDIA_BG_DEFAULT
        if (mode == MEDIA_BG_DEFAULT) return false
        val w = box.width()
        val h = box.height()
        if (w <= 0f || h <= 0f) return true
        val base = 0xFF0C0D10.toInt()
        when (mode) {
            MEDIA_BG_NONE -> {
                fill.shader = null
                fill.color = base.withAlpha(fade)
                canvas.drawRect(box, fill)
            }
            MEDIA_BG_COVER, MEDIA_BG_BLURRED_COVER -> {
                fill.shader = null
                fill.color = base.withAlpha(fade)
                canvas.drawRect(box, fill)
                val art = sheet.item.art
                val bitmap = if (mode == MEDIA_BG_BLURRED_COVER) art?.backdrop ?: art?.cover else art?.cover
                if (bitmap != null && !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0) {
                    val k = max(w / bitmap.width, h / bitmap.height)
                    bgMatrix.setScale(k, k)
                    bgMatrix.postTranslate(box.centerX() - bitmap.width * k / 2f, box.centerY() - bitmap.height * k / 2f)
                    bgPaint.shader = null
                    bgPaint.alpha = (255 * fade).toInt()
                    canvas.drawBitmap(bitmap, bgMatrix, bgPaint)
                    bgPaint.alpha = 255
                }
                val stops =
                    if (mode == MEDIA_BG_BLURRED_COVER) {
                        intArrayOf(
                            0xFF08080B.toInt().withAlpha(0.42f * fade),
                            0xFF08080B.toInt().withAlpha(0.36f * fade),
                            0xFF08080B.toInt().withAlpha(0.68f * fade),
                        )
                    } else {
                        intArrayOf(
                            0xFF08080B.toInt().withAlpha(0.62f * fade),
                            0xFF08080B.toInt().withAlpha(0.50f * fade),
                            0xFF08080B.toInt().withAlpha(0.84f * fade),
                        )
                    }
                fill.shader = LinearGradient(0f, box.top, 0f, box.bottom, stops, floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
                fill.alpha = 255
                canvas.drawRect(box, fill)
                fill.shader = null
            }
            MEDIA_BG_WAVES, MEDIA_BG_GRADIENT -> {
                val accent = tintOf(sheet.item)
                val c1 = blend(0xFF0A0B10.toInt(), accent, if (mode == MEDIA_BG_WAVES) 0.34f else 0.42f)
                val c2 = blend(0xFF0A0B10.toInt(), hueShift(accent, 55f), if (mode == MEDIA_BG_WAVES) 0.30f else 0.34f)
                fill.shader = LinearGradient(box.left, box.top, box.right, box.bottom, c1.withAlpha(fade), c2.withAlpha(fade), Shader.TileMode.CLAMP)
                fill.alpha = 255
                canvas.drawRect(box, fill)
                fill.shader = null
                if (mode == MEDIA_BG_WAVES) {
                    if (media.playing) sheet.content.keepAlive()
                    val phase = (SystemClock.uptimeMillis() / 1000.0 * 0.7).toFloat()
                    val waveTint = lighten(accent, 0.22f)
                    val step = (12f * dp).coerceAtLeast(2f)
                    for (layer in 0..2) {
                        val baseY = box.top + h * (0.50f + layer * 0.12f)
                        val amp = h * 0.12f
                        bgWavePath.rewind()
                        bgWavePath.moveTo(box.left, box.bottom)
                        var x = 0f
                        while (x < w) {
                            bgWavePath.lineTo(box.left + x, baseY + sin(x / w * 7f + layer + phase) * amp)
                            x += step
                        }
                        bgWavePath.lineTo(box.right, baseY + sin(7f + layer + phase) * amp)
                        bgWavePath.lineTo(box.right, box.bottom)
                        bgWavePath.close()
                        fill.color = waveTint.withAlpha((0.10f + layer * 0.05f) * fade)
                        canvas.drawPath(bgWavePath, fill)
                    }
                }
            }
            else -> return false
        }
        return true
    }

    /** Draws the obsidian edge-glow glass background for Music -> Background -> Glass glow (-1), letting cross-window blur show through when enabled. */
    protected fun drawMediaGlassGlow(canvas: Canvas, sheet: Sheet, box: RectF, fade: Float) {
        val w = box.width()
        val h = box.height()
        if (w <= 0f || h <= 0f) return
        val g = glass.value.coerceIn(0f, 1f)
        val accent = tintOf(sheet.item)
        val second = hueShift(accent, 38f)
        val top = 0xFF07080B.toInt().withAlpha(lerp(0.95f, 0.62f, g) * fade)
        val mid = 0xFF08090D.toInt().withAlpha(lerp(0.92f, 0.54f, g) * fade)
        val bottom = blend(0xFF090A0E.toInt(), accent, 0.14f).withAlpha(lerp(0.88f, 0.48f, g) * fade)
        fill.shader = LinearGradient(
            0f,
            box.top,
            0f,
            box.bottom,
            intArrayOf(top, mid, bottom),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        fill.alpha = 255
        canvas.drawRect(box, fill)
        fill.shader = null

        val glowAlpha1 = lerp(0.32f, 0.30f, g) * fade
        val glowAlpha2 = lerp(0.22f, 0.20f, g) * fade
        shade.shader = RadialGradient(
            box.left + w * 0.82f,
            box.bottom + h * 0.18f,
            max(w * 0.72f, 1f),
            intArrayOf(accent.withAlpha(glowAlpha1), accent.withAlpha(glowAlpha1 * 0.38f), accent.withAlpha(0f)),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        shade.alpha = 255
        canvas.drawRect(box, shade)
        shade.shader = RadialGradient(
            box.left + w * 0.18f,
            box.bottom + h * 0.22f,
            max(w * 0.62f, 1f),
            intArrayOf(second.withAlpha(glowAlpha2), second.withAlpha(glowAlpha2 * 0.35f), second.withAlpha(0f)),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        shade.alpha = 255
        canvas.drawRect(box, shade)

        shade.shader = LinearGradient(
            0f,
            box.top,
            0f,
            box.top + h * 0.22f,
            0xFFFFFFFF.toInt().withAlpha(lerp(0.055f, 0.085f, g) * fade),
            0x00FFFFFF,
            Shader.TileMode.CLAMP,
        )
        shade.alpha = 255
        canvas.drawRect(box, shade)
        shade.shader = null
    }

    /** Smoothly fades media card fills into the capsule color while opening or closing. */
    protected fun mediaFade(s: Float, closing: Boolean, closeStart: Float = 0.08f, closeSpan: Float = 0.58f): Float {
        val t = if (closing) ((s - closeStart) / closeSpan) else ((s - 0.02f) / 0.28f)
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    /** Soft dual-tone aurora mist along the capsule-to-companion seam while a colored media card settles into black. */
    protected fun drawSeamAurora(
        canvas: Canvas,
        junctionX: Float,
        centerY: Float,
        reach: Float,
        tint: Int,
        alpha: Float,
        towardRight: Boolean,
    ) {
        if (alpha <= 0.01f || reach <= 1f) return
        val dir = if (towardRight) 1f else -1f
        val second = hueShift(tint, 34f)
        val glow = alpha.coerceIn(0f, 1f)
        val x1 = junctionX - dir * reach * 0.28f
        val x2 = junctionX + dir * reach * 0.16f
        val left = min(x1, x2) - reach
        val right = max(x1, x2) + reach
        val top = centerY - reach
        val bottom = centerY + reach
        shade.shader = RadialGradient(
            x1,
            centerY,
            reach,
            intArrayOf(tint.withAlpha(0.42f * glow), tint.withAlpha(0.16f * glow), tint.withAlpha(0f)),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        shade.alpha = 255
        canvas.drawRect(left, top, right, bottom, shade)
        shade.shader = RadialGradient(
            x2,
            centerY,
            reach * 0.85f,
            intArrayOf(second.withAlpha(0.28f * glow), second.withAlpha(0.10f * glow), second.withAlpha(0f)),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
        shade.alpha = 255
        canvas.drawRect(left, top, right, bottom, shade)
        shade.shader = null
    }

    /** Black at the top, glass at the bottom. Without a blur behind it the glass stays dark enough to read on. */
    protected open fun drawCardFill(canvas: Canvas, sheet: Sheet, tint: Int, fade: Float) {
        if (sheet.item.media != null) {
            val mode = place?.mediaBackground ?: MEDIA_BG_DEFAULT
            val baseColor = if (place?.bottom == true) 0xFF22222A.toInt() else chip
            fill.shader = null
            fill.color = baseColor.withAlpha(fade)
            canvas.drawPath(shape, fill)
            val bgFade = if (mode == MEDIA_BG_NONE) 0f else mediaFade(sheet.size.value, sheet.closing, closeStart = 0.12f, closeSpan = 0.52f)
            if (bgFade > 0.01f) {
                canvas.save()
                canvas.clipPath(shape)
                if (mode == MEDIA_BG_DEFAULT) {
                    drawMediaGlassGlow(canvas, sheet, sheet.box, fade * bgFade)
                } else {
                    drawMediaBackground(canvas, sheet, sheet.box, fade * bgFade)
                }
                canvas.restore()
            }
            return
        }
        val box = sheet.box
        val g = glass.value.coerceIn(0f, 1f)
        val body = blend(0xFF050507.toInt(), tint, 0.015f)
        val top = body.withAlpha(lerp(1f, 0.96f, g) * fade)
        val bottom = blend(body, tint, 0.05f).withAlpha(lerp(1f, 0.66f, g) * fade)
        fill.shader = LinearGradient(0f, box.top, 0f, box.bottom, intArrayOf(top, top, bottom), floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP)
        fill.alpha = 255
        canvas.drawPath(shape, fill)
    }

    protected open fun drawLights(canvas: Canvas, sheet: Sheet, strength: Float) {
        val item = sheet.item
        val box = sheet.box
        if (item.media == null) pool(canvas, box, tintOf(item), 0.10f * strength * glass.value.coerceIn(0f, 1f))
        if (item.kind == Kind.CALL) band(canvas, box, box.left + box.width() * sheet.content.callLight(), 62 * dp, 0xFF2BC24A.toInt(), 0.36f * strength)
        sheet.content.sweep?.takeIf { item.media != null }?.let {
            band(canvas, box, box.left + box.width() * it, 90 * dp, 0xFFFFFFFF.toInt(), 0.22f * sin(Math.PI * it).toFloat() * strength)
        }
        if (item.alert) {
            // Light of the same colour all along the inside of the edge.
            border.shader = null
            for ((wide, glow) in ALERT) {
                border.strokeWidth = wide * dp
                border.color = item.accent.withAlpha(glow * strength)
                canvas.drawPath(shape, border)
            }
            border.strokeWidth = BORDER * dp
        }
        val touch = sheet.press.value.coerceIn(0f, 1f) * strength
        if (touch > 0.01f) {
            val g = glass.value.coerceIn(0f, 1f)
            val peak = lerp(0.08f, 0.11f, g) * touch
            val radius = max(box.width(), box.height()) * 0.65f
            shade.shader = RadialGradient(
                touchX,
                touchY,
                radius.coerceAtLeast(100 * dp),
                intArrayOf(
                    0xFFFFFFFF.toInt().withAlpha(peak),
                    0xFFFFFFFF.toInt().withAlpha(peak * 0.35f),
                    0x00FFFFFF,
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
            shade.alpha = 255
            canvas.drawRect(box, shade)
            shade.shader = null
        }
    }

    /** Colour gathering at the lower edge. */
    protected fun pool(canvas: Canvas, box: RectF, tint: Int, alpha: Float) {
        shade.shader = LinearGradient(0f, box.bottom, 0f, box.bottom - box.height() * 0.5f, tint.withAlpha(alpha), tint.withAlpha(0f), Shader.TileMode.CLAMP)
        shade.alpha = 255
        canvas.drawRect(box, shade)
    }

    protected fun band(canvas: Canvas, box: RectF, x: Float, reach: Float, color: Int, alpha: Float) {
        shade.shader = LinearGradient(x - reach, 0f, x + reach, 0f, intArrayOf(color.withAlpha(0f), color.withAlpha(alpha), color.withAlpha(0f)), null, Shader.TileMode.CLAMP)
        shade.alpha = 255
        canvas.drawRect(box, shade)
    }

    protected fun blurred(canvas: Canvas, box: RectF, radius: Float, targetNode: RenderNode? = null, draw: (Canvas) -> Unit) {
        canvas.save()
        if (radius < 0.6f || !canvas.isHardwareAccelerated) {
            draw(canvas)
        } else {
            val l = box.left.toInt()
            val t = box.top.toInt()
            val r = box.right.toInt() + 1
            val b = box.bottom.toInt() + 1
            if (r <= l || b <= t) { draw(canvas); canvas.restore(); return }
            val node = targetNode ?: if (box === rect) layer else dropLayer
            node.setPosition(l, t, r, b)
            node.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL))
            val recording = node.beginRecording()
            recording.translate(-l.toFloat(), -t.toFloat())
            draw(recording)
            node.endRecording()
            canvas.drawRenderNode(node)
        }
        canvas.restore()
    }

    /** Like [blurred], but the shape itself may run out of focus beyond [box]. */
    protected fun hazy(canvas: Canvas, box: RectF, radius: Float, draw: (Canvas) -> Unit) {
        if (radius < 0.6f || !canvas.isHardwareAccelerated) return draw(canvas)
        blurred(canvas, RectF(box).apply { inset(-radius * 3, -radius * 3) }, radius, null, draw)
    }

    /** The bridge between two round shapes that are about to part or have just met. */
    protected fun goo(canvas: Canvas, x1: Float, r1: Float, x2: Float, r2: Float, y: Float, paint: Paint = fill, record: Path? = null) {
        val d = abs(x2 - x1)
        if (d <= abs(r1 - r2) || d > r1 + r2 + 9 * dp) return
        val touching = d < r1 + r2
        val u1 = if (touching) acos(((r1 * r1 + d * d - r2 * r2) / (2 * r1 * d)).coerceIn(-1f, 1f)) else 0f
        val u2 = if (touching) acos(((r2 * r2 + d * d - r1 * r1) / (2 * r2 * d)).coerceIn(-1f, 1f)) else 0f
        val most = acos(((r1 - r2) / d).coerceIn(-1f, 1f))
        val a1 = u1 + (most - u1) * SPREAD
        val a2 = (PI.toFloat() - u2 - (PI.toFloat() - u2 - most) * SPREAD)
        val ax = x1 + r1 * cos(a1); val ay = r1 * sin(a1)
        val bx = x2 + r2 * cos(a2); val by = r2 * sin(a2)
        val pull = min(SPREAD * 2.4f, abs(bx - ax) / (r1 + r2)) * min(1f, d * 2 / (r1 + r2))
        val h1 = r1 * pull
        val h2 = r2 * pull
        neck.rewind()
        neck.moveTo(ax, y - ay)
        neck.cubicTo(ax + h1 * sin(a1), y - ay + h1 * cos(a1), bx - h2 * sin(a2), y - by - h2 * cos(a2), bx, y - by)
        neck.lineTo(bx, y + by)
        neck.cubicTo(bx - h2 * sin(a2), y + by + h2 * cos(a2), ax + h1 * sin(a1), y + ay - h1 * cos(a1), ax, y + ay)
        neck.close()
        record?.addPath(neck)
        canvas.drawPath(neck, paint)
    }

    /**
     * Fills shapes that may touch or overlap. On a dark ground they get one common outline: the
     * same shapes, a little larger, lie underneath.
     */
    protected fun union(canvas: Canvas, area: RectF, dark: Boolean, fade: Float, draw: (Canvas, Float, Paint) -> Unit) {
        if (dark) {
            canvas.saveLayerAlpha(area.left - 2 * dp, area.top - 2 * dp, area.right + 2 * dp, area.bottom + 2 * dp, (0.42f * 255 * fade).toInt())
            shade.shader = null
            shade.color = 0xFF7A7A7A.toInt()
            draw(canvas, BORDER * dp, shade)
            canvas.restore()
        }
        fill.shader = null
        fill.color = chip.withAlpha(fade)
        draw(canvas, 0f, fill)
    }

    /** Black shapes that come within about [radius] of each other run together, as drops of water do. */
    protected fun melt(canvas: Canvas, area: RectF, radius: Float, draw: (Canvas) -> Unit) {
        if (radius < 0.6f || !canvas.isHardwareAccelerated) return draw(canvas)
        val room = RectF(area).apply { inset(-radius * 2, -radius * 2) }
        val ml = room.left.toInt(); val mt = room.top.toInt(); val mr = room.right.toInt() + 1; val mb = room.bottom.toInt() + 1
        if (mr <= ml || mb <= mt) return draw(canvas)
        val node = RenderNode("melt")
        node.setPosition(ml, mt, mr, mb)
        node.setRenderEffect(RenderEffect.createColorFilterEffect(MELT, RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL)))
        val recording = node.beginRecording()
        recording.translate(-room.left.toInt().toFloat(), -room.top.toInt().toFloat())
        draw(recording)
        node.endRecording()
        canvas.drawRenderNode(node)
    }

    protected fun outline(box: RectF, radius: Float) {
        val half = border.strokeWidth / 2
        edgeLine.rewind()
        edgeLine.addSmoothRect(RectF(box).apply { inset(half, half) }, (radius - half).coerceAtLeast(0f))
    }

    /** The edge of glass: a line of light, faint above and tinted below. */
    protected fun rim(canvas: Canvas, box: RectF, radius: Float, tint: Int, shine: Float, fade: Float) {
        outline(box, radius)
        border.shader = LinearGradient(
            0f, box.top, 0f, box.bottom,
            intArrayOf(0xFFFFFFFF.toInt().withAlpha(0.2f * fade), 0xFFFFFFFF.toInt().withAlpha(0.08f * fade), lighten(tint, 0.3f).withAlpha(shine * fade)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        border.alpha = 255
        canvas.drawPath(edgeLine, border)
    }

    /**
     * ( capsule ): the ends of the activities waiting on either side. Each is a piece of the very
     * outline of the capsule, moved outwards from under it.
     */
    protected open fun drawArcs(canvas: Canvas, p: BarPlace, fade: Float) {
        val r = rect.height() / 2
        val reach = (if (p.bottom) 7 else 5) * dp * hint.value
        val angle = if (p.bottom) 28f else 33f
        val alpha = hint.value.coerceIn(0f, 1f) * fade
        for (side in SIDES) {
            val cx = (if (side < 0) rect.left + r else rect.right - r) + side * reach
            val from = (if (side < 0) 180f else 0f) - angle
            fun stroke(width: Float, color: Int) {
                arc.strokeWidth = width * dp
                arc.color = color
                canvas.drawArc(cx - r, rect.top, cx + r, rect.bottom, from, angle * 2, false, arc)
            }
            if (p.bottom) stroke(1.8f, 0xFFFFFFFF.toInt().withAlpha(0.34f * alpha)) else {
                if (p.onDark) stroke(2.3f, 0xFF7A7A7A.toInt().withAlpha(0.42f * alpha))
                stroke(1.45f, 0xFF000000.toInt().withAlpha(alpha))
            }
        }
    }

    // endregion
    // region Touch

    protected enum class Grab { NONE, SPOT, CAPSULE, CARD, SEEK }

    protected var velocity: VelocityTracker? = null
    private fun obtainVelocity(): VelocityTracker = velocity ?: VelocityTracker.obtain().also { velocity = it }
    protected val slop = ViewConfiguration.get(context).scaledTouchSlop
    protected var grab = Grab.NONE
    protected var sheet: Sheet? = null
    protected var touchX = 0f
    protected var touchY = 0f
    protected var downX = 0f
    protected var downY = 0f
    protected var dragged = false
    protected var drag: BarContent.Drag? = null
    protected var held = false
    protected var target: LiveItem? = null

    /** The activity at [x] of the closed bar. */
    protected open fun itemAt(x: Float) = shown

    protected val hold = Runnable {
        held = true
        buzz(HapticFeedbackConstants.LONG_PRESS)
        if (grab == Grab.SPOT) host.onHoldSpot() else activate(second = true)
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility") // Taps end up in performClick.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x + origin.x
        val y = event.y + origin.y
        val vt = obtainVelocity()
        if (event.actionMasked == MotionEvent.ACTION_DOWN) vt.clear()
        vt.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_OUTSIDE -> { collapse(); stepAside() }
            MotionEvent.ACTION_DOWN -> {
                // Moves arrive as they happen rather than once a frame, or a busy phone would
                // mistake a quick swipe for a long press.
                requestUnbufferedDispatch(event)
                down(x, y)
            }
            MotionEvent.ACTION_MOVE -> move(x, y)
            MotionEvent.ACTION_UP -> { up(x, y); target = null }
            MotionEvent.ACTION_CANCEL -> { sheet?.content?.scrub = null; release(); target = null }
        }
        return true
    }

    protected fun down(x: Float, y: Float) {
        val p = place ?: return
        clipBounds = null
        downX = x; downY = y; touchX = x; touchY = y
        dragged = false; held = false
        sheet = if (expanded) sheets.firstOrNull { !it.closing && cardRect(p, it).contains(x, y) } else null
        val touched = sheet
        grab = when {
            items.isEmpty() -> if (p.spot || p.call || stays(p) != null) Grab.SPOT else Grab.NONE
            touched != null -> {
                val box = cardRect(p, touched)
                drag = touched.content.dragAt(x - box.left, y - box.top)
                if (drag != null) Grab.SEEK else Grab.CARD
            }
            expanded -> { collapse(); Grab.NONE }
            else -> Grab.CAPSULE
        }
        touched?.press?.to(1f, 0.22f, 0.1f)
        val popupId = autoExpandedId
        if (touched != null && popupId != null && touchingPopupId != popupId) {
            touchingPopupId = popupId
            host.onPopupTouched(popupId, true)
        }
        if (grab == Grab.CAPSULE) target = itemAt(x)
        if (grab == Grab.CAPSULE || grab == Grab.SPOT) postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
        if (grab == Grab.SEEK) touched?.content?.touchSeek(true)
        invalidate()
    }

    protected fun move(x: Float, y: Float) {
        if (grab == Grab.NONE || held) return
        touchX = x; touchY = y
        if (!dragged && max(abs(x - downX), abs(y - downY)) > slop) {
            dragged = true
            removeCallbacks(hold)
        }
        // The capsule itself does not follow the finger: it answers when the finger leaves.
        val bar = drag
        val touched = sheet
        val p = place
        if (grab == Grab.SEEK && bar != null && touched != null && p != null && (dragged || bar.live != null)) {
            val box = cardRect(p, touched)
            touched.content.scrub = bar.at(x - box.left)
            bar.live?.invoke(bar.at(x - box.left))
        }
        if (grab == Grab.CARD && dragged && touched != null) cardDragged(touched, y - downY)
        invalidate()
    }

    protected fun up(x: Float, y: Float) {
        val p = place ?: return
        val action = grab
        val touched = sheet
        val bar = drag
        val vt = obtainVelocity()
        vt.computeCurrentVelocity(1000)
        val speed = vt.xVelocity
        release()
        if (held) return
        val dx = x - downX
        val dy = y - downY
        val sideways = abs(dx) > abs(dy)
        val towardEdge = if (p.bottom) dy else -dy
        when (action) {
            Grab.NONE -> Unit
            Grab.SPOT -> if (!dragged) {
                if (!p.spot) return
                buzz(HapticFeedbackConstants.CONTEXT_CLICK)
                host.onSpot()
            } else if (!sideways && dy > 20 * dp) host.onPullDown()
            Grab.SEEK -> {
                if (touched == null || bar == null) return
                val fraction = bar.at(x - cardRect(p, touched).left)
                touched.content.scrub = null
                buzz(HapticFeedbackConstants.CLOCK_TICK)
                if (bar.live != null) bar.live.invoke(fraction) else touched.item.media?.let { it.controls.seek((fraction * it.durationMs).toLong()) }
            }
            Grab.CARD -> {
                if (touched == null) return
                val box = cardRect(p, touched)
                if (dragged) {
                    val flick = abs(speed) > 300 * dp && sign(speed) == sign(dx)
                    if (!sideways) {
                        cardFlung(towardEdge)
                    } else if (flick || abs(dx) > 28 * dp) {
                        buzz(HapticFeedbackConstants.CONTEXT_CLICK)
                        val item = touched.item
                        collapse()
                        if (item.kind == Kind.MESSAGE) host.dismiss(item)
                    }
                    return
                }
                val hit = touched.content.actionAt(x - box.left, y - box.top)
                if (hit != null) {
                    buzz(HapticFeedbackConstants.CONTEXT_CLICK)
                    hit()
                } else if (touched.item.kind != Kind.PANEL) {
                    host.open(touched.item, box)
                    collapse()
                }
            }
            Grab.CAPSULE -> {
                val item = shown ?: return
                val flick = abs(speed) > 300 * dp && sign(speed) == sign(dx)
                when {
                    small -> {
                        buzz(HapticFeedbackConstants.CONTEXT_CLICK)
                        reduce(false)
                    }
                    !dragged -> if (p.bottom && content.onPillButton(item, x - capsuleRect(p).left, capsuleRect(p).width())) {
                        buzz(HapticFeedbackConstants.CONTEXT_CLICK)
                        item.media?.controls?.toggle()
                    } else performClick()
                    sideways && (flick || abs(dx) > 28 * dp) -> if (items.size > 1) swipe(forward = dx < 0) else putAway(item)
                    !sideways && towardEdge > 14 * dp -> putAway(item)
                    !sideways && towardEdge < -20 * dp -> performClick()
                }
            }
        }
    }

    /** A finger moves an open card by [dy]. */
    protected open fun cardDragged(sheet: Sheet, dy: Float) = Unit

    /** A card was swiped up or down; [towardEdge] is positive where the bar lives. */
    protected open fun cardFlung(towardEdge: Float) {
        if (towardEdge > 24 * dp) collapse()
    }

    /** The same as swiping the open card upwards. */
    fun flick() = cardFlung(if (place?.bottom == true) -48 * dp else 48 * dp)

    protected open fun release() {
        removeCallbacks(hold)
        clearPopupTouch()
        sheet?.run { content.touchSeek(false); press.to(0f, 0.34f, 0.3f) }
        sheet = null
        drag = null
        grab = Grab.NONE
        invalidate()
    }

    protected open fun swipe(forward: Boolean) {
        if (items.size < 2) return
        buzz(HapticFeedbackConstants.CONTEXT_CLICK)
        host.swipe(items.first(), if (forward) items[1] else items.last(), forward)
    }

    /** Whatever is still going on only gets small; just passing messages go for good. */
    protected fun putAway(item: LiveItem) {
        buzz(HapticFeedbackConstants.CONTEXT_CLICK)
        if (item.kind.transient) host.dismiss(item) else reduce(true)
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (items.isEmpty()) return false
        buzz(HapticFeedbackConstants.CONTEXT_CLICK)
        if (small) reduce(false) else activate(second = false)
        return true
    }

    /** What a tap does, or a long press for the [second] action. */
    protected fun activate(second: Boolean) {
        val p = place ?: return
        if (p.tapOpensApp == second) {
            if (expanded) collapse() else expand()
        } else {
            (target ?: shown)?.let { host.open(it, capsuleRect(p)) }
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Button"
    }

    protected fun buzz(effect: Int) {
        if (place?.haptics == true && (target ?: sheet?.item ?: shown)?.haptics != false) performHapticFeedback(effect)
    }

    override fun onDetachedFromWindow() {
        clearPopupTouch()
        removeCallbacks(hold)
        removeCallbacks(speakAgain)
        script.clear()
        lastFrame = 0L
        velocity?.recycle()
        velocity = null
        super.onDetachedFromWindow()
    }

    // endregion

    companion object {
        const val MEDIA_BG_DEFAULT = -1
        const val MEDIA_BG_NONE = 0
        const val MEDIA_BG_COVER = 1
        const val MEDIA_BG_BLURRED_COVER = 2
        const val MEDIA_BG_WAVES = 3
        const val MEDIA_BG_GRADIENT = 4
        internal const val MAX_CARDS = 3
        internal const val BORDER = 1.1f
        private const val SPREAD = 0.5f

        /** Makes everything that is more than half covered solid, and the rest nothing. */
        private val MELT = ColorMatrixColorFilter(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 24f, -11.5f * 255))

        internal val SIDES = floatArrayOf(-1f, 1f)
        internal val ALERT = listOf(26f to 0.07f, 16f to 0.12f, 8f to 0.2f, 3f to 0.55f)

        /** Corner of an open card and space between two of them, in dp. */
        internal const val CORNER = 27f
        internal const val GAP = 6

        fun of(style: Style, context: Context, host: Host): BarView = when (style) {
            Style.COLOR -> BarView(context, host)
            Style.ONE -> OneBarView(context, host)
            Style.ORIGIN -> OriginBarView(context, host)
            Style.HARMONY -> HarmonyBarView(context, host)
            Style.IOS -> IslandBarView(context, host)
        }

        /** A hole near the middle sits inside the capsule; one in a corner is left alone. */
        fun cameraInCapsule(p: BarPlace): RectF? =
            p.camera?.takeIf { !p.bottom && abs(it.centerX() - p.screenWidth / 2f) < p.screenWidth * 0.08f }
    }
}

fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

/** From [a] to [b], both opaque. */
fun blend(a: Int, b: Int, t: Float): Int {
    fun mix(shift: Int) = lerp((a shr shift and 255).toFloat(), (b shr shift and 255).toFloat(), t.coerceIn(0f, 1f)).toInt() shl shift
    return 0xFF000000.toInt() or mix(16) or mix(8) or mix(0)
}

fun Int.withAlpha(alpha: Float) = (this and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)

fun hueShift(color: Int, degrees: Float): Int {
    val hsv = FloatArray(3)
    Color.colorToHSV(color, hsv)
    hsv[0] = (hsv[0] + degrees + 360f) % 360f
    return Color.HSVToColor(hsv)
}

/** Safe clamp when dynamic screen bounds can be smaller than the preferred minimum width. */
fun Float.clampWidth(min: Float, max: Float): Float = if (max < min) max.coerceAtLeast(0f) else coerceIn(min, max)
