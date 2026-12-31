/*
 * Copyright (C) 2026 Alai CLO
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.alaicapsule

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.os.SystemClock
import android.util.LruCache
import com.android.internal.util.lunaris.LunarisBarSettings
import com.android.systemui.animation.ActivityTransitionAnimator
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.islandevents.shared.LiveActivityType
import com.android.systemui.islandevents.shared.LiveStage
import com.android.systemui.res.R
import com.android.systemui.statusbar.featurepods.info.shared.model.InfoModel
import com.android.systemui.statusbar.featurepods.media.shared.model.MediaControlChipModel
import com.android.systemui.statusbar.featurepods.popups.shared.model.PopupActionModel
import com.android.systemui.statusbar.featurepods.popups.shared.model.PopupActionRole
import com.android.systemui.statusbar.featurepods.popups.ui.model.BluetoothBatteryComponent
import com.android.systemui.statusbar.featurepods.popups.ui.model.NotificationReplyModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipId
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupContentModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.SystemEventKind
import com.android.systemui.statusbar.featurepods.screenrecord.shared.model.ScreenRecordPopupModel
import kotlin.math.max
import kotlin.math.roundToInt

/** Maps every Lunaris Bar [PopupChipModel.Shown] subtype into [LiveItem] for DynamicBarALL views. */
class AlaiCapsuleMapper(
    private val context: Context,
    private val onReply: (title: String, reply: NotificationReplyModel) -> Unit,
) {
    private val iconPx = max(64, (56 * context.resources.displayMetrics.density).roundToInt())
    private val bitmapCache =
        object : LruCache<Int, Bitmap>(32) {
            override fun sizeOf(key: Int, value: Bitmap): Int = 1
        }
    private var lastTorchLevel: Float = 1f

    fun trim() {
        bitmapCache.evictAll()
    }

    fun map(
        chip: PopupChipModel.Shown,
        hideLockscreenContent: Boolean,
        showLyrics: Boolean,
        settings: LunarisBarSettings,
    ): LiveItem? {
        val raw =
            when (val content = chip.popupContent) {
                is PopupContentModel.Media -> mapMedia(chip, content.model, showLyrics)
                is PopupContentModel.SystemEvent ->
                    mapSystemEvent(chip, content, hideLockscreenContent, settings)
                is PopupContentModel.ScreenRecord -> mapScreenRecord(chip, content.model)
                is PopupContentModel.Flashlight -> mapFlashlight(chip, content)
                is PopupContentModel.Stopwatch -> mapStopwatch(chip, content)
                is PopupContentModel.Alarm -> mapAlarm(chip, content)
                is PopupContentModel.LiveScore -> mapLiveScore(chip, content)
                is PopupContentModel.Info -> mapInfo(chip, content)
                PopupContentModel.None -> mapIndicator(chip)
            } ?: return null
        val featureKey = featureKeyFor(chip) ?: return raw
        val prefix = "feature_$featureKey"
        val haptics = settings.enabled("${prefix}_haptics", true)
        val hideLead = settings.integer("${prefix}_left_content", 0, 0, 2) == 2
        val hideTrail = settings.integer("${prefix}_right_content", 0, 0, 3) == 3
        val covered = raw.covered?.copy(haptics = haptics, hideLead = hideLead, hideTrail = hideTrail)
        return raw.copy(haptics = haptics, hideLead = hideLead, hideTrail = hideTrail, covered = covered)
    }

    private fun featureKeyFor(chip: PopupChipModel.Shown): String? =
        when (val content = chip.popupContent) {
            is PopupContentModel.Media -> null
            is PopupContentModel.ScreenRecord -> "screenrecord"
            is PopupContentModel.Flashlight -> "flashlight"
            is PopupContentModel.Stopwatch -> "stopwatch"
            is PopupContentModel.Alarm -> "alarm"
            is PopupContentModel.LiveScore -> "livescore"
            is PopupContentModel.Info ->
                when (content.model) {
                    is InfoModel.Weather -> "weather"
                    is InfoModel.WeatherAlert -> "weatheralert"
                    is InfoModel.Calendar -> "calendar"
                    is InfoModel.Steps -> "steps"
                }
            is PopupContentModel.SystemEvent ->
                when (content.kind) {
                    SystemEventKind.Charging -> "charging"
                    SystemEventKind.Unlock -> "unlock"
                    SystemEventKind.Bluetooth -> "bluetooth"
                    SystemEventKind.Hotspot -> "hotspot"
                    SystemEventKind.Vpn -> "vpn"
                    SystemEventKind.Ringer -> "ringer"
                    SystemEventKind.Call -> "call"
                    SystemEventKind.Notification -> "notification"
                    SystemEventKind.Ongoing -> "ongoing"
                    SystemEventKind.Timer -> "timer"
                    SystemEventKind.Recording -> "recording"
                    SystemEventKind.NowPlaying -> "nowplaying"
                    SystemEventKind.RecentApps -> "recentapps"
                    SystemEventKind.Dnd -> null
                }
            PopupContentModel.None ->
                when (chip.chipId) {
                    PopupChipId.AvControlsIndicator -> "privacy"
                    PopupChipId.ShareScreenPrivacyIndicator -> "screenshare"
                    else -> null
                }
        }

    fun open(
        chip: PopupChipModel.Shown,
        from: RectF,
        makeLaunchController: (RectF) -> ActivityTransitionAnimator.Controller?,
    ) {
        when (val content = chip.popupContent) {
            is PopupContentModel.Media -> {
                val media = content.model
                val launch = media.openAppFromIsland
                if (launch != null) {
                    launch(makeLaunchController(from))
                } else {
                    media.openApp?.invoke()
                }
            }
            is PopupContentModel.Info -> content.onOpen?.invoke()
            is PopupContentModel.Alarm -> content.model.onOpen?.invoke()
            is PopupContentModel.Stopwatch -> content.model.onOpen?.invoke()
            is PopupContentModel.LiveScore -> content.model.onOpen?.invoke()
            is PopupContentModel.SystemEvent -> {
                content.actions.firstOrNull { it.role == PopupActionRole.OpenApp }?.onClick?.invoke()
                    ?: chip.showPopup()
            }
            else -> chip.showPopup()
        }
    }

    private fun mapMedia(
        chip: PopupChipModel.Shown,
        model: MediaControlChipModel,
        showLyrics: Boolean,
    ): LiveItem {
        val artworkBitmap = bitmapFromIcon(model.artworkIcon, 320)
        val art = artworkBitmap?.let(Art::of)
        val appBitmap = bitmapFromIcon(model.appIcon, iconPx)
        val extras = model.customActions.filter { it.action != null }.take(2)
        val extra1 =
            extras.getOrNull(0)?.let { action ->
                MediaExtra(
                    icon = action.icon?.let { drawableToBitmap(it, iconPx) },
                    glyph = R.drawable.g_heart,
                    run = { action.action?.run() },
                )
            }
        val extra2 =
            extras.getOrNull(1)?.let { action ->
                MediaExtra(
                    icon = action.icon?.let { drawableToBitmap(it, iconPx) },
                    glyph = R.drawable.g_add,
                    run = { action.action?.run() },
                )
            }
        val controls =
            object : MediaControls {
                override fun toggle() {
                    model.playOrPause?.action?.run()
                }

                override fun next() {
                    model.nextAction?.action?.run()
                }

                override fun previous() {
                    model.previousAction?.action?.run()
                }

                override fun seek(positionMs: Long) {
                    model.seekTo?.invoke(positionMs)
                }
            }
        val media =
            Media(
                playing = model.isPlaying,
                positionMs = model.positionMs.coerceAtLeast(0L),
                durationMs = model.durationMs.coerceAtLeast(0L),
                updatedAt =
                    if (model.positionUpdateTimeMs > 0L) model.positionUpdateTimeMs
                    else SystemClock.elapsedRealtime(),
                speed = model.playbackSpeed.takeIf { it > 0f } ?: 1f,
                controls = controls,
                extra = extra1,
                output = model.openOutput,
                device = model.appName,
                extra2 = extra2,
            )
        val title = model.songName?.toString().orEmpty().ifBlank { model.appName.orEmpty() }
        val lyricLine =
            if (showLyrics) {
                activeSyncedLyric(model.syncedLyrics, model.currentPositionMs())
                    ?: model.lyrics
                        ?.lineSequence()
                        ?.map { it.trim() }
                        ?.firstOrNull { it.isNotEmpty() }
            } else {
                null
            }
        val subtitle = lyricLine ?: model.artistName?.toString().orEmpty()
        return LiveItem(
            id = chip.chipId.value,
            kind = Kind.MUSIC,
            title = title,
            text = subtitle,
            pkg = model.packageName ?: chip.sourcePackageName,
            icon = if (art == null) appBitmap else null,
            badge = appBitmap,
            glyph = R.drawable.g_notes,
            art = art,
            accent = art?.accent ?: BLUE,
            media = media,
        )
    }

    private fun mapSystemEvent(
        chip: PopupChipModel.Shown,
        event: PopupContentModel.SystemEvent,
        hideLockscreenContent: Boolean,
        settings: LunarisBarSettings,
    ): LiveItem {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val iconBitmap = bitmapFromIcon(event.icon, iconPx)
        val imageBitmap = bitmapFromIcon(event.image, 256)
        val appBitmap = bitmapFromIcon(event.appIcon, iconPx)
        val baseTitle = event.title.ifBlank { event.appName.orEmpty() }

        return when (event.kind) {
            SystemEventKind.Charging -> {
                val details =
                    event.chargingDetails.joinToString(" · ") { "${it.value}${it.unit}" }
                val sub = listOf(event.text, details).filter { it.isNotBlank() }.joinToString(" · ")
                val level = event.prominentText ?: chip.chipText.orEmpty()
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.STATUS,
                    title = baseTitle,
                    text = sub,
                    short = level,
                    glyph = R.drawable.g_bolt,
                    accent = GREEN,
                    progress = event.progress,
                    actions = mapActions(event.actions, Kind.STATUS),
                    ttlMs = 6000L,
                )
            }
            SystemEventKind.Unlock ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.STATUS,
                    title = baseTitle,
                    text = event.text,
                    glyph = R.drawable.g_lock,
                    accent = GREEN,
                    ttlMs = 2500L,
                )
            SystemEventKind.Bluetooth -> {
                val showBattery = settings.enabled("feature_bluetooth_show_battery", true)
                val batterySummary =
                    if (showBattery) {
                        event.bluetoothBatteries.joinToString(" · ") { part ->
                            val prefix =
                                when (part.component) {
                                    BluetoothBatteryComponent.LeftEarbud -> "L"
                                    BluetoothBatteryComponent.RightEarbud -> "R"
                                    BluetoothBatteryComponent.Case -> "Case"
                                }
                            "$prefix ${part.level}%"
                        }
                    } else {
                        ""
                    }
                val sub =
                    listOf(event.text, batterySummary).filter { it.isNotBlank() }.joinToString(" · ")
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.STATUS,
                    title = baseTitle,
                    text = sub,
                    short = if (showBattery) event.prominentText.orEmpty() else "",
                    icon = imageBitmap ?: iconBitmap,
                    glyph = R.drawable.g_headset,
                    accent = BLUE,
                    progress = if (showBattery) event.progress else null,
                    actions = mapActions(event.actions, Kind.STATUS),
                    ttlMs = 5000L,
                )
            }
            SystemEventKind.Hotspot ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.SYSTEM,
                    title = baseTitle,
                    text = event.text,
                    short = chip.chipText.orEmpty(),
                    glyph = R.drawable.g_wifi,
                    accent = GREEN,
                    actions = mapActions(event.actions, Kind.SYSTEM),
                )
            SystemEventKind.Vpn ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.SYSTEM,
                    title = baseTitle,
                    text = event.text,
                    glyph = R.drawable.g_lock,
                    accent = BLUE,
                    actions = mapActions(event.actions, Kind.SYSTEM),
                )
            SystemEventKind.Ringer -> {
                val glyph =
                    when (event.ringerMode) {
                        AudioManager.RINGER_MODE_SILENT -> R.drawable.g_bell_off
                        AudioManager.RINGER_MODE_VIBRATE -> R.drawable.g_vibrate
                        else -> R.drawable.g_bell
                    }
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.STATUS,
                    title = baseTitle,
                    text = event.text,
                    glyph = glyph,
                    accent = if (event.ringerMode == AudioManager.RINGER_MODE_SILENT) LiveItem.CALL_RED else BLUE,
                    actions = mapActions(event.actions, Kind.STATUS),
                    ttlMs = 3500L,
                )
            }
            SystemEventKind.Dnd ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.SYSTEM,
                    title = baseTitle,
                    text = event.text,
                    glyph = R.drawable.g_moon,
                    accent = VIOLET,
                    actions = mapActions(event.actions, Kind.SYSTEM),
                )
            SystemEventKind.Call -> {
                val callClock =
                    (chip.callStartTimeMs ?: event.callStartTimeMs)
                        ?.takeIf { it > 0L }
                        ?.let { startWall ->
                            val elapsedBase = nowElapsed - (nowWall - startWall).coerceAtLeast(0L)
                            Clock(elapsedBase, countDown = false)
                        }
                val liveActions = mapActions(event.actions, Kind.CALL)
                val full =
                    LiveItem(
                        id = chip.chipId.value,
                        kind = Kind.CALL,
                        title = baseTitle,
                        text = event.text.ifBlank { event.prominentText.orEmpty() },
                        pkg = chip.sourcePackageName,
                        icon = if (event.callHasCallerImage) iconBitmap else null,
                        badge = appBitmap,
                        glyph = R.drawable.g_call,
                        accent = if (event.callRecordingActive) LiveItem.CALL_RED else GREEN,
                        clock = callClock,
                        actions = liveActions,
                        alert = chip.requiresFullIsland,
                    )
                full.copy(
                    covered =
                        if (hideLockscreenContent) {
                            full.copy(
                                title = event.appName ?: baseTitle,
                                text = event.prominentText.orEmpty(),
                                icon = appBitmap,
                            )
                        } else {
                            full
                        }
                )
            }
            SystemEventKind.Notification -> {
                val count = chip.notificationCount ?: 1
                val short =
                    when {
                        event.progress != null -> "${(event.progress.coerceIn(0f, 1f) * 100).toInt()}%"
                        count > 1 -> count.toString()
                        else -> baseTitle
                    }
                val actions = buildList {
                    event.reply?.takeIf { it.isAvailable() }?.let { reply ->
                        add(
                            LiveAction(
                                label = reply.label,
                                glyph = R.drawable.g_reply,
                                color = BLUE,
                                run = { onReply(baseTitle, reply) },
                            )
                        )
                    }
                    addAll(mapActions(event.actions, Kind.MESSAGE))
                }
                val full =
                    LiveItem(
                        id = chip.chipId.value,
                        kind = Kind.MESSAGE,
                        title = baseTitle,
                        text = event.text,
                        pkg = chip.sourcePackageName,
                        short = short,
                        icon = imageBitmap ?: iconBitmap ?: appBitmap,
                        badge = appBitmap,
                        glyph = R.drawable.g_note,
                        accent = BLUE,
                        progress =
                            when {
                                event.indeterminate -> LiveItem.BUSY
                                else -> event.progress
                            },
                        actions = actions,
                        ttlMs = chip.autoPopupDurationMs.takeIf { it > 0L } ?: 4500L,
                    )
                val covered =
                    if (hideLockscreenContent) {
                        full.copy(
                            title = event.appName ?: context.getString(R.string.alai_capsule_title),
                            text = context.getString(R.string.alai_capsule_covered),
                            short = if (count > 1) count.toString() else "",
                            icon = appBitmap,
                            actions = emptyList(),
                        )
                    } else {
                        full
                    }
                full.copy(covered = covered)
            }
            SystemEventKind.Ongoing -> {
                val live = event.live
                val isNav = live?.type == LiveActivityType.Navigation
                val isJourney =
                    live?.type == LiveActivityType.Delivery || live?.type == LiveActivityType.Ride
                val stage = live?.content?.stage
                val stops =
                    if (stage != null || isJourney) listOf(0.33f, 0.66f) else emptyList()
                val stageProgress =
                    when (stage) {
                        LiveStage.Confirmed,
                        LiveStage.Finding -> 0.16f
                        LiveStage.Preparing,
                        LiveStage.PickingUp -> 0.42f
                        LiveStage.OnTheWay,
                        LiveStage.InTrip -> 0.72f
                        LiveStage.Delivered,
                        LiveStage.Arrived -> 1.0f
                        null -> null
                    }
                val tracker = live?.trackerIcon?.let { drawableToBitmap(it, iconPx) }
                val progress =
                    when {
                        event.progress != null -> event.progress
                        live?.progress != null -> live.progress
                        stageProgress != null -> stageProgress
                        event.indeterminate || live?.indeterminate == true -> LiveItem.BUSY
                        else -> null
                    }
                val extraParts =
                    listOfNotNull(
                        event.text.takeIf { it.isNotBlank() },
                        live?.content?.plate?.takeIf { it.isNotBlank() },
                        live?.content?.pin?.takeIf { it.isNotBlank() }?.let { "PIN $it" },
                        live?.content?.arrival?.takeIf { it.isNotBlank() && it != event.prominentText },
                    )
                val glyph =
                    when {
                        isNav -> R.drawable.g_nav
                        live?.type == LiveActivityType.Ride -> R.drawable.g_car
                        else -> R.drawable.g_flag
                    }
                val accent =
                    when {
                        isNav -> GREEN
                        live?.type == LiveActivityType.Delivery -> ORANGE
                        else -> BLUE
                    }
                LiveItem(
                    id = chip.chipId.value,
                    kind =
                        when {
                            isNav -> Kind.NAVIGATION
                            progress != null || isJourney -> Kind.PROGRESS
                            else -> Kind.SYSTEM
                        },
                    title = baseTitle,
                    text = extraParts.distinct().joinToString(" · "),
                    pkg = chip.sourcePackageName,
                    short =
                        event.prominentText
                            ?: live?.content?.eta
                            ?: live?.content?.distance
                            ?: chip.chipText.orEmpty(),
                    icon = iconBitmap ?: appBitmap,
                    badge = appBitmap,
                    glyph = glyph,
                    accent = accent,
                    progress = progress,
                    stops = stops,
                    tracker = tracker,
                    actions = mapActions(event.actions, if (isNav) Kind.NAVIGATION else Kind.PROGRESS),
                    headline = isNav || live != null,
                )
            }
            SystemEventKind.Timer -> {
                val endElapsed =
                    event.timerEndElapsedRealtimeMs?.takeIf { it > 0L }
                        ?: event.timerEndTimeMs
                            ?.takeIf { it > 0L }
                            ?.let { nowElapsed + (it - nowWall) }
                val clock =
                    when {
                        event.timerPaused && event.timerRemainingMs != null ->
                            Clock(nowElapsed, countDown = true, paused = event.timerRemainingMs.coerceAtLeast(0L))
                        endElapsed != null -> Clock(endElapsed, countDown = true)
                        else -> null
                    }
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.TIMER,
                    title = baseTitle,
                    text = event.text,
                    pkg = chip.sourcePackageName,
                    icon = iconBitmap,
                    glyph = R.drawable.g_timer,
                    accent = ORANGE,
                    clock = clock,
                    total = event.timerOriginalDurationMs ?: 0L,
                    actions = mapActions(event.actions, Kind.TIMER),
                )
            }
            SystemEventKind.Recording -> {
                val pausedAt = event.recordingPausedAtMs
                val startWall = event.recordingStartTimeMs
                val clock =
                    when {
                        pausedAt != null && startWall != null ->
                            Clock(
                                nowElapsed,
                                countDown = false,
                                paused = (pausedAt - startWall - event.recordingPausedDurationMs).coerceAtLeast(0L),
                            )
                        startWall != null && startWall > 0L ->
                            Clock(
                                nowElapsed -
                                    (nowWall - startWall - event.recordingPausedDurationMs).coerceAtLeast(0L),
                                countDown = false,
                            )
                        else -> null
                    }
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.TIMER,
                    title = baseTitle,
                    text = event.text,
                    pkg = chip.sourcePackageName,
                    glyph = R.drawable.g_record,
                    accent = LiveItem.CALL_RED,
                    clock = clock,
                    recorder = true,
                    actions = mapActions(event.actions, Kind.TIMER),
                )
            }
            SystemEventKind.NowPlaying ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.STATUS,
                    title = baseTitle,
                    text = event.text,
                    pkg = chip.sourcePackageName,
                    icon = iconBitmap,
                    glyph = R.drawable.g_notes,
                    accent = BLUE,
                    actions = mapActions(event.actions, Kind.STATUS),
                    ttlMs = 6000L,
                )
            SystemEventKind.RecentApps ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.SYSTEM,
                    title = context.getString(R.string.alai_capsule_recent_apps),
                    text = event.text,
                    short = chip.chipText.orEmpty(),
                    glyph = R.drawable.g_tile,
                    accent = BLUE,
                    apps =
                        event.recentApps.take(5).map { app ->
                            LiveAction(
                                label = app.label,
                                icon = app.icon?.let { drawableToBitmap(it, iconPx) },
                                run = app.onOpen,
                            )
                        },
                )
        }
    }

    private fun mapScreenRecord(
        chip: PopupChipModel.Shown,
        model: ScreenRecordPopupModel,
    ): LiveItem =
        when (model) {
            is ScreenRecordPopupModel.Starting ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.TIMER,
                    title = context.getString(R.string.alai_capsule_screen_record_starting, model.secondsUntilStarted),
                    short = "${model.secondsUntilStarted}s",
                    glyph = R.drawable.g_record,
                    accent = LiveItem.CALL_RED,
                    recorder = true,
                )
            is ScreenRecordPopupModel.Recording ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.TIMER,
                    title = context.getString(R.string.alai_capsule_screen_record_active),
                    glyph = R.drawable.g_record,
                    accent = LiveItem.CALL_RED,
                    recorder = true,
                    clock = Clock(model.startElapsedRealtimeMs, countDown = false),
                    actions =
                        listOf(
                            LiveAction(
                                label = context.getString(R.string.alai_capsule_screen_record_stop),
                                glyph = R.drawable.g_stop,
                                color = LiveItem.CALL_RED,
                                run = model.stopRecording,
                            )
                        ),
                )
        }

    private fun mapFlashlight(
        chip: PopupChipModel.Shown,
        content: PopupContentModel.Flashlight,
    ): LiveItem {
        val model = content.model
        val maxLevel = model.maxLevel?.takeIf { it > 1 }
        val slider =
            if (maxLevel != null && model.level != null) {
                val frac = (model.level.toFloat() / maxLevel).coerceIn(0f, 1f)
                lastTorchLevel = frac
                Slider(frac) { next ->
                    val clamped = next.coerceIn(0f, 1f)
                    lastTorchLevel = clamped
                    val level = (clamped * maxLevel).roundToInt().coerceIn(1, maxLevel)
                    model.setLevelTemporary(level)
                    model.setLevel(level)
                }
            } else {
                null
            }
        return LiveItem(
            id = chip.chipId.value,
            kind = Kind.TORCH,
            title = context.getString(R.string.alai_capsule_flashlight),
            text = model.strengthPercent?.let { "$it%" }.orEmpty(),
            short = model.strengthPercent?.let { "$it%" }.orEmpty(),
            glyph = R.drawable.g_torch,
            accent = ORANGE,
            slider = slider,
            toggle = Toggle(on = true, color = ORANGE, flip = model.turnOff),
            actions =
                listOf(
                    LiveAction(
                        label = context.getString(R.string.alai_capsule_flashlight_off),
                        glyph = R.drawable.g_power,
                        color = ORANGE,
                        run = model.turnOff,
                    )
                ),
        )
    }

    private fun mapStopwatch(
        chip: PopupChipModel.Shown,
        content: PopupContentModel.Stopwatch,
    ): LiveItem {
        val model = content.model
        val pausedMs =
            if (!model.isRunning) {
                (SystemClock.elapsedRealtime() - model.baseElapsedRealtimeMs).coerceAtLeast(0L)
            } else {
                null
            }
        return LiveItem(
            id = chip.chipId.value,
            kind = Kind.TIMER,
            title = model.title,
            text = model.subtitle.orEmpty(),
            pkg = model.sourcePackageName ?: chip.sourcePackageName,
            icon = bitmapFromIcon(model.icon, iconPx),
            glyph = R.drawable.g_stopwatch,
            accent = ORANGE,
            clock = Clock(model.baseElapsedRealtimeMs, countDown = false, paused = pausedMs),
            actions = mapActions(model.actions, Kind.TIMER),
        )
    }

    private fun mapAlarm(
        chip: PopupChipModel.Shown,
        content: PopupContentModel.Alarm,
    ): LiveItem {
        val model = content.model
        return LiveItem(
            id = chip.chipId.value,
            kind = Kind.ALARM,
            title = model.title,
            text = listOf(model.dayText, model.fullTimeText).filter { it.isNotBlank() }.joinToString(" · "),
            short = model.chipTimeText,
            glyph = R.drawable.g_alarm,
            accent = ORANGE,
            alert = chip.requiresFullIsland,
            actions = mapActions(model.actions, Kind.ALARM),
        )
    }

    private fun mapLiveScore(
        chip: PopupChipModel.Shown,
        content: PopupContentModel.LiveScore,
    ): LiveItem {
        val model = content.model
        return LiveItem(
            id = chip.chipId.value,
            kind = Kind.PROGRESS,
            title = model.title ?: model.appName,
            text = model.subtitle.orEmpty(),
            pkg = model.sourcePackageName ?: chip.sourcePackageName,
            short = model.score,
            icon = bitmapFromIcon(model.icon, iconPx),
            glyph = R.drawable.g_flag,
            accent = GREEN,
            headline = true,
        )
    }

    private fun mapInfo(
        chip: PopupChipModel.Shown,
        content: PopupContentModel.Info,
    ): LiveItem =
        when (val info = content.model) {
            is InfoModel.Weather -> {
                val range =
                    listOfNotNull(
                            info.low?.let { "L:$it" },
                            info.high?.let { "H:$it" },
                        )
                        .joinToString(" ")
                val sub = listOf(info.condition, range).filter { it.isNotBlank() }.joinToString(" · ")
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.SYSTEM,
                    title = info.temperature,
                    text = sub,
                    short = info.temperature,
                    icon = info.icon?.let { drawableToBitmap(it, iconPx) },
                    glyph = R.drawable.g_sun,
                    accent = BLUE,
                )
            }
            is InfoModel.WeatherAlert ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.STATUS,
                    title = info.title,
                    text = listOfNotNull(info.description, info.source).filter { it.isNotBlank() }.joinToString(" · "),
                    glyph = R.drawable.g_bell,
                    accent = if (info.isSevere) LiveItem.CALL_RED else ORANGE,
                    alert = info.isSevere,
                    actions =
                        listOfNotNull(
                            content.onDismissAlert?.let {
                                LiveAction(context.getString(R.string.alai_capsule_cancel), R.drawable.g_close, run = it)
                            }
                        ),
                )
            is InfoModel.Calendar -> {
                val next = info.entries.firstOrNull()
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.SYSTEM,
                    title = next?.title ?: info.today.toString(),
                    text = next?.time.orEmpty(),
                    short = next?.time.orEmpty(),
                    glyph = R.drawable.g_alarm,
                    accent = BLUE,
                )
            }
            is InfoModel.Steps ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.SYSTEM,
                    title = context.getString(R.string.alai_capsule_steps, info.count),
                    short = info.count.toString(),
                    glyph = R.drawable.g_flag,
                    accent = GREEN,
                )
        }

    private fun mapIndicator(chip: PopupChipModel.Shown): LiveItem? =
        when (chip.chipId) {
            PopupChipId.AvControlsIndicator ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.SYSTEM,
                    title = context.getString(R.string.alai_capsule_camera_mic),
                    text = chip.contentDescription.orEmpty(),
                    glyph = R.drawable.g_record,
                    accent = GREEN,
                )
            PopupChipId.ShareScreenPrivacyIndicator ->
                LiveItem(
                    id = chip.chipId.value,
                    kind = Kind.SYSTEM,
                    title = context.getString(R.string.alai_capsule_screen_sharing),
                    text = chip.contentDescription.orEmpty(),
                    glyph = R.drawable.g_cast,
                    accent = LiveItem.CALL_RED,
                )
            else -> null
        }

    private fun mapActions(actions: List<PopupActionModel>, kind: Kind): List<LiveAction> =
        actions.mapNotNull { action ->
            if (action.role == PopupActionRole.OpenApp && kind != Kind.CALL) return@mapNotNull null
            val glyph =
                when (action.role) {
                    PopupActionRole.AnswerCall -> R.drawable.g_call
                    PopupActionRole.EndCall -> R.drawable.g_call_end
                    PopupActionRole.CallSpeaker -> R.drawable.g_sound
                    PopupActionRole.CallMute -> R.drawable.g_mute
                    PopupActionRole.CallRecord -> R.drawable.g_record
                    PopupActionRole.CallMessage -> R.drawable.g_reply
                    PopupActionRole.PauseRecording -> R.drawable.g_pause
                    PopupActionRole.ResumeRecording -> R.drawable.g_play
                    PopupActionRole.StopRecording -> R.drawable.g_stop
                    else -> 0
                }
            val color =
                when (action.role) {
                    PopupActionRole.AnswerCall -> GREEN
                    PopupActionRole.EndCall,
                    PopupActionRole.StopRecording -> LiveItem.CALL_RED
                    PopupActionRole.CallRecord -> if (action.emphasized) LiveItem.CALL_RED else 0
                    else -> 0
                }
            LiveAction(
                label = action.label,
                glyph = glyph,
                color = color,
                active = action.emphasized,
                run = action.onClick,
            )
        }

    private fun bitmapFromIcon(icon: Icon?, size: Int): Bitmap? =
        when (icon) {
            is Icon.Loaded -> drawableToBitmap(icon.drawable, size)
            is Icon.Resource ->
                runCatching {
                        context.getDrawable(icon.resId)?.let { drawableToBitmap(it, size) }
                    }
                    .getOrNull()
            null -> null
        }

    private fun drawableToBitmap(drawable: Drawable, size: Int): Bitmap? {
        if (drawable is BitmapDrawable) {
            val existing = drawable.bitmap
            if (existing != null && !existing.isRecycled && existing.width > 0 && existing.height > 0) {
                return existing
            }
        }
        val key = System.identityHashCode(drawable) * 31 + size
        bitmapCache.get(key)?.let { cached ->
            if (!cached.isRecycled) return cached
        }
        val safeSize = size.coerceIn(16, 512)
        val bitmap =
            runCatching {
                    Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888).also { bmp ->
                        val canvas = Canvas(bmp)
                        val oldBounds = drawable.copyBounds()
                        drawable.setBounds(0, 0, safeSize, safeSize)
                        drawable.draw(canvas)
                        drawable.bounds = oldBounds
                    }
                }
                .getOrNull() ?: return null
        bitmapCache.put(key, bitmap)
        return bitmap
    }

    private fun activeSyncedLyric(lrc: String?, positionMs: Long): String? {
        if (lrc.isNullOrBlank()) return null
        var bestMs = -1L
        var bestText: String? = null
        for (raw in lrc.lineSequence()) {
            val match = LRC_LINE_REGEX.matchEntire(raw.trim()) ?: continue
            val min = match.groupValues[1].toLongOrNull() ?: continue
            val sec = match.groupValues[2].toLongOrNull() ?: continue
            val fracRaw = match.groupValues[3]
            val fracMs =
                when (fracRaw.length) {
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    3 -> fracRaw.toLongOrNull() ?: 0L
                    else -> 0L
                }
            val timeMs = min * 60_000L + sec * 1_000L + fracMs
            val text = match.groupValues[4].trim()
            if (text.isNotEmpty() && timeMs <= positionMs && timeMs >= bestMs) {
                bestMs = timeMs
                bestText = text
            }
        }
        return bestText
    }

    private companion object {
        val LRC_LINE_REGEX = Regex("""^\[(\d+):(\d{2})(?:[.:](\d{1,3}))?]\s*(.*)$""")
        const val BLUE = 0xFF3B82F6.toInt()
        const val GREEN = 0xFF34C759.toInt()
        const val ORANGE = 0xFFFF9500.toInt()
        const val VIOLET = 0xFF8B5CF6.toInt()
    }
}
