/*
 * Copyright (C) 2026 Lunaris CLO
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.wm.shell.splitscreen

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityManager.RunningTaskInfo
import android.app.ActivityOptions
import android.app.ActivityTaskManager.INVALID_TASK_ID
import android.app.IActivityTaskManager
import android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD
import android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN
import android.app.WindowConfiguration.WINDOWING_MODE_MULTI_WINDOW
import android.app.WindowConfiguration.WINDOWING_MODE_UNDEFINED
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Handler
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.SurfaceControl
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
import android.view.WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
import android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
import android.view.WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION
import android.view.WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY
import android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.window.TaskSnapshot
import android.window.TaskSnapshotManager
import android.window.WindowContainerTransaction
import com.android.wm.shell.R
import com.android.wm.shell.RootTaskDisplayAreaOrganizer
import com.android.wm.shell.ShellTaskOrganizer
import com.android.wm.shell.common.DisplayController
import com.android.wm.shell.common.ShellExecutor
import com.android.wm.shell.common.pip.PipUtils
import com.android.wm.shell.splitscreen.SplitScreenController.EXIT_REASON_FULLSCREEN_SHORTCUT
import com.android.wm.shell.splitscreen.SplitScreenController.EXIT_REASON_UNKNOWN
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Manages Split Screen Workbench mode:
 * - Top-shelf layout (up to 5 angled recent/split app cards above a rounded active app frame)
 * - Left-shelf layout ("Switch layout": up to 5 3D-tilted cards stacked on the left edge)
 * - Blurred active wallpaper backdrop behind the active task and shelf
 * - Simultaneous shrink-to-shelf + enlarge-from-behind app-switch animation
 * - Bottom-right curved corner drag-to-resize affordance
 * - Workbench three-dot menu (Switch to full screen, Switch layout, Replace app, Close app)
 */
class SplitWorkbenchController(
    private val context: Context,
    private val splitScreenController: SplitScreenController,
    private val taskOrganizer: ShellTaskOrganizer,
    private val displayController: DisplayController,
    private val rootTdaOrganizer: RootTaskDisplayAreaOrganizer,
    private val activityTaskManager: IActivityTaskManager,
    private val mainExecutor: ShellExecutor,
    private val mainHandler: Handler,
) {
    enum class LayoutMode {
        TOP_SHELF,
        LEFT_SHELF,
    }

    data class WorkbenchApp(
        var taskId: Int,
        val packageName: String,
        val label: CharSequence,
        val icon: Drawable?,
        val userId: Int,
        var snapshot: Bitmap? = null,
    )

    private val ioExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "SplitWorkbenchIO").apply { isDaemon = true }
        }
    private val generation = AtomicInteger(0)
    private val tmpTx = SurfaceControl.Transaction()

    private var windowManager: WindowManager? = null
    private var wallpaperBackdrop: WorkbenchWallpaperBackdrop? = null

    // Separate lightweight overlay windows so touches inside the active app go directly to the app.
    private var shelfWindowView: FrameLayout? = null
    private var handleWindowView: ThreeDotHandleView? = null
    private var cornerWindowView: WorkbenchCornerHandleView? = null
    private var menuBackdropView: FrameLayout? = null
    private var transitionOverlayView: FrameLayout? = null

    private val shelfCardViews = ArrayList<WorkbenchShelfCardView>()
    private val shelfCardRects = ArrayList<Rect>()

    private var activeApp: WorkbenchApp? = null
    private val shelfApps = ArrayList<WorkbenchApp>()

    var isActive: Boolean = false
        private set

    private var layoutMode: LayoutMode = LayoutMode.TOP_SHELF
    private var displayWidth = 0
    private var displayHeight = 0
    private var statusBarInset = 0
    private var navBarInset = 0

    private val activeBounds = Rect()
    private val dragStartBounds = Rect()
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var customWidthRatio = 1f
    private var customHeightRatio = 1f
    private var isSwitching = false
    private var activeLeash: SurfaceControl? = null
    private var activeMenuShowing = false

    private var onStateChangedListener: ((Boolean) -> Unit)? = null

    fun setOnStateChangedListener(listener: (Boolean) -> Unit) {
        onStateChangedListener = listener
    }

    /**
     * Enters Workbench mode from split screen:
     * [activeTask] stays as the main active window while [shrunkTask] shrinks into shelf slot 0
     * alongside up to 4 other recent apps (max 5 total in the shelf).
     */
    fun enterWorkbench(
        activeTask: RunningTaskInfo,
        shrunkTask: RunningTaskInfo?,
        activeStartBounds: Rect,
        shrunkStartBounds: Rect,
    ) {
        mainExecutor.execute {
            enterWorkbenchInternal(activeTask, shrunkTask, Rect(activeStartBounds), Rect(shrunkStartBounds))
        }
    }

    fun onKeyguardOrSleep() {
        if (isActive) {
            mainExecutor.execute { exitWorkbench(expandActiveToFullscreen = false) }
        }
    }

    private fun enterWorkbenchInternal(
        activeTask: RunningTaskInfo,
        shrunkTask: RunningTaskInfo?,
        activeStartBounds: Rect,
        shrunkStartBounds: Rect,
    ) {
        if (isActive) {
            exitWorkbench(expandActiveToFullscreen = false)
        }
        val gen = generation.incrementAndGet()
        updateDisplayMetrics()
        if (displayWidth <= 0 || displayHeight <= 0) return

        windowManager = context.getSystemService(WindowManager::class.java)
        isActive = true
        layoutMode = LayoutMode.TOP_SHELF
        customWidthRatio = 1f
        customHeightRatio = 1f
        isSwitching = false
        onStateChangedListener?.invoke(true)

        val activeEntry = buildAppEntry(activeTask)
        val shrunkEntry = shrunkTask?.let { buildAppEntry(it) }
        activeApp = activeEntry
        shelfApps.clear()
        if (shrunkEntry != null && shrunkEntry.taskId != activeEntry.taskId) {
            shelfApps.add(shrunkEntry)
        }

        computeActiveBounds(activeBounds)
        createWallpaperBackdrop(gen)

        // Exit split screen keeping the active app on top, then position it in Workbench bounds.
        splitScreenController.exitSplitScreen(activeEntry.taskId, EXIT_REASON_UNKNOWN)

        // Populate snapshots + remaining recent apps off the main thread.
        val currentUser = ActivityManager.getCurrentUser()
        val excludeIds = HashSet<Int>().apply {
            add(activeEntry.taskId)
            shrunkEntry?.let { add(it.taskId) }
        }
        ioExecutor.execute {
            activeEntry.snapshot = loadTaskSnapshotBitmap(activeEntry.taskId)
            shrunkEntry?.snapshot = loadTaskSnapshotBitmap(shrunkEntry.taskId)
            val extras = loadRecentShelfApps(currentUser, excludeIds, MAX_SHELF_APPS - shelfApps.size)
            mainExecutor.execute {
                if (gen != generation.get() || !isActive) return@execute
                shelfApps.addAll(extras)
                if (shelfApps.size > MAX_SHELF_APPS) {
                    shelfApps.subList(MAX_SHELF_APPS, shelfApps.size).clear()
                }
                showShelfAndControls()
                applyActiveTaskBounds(activeEntry.taskId, activeBounds, bringToFront = true)
                playEnterAnimation(shrunkEntry, shrunkStartBounds)
            }
        }
    }

    private fun playEnterAnimation(shrunkEntry: WorkbenchApp?, shrunkStartBounds: Rect) {
        if (shrunkEntry == null || shelfCardRects.isEmpty() || shrunkStartBounds.isEmpty) return
        val targetRect = shelfCardRects[0]
        val cardView =
            WorkbenchShelfCardView(context).apply {
                bind(shrunkEntry.icon, shrunkEntry.snapshot, badgeAtBottom = false)
            }
        val overlay = createTransitionOverlay() ?: return
        val lp =
            FrameLayout.LayoutParams(shrunkStartBounds.width(), shrunkStartBounds.height()).apply {
                leftMargin = shrunkStartBounds.left
                topMargin = shrunkStartBounds.top
            }
        overlay.addView(cardView, lp)
        if (shelfCardViews.isNotEmpty()) {
            shelfCardViews[0].alpha = 0f
        }

        val startW = shrunkStartBounds.width().toFloat().coerceAtLeast(1f)
        val startH = shrunkStartBounds.height().toFloat().coerceAtLeast(1f)
        val endScaleX = targetRect.width().toFloat() / startW
        val endScaleY = targetRect.height().toFloat() / startH
        val dx = targetRect.exactCenterX() - shrunkStartBounds.exactCenterX()
        val dy = targetRect.exactCenterY() - shrunkStartBounds.exactCenterY()

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ENTER_ANIM_MS
            interpolator = EMPHASIZED_INTERPOLATOR
            addUpdateListener { va ->
                val p = va.animatedValue as Float
                cardView.translationX = dx * p
                cardView.translationY = dy * p
                cardView.scaleX = 1f + (endScaleX - 1f) * p
                cardView.scaleY = 1f + (endScaleY - 1f) * p
                cardView.rotationX = TOP_CARD_TILT_X * p
            }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (shelfCardViews.isNotEmpty()) {
                            shelfCardViews[0].alpha = 1f
                        }
                        removeTransitionOverlay()
                    }
                }
            )
        }
        anim.start()
    }

    /**
     * Switches the active Workbench app with the tapped shelf card [slotIndex]:
     * - Current active app smoothly shrinks and glides into slot [slotIndex] (on top).
     * - Simultaneously, the tapped shelf app enlarges behind it from slot [slotIndex] into
     *   [activeBounds] and takes focus on screen.
     */
    private fun switchWithShelfApp(slotIndex: Int) {
        if (!isActive || isSwitching || slotIndex !in shelfApps.indices) return
        val outgoing = activeApp ?: return
        val incoming = shelfApps[slotIndex]
        if (outgoing.taskId == incoming.taskId) return

        dismissMenus()
        isSwitching = true
        val gen = generation.get()

        // Capture a fresh snapshot of the outgoing active app so the shrink animation looks live.
        ioExecutor.execute {
            val freshOut = loadTaskSnapshotBitmap(outgoing.taskId)
            val freshIn = incoming.snapshot ?: loadTaskSnapshotBitmap(incoming.taskId)
            mainExecutor.execute {
                if (gen != generation.get() || !isActive) {
                    isSwitching = false
                    return@execute
                }
                if (freshOut != null) outgoing.snapshot = freshOut
                if (freshIn != null) incoming.snapshot = freshIn
                runSimultaneousSwitchAnimation(slotIndex, outgoing, incoming)
            }
        }
    }

    private fun runSimultaneousSwitchAnimation(
        slotIndex: Int,
        outgoing: WorkbenchApp,
        incoming: WorkbenchApp,
    ) {
        val slotRect = shelfCardRects.getOrNull(slotIndex)
        val overlay = createTransitionOverlay()
        if (slotRect == null || overlay == null) {
            commitSwitchedTasks(slotIndex, outgoing, incoming)
            isSwitching = false
            return
        }

        val isLeft = layoutMode == LayoutMode.LEFT_SHELF
        val slotRotX = if (isLeft) 0f else TOP_CARD_TILT_X
        val slotRotY =
            if (isLeft) LEFT_CARD_TILT_Y
            else computeTopCardFanAngle(slotIndex, shelfApps.size)

        // Hide the tapped slot card during flight so it appears to lift out seamlessly.
        shelfCardViews.getOrNull(slotIndex)?.alpha = 0f

        // 1. Incoming app view (ADDED FIRST -> drawn BEHIND outgoing view) enlarges from slot -> activeBounds.
        val incomingView =
            WorkbenchShelfCardView(context).apply {
                bind(incoming.icon, incoming.snapshot, badgeAtBottom = isLeft)
                cameraDistance = WorkbenchUi.dp(context, 4200f)
            }
        val inLp =
            FrameLayout.LayoutParams(activeBounds.width(), activeBounds.height()).apply {
                leftMargin = activeBounds.left
                topMargin = activeBounds.top
            }
        overlay.addView(incomingView, inLp)

        // 2. Outgoing app view (ADDED SECOND -> drawn ON TOP) shrinks from activeBounds -> slot.
        val outgoingView =
            WorkbenchShelfCardView(context).apply {
                bind(outgoing.icon, outgoing.snapshot, badgeAtBottom = isLeft)
                cameraDistance = WorkbenchUi.dp(context, 4200f)
            }
        val outLp =
            FrameLayout.LayoutParams(activeBounds.width(), activeBounds.height()).apply {
                leftMargin = activeBounds.left
                topMargin = activeBounds.top
            }
        overlay.addView(outgoingView, outLp)

        val activeW = activeBounds.width().toFloat().coerceAtLeast(1f)
        val activeH = activeBounds.height().toFloat().coerceAtLeast(1f)
        val slotScaleX = slotRect.width().toFloat() / activeW
        val slotScaleY = slotRect.height().toFloat() / activeH
        val dxToSlot = slotRect.exactCenterX() - activeBounds.exactCenterX()
        val dyToSlot = slotRect.exactCenterY() - activeBounds.exactCenterY()

        // Start live task activation immediately behind the transition overlay so it is ready on frame N.
        commitSwitchedTasks(slotIndex, outgoing, incoming)

        val anim =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = SWITCH_ANIM_MS
                interpolator = EMPHASIZED_INTERPOLATOR
                addUpdateListener { va ->
                    val p = va.animatedValue as Float
                    // Outgoing (on top): activeBounds -> slotRect
                    outgoingView.translationX = dxToSlot * p
                    outgoingView.translationY = dyToSlot * p
                    outgoingView.scaleX = 1f + (slotScaleX - 1f) * p
                    outgoingView.scaleY = 1f + (slotScaleY - 1f) * p
                    outgoingView.rotationX = slotRotX * p
                    outgoingView.rotationY = slotRotY * p
                    outgoingView.alpha = 1f - 0.08f * p

                    // Incoming (behind): slotRect -> activeBounds (enlarges simultaneously!)
                    val inv = 1f - p
                    incomingView.translationX = dxToSlot * inv
                    incomingView.translationY = dyToSlot * inv
                    incomingView.scaleX = 1f + (slotScaleX - 1f) * inv
                    incomingView.scaleY = 1f + (slotScaleY - 1f) * inv
                    incomingView.rotationX = slotRotX * inv
                    incomingView.rotationY = slotRotY * inv
                    incomingView.alpha = 0.82f + 0.18f * p
                }
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            rebuildShelfCards()
                            removeTransitionOverlay()
                            isSwitching = false
                        }
                    }
                )
            }
        anim.start()
    }

    private fun commitSwitchedTasks(
        slotIndex: Int,
        outgoing: WorkbenchApp,
        incoming: WorkbenchApp,
    ) {
        shelfApps[slotIndex] = outgoing
        activeApp = incoming
        if (incoming.taskId != INVALID_TASK_ID) {
            applyActiveTaskBounds(incoming.taskId, activeBounds, bringToFront = true)
        } else {
            launchColdAppIntoActive(incoming)
        }
    }

    private fun launchColdAppIntoActive(app: WorkbenchApp) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(app.packageName) ?: return
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts =
            ActivityOptions.makeBasic().apply {
                setLaunchWindowingMode(WINDOWING_MODE_MULTI_WINDOW)
                setLaunchBounds(Rect(activeBounds))
            }
        try {
            context.startActivity(launchIntent, opts.toBundle())
            mainHandler.postDelayed({
                if (!isActive || activeApp !== app) return@postDelayed
                val running =
                    taskOrganizer.getRunningTasks(Display.DEFAULT_DISPLAY)
                        .firstOrNull { it.topActivity?.packageName == app.packageName }
                if (running != null) {
                    app.taskId = running.taskId
                    applyActiveTaskBounds(running.taskId, activeBounds, bringToFront = false)
                }
            }, 260L)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to launch shelf app ${app.packageName}", t)
        }
    }

    private fun removeShelfApp(slotIndex: Int) {
        if (!isActive || isSwitching || slotIndex !in shelfApps.indices) return
        shelfApps.removeAt(slotIndex)
        rebuildShelfCards()
    }

    private fun showAddShelfAppPicker() {
        if (!isActive || shelfApps.size >= MAX_SHELF_APPS) return
        dismissMenus()
        val wm = windowManager ?: return
        val currentUser = ActivityManager.getCurrentUser()
        val excludedPkgs = HashSet<String>().apply {
            activeApp?.packageName?.let { add(it) }
            shelfApps.forEach { add(it.packageName) }
        }
        val activeId = activeApp?.taskId ?: INVALID_TASK_ID

        ioExecutor.execute {
            val entries = loadLaunchablePickerApps(currentUser, activeId, excludedPkgs)
            mainExecutor.execute {
                if (!isActive) return@execute
                val backdrop =
                    FrameLayout(context).apply {
                        setBackgroundColor(Color.argb(96, 0, 0, 0))
                        setOnClickListener { dismissMenus() }
                    }
                val pickerCard =
                    WorkbenchAppPickerBuilder.buildPickerCard(
                        context = context,
                        title = context.getString(R.string.workbench_shelf_add_app),
                        entries = entries,
                    ) { chosen ->
                        dismissMenus()
                        addAppToShelf(chosen)
                    }
                val lp =
                    FrameLayout.LayoutParams(
                        min(displayWidth - WorkbenchUi.dpPx(context, 40f), WorkbenchUi.dpPx(context, 340f)),
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    )
                backdrop.addView(pickerCard, lp)
                val wlp = buildFullscreenOverlayParams("WorkbenchAddAppPicker", focusable = true)
                menuBackdropView = backdrop
                try {
                    wm.addView(backdrop, wlp)
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to show add app picker", t)
                    menuBackdropView = null
                }
            }
        }
    }

    private fun addAppToShelf(chosen: WorkbenchAppPickerBuilder.AppEntry) {
        if (!isActive || shelfApps.size >= MAX_SHELF_APPS) return
        if (shelfApps.any { it.packageName == chosen.packageName } ||
            activeApp?.packageName == chosen.packageName
        ) {
            return
        }
        val newEntry =
            WorkbenchApp(
                taskId = chosen.taskId,
                packageName = chosen.packageName,
                label = chosen.label,
                icon = chosen.icon,
                userId = chosen.userId,
            )
        shelfApps.add(newEntry)
        rebuildShelfCards()
        if (newEntry.taskId != INVALID_TASK_ID) {
            val gen = generation.get()
            ioExecutor.execute {
                val snap = loadTaskSnapshotBitmap(newEntry.taskId)
                if (snap != null) {
                    mainExecutor.execute {
                        if (gen == generation.get() && isActive) {
                            newEntry.snapshot = snap
                            rebuildShelfCards()
                        }
                    }
                }
            }
        }
    }

    /** Toggles between Top-shelf (Screenshot 2) and Left-shelf 3D stack (Screenshot 4). */
    private fun toggleLayoutMode() {
        if (!isActive || isSwitching) return
        dismissMenus()
        layoutMode =
            if (layoutMode == LayoutMode.TOP_SHELF) LayoutMode.LEFT_SHELF
            else LayoutMode.TOP_SHELF
        customWidthRatio = 1f
        customHeightRatio = 1f
        computeActiveBounds(activeBounds)

        activeApp?.let { applyActiveTaskBounds(it.taskId, activeBounds, bringToFront = false) }
        updateShelfAndControlPositions()
        rebuildShelfCards()
    }

    /** Opens the Replace App picker for the active Workbench window. */
    private fun showReplaceAppPicker() {
        if (!isActive) return
        dismissMenus()
        val wm = windowManager ?: return
        val currentUser = ActivityManager.getCurrentUser()
        val activeId = activeApp?.taskId ?: INVALID_TASK_ID

        ioExecutor.execute {
            val entries = loadLaunchablePickerApps(currentUser, activeId)
            mainExecutor.execute {
                if (!isActive) return@execute
                val backdrop =
                    FrameLayout(context).apply {
                        setBackgroundColor(Color.argb(96, 0, 0, 0))
                        setOnClickListener { dismissMenus() }
                    }
                val pickerCard =
                    WorkbenchAppPickerBuilder.buildPickerCard(
                        context = context,
                        title = context.getString(R.string.split_menu_replace_app),
                        entries = entries,
                    ) { chosen ->
                        dismissMenus()
                        replaceActiveApp(chosen)
                    }
                val lp =
                    FrameLayout.LayoutParams(
                        min(displayWidth - WorkbenchUi.dpPx(context, 40f), WorkbenchUi.dpPx(context, 340f)),
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    )
                backdrop.addView(pickerCard, lp)
                val wlp = buildFullscreenOverlayParams("WorkbenchReplacePicker", focusable = true)
                menuBackdropView = backdrop
                try {
                    wm.addView(backdrop, wlp)
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to show replace app picker", t)
                    menuBackdropView = null
                }
            }
        }
    }

    private fun replaceActiveApp(chosen: WorkbenchAppPickerBuilder.AppEntry) {
        if (!isActive) return
        if (chosen.taskId != INVALID_TASK_ID) {
            val existingIdx = shelfApps.indexOfFirst { it.taskId == chosen.taskId }
            if (existingIdx >= 0) {
                switchWithShelfApp(existingIdx)
                return
            }
            val newActive =
                WorkbenchApp(
                    taskId = chosen.taskId,
                    packageName = chosen.packageName,
                    label = chosen.label,
                    icon = chosen.icon,
                    userId = chosen.userId,
                )
            activeApp = newActive
            applyActiveTaskBounds(newActive.taskId, activeBounds, bringToFront = true)
            return
        }
        // Launch fresh app package into Workbench bounds.
        val launchIntent = context.packageManager.getLaunchIntentForPackage(chosen.packageName) ?: return
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts =
            ActivityOptions.makeBasic().apply {
                setLaunchWindowingMode(WINDOWING_MODE_MULTI_WINDOW)
                setLaunchBounds(Rect(activeBounds))
            }
        try {
            context.startActivity(launchIntent, opts.toBundle())
            mainHandler.postDelayed({
                if (!isActive) return@postDelayed
                val top = taskOrganizer.getTopFullscreenStandardTask(Display.DEFAULT_DISPLAY)?.first
                if (top != null && top.topActivity?.packageName == chosen.packageName) {
                    activeApp = buildAppEntry(top)
                    applyActiveTaskBounds(top.taskId, activeBounds, bringToFront = false)
                }
            }, 260L)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to launch replacement app ${chosen.packageName}", t)
        }
    }

    private fun closeActiveApp() {
        if (!isActive) return
        dismissMenus()
        val closing = activeApp ?: return
        try {
            activityTaskManager.removeTask(closing.taskId)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to remove task ${closing.taskId}", t)
        }
        if (shelfApps.isEmpty()) {
            exitWorkbench(expandActiveToFullscreen = false)
            return
        }
        val next = shelfApps.removeAt(0)
        activeApp = next
        rebuildShelfCards()
        applyActiveTaskBounds(next.taskId, activeBounds, bringToFront = true)
    }

    fun exitWorkbench(expandActiveToFullscreen: Boolean) {
        if (!isActive) return
        generation.incrementAndGet()
        isActive = false
        isSwitching = false
        dismissMenus()
        removeTransitionOverlay()
        removeShelfAndControls()
        releaseWallpaperBackdrop()

        val current = activeApp
        activeApp = null
        shelfApps.clear()
        resetActiveLeashTransform()

        if (expandActiveToFullscreen && current != null) {
            restoreTaskToFullscreen(current.taskId)
        } else if (current != null) {
            restoreTaskBoundsOnly(current.taskId)
        }
        onStateChangedListener?.invoke(false)
    }

    private fun showWorkbenchMenu() {
        if (!isActive) return
        if (activeMenuShowing) {
            dismissMenus()
            return
        }
        val wm = windowManager ?: return
        activeMenuShowing = true
        handleWindowView?.active = true

        val backdrop =
            FrameLayout(context).apply {
                setOnClickListener { dismissMenus() }
            }
        val menu =
            SplitActionMenuBuilder.buildWorkbenchMenu(
                context = context,
                onFullscreen = { exitWorkbench(expandActiveToFullscreen = true) },
                onSwitchLayout = { toggleLayoutMode() },
                onReplaceApp = { showReplaceAppPicker() },
                onCloseApp = { closeActiveApp() },
                fullscreenLabel = context.getString(R.string.workbench_menu_switch_fullscreen),
                switchLayoutLabel = context.getString(R.string.workbench_menu_switch_layout),
                replaceLabel = context.getString(R.string.split_menu_replace_app),
                closeLabel = context.getString(R.string.split_menu_close_app),
            )
        val lp =
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START,
            ).apply {
                val menuWidthEst = WorkbenchUi.dpPx(context, 220f)
                leftMargin =
                    (activeBounds.centerX() - menuWidthEst / 2)
                        .coerceIn(WorkbenchUi.dpPx(context, 16f), max(16, displayWidth - menuWidthEst - 16))
                topMargin = activeBounds.top + WorkbenchUi.dpPx(context, 34f)
            }
        backdrop.addView(menu, lp)

        menu.alpha = 0f
        menu.scaleX = 0.92f
        menu.scaleY = 0.92f
        menu.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180L).start()

        menuBackdropView = backdrop
        try {
            wm.addView(backdrop, buildFullscreenOverlayParams("WorkbenchMenu", focusable = false))
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to show workbench menu", t)
            menuBackdropView = null
            activeMenuShowing = false
            handleWindowView?.active = false
        }
    }

    private fun dismissMenus() {
        activeMenuShowing = false
        handleWindowView?.active = false
        val wm = windowManager ?: return
        menuBackdropView?.let { view ->
            try {
                wm.removeViewImmediate(view)
            } catch (_: Throwable) {
            }
            menuBackdropView = null
        }
    }

    // ---- Shelf, Handle & Bottom-Right Curved Corner Resize Overlay ----

    private fun showShelfAndControls() {
        val wm = windowManager ?: return
        removeShelfAndControls()

        // 1. Shelf window (covers ONLY the top strip or left strip so active app touches pass through)
        val shelfContainer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        shelfWindowView = shelfContainer
        val shelfLp = buildShelfWindowParams()
        try {
            wm.addView(shelfContainer, shelfLp)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to add workbench shelf window", t)
        }

        // 2. Three-dot handle pill at top center of activeBounds
        val handle =
            ThreeDotHandleView(context).apply {
                setOnClickListener { showWorkbenchMenu() }
            }
        handleWindowView = handle
        try {
            wm.addView(handle, buildHandleWindowParams())
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to add workbench handle", t)
        }

        // 3. Bottom-right curved corner drag-to-resize handle
        val corner =
            WorkbenchCornerHandleView(
                context = context,
                onDragStart = ::onCornerDragStart,
                onDragMove = ::onCornerDragMove,
                onDragEnd = ::onCornerDragEnd,
            )
        cornerWindowView = corner
        try {
            wm.addView(corner, buildCornerWindowParams())
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to add workbench corner handle", t)
        }

        rebuildShelfCards()
    }

    private fun updateShelfAndControlPositions() {
        val wm = windowManager ?: return
        shelfWindowView?.let {
            try {
                wm.updateViewLayout(it, buildShelfWindowParams())
            } catch (_: Throwable) {
            }
        }
        handleWindowView?.let {
            try {
                wm.updateViewLayout(it, buildHandleWindowParams())
            } catch (_: Throwable) {
            }
        }
        cornerWindowView?.let {
            try {
                wm.updateViewLayout(it, buildCornerWindowParams())
            } catch (_: Throwable) {
            }
        }
    }

    private fun rebuildShelfCards() {
        val container = shelfWindowView ?: return
        container.removeAllViews()
        shelfCardViews.clear()
        shelfCardRects.clear()

        val count = min(shelfApps.size, MAX_SHELF_APPS)
        val showAddCard = count < MAX_SHELF_APPS
        val totalSlots = count + if (showAddCard) 1 else 0
        if (totalSlots == 0) return

        val isLeft = layoutMode == LayoutMode.LEFT_SHELF
        val shelfOriginX = 0
        val shelfOriginY = statusBarInset

        if (!isLeft) {
            // Top horizontal shelf (Screenshot 2): up to 5 cards evenly laid out with subtle angle.
            val sideMargin = WorkbenchUi.dpPx(context, 14f)
            val gap = WorkbenchUi.dpPx(context, 10f)
            val shelfH = computeTopShelfHeightPx()
            val cardH = shelfH - WorkbenchUi.dpPx(context, 14f)
            val denom = max(totalSlots, 4)
            val maxCardW = (displayWidth - sideMargin * 2 - gap * (denom - 1)) / denom
            val cardW = min(maxCardW, (cardH * 0.68f).roundToInt())
            val totalW = totalSlots * cardW + (totalSlots - 1) * gap
            val startX = (displayWidth - totalW) / 2
            val topPad = WorkbenchUi.dpPx(context, 6f)

            for (i in 0 until count) {
                val app = shelfApps[i]
                val left = startX + i * (cardW + gap)
                val card =
                    WorkbenchShelfCardView(context).apply {
                        bind(
                            icon = app.icon,
                            snapshot = app.snapshot,
                            badgeAtBottom = false,
                            onRemove = { removeShelfApp(i) },
                        )
                        cameraDistance = WorkbenchUi.dp(context, 3600f)
                        rotationX = TOP_CARD_TILT_X
                        rotationY = computeTopCardFanAngle(i, totalSlots)
                        setOnClickListener { switchWithShelfApp(i) }
                    }
                val lp =
                    FrameLayout.LayoutParams(cardW, cardH).apply {
                        leftMargin = left - shelfOriginX
                        topMargin = topPad
                    }
                container.addView(card, lp)
                shelfCardViews.add(card)
                shelfCardRects.add(Rect(left, shelfOriginY + topPad, left + cardW, shelfOriginY + topPad + cardH))
            }
            if (showAddCard) {
                val left = startX + count * (cardW + gap)
                val addCard =
                    WorkbenchAddCardView(context).apply {
                        cameraDistance = WorkbenchUi.dp(context, 3600f)
                        rotationX = TOP_CARD_TILT_X
                        rotationY = computeTopCardFanAngle(count, totalSlots)
                        setOnClickListener { showAddShelfAppPicker() }
                    }
                val lp =
                    FrameLayout.LayoutParams(cardW, cardH).apply {
                        leftMargin = left - shelfOriginX
                        topMargin = topPad
                    }
                container.addView(addCard, lp)
            }
        } else {
            // Left-side 3D perspective vertical stack (Screenshot 4): up to 5 tilted cards peeking on left edge.
            val availH = displayHeight - statusBarInset - navBarInset - WorkbenchUi.dpPx(context, 28f)
            val gap = WorkbenchUi.dpPx(context, 10f)
            val cardH = min(WorkbenchUi.dpPx(context, 176f), (availH - gap * (totalSlots - 1)) / totalSlots)
            val cardW = WorkbenchUi.dpPx(context, 108f)
            val totalH = totalSlots * cardH + (totalSlots - 1) * gap
            val startY = statusBarInset + ((displayHeight - statusBarInset - navBarInset) - totalH) / 2
            val leftOffset = -WorkbenchUi.dpPx(context, 28f)

            for (i in 0 until count) {
                val app = shelfApps[i]
                val top = startY + i * (cardH + gap)
                val card =
                    WorkbenchShelfCardView(context).apply {
                        bind(
                            icon = app.icon,
                            snapshot = app.snapshot,
                            badgeAtBottom = true,
                            onRemove = { removeShelfApp(i) },
                        )
                        cameraDistance = WorkbenchUi.dp(context, 2800f)
                        pivotX = 0f
                        pivotY = cardH / 2f
                        rotationY = LEFT_CARD_TILT_Y
                        setOnClickListener { switchWithShelfApp(i) }
                    }
                val lp =
                    FrameLayout.LayoutParams(cardW, cardH).apply {
                        leftMargin = leftOffset
                        topMargin = top - shelfOriginY
                    }
                container.addView(card, lp)
                shelfCardViews.add(card)
                shelfCardRects.add(Rect(0, top, cardW + leftOffset, top + cardH))
            }
            if (showAddCard) {
                val top = startY + count * (cardH + gap)
                val addCard =
                    WorkbenchAddCardView(context).apply {
                        cameraDistance = WorkbenchUi.dp(context, 2800f)
                        pivotX = 0f
                        pivotY = cardH / 2f
                        rotationY = LEFT_CARD_TILT_Y
                        setOnClickListener { showAddShelfAppPicker() }
                    }
                val lp =
                    FrameLayout.LayoutParams(cardW, cardH).apply {
                        leftMargin = leftOffset
                        topMargin = top - shelfOriginY
                    }
                container.addView(addCard, lp)
            }
        }
    }

    private fun computeTopCardFanAngle(index: Int, count: Int): Float {
        if (count <= 1) return 0f
        val center = (count - 1) / 2f
        val norm = (index - center) / max(1f, center)
        return -norm * 4.5f
    }

    // ---- Corner Drag-to-Resize ----

    private fun onCornerDragStart(rawX: Float, rawY: Float) {
        dragStartBounds.set(activeBounds)
        dragStartX = rawX
        dragStartY = rawY
    }

    private fun onCornerDragMove(rawX: Float, rawY: Float) {
        val dx = (rawX - dragStartX).roundToInt()
        val dy = (rawY - dragStartY).roundToInt()
        val minW = (displayWidth * 0.62f).roundToInt()
        val minH = (displayHeight * 0.45f).roundToInt()
        val maxRight = displayWidth - WorkbenchUi.dpPx(context, 6f)
        val maxBottom = displayHeight - navBarInset - WorkbenchUi.dpPx(context, 6f)

        val newRight = (dragStartBounds.right + dx).coerceIn(dragStartBounds.left + minW, maxRight)
        val newBottom = (dragStartBounds.bottom + dy).coerceIn(dragStartBounds.top + minH, maxBottom)
        activeBounds.set(dragStartBounds.left, dragStartBounds.top, newRight, newBottom)

        // Smoothly scale the live task surface leash during drag for 120fps responsiveness.
        val leash = activeLeash
        if (leash != null && leash.isValid && dragStartBounds.width() > 0 && dragStartBounds.height() > 0) {
            val sx = activeBounds.width().toFloat() / dragStartBounds.width().toFloat()
            val sy = activeBounds.height().toFloat() / dragStartBounds.height().toFloat()
            tmpTx
                .setPosition(leash, activeBounds.left.toFloat(), activeBounds.top.toFloat())
                .setScale(leash, sx, sy)
                .setCornerRadius(leash, WorkbenchUi.dp(context, ACTIVE_CORNER_RADIUS_DP))
                .apply()
        }
        updateShelfAndControlPositions()
    }

    private fun onCornerDragEnd(rawX: Float, rawY: Float) {
        // If user dragged close to full screen size, expand cleanly to fullscreen.
        val expandedToFull =
            activeBounds.width() >= displayWidth * 0.96f &&
                activeBounds.height() >= (displayHeight - statusBarInset - navBarInset) * 0.94f
        if (expandedToFull) {
            exitWorkbench(expandActiveToFullscreen = true)
            return
        }
        val base = Rect()
        val savedW = customWidthRatio
        val savedH = customHeightRatio
        customWidthRatio = 1f
        customHeightRatio = 1f
        computeActiveBounds(base)
        customWidthRatio =
            if (base.width() > 0) (activeBounds.width().toFloat() / base.width()).coerceIn(0.65f, 1.04f)
            else savedW
        customHeightRatio =
            if (base.height() > 0) (activeBounds.height().toFloat() / base.height()).coerceIn(0.55f, 1.05f)
            else savedH

        activeApp?.let { applyActiveTaskBounds(it.taskId, activeBounds, bringToFront = false) }
        updateShelfAndControlPositions()
    }

    // ---- Task Bounds, Surface & Wallpaper Helpers ----

    private fun applyActiveTaskBounds(taskId: Int, bounds: Rect, bringToFront: Boolean) {
        val opts =
            ActivityOptions.makeBasic().apply {
                setLaunchWindowingMode(WINDOWING_MODE_MULTI_WINDOW)
                setLaunchBounds(Rect(bounds))
            }
        if (bringToFront) {
            try {
                activityTaskManager.startActivityFromRecents(taskId, opts.toBundle())
            } catch (t: Throwable) {
                Log.w(TAG, "startActivityFromRecents failed for task $taskId", t)
            }
        }
        val info = taskOrganizer.getRunningTaskInfo(taskId)
        if (info != null) {
            val wct = WindowContainerTransaction()
            wct.setWindowingMode(info.token, WINDOWING_MODE_MULTI_WINDOW)
            wct.setBounds(info.token, bounds)
            if (bringToFront) {
                wct.reorder(info.token, true)
            }
            taskOrganizer.applyTransaction(wct)
        }
        mainHandler.postDelayed({ applyActiveLeashStyling(taskId, bounds) }, 48L)
    }

    private fun applyActiveLeashStyling(taskId: Int, bounds: Rect) {
        if (!isActive || activeApp?.taskId != taskId) return
        val leash = findTaskLeash(taskId) ?: return
        activeLeash = leash
        val radius = WorkbenchUi.dp(context, ACTIVE_CORNER_RADIUS_DP)
        tmpTx
            .setScale(leash, 1f, 1f)
            .setPosition(leash, bounds.left.toFloat(), bounds.top.toFloat())
            .setWindowCrop(leash, bounds.width(), bounds.height())
            .setCornerRadius(leash, radius)
            .setShadowRadius(leash, WorkbenchUi.dp(context, 16f))
        wallpaperBackdrop?.getLeash()?.let { bgLeash ->
            if (bgLeash.isValid) {
                tmpTx.setRelativeLayer(bgLeash, leash, -1).show(bgLeash)
            }
        }
        tmpTx.apply()
    }

    private fun resetActiveLeashTransform() {
        val leash = activeLeash
        activeLeash = null
        if (leash != null && leash.isValid) {
            tmpTx
                .setScale(leash, 1f, 1f)
                .setPosition(leash, 0f, 0f)
                .setWindowCrop(leash, null)
                .setCornerRadius(leash, 0f)
                .setShadowRadius(leash, 0f)
                .apply()
        }
    }

    private fun restoreTaskToFullscreen(taskId: Int) {
        val info = taskOrganizer.getRunningTaskInfo(taskId)
        if (info != null) {
            val wct = WindowContainerTransaction()
            wct.setWindowingMode(info.token, WINDOWING_MODE_FULLSCREEN)
            wct.setBounds(info.token, Rect())
            wct.reorder(info.token, true)
            taskOrganizer.applyTransaction(wct)
        } else {
            try {
                val opts = ActivityOptions.makeBasic().apply {
                    setLaunchWindowingMode(WINDOWING_MODE_FULLSCREEN)
                }
                activityTaskManager.startActivityFromRecents(taskId, opts.toBundle())
            } catch (_: Throwable) {
            }
        }
    }

    private fun restoreTaskBoundsOnly(taskId: Int) {
        val info = taskOrganizer.getRunningTaskInfo(taskId) ?: return
        val wct = WindowContainerTransaction()
        wct.setWindowingMode(info.token, WINDOWING_MODE_UNDEFINED)
        wct.setBounds(info.token, Rect())
        taskOrganizer.applyTransaction(wct)
    }

    private fun findTaskLeash(taskId: Int): SurfaceControl? {
        return try {
            taskOrganizer.getRunningTasks(Display.DEFAULT_DISPLAY)
                .firstOrNull { it.taskId == taskId }
                ?.let {
                    // Use top fullscreen/standard task leash helper when available.
                    val top = taskOrganizer.getTopFullscreenStandardTask(Display.DEFAULT_DISPLAY)
                    if (top != null && top.first.taskId == taskId) top.second else null
                }
        } catch (_: Throwable) {
            null
        }
    }

    private fun createWallpaperBackdrop(gen: Int) {
        releaseWallpaperBackdrop()
        val display = displayController.getDisplay(Display.DEFAULT_DISPLAY) ?: context.display ?: return
        val winContext =
            try {
                context.createWindowContext(display, TYPE_APPLICATION_OVERLAY, null)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to create backdrop window context", t)
                return
            }
        val userId = ActivityManager.getCurrentUser()
        val backdrop = WorkbenchWallpaperBackdrop(winContext, display, rootTdaOrganizer)
        if (!backdrop.init(displayWidth, displayHeight, userId)) {
            backdrop.release(tmpTx)
            tmpTx.apply()
            return
        }
        wallpaperBackdrop = backdrop
        backdrop.getLeash()?.let { leash ->
            if (leash.isValid) {
                tmpTx.setLayer(leash, -1).show(leash).apply()
            }
        }
        ioExecutor.execute {
            if (gen != generation.get()) return@execute
            val drawable =
                WorkbenchWallpaperBackdrop.loadWallpaperDrawable(
                    winContext,
                    userId,
                    displayWidth,
                    displayHeight,
                ) ?: return@execute
            mainExecutor.execute {
                if (gen != generation.get() || wallpaperBackdrop != backdrop) return@execute
                backdrop.setWallpaperDrawable(drawable)
            }
        }
    }

    private fun releaseWallpaperBackdrop() {
        val backdrop = wallpaperBackdrop ?: return
        wallpaperBackdrop = null
        if (backdrop.release(tmpTx)) {
            tmpTx.apply()
        }
    }

    private fun createTransitionOverlay(): FrameLayout? {
        removeTransitionOverlay()
        val wm = windowManager ?: return null
        val overlay = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        transitionOverlayView = overlay
        return try {
            wm.addView(overlay, buildFullscreenOverlayParams("WorkbenchTransition", focusable = false, touchable = false))
            overlay
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to add transition overlay", t)
            transitionOverlayView = null
            null
        }
    }

    private fun removeTransitionOverlay() {
        val wm = windowManager ?: return
        transitionOverlayView?.let {
            try {
                wm.removeViewImmediate(it)
            } catch (_: Throwable) {
            }
            transitionOverlayView = null
        }
    }

    private fun removeShelfAndControls() {
        val wm = windowManager ?: return
        shelfWindowView?.let {
            try {
                wm.removeViewImmediate(it)
            } catch (_: Throwable) {
            }
            shelfWindowView = null
        }
        handleWindowView?.let {
            try {
                wm.removeViewImmediate(it)
            } catch (_: Throwable) {
            }
            handleWindowView = null
        }
        cornerWindowView?.let {
            try {
                wm.removeViewImmediate(it)
            } catch (_: Throwable) {
            }
            cornerWindowView = null
        }
        shelfCardViews.clear()
        shelfCardRects.clear()
    }

    // ---- Layout Geometry & WindowParams ----

    private fun updateDisplayMetrics() {
        val layout = displayController.getDisplayLayout(Display.DEFAULT_DISPLAY)
        if (layout != null) {
            displayWidth = layout.width()
            displayHeight = layout.height()
            val stable = Rect()
            layout.getStableBounds(stable)
            statusBarInset = max(stable.top, WorkbenchUi.dpPx(context, 32f))
            navBarInset = max(displayHeight - stable.bottom, WorkbenchUi.dpPx(context, 16f))
        } else {
            val dm = context.resources.displayMetrics
            displayWidth = dm.widthPixels
            displayHeight = dm.heightPixels
            statusBarInset = WorkbenchUi.dpPx(context, 36f)
            navBarInset = WorkbenchUi.dpPx(context, 24f)
        }
    }

    private fun computeTopShelfHeightPx(): Int =
        (displayHeight * 0.165f).roundToInt().coerceIn(WorkbenchUi.dpPx(context, 118f), WorkbenchUi.dpPx(context, 164f))

    private fun computeActiveBounds(out: Rect) {
        val marginH = WorkbenchUi.dpPx(context, 10f)
        val marginBottom = navBarInset + WorkbenchUi.dpPx(context, 12f)
        if (layoutMode == LayoutMode.TOP_SHELF) {
            val top = statusBarInset + computeTopShelfHeightPx() + WorkbenchUi.dpPx(context, 6f)
            val fullW = displayWidth - marginH * 2
            val fullH = displayHeight - top - marginBottom
            val w = (fullW * customWidthRatio).roundToInt()
            val h = (fullH * customHeightRatio).roundToInt()
            val left = (displayWidth - w) / 2
            out.set(left, top, left + w, top + h)
        } else {
            val left = (displayWidth * 0.125f).roundToInt()
            val right = displayWidth - marginH
            val top = statusBarInset + WorkbenchUi.dpPx(context, 8f)
            val fullW = right - left
            val fullH = displayHeight - top - marginBottom
            val w = (fullW * customWidthRatio).roundToInt()
            val h = (fullH * customHeightRatio).roundToInt()
            out.set(left, top, min(displayWidth - marginH, left + w), top + h)
        }
    }

    private fun buildShelfWindowParams(): WindowManager.LayoutParams {
        val isLeft = layoutMode == LayoutMode.LEFT_SHELF
        val width = if (isLeft) (displayWidth * 0.145f).roundToInt() else displayWidth
        val height =
            if (isLeft) (displayHeight - statusBarInset - navBarInset)
            else computeTopShelfHeightPx()
        return WindowManager.LayoutParams(
            width,
            height,
            0,
            statusBarInset,
            TYPE_APPLICATION_OVERLAY,
            FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "WorkbenchShelf"
            layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            privateFlags = privateFlags or PRIVATE_FLAG_NO_MOVE_ANIMATION or PRIVATE_FLAG_TRUSTED_OVERLAY
        }
    }

    private fun buildHandleWindowParams(): WindowManager.LayoutParams {
        val w = WorkbenchUi.dpPx(context, 64f)
        val h = WorkbenchUi.dpPx(context, 28f)
        return WindowManager.LayoutParams(
            w,
            h,
            activeBounds.centerX() - w / 2,
            activeBounds.top + WorkbenchUi.dpPx(context, 2f),
            TYPE_APPLICATION_OVERLAY,
            FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "WorkbenchHandle"
            layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            privateFlags = privateFlags or PRIVATE_FLAG_NO_MOVE_ANIMATION or PRIVATE_FLAG_TRUSTED_OVERLAY
        }
    }

    private fun buildCornerWindowParams(): WindowManager.LayoutParams {
        val size = WorkbenchUi.dpPx(context, 54f)
        val overhang = WorkbenchUi.dpPx(context, 10f)
        return WindowManager.LayoutParams(
            size,
            size,
            activeBounds.right - size + overhang,
            activeBounds.bottom - size + overhang,
            TYPE_APPLICATION_OVERLAY,
            FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "WorkbenchCornerResize"
            layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            privateFlags = privateFlags or PRIVATE_FLAG_NO_MOVE_ANIMATION or PRIVATE_FLAG_TRUSTED_OVERLAY
        }
    }

    private fun buildFullscreenOverlayParams(
        titleName: String,
        focusable: Boolean,
        touchable: Boolean = true,
    ): WindowManager.LayoutParams {
        var flags = FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS or FLAG_WATCH_OUTSIDE_TOUCH
        if (!focusable) flags = flags or FLAG_NOT_FOCUSABLE
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = titleName
            layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            privateFlags = privateFlags or PRIVATE_FLAG_NO_MOVE_ANIMATION or PRIVATE_FLAG_TRUSTED_OVERLAY
        }
    }

    // ---- Recents & Snapshot Helpers ----

    private fun buildAppEntry(info: RunningTaskInfo): WorkbenchApp {
        val pkg = info.topActivity?.packageName ?: info.baseActivity?.packageName ?: ""
        val pm = context.packageManager
        var label: CharSequence = pkg
        var icon: Drawable? = null
        if (pkg.isNotEmpty()) {
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                label = pm.getApplicationLabel(ai)
                icon = pm.getApplicationIcon(ai)
            } catch (_: Throwable) {
            }
        }
        return WorkbenchApp(
            taskId = info.taskId,
            packageName = pkg,
            label = label,
            icon = icon,
            userId = info.userId,
        )
    }

    @SuppressLint("MissingPermission")
    private fun loadRecentShelfApps(
        userId: Int,
        excludeTaskIds: Set<Int>,
        limit: Int,
    ): List<WorkbenchApp> {
        if (limit <= 0) return emptyList()
        val result = ArrayList<WorkbenchApp>(limit)
        val seenPkgs = HashSet<String>()
        val pm = context.packageManager
        val recents =
            try {
                activityTaskManager
                    .getRecentTasks(24, ActivityManager.RECENT_IGNORE_UNAVAILABLE, userId)
                    ?.list ?: emptyList()
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to query recent tasks", t)
                emptyList()
            }
        for (recent in recents) {
            if (result.size >= limit) break
            if (recent.taskId == INVALID_TASK_ID || excludeTaskIds.contains(recent.taskId)) continue
            if (recent.topActivityType != ACTIVITY_TYPE_STANDARD && recent.topActivityType != 0) continue
            val pkg =
                recent.baseIntent?.component?.packageName
                    ?: recent.topActivity?.packageName
                    ?: continue
            if (pkg == context.packageName || pkg == "com.android.systemui" || !seenPkgs.add(pkg)) {
                continue
            }
            var label: CharSequence = pkg
            var icon: Drawable? = null
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                label = pm.getApplicationLabel(ai)
                icon = pm.getApplicationIcon(ai)
            } catch (_: Throwable) {
            }
            val snap = loadTaskSnapshotBitmap(recent.taskId)
            result.add(
                WorkbenchApp(
                    taskId = recent.taskId,
                    packageName = pkg,
                    label = label,
                    icon = icon,
                    userId = recent.userId,
                    snapshot = snap,
                )
            )
        }
        return result
    }

    @SuppressLint("MissingPermission")
    private fun loadLaunchablePickerApps(
        userId: Int,
        excludeTaskId: Int,
        excludePackages: Set<String> = emptySet(),
    ): List<WorkbenchAppPickerBuilder.AppEntry> {
        val entries = ArrayList<WorkbenchAppPickerBuilder.AppEntry>()
        val seenPkgs = HashSet<String>(excludePackages)
        val pm = context.packageManager

        // Put recent apps first so switching is fast.
        val recents =
            try {
                activityTaskManager
                    .getRecentTasks(20, ActivityManager.RECENT_IGNORE_UNAVAILABLE, userId)
                    ?.list ?: emptyList()
            } catch (_: Throwable) {
                emptyList()
            }
        for (recent in recents) {
            if (recent.taskId == excludeTaskId) continue
            val pkg = recent.baseIntent?.component?.packageName ?: continue
            if (pkg == context.packageName || pkg == "com.android.systemui" || !seenPkgs.add(pkg)) continue
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                entries.add(
                    WorkbenchAppPickerBuilder.AppEntry(
                        label = pm.getApplicationLabel(ai),
                        icon = pm.getApplicationIcon(ai),
                        packageName = pkg,
                        taskId = recent.taskId,
                        userId = recent.userId,
                    )
                )
            } catch (_: Throwable) {
            }
        }

        // Follow with installed launcher apps.
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved =
            try {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0))
            } catch (_: Throwable) {
                emptyList()
            }
        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (!seenPkgs.add(pkg)) continue
            entries.add(
                WorkbenchAppPickerBuilder.AppEntry(
                    label = ri.loadLabel(pm),
                    icon = ri.loadIcon(pm),
                    packageName = pkg,
                    taskId = INVALID_TASK_ID,
                    userId = userId,
                )
            )
            if (entries.size >= 36) break
        }
        return entries
    }

    private fun loadTaskSnapshotBitmap(taskId: Int): Bitmap? {
        if (taskId <= 0) return null
        return try {
            var snapshot: TaskSnapshot? = PipUtils.getTaskSnapshot(taskId, false)
            if (snapshot == null) {
                snapshot = TaskSnapshotManager.getInstance().takeTaskSnapshot(taskId, true)
            }
            val buffer = snapshot?.hardwareBuffer ?: return null
            val wrapped = Bitmap.wrapHardwareBuffer(buffer, snapshot.colorSpace)
            val copy = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
            wrapped?.recycle()
            buffer.close()
            copy
        } catch (t: Throwable) {
            Log.d(TAG, "Snapshot unavailable for task $taskId: ${t.message}")
            null
        }
    }

    companion object {
        private const val TAG = "SplitWorkbenchCtrl"
        private const val MAX_SHELF_APPS = 5
        private const val ENTER_ANIM_MS = 320L
        private const val SWITCH_ANIM_MS = 360L
        private const val TOP_CARD_TILT_X = -6f
        private const val LEFT_CARD_TILT_Y = 20f
        private const val ACTIVE_CORNER_RADIUS_DP = 26f
        private val EMPHASIZED_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
