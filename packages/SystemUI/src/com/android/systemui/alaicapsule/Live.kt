package com.android.systemui.alaicapsule

import android.app.PendingIntent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** What a live activity is about. A higher [rank] is shown first. */
enum class Kind(val rank: Int, val transient: Boolean = false) {
    /** The quick panel, which is there only while its card is open. */
    PANEL(200, transient = true),
    STATUS(100, transient = true),
    ALARM(95),
    CALL(90),
    MESSAGE(85, transient = true),
    TIMER(70),
    NAVIGATION(65),
    MUSIC(60),
    PROGRESS(40),
    /** Something the phone keeps doing in the background, such as a hotspot. */
    SYSTEM(30),
    TORCH(20),
}

class LiveAction(
    val label: String,
    val glyph: Int = 0,
    val color: Int = 0,
    /** A switch that is on. */
    val active: Boolean = false,
    /** An app's own icon, instead of a symbol. */
    val icon: Bitmap? = null,
    val run: () -> Unit,
)

/** The switch at the end of a card. */
class Toggle(val on: Boolean, val color: Int, val flip: () -> Unit)

/** A level the user drags, from 0 to 1. */
class Slider(val value: Float, val set: (Float) -> Unit)

interface MediaControls {
    fun toggle()
    fun next()
    fun previous()
    fun seek(positionMs: Long)
}

/** The button a player adds of its own, usually "like". */
class MediaExtra(val icon: Bitmap?, val glyph: Int = 0, val run: () -> Unit)

class Media(
    val playing: Boolean,
    private val positionMs: Long,
    val durationMs: Long,
    private val updatedAt: Long,
    private val speed: Float,
    val controls: MediaControls,
    val extra: MediaExtra? = null,
    /** Opens the choice of speaker or headphones. */
    val output: (() -> Unit)? = null,
    /** Name of the headphones or speaker it plays on, or null for the phone itself. */
    val device: String? = null,
    /** A second button of the player's own, for looks that have room for it. */
    val extra2: MediaExtra? = null,
) {
    fun position(now: Long = SystemClock.elapsedRealtime()): Long {
        val moved = if (playing) ((now - updatedAt) * speed).toLong() else 0L
        val position = (positionMs + moved).coerceAtLeast(0)
        return if (durationMs > 0) position.coerceAtMost(durationMs) else position
    }
}

/** A clock running up from, or down to, [base] on the elapsedRealtime scale, or standing still at [paused]. */
class Clock(val base: Long, val countDown: Boolean, val paused: Long? = null) {
    fun millis(now: Long = SystemClock.elapsedRealtime()) =
        paused ?: (if (countDown) base - now else now - base).coerceAtLeast(0)

    /** Milliseconds since the seconds last changed. */
    fun sinceTick(now: Long = SystemClock.elapsedRealtime()): Long {
        if (paused != null) return Long.MAX_VALUE
        val ms = millis(now)
        return if (countDown) (1000 - ms % 1000) % 1000 else ms % 1000
    }
}

data class LiveItem(
    val id: String,
    val kind: Kind,
    val title: String,
    val text: String = "",
    val pkg: String? = null,
    /** Text at the right end of the capsule; clocks, media and progress have their own. */
    val short: String = "",
    val icon: Bitmap? = null,
    /** The app's icon, when [icon] or [art] already show something else. */
    val badge: Bitmap? = null,
    val glyph: Int = 0,
    /** The symbol of the notification itself, white, for parts of the system that have no icon worth showing. */
    val mark: Bitmap? = null,
    val art: Art? = null,
    val accent: Int = 0xFFFFFFFF.toInt(),
    /** From 0 to 1, or [BUSY] when nobody knows how long it will take. */
    val progress: Float? = null,
    /** Where on the way from 0 to 1 the stops are, and what travels along it. */
    val stops: List<Float> = emptyList(),
    val tracker: Bitmap? = null,
    val clock: Clock? = null,
    /** What a countdown started from, in milliseconds. */
    val total: Long = 0,
    val media: Media? = null,
    val actions: List<LiveAction> = emptyList(),
    /** Apps and the volume of the quick panel. */
    val apps: List<LiveAction> = emptyList(),
    val slider: Slider? = null,
    val toggle: Toggle? = null,
    /** Needs attention: the card glows in its colour all around. */
    val alert: Boolean = false,
    /** The title is the news itself, such as an arrival time, and takes the colour. */
    val headline: Boolean = false,
    /** A sound recorder, which shows its wave. */
    val recorder: Boolean = false,
    val open: PendingIntent? = null,
    val ttlMs: Long = 0,
    /** What may be seen of a message while the phone is locked: which app it comes from, or nothing at all. */
    val covered: LiveItem? = null,
    val haptics: Boolean = true,
    val hideLead: Boolean = false,
    val hideTrail: Boolean = false,
) {
    /** How far along it is, for the ring of the reduced bar. */
    fun share(): Float? = when {
        progress != null -> progress
        clock != null && clock.countDown && total > 0 -> (clock.millis().toFloat() / total).coerceIn(0f, 1f)
        media != null && media.durationMs > 0 -> media.position().toFloat() / media.durationMs
        else -> null
    }

    companion object {
        const val BUSY = -1f
        const val CALL_RED = 0xFFF4392F.toInt()
    }
}

/** The live activities known right now. Main thread only. */
class LiveCenter(
    private val schedule: (Long, Runnable) -> Unit = Handler(Looper.getMainLooper()).let { h -> { ms, r -> h.postDelayed(r, ms) } },
) {
    /** The user reorders activities by swiping: lower [turn]s come first. */
    private class Entry(val item: LiveItem, val order: Long, var turn: Int = 0)

    private val entries = HashMap<String, Entry>()
    private var counter = 0L
    var onChange: (() -> Unit)? = null

    /** Whether the user has a card open, so that nothing disappears under their finger. */
    var cardOpen = false

    fun put(item: LiveItem) {
        val old = entries[item.id]
        val entry = Entry(item, old?.order ?: counter++, old?.turn ?: 0)
        entries[item.id] = entry
        if (item.ttlMs > 0) schedule(item.ttlMs) { expire(entry) }
        onChange?.invoke()
    }

    private fun expire(entry: Entry) {
        if (entries[entry.item.id] !== entry) return
        if (cardOpen) schedule(1500) { expire(entry) } else remove(entry.item.id)
    }

    operator fun get(id: String) = entries[id]?.item

    fun remove(id: String) {
        if (entries.remove(id) != null) onChange?.invoke()
    }

    fun ids(prefix: String) = entries.keys.filter { it.startsWith(prefix) }

    fun removeAll(prefix: String) = ids(prefix).forEach(::remove)

    /** Swipe to the next activity: [first] goes to the back of the row. */
    fun next(first: String) {
        val entry = entries[first] ?: return
        if (entry.item.kind.transient) return remove(first)
        entry.turn = (entries.values.maxOfOrNull { it.turn } ?: 0) + 1
        onChange?.invoke()
    }

    /** Swipe to the previous activity: [last] comes to the front, over [first]. */
    fun previous(last: String, first: String) {
        val entry = entries[last] ?: return
        entry.turn = (entries.values.minOfOrNull { it.turn } ?: 0) - 1
        if (entries[first]?.item?.kind?.transient == true) remove(first) else onChange?.invoke()
    }

    /** Activities in display order, without those that the app in the [foreground] already shows better itself. */
    fun visible(foreground: String? = null): List<LiveItem> = entries.values
        .filter { it.item.pkg == null || it.item.pkg != foreground || it.item.kind !in ON_SCREEN }
        .sortedWith(
            compareByDescending<Entry> { it.item.kind.transient }
                .thenBy { it.turn }
                .thenByDescending { it.item.kind.rank }
                .thenByDescending { it.order },
        )
        .map { it.item }

    companion object {
        /** The one shown by the real bar; the preview in the settings has its own. */
        val shared by lazy { LiveCenter() }

        /** Downloads and timers are not here: apps start them and then show something else. */
        private val ON_SCREEN = setOf(Kind.MUSIC, Kind.NAVIGATION, Kind.CALL)
    }
}

/** A countdown shows the second it is in the middle of, so it reaches zero only when it ends. */
fun formatClock(clock: Clock, ticksAgo: Int = 0): String {
    val back = if (clock.countDown) ticksAgo else -ticksAgo
    return formatClock((clock.millis() + (if (clock.countDown && clock.paused == null) 999 else 0) + back * 1000L).coerceAtLeast(0))
}

fun formatClock(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = total / 60 % 60
    val s = total % 60
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (h > 0) "$h:${two(m)}:${two(s)}" else "${two(m)}:${two(s)}"
}
