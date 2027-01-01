/*
 * Copyright (C) 2026 Alai CLO
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.alaicapsule

import android.app.AlertDialog
import android.app.StatusBarManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.UserHandle
import android.provider.Settings
import android.text.InputType
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import androidx.compose.ui.geometry.Rect as ComposeRect
import com.android.internal.util.lunaris.LunarisBarSettings
import com.android.systemui.animation.ActivityTransitionAnimator
import com.android.systemui.animation.TransitionAnimator
import com.android.systemui.islandevents.model.IslandEventOwner
import com.android.systemui.res.R
import com.android.systemui.statusbar.featurepods.popups.data.repository.LunarisBarTransitionState
import com.android.systemui.statusbar.featurepods.popups.shared.DynamicIslandFeatureSettings
import com.android.systemui.statusbar.featurepods.popups.shared.DynamicIslandFeatureSettings.readDynamicIslandFeatureEnabled
import com.android.systemui.statusbar.featurepods.popups.ui.model.NotificationReplyModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipId
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupContentModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.SystemEventKind
import com.android.systemui.statusbar.notification.interruption.PeekMuteNotificationsSuppressor
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * SystemUI window host driving DynamicBarALL's five-style capsule renderer from
 * Lunaris Bar's existing [PopupChipModel] streams and settings keys.
 */
class AlaiCapsuleHost(
    private val anchorView: View,
    private val isKeyguard: Boolean,
    private val onIslandBoundsChanged: (Rect) -> Unit,
    private val onIslandActiveChanged: (Boolean) -> Unit,
    private val onIslandSwipeBoundsChanged: ((ComposeRect?, Boolean) -> Unit)?,
    private val onMediaControlPopupVisibilityChanged: (Boolean) -> Unit,
) : BarView.Host {

    private val context: Context = anchorView.context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windows: WindowManager = context.getSystemService(WindowManager::class.java)
    private val wallpaperManager: WallpaperManager? =
        runCatching { context.getSystemService(WallpaperManager::class.java) }.getOrNull()
    private val powerManager: PowerManager? =
        runCatching { context.getSystemService(PowerManager::class.java) }.getOrNull()
    private val statusBarManager: StatusBarManager? =
        runCatching { context.getSystemService(StatusBarManager::class.java) }.getOrNull()
    private val mapper = AlaiCapsuleMapper(context, ::showInlineReply)

    private var config: AlaiCapsuleConfig = AlaiCapsuleConfig.read(context)
    private var style: Style = config.style
    private var densityDpi: Int = context.resources.configuration.densityDpi
    private var view: BarView? = null
    private var viewAttached = false
    private var frosts: List<Frost> = emptyList()
    private var attached = false
    private var destroyed = false
    private var collapseForShade = false
    private var statusBarVisible = true
    private var latestChips: List<PopupChipModel.Shown> = emptyList()
    private var chipById: Map<String, PopupChipModel.Shown> = emptyMap()
    private var mediaTransitionChip: PopupChipModel.Shown? = null
    private var eventTransitionChip: PopupChipModel.Shown? = null
    private var orderedIds = ArrayList<String>()
    private val turnById = HashMap<String, Int>()
    private val knownTransientIds = HashSet<String>()
    private var darkWallpaper: Boolean? = null
    private var touchable: List<Rect>? = null
    private val room = Rect()
    private val publishedCoverage = Rect()
    private var lastActive = false
    private var lastMediaPopupShown = false
    private var replyDialog: AlertDialog? = null
    private var replyChip: PopupChipModel.Shown? = null
    private val transitionOwners = HashMap<String, Any>()
    private val arrivalPulse = Runnable {
        if (!destroyed) view?.pulseArrival()
    }

    private val params =
        WindowManager.LayoutParams(
                0,
                0,
                // Stay above TYPE_NOTIFICATION_SHADE so lockscreen status bar icons never paint over the capsule.
                WindowManager.LayoutParams.TYPE_STATUS_BAR_SUB_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT,
            )
            .apply {
                gravity = Gravity.TOP or Gravity.START
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
                title = if (isKeyguard) "AlaiCapsuleKeyguard" else "AlaiCapsule"
                windowAnimations = 0
            }

    private val settingsObserver =
        object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                if (!destroyed) refresh()
            }
        }

    private val wallpaperListener =
        WallpaperManager.OnColorsChangedListener { _, _ ->
            darkWallpaper = null
            if (!destroyed) refresh()
        }

    private val componentCallbacks =
        object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                if (destroyed) return
                val nextDpi = newConfig.densityDpi
                if (nextDpi != densityDpi) {
                    densityDpi = nextDpi
                    restyle(config.style)
                }
                refresh()
            }

            override fun onLowMemory() {
                mapper.trim()
            }
        }

    fun attach() {
        if (attached || destroyed) return
        attached = true
        config = AlaiCapsuleConfig.read(context)
        style = config.style
        densityDpi = context.resources.configuration.densityDpi
        ensureOverlay()
        val resolver = context.contentResolver
        for (key in
            listOf(
                LunarisBarSettings.KEY,
                LunarisBarSettings.ALTERNATIVE_MEDIA,
                DynamicIslandFeatureSettings.LOCKSCREEN,
                DynamicIslandFeatureSettings.DISABLE_IN_LANDSCAPE,
                DynamicIslandFeatureSettings.HIDE_NOTIFICATION_CONTENT_ON_LOCKSCREEN,
                DynamicIslandFeatureSettings.SHOW_LYRICS,
                PeekMuteNotificationsSuppressor.MUTE_NOTIFICATIONS_SETTING,
            )) {
            runCatching {
                resolver.registerContentObserver(
                    Settings.System.getUriFor(key),
                    false,
                    settingsObserver,
                    UserHandle.USER_ALL,
                )
            }
        }
        runCatching {
            wallpaperManager?.addOnColorsChangedListener(wallpaperListener, mainHandler)
        }
        runCatching { context.registerComponentCallbacks(componentCallbacks) }
        refresh()
    }

    fun detach() {
        if (destroyed) return
        destroyed = true
        attached = false
        replyDialog?.dismiss()
        replyDialog = null
        replyChip?.onNotificationPopupReplyChanged?.invoke(false)
        replyChip = null
        runCatching { context.contentResolver.unregisterContentObserver(settingsObserver) }
        runCatching { wallpaperManager?.removeOnColorsChangedListener(wallpaperListener) }
        runCatching { context.unregisterComponentCallbacks(componentCallbacks) }
        mainHandler.removeCallbacks(arrivalPulse)
        transitionOwners.values.forEach(LunarisBarTransitionState::clear)
        transitionOwners.clear()
        removeOverlay()
        mapper.trim()
        publishCoverage(Rect(), false, null, false)
    }

    fun update(
        chips: List<PopupChipModel.Shown>,
        collapseForShade: Boolean,
        isStatusBarVisible: Boolean,
        mediaTransitionChip: PopupChipModel.Shown?,
        eventTransitionChip: PopupChipModel.Shown?,
    ) {
        this.latestChips = chips
        this.collapseForShade = collapseForShade
        this.statusBarVisible = isStatusBarVisible
        this.mediaTransitionChip = mediaTransitionChip
        this.eventTransitionChip = eventTransitionChip
        if (attached && !destroyed) refresh()
    }

    private fun ensureOverlay() {
        if (view != null) return
        // Frost windows live below BarView so cross-window blur sits under the card.
        frosts = runCatching { List(3) { Frost(context, windows) } }.getOrDefault(emptyList())
        val created = BarView.of(style, context, this)
        view = created
        touchable = null
        runCatching {
            windows.addView(created, params)
            viewAttached = true
        }.onFailure {
            viewAttached = false
        }
    }

    private fun removeOverlay() {
        val current = view
        view = null
        if (current != null && viewAttached) {
            runCatching { windows.removeViewImmediate(current) }
        }
        viewAttached = false
        frosts.forEach(Frost::close)
        frosts = emptyList()
        touchable = null
    }

    private fun restyle(newStyle: Style) {
        val old = view
        old?.collapse()
        style = newStyle
        frosts.forEach(Frost::hide)
        if (old != null && viewAttached) {
            runCatching { windows.removeViewImmediate(old) }
        }
        viewAttached = false
        val created = BarView.of(newStyle, context, this)
        created.origin.set(params.x, params.y)
        view = created
        touchable = null
        runCatching {
            windows.addView(created, params)
            viewAttached = true
        }.onFailure {
            viewAttached = false
        }
    }

    private fun refresh() {
        val latest = AlaiCapsuleConfig.read(context)
        val prevStyle = style
        config = latest
        if (latest.style != prevStyle) {
            restyle(latest.style)
        }
        val currentView = view ?: return
        val screenOn = powerManager?.isInteractive ?: true
        val place = measure(latest)
        val landscape = place.screenWidth > place.screenHeight
        val hidden =
            !screenOn ||
                collapseForShade ||
                (!isKeyguard && !statusBarVisible) ||
                (isKeyguard && !latest.lockscreenEnabled) ||
                (!isKeyguard && latest.disableInLandscape && landscape)

        val reach = min(place.screenHeight, (600 * context.resources.displayMetrics.density).toInt())
        val top = if (place.bottom) place.screenHeight - reach else 0
        room.set(0, top, place.screenWidth, top + reach)
        moveWindow(room)

        currentView.place(
            place.copy(
                spot = false,
                call = false,
                still = !isKeyguard && !hidden && !landscape && latest.style == Style.IOS && latest.iosIdle,
            )
        )

        if (hidden) {
            chipById = emptyMap()
            orderedIds.clear()
            currentView.show(emptyList())
            publishCoverage(Rect(), false, null, false)
            if (!isKeyguard && !collapseForShade && screenOn && !(latest.disableInLandscape && landscape)) {
                publishTransitionTargets(latestChips, emptyList())
            } else {
                clearTransitionTargets()
            }
            return
        }

        val mapped = ArrayList<Pair<PopupChipModel.Shown, LiveItem>>(latestChips.size)
        for (chip in latestChips) {
            if (!latest.mediaMini && chip.chipId == PopupChipId.MediaControl) continue
            if (
                latest.notificationsMuted &&
                    (chip.popupContent as? PopupContentModel.SystemEvent)?.kind ==
                        SystemEventKind.Notification
            ) {
                continue
            }
            val item =
                mapper.map(
                    chip = chip,
                    hideLockscreenContent =
                        isKeyguard && latest.hideNotificationContentOnLockscreen,
                    showLyrics = latest.showLyrics,
                    settings = latest.settings,
                ) ?: continue
            val visibleItem =
                if (isKeyguard && item.kind == Kind.MESSAGE) {
                    item.covered ?: continue
                } else {
                    item
                }
            mapped += chip to visibleItem
        }
        chipById = mapped.associate { (chip, item) -> item.id to chip }
        val activeIds = mapped.mapTo(HashSet()) { it.second.id }
        turnById.keys.retainAll(activeIds)
        knownTransientIds.retainAll(activeIds)
        for ((_, item) in mapped) {
            if (item.kind.transient && knownTransientIds.add(item.id)) {
                // Newly arrived transient events (charging, notifications, status) surface first,
                // while subsequent updates keep the user's swiped order.
                turnById[item.id] = (turnById.values.minOrNull() ?: 0) - 1
            }
        }

        val sorted =
            mapped
                .map { it.second }
                .sortedWith(
                    compareBy<LiveItem> { turnById[it.id] ?: 0 }
                        .thenByDescending { it.kind.transient }
                        .thenByDescending { it.kind.rank }
                )
        orderedIds.clear()
        sorted.mapTo(orderedIds) { it.id }

        val autoPopupId =
            if (isKeyguard) {
                null
            } else {
                mapped
                    .firstOrNull { (chip, item) ->
                        chip.isPopupShown && item.kind == Kind.MESSAGE
                    }
                    ?.second
                    ?.id
            }
        currentView.show(sorted, autoPopupId)
        publishTransitionTargets(latestChips, sorted)
    }

    fun onTargetRequested() {
        if (destroyed || isKeyguard) return
        mainHandler.removeCallbacks(arrivalPulse)
        mainHandler.postDelayed(arrivalPulse, 240L)
    }

    private fun clearTransitionTargets() {
        if (transitionOwners.isEmpty()) return
        transitionOwners.values.forEach(LunarisBarTransitionState::clear)
        transitionOwners.clear()
    }

    private fun measure(cfg: AlaiCapsuleConfig): BarPlace {
        val density = context.resources.displayMetrics.density
        val metrics = windows.maximumWindowMetrics
        val bounds = metrics.bounds
        val insets = metrics.windowInsets
        val statusBottom = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val navTop = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        val display =
            anchorView.display
                ?: runCatching {
                        context
                            .getSystemService(DisplayManager::class.java)
                            ?.getDisplay(Display.DEFAULT_DISPLAY)
                    }
                    .getOrNull()
        val cutout = display?.cutout
        val camera =
            cfg.eye.place(
                cameraOf(cutout, density),
                bounds.width().toFloat(),
                statusBottom.toFloat(),
                density,
                cfg.eyeWideAdj,
                cfg.eyeHighAdj,
            )
        return BarPlace(
            screenWidth = bounds.width(),
            screenHeight = bounds.height(),
            statusBottom = statusBottom,
            navigationTop = navTop,
            camera = camera,
            bottom = isKeyguard,
            locked = isKeyguard,
            extraWidth = cfg.extraWidthPx,
            shiftX = if (isKeyguard) 0f else cfg.shiftXPx,
            shiftY = if (isKeyguard) 0f else cfg.shiftYPx,
            haptics = cfg.haptics,
            tapOpensApp = cfg.tapOpensApp,
            spot = false,
            autoOpen = cfg.autoOpen,
            onDark = isDarkBehind(),
            cards = cfg.oneCards,
            grey = cfg.oneGrey,
            glow = cfg.originGlow,
            still = !isKeyguard && cfg.style == Style.IOS && cfg.iosIdle,
            call = false,
            mediaBackground = cfg.mediaBackground,
            equalizer = cfg.equalizer,
            rotateArtwork = cfg.rotateArtwork,
        )
    }

    private fun isDarkBehind(): Boolean {
        if (!isKeyguard) {
            return context.resources.configuration.isNightModeActive
        }
        return darkWallpaper
            ?: run {
                val colors =
                    runCatching {
                            wallpaperManager?.getWallpaperColors(WallpaperManager.FLAG_LOCK)
                                ?: wallpaperManager?.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                        }
                        .getOrNull()
                (colors == null ||
                        colors.colorHints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT == 0)
                    .also { darkWallpaper = it }
            }
    }

    private fun moveWindow(to: Rect) {
        val current = view ?: return
        if (!viewAttached) return
        if (
            params.x == to.left &&
                params.y == to.top &&
                params.width == to.width() &&
                params.height == to.height()
        ) {
            return
        }
        params.x = to.left
        params.y = to.top
        params.width = to.width()
        params.height = to.height()
        current.origin.set(to.left, to.top)
        runCatching { windows.updateViewLayout(current, params) }
        current.invalidate()
    }

    private fun publishCoverage(
        coverage: Rect,
        active: Boolean,
        swipeBounds: ComposeRect?,
        mediaPopupShown: Boolean,
    ) {
        val displayId = anchorView.display?.displayId ?: context.displayId
        if (!isKeyguard) {
            setTopCapsuleBounds(displayId, coverage)
        }
        if (active && lastActive != active) {
            lastActive = active
            onIslandActiveChanged(true)
        }
        if (publishedCoverage != coverage) {
            publishedCoverage.set(coverage)
            onIslandBoundsChanged(Rect(coverage))
        }
        if (!active && lastActive != active) {
            lastActive = active
            onIslandActiveChanged(false)
        }
        onIslandSwipeBoundsChanged?.invoke(swipeBounds, false)
        if (lastMediaPopupShown != mediaPopupShown) {
            lastMediaPopupShown = mediaPopupShown
            onMediaControlPopupVisibilityChanged(mediaPopupShown)
        }
    }

    private fun publishTransitionTargets(
        chips: List<PopupChipModel.Shown>,
        items: List<LiveItem>,
    ) {
        val display = anchorView.display ?: return
        val currentView = view ?: return
        val itemById = items.associateBy { it.id }
        val activeKeys = HashSet<String>()
        val candidates = buildList {
            addAll(chips)
            mediaTransitionChip?.let { add(it) }
            eventTransitionChip?.let { add(it) }
        }
        for (chip in candidates) {
            if (!config.mediaMini && chip.chipId == PopupChipId.MediaControl) continue
            val media = (chip.popupContent as? PopupContentModel.Media)?.model
            val pkg = chip.sourcePackageName ?: media?.packageName ?: continue
            val userId = chip.sourceUserId ?: media?.sourceUserId ?: continue
            if (pkg.isEmpty() || (userId < 0 && userId != UserHandle.USER_ALL)) continue
            val key = "${chip.chipId.value}|$pkg|$userId"
            if (!activeKeys.add(key)) continue
            val targetF = currentView.restingTargetRect(itemById[chip.chipId.value]) ?: continue
            val bounds = Rect().apply { targetF.roundOut(this) }
            val owner = transitionOwners.getOrPut(key) { Any() }
            LunarisBarTransitionState.update(
                owner,
                setOf(IslandEventOwner(pkg, userId)),
                display.displayId,
                display.rotation,
                bounds,
                requestMediaArrival = true,
            )
        }
        val it = transitionOwners.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.key !in activeKeys) {
                LunarisBarTransitionState.clear(entry.value)
                it.remove()
            }
        }
    }

    private fun launchControllerFor(bounds: RectF): ActivityTransitionAnimator.Controller? {
        if (bounds.isEmpty || !anchorView.isShown) return null
        val root = anchorView.rootView as? ViewGroup ?: return null
        return object : ActivityTransitionAnimator.Controller {
            override var transitionContainer = root
            override val isLaunching = true
            override val transitionCookie =
                if (ActivityTransitionAnimator.shellMigrationEnabled()) {
                    ActivityTransitionAnimator.TransitionCookie("AlaiCapsule_${UUID.randomUUID()}")
                } else {
                    null
                }

            override fun createAnimatorState() =
                TransitionAnimator.State(
                    top = bounds.top.roundToInt(),
                    bottom = bounds.bottom.roundToInt(),
                    left = bounds.left.roundToInt(),
                    right = bounds.right.roundToInt(),
                    topCornerRadius = bounds.height() / 2f,
                    bottomCornerRadius = bounds.height() / 2f,
                )
        }
    }

    private fun showInlineReply(title: String, reply: NotificationReplyModel) {
        if (destroyed || !reply.isAvailable()) return
        replyDialog?.dismiss()
        replyChip?.onNotificationPopupReplyChanged?.invoke(false)
        val activeChip =
            chipById.values.firstOrNull {
                (it.popupContent as? PopupContentModel.SystemEvent)?.reply === reply
            }
        replyChip = activeChip
        activeChip?.onNotificationPopupReplyChanged?.invoke(true)
        val input =
            EditText(context).apply {
                hint = context.getString(R.string.alai_capsule_reply_hint)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                val pad = (20 * context.resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
            }
        val dialog =
            AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(title)
                .setView(input)
                .setNegativeButton(R.string.alai_capsule_cancel, null)
                .setPositiveButton(R.string.alai_capsule_send) { _, _ ->
                    val text = input.text?.toString()?.trim().orEmpty()
                    if (text.isNotEmpty() && !reply.submit(text)) {
                        Toast.makeText(
                                context,
                                R.string.lunaris_bar_send_reply,
                                Toast.LENGTH_SHORT,
                            )
                            .show()
                    }
                }
                .create()
        dialog.window?.apply {
            setType(WindowManager.LayoutParams.TYPE_STATUS_BAR_SUB_PANEL)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        }
        dialog.setOnDismissListener {
            if (replyDialog === dialog) {
                replyDialog = null
                replyChip?.onNotificationPopupReplyChanged?.invoke(false)
                replyChip = null
            }
        }
        replyDialog = dialog
        runCatching { dialog.show() }
            .onFailure {
                if (replyDialog === dialog) {
                    replyDialog = null
                    replyChip?.onNotificationPopupReplyChanged?.invoke(false)
                    replyChip = null
                }
            }
    }

    // region BarView.Host

    override fun onAreas(areas: List<Rect>, settled: Boolean) {
        val current = view ?: return
        current.visibility = if (areas.isEmpty() && settled) View.INVISIBLE else View.VISIBLE
        val local = areas.map { Rect(it).apply { offset(-room.left, -room.top) } }
        if (local != touchable) {
            val root = current.rootSurfaceControl
            if (root == null) {
                current.post { if (!destroyed) onAreas(areas, settled) }
            } else {
                val region = Region()
                local.forEach { region.op(it, Region.Op.UNION) }
                runCatching { root.setTouchableRegion(region) }
                touchable = local
            }
        }
        val coverage = Rect()
        if (!collapseForShade) {
            areas.forEach { coverage.union(it) }
        }
        val swipeRect =
            coverage
                .takeIf { !it.isEmpty && !current.expanded && !collapseForShade && !isKeyguard }
                ?.let {
                    ComposeRect(
                        it.left.toFloat(),
                        it.top.toFloat(),
                        it.right.toFloat(),
                        it.bottom.toFloat(),
                    )
                }
        val active =
            areas.isNotEmpty() ||
                (!isKeyguard && !collapseForShade && statusBarVisible && config.style == Style.IOS && config.iosIdle)
        val mediaShown =
            current.expanded &&
                latestChips.any { it.chipId == PopupChipId.MediaControl }
        publishCoverage(coverage, active, swipeRect, mediaShown)
    }

    override fun onGlass(panes: List<BarView.Pane>): Boolean {
        val wanted = if (config.glass && !collapseForShade) panes else emptyList()
        frosts.drop(wanted.size).forEach(Frost::hide)
        return wanted.isNotEmpty() &&
            frosts.size >= wanted.size &&
            wanted.zip(frosts).all { (pane, frost) -> frost.follow(pane.area, pane.radius) }
    }

    override fun open(item: LiveItem, from: RectF) {
        val chip = chipById[item.id] ?: return
        mapper.open(chip, from) { launchControllerFor(it) }
    }

    override fun dismiss(item: LiveItem) {
        val chip = chipById[item.id] ?: return
        (chip.dismissNotification ?: chip.dismiss).invoke()
    }

    override fun onPopupDismissed(id: String) {
        chipById[id]?.hidePopup?.invoke()
    }

    override fun onPopupTouched(id: String, touching: Boolean) {
        chipById[id]?.onNotificationPopupTouchChanged?.invoke(touching)
    }

    override fun onSpot() = Unit

    override fun onPullDown() {
        runCatching { statusBarManager?.expandNotificationsPanel() }
    }

    override fun swipe(from: LiveItem, to: LiveItem, forward: Boolean) {
        val ids = orderedIds.toMutableList()
        if (ids.size < 2) return
        if (forward) {
            val head = ids.removeAt(0)
            ids.add(head)
        } else {
            val tail = ids.removeAt(ids.lastIndex)
            ids.add(0, tail)
        }
        turnById.clear()
        ids.forEachIndexed { index, id -> turnById[id] = index }
        refresh()
    }

    // endregion

    companion object {
        private val topBoundsByDisplay = ConcurrentHashMap<Int, MutableStateFlow<Rect>>()

        fun topCapsuleBounds(displayId: Int): StateFlow<Rect> =
            topBoundsByDisplay.getOrPut(displayId) { MutableStateFlow(Rect()) }.asStateFlow()

        private fun setTopCapsuleBounds(displayId: Int, bounds: Rect) {
            val flow = topBoundsByDisplay.getOrPut(displayId) { MutableStateFlow(Rect()) }
            if (flow.value != bounds) {
                flow.value = Rect(bounds)
            }
        }
    }
}
