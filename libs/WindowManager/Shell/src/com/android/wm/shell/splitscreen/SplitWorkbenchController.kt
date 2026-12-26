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
import android.app.TaskStackListener
import android.app.WindowConfiguration.ACTIVITY_TYPE_HOME
import android.app.WindowConfiguration.ACTIVITY_TYPE_RECENTS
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
import android.os.SystemClock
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
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.window.TaskSnapshot
import android.window.TaskSnapshotManager
import android.window.WindowContainerTransaction
import com.android.wm.shell.R
import com.android.wm.shell.RootTaskDisplayAreaOrganizer
import com.android.wm.shell.ShellTaskOrganizer
import com.android.wm.shell.common.DisplayController
import com.android.wm.shell.common.ShellExecutor
import com.android.wm.shell.splitscreen.SplitScreenController.EXIT_REASON_FULLSCREEN_SHORTCUT
import com.android.wm.shell.splitscreen.SplitScreenController.EXIT_REASON_UNKNOWN
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.cos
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

    private data class ShelfLayout(
        val cardRects: List<Rect>,
        val addRect: Rect?,
        val cardW: Int,
        val cardH: Int,
    )

    private var windowManager: WindowManager? = null
    private var wallpaperBackdrop: WorkbenchWallpaperBackdrop? = null
    private var cachedBlurredWallpaper: Bitmap? = null

    // Separate lightweight overlay windows so touches inside the active app go directly to the app.
    private var shelfWindowView: FrameLayout? = null
    private var handleWindowView: ThreeDotHandleView? = null
    private var cornerWindowView: WorkbenchCornerHandleView? = null
    private var menuBackdropView: FrameLayout? = null
    private var transitionOverlayView: FrameLayout? = null
    private var curtainBgView: FrameLayout? = null
    private var currentShelfLayout: ShelfLayout? = null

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
    private var customOffsetX = 0
    private var customOffsetY = 0
    private var isSwitching = false
    private var switchingIncomingTaskId = INVALID_TASK_ID
    private var switchingOutgoingTaskId = INVALID_TASK_ID
    private var switchingIncomingAlpha = 1f
    private var activeLeash: SurfaceControl? = null
    private var activeMenuShowing = false
    private var activeAnimator: ValueAnimator? = null
    private var enterGraceUntilMs = 0L
    private var taskStackListenerRegistered = false
    private val pendingLeashStyleRunnables = ArrayList<Runnable>()

    private val taskStackListener =
        object : TaskStackListener() {
            override fun onTaskMovedToFront(taskInfo: RunningTaskInfo) {
                mainExecutor.execute {
                    if (!isActive || isSwitching) return@execute
                    if (SystemClock.uptimeMillis() < enterGraceUntilMs) return@execute
                    val type = taskInfo.activityType
                    val topType = taskInfo.topActivityType
                    if (type == ACTIVITY_TYPE_HOME ||
                        type == ACTIVITY_TYPE_RECENTS ||
                        topType == ACTIVITY_TYPE_HOME ||
                        topType == ACTIVITY_TYPE_RECENTS
                    ) {
                        exitWorkbench(expandActiveToFullscreen = false)
                    } else if (activeApp?.taskId == taskInfo.taskId) {
                        scheduleActiveLeashStyling(taskInfo.taskId, activeBounds)
                    }
                }
            }

            override fun onTaskRemoved(taskId: Int) {
                mainExecutor.execute {
                    if (!isActive || isSwitching) return@execute
                    if (activeApp?.taskId == taskId) {
                        exitWorkbench(expandActiveToFullscreen = false)
                    }
                }
            }
        }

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
        customOffsetX = 0
        customOffsetY = 0
        isSwitching = true
        enterGraceUntilMs = SystemClock.uptimeMillis() + 650L
        registerTaskStackListener()
        onStateChangedListener?.invoke(true)

        val activeEntry = buildAppEntry(activeTask)
        val shrunkEntry = shrunkTask?.let { buildAppEntry(it) }
        activeApp = activeEntry
        shelfApps.clear()
        if (shrunkEntry != null && shrunkEntry.taskId != activeEntry.taskId) {
            shelfApps.add(shrunkEntry)
        }

        computeActiveBounds(activeBounds)
        val display = displayController.getDisplay(Display.DEFAULT_DISPLAY) ?: context.display
        val winContext =
            if (display != null) {
                try {
                    context.createWindowContext(display, TYPE_APPLICATION_OVERLAY, null)
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to create backdrop window context", t)
                    null
                }
            } else {
                null
            }

        // Capture fresh split snapshots, cached recents and pre-blurred wallpaper together on IO
        // so frame 0 of the enter curtain already has final slot positions and blurred wallpaper.
        val currentUser = ActivityManager.getCurrentUser()
        val excludeIds = HashSet<Int>().apply {
            add(activeEntry.taskId)
            shrunkEntry?.let { add(it.taskId) }
        }
        val reqW = displayWidth
        val reqH = displayHeight
        ioExecutor.execute {
            activeEntry.snapshot = loadTaskSnapshotBitmap(activeEntry.taskId, preferFreshCapture = true)
            if (shrunkEntry != null) {
                shrunkEntry.snapshot = loadTaskSnapshotBitmap(shrunkEntry.taskId, preferFreshCapture = true)
            }
            val blurredWallpaper =
                if (winContext != null) {
                    loadPreBlurredWallpaper(winContext, currentUser, reqW, reqH)
                } else {
                    null
                }
            val extras = loadRecentShelfApps(currentUser, excludeIds, MAX_SHELF_APPS - shelfApps.size)
            mainExecutor.execute {
                if (gen != generation.get() || !isActive) {
                    blurredWallpaper?.recycle()
                    return@execute
                }
                shelfApps.addAll(extras)
                if (shelfApps.size > MAX_SHELF_APPS) {
                    shelfApps.subList(MAX_SHELF_APPS, shelfApps.size).clear()
                }
                setCachedBlurredWallpaper(blurredWallpaper)
                createWallpaperBackdrop(winContext, display, currentUser, blurredWallpaper)
                playEnterAnimation(
                    gen = gen,
                    activeEntry = activeEntry,
                    shrunkEntry = shrunkEntry,
                    activeStartBounds = activeStartBounds,
                    shrunkStartBounds = shrunkStartBounds,
                )
            }
        }
    }

    private fun playEnterAnimation(
        gen: Int,
        activeEntry: WorkbenchApp,
        shrunkEntry: WorkbenchApp?,
        activeStartBounds: Rect,
        shrunkStartBounds: Rect,
    ) {
        val count = min(shelfApps.size, MAX_SHELF_APPS)
        val showAdd = count < MAX_SHELF_APPS
        val targetLayout = computeShelfLayout(LayoutMode.TOP_SHELF, count, showAdd)
        currentShelfLayout = targetLayout

        val overlay = createTransitionOverlay()
        if (overlay == null) {
            splitScreenController.exitSplitScreen(activeEntry.taskId, EXIT_REASON_UNKNOWN)
            showShelfAndControls()
            applyActiveTaskBounds(activeEntry.taskId, activeBounds, bringToFront = true)
            isSwitching = false
            return
        }

        val curtainBg = buildCurtainBackground()
        overlay.addView(
            curtainBg,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        curtainBgView = curtainBg

        // Pre-add slots 1..count-1 and '+' hidden above resting position so they glide in cleanly.
        val extraSlideViews = ArrayList<View>()
        val startOffsetY = -WorkbenchUi.dp(context, 14f)
        for (i in 1 until count) {
            val rect = targetLayout.cardRects[i]
            val clone =
                buildStaticShelfCardClone(
                    app = shelfApps[i],
                    rect = rect,
                    isLeft = false,
                ).apply {
                    alpha = 0f
                    translationY = startOffsetY
                }
            curtainBg.addView(clone, rectToLayoutParams(rect))
            extraSlideViews.add(clone)
        }
        targetLayout.addRect?.let { addRect ->
            val addClone =
                buildStaticAddCardClone(addRect, isLeft = false).apply {
                    alpha = 0f
                    translationY = startOffsetY
                }
            curtainBg.addView(addClone, rectToLayoutParams(addRect))
            extraSlideViews.add(addClone)
        }

        val activeRadiusPx = WorkbenchUi.dp(context, ACTIVE_CORNER_RADIUS_DP)
        val shelfRadiusPx = WorkbenchUi.dp(context, SHELF_CORNER_RADIUS_DP)
        val baseW = activeBounds.width().toFloat().coerceAtLeast(1f)
        val baseH = activeBounds.height().toFloat().coerceAtLeast(1f)
        val baseLeft = activeBounds.left.toFloat()
        val baseTop = activeBounds.top.toFloat()
        val topCamDist = WorkbenchUi.dp(context, TOP_CAM_DIST_DP)

        val hasShrunk = shrunkEntry != null && targetLayout.cardRects.isNotEmpty() && !shrunkStartBounds.isEmpty
        val shrunkStartRect = if (hasShrunk) shrunkStartBounds else Rect()
        val shrunkTargetRect = if (hasShrunk) targetLayout.cardRects[0] else Rect()
        val shrunkCard =
            if (hasShrunk) {
                WorkbenchShelfCardView(context).apply {
                    bind(shrunkEntry!!.icon, shrunkEntry.snapshot, badgeAtBottom = false)
                    cameraDistance = topCamDist
                    setBadgeAlpha(0f)
                    applyMorphRect(
                        baseLeft = baseLeft,
                        baseTop = baseTop,
                        baseW = baseW,
                        baseH = baseH,
                        targetCenterX = shrunkStartRect.exactCenterX(),
                        targetCenterY = shrunkStartRect.exactCenterY(),
                        targetW = shrunkStartRect.width().toFloat(),
                        targetH = shrunkStartRect.height().toFloat(),
                        visualRadiusPx = activeRadiusPx,
                    )
                }.also { overlay.addView(it, rectToLayoutParams(activeBounds)) }
            } else {
                null
            }

        val startActive = if (!activeStartBounds.isEmpty) activeStartBounds else activeBounds
        val activeCard =
            WorkbenchShelfCardView(context).apply {
                bind(activeEntry.icon, activeEntry.snapshot, badgeAtBottom = false)
                cameraDistance = topCamDist
                setBadgeAlpha(0f)
                applyMorphRect(
                    baseLeft = baseLeft,
                    baseTop = baseTop,
                    baseW = baseW,
                    baseH = baseH,
                    targetCenterX = startActive.exactCenterX(),
                    targetCenterY = startActive.exactCenterY(),
                    targetW = startActive.width().toFloat(),
                    targetH = startActive.height().toFloat(),
                    visualRadiusPx = activeRadiusPx,
                )
            }
        overlay.addView(activeCard, rectToLayoutParams(activeBounds))

        val targetBoundsSnapshot = Rect(activeBounds)

        // Commit exitSplitScreen & live resize only after Frame 0 of the opaque curtain hits SF.
        runAfterFrameCommitted(overlay) {
            if (gen != generation.get() || !isActive) return@runAfterFrameCommitted
            splitScreenController.exitSplitScreen(activeEntry.taskId, EXIT_REASON_UNKNOWN)
            showShelfAndControls()
            handleWindowView?.alpha = 0f
            cornerWindowView?.alpha = 0f
            applyActiveTaskBounds(activeEntry.taskId, targetBoundsSnapshot, bringToFront = true)

            activeAnimator?.cancel()
            val anim =
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = ENTER_ANIM_MS
                    interpolator = ORIGIN_DECEL_INTERPOLATOR
                    addUpdateListener { va ->
                        val p = va.animatedValue as Float
                        activeCard.applyMorphRect(
                            baseLeft = baseLeft,
                            baseTop = baseTop,
                            baseW = baseW,
                            baseH = baseH,
                            targetCenterX = lerp(startActive.exactCenterX(), targetBoundsSnapshot.exactCenterX(), p),
                            targetCenterY = lerp(startActive.exactCenterY(), targetBoundsSnapshot.exactCenterY(), p),
                            targetW = lerp(startActive.width().toFloat(), targetBoundsSnapshot.width().toFloat(), p),
                            targetH = lerp(startActive.height().toFloat(), targetBoundsSnapshot.height().toFloat(), p),
                            visualRadiusPx = activeRadiusPx,
                        )
                        if (shrunkCard != null) {
                            shrunkCard.applyMorphRect(
                                baseLeft = baseLeft,
                                baseTop = baseTop,
                                baseW = baseW,
                                baseH = baseH,
                                targetCenterX = lerp(shrunkStartRect.exactCenterX(), shrunkTargetRect.exactCenterX(), p),
                                targetCenterY = lerp(shrunkStartRect.exactCenterY(), shrunkTargetRect.exactCenterY(), p),
                                targetW = lerp(shrunkStartRect.width().toFloat(), shrunkTargetRect.width().toFloat(), p),
                                targetH = lerp(shrunkStartRect.height().toFloat(), shrunkTargetRect.height().toFloat(), p),
                                visualRadiusPx = lerp(activeRadiusPx, shelfRadiusPx, p),
                            )
                            shrunkCard.setBadgeAlpha(((p - 0.45f) / 0.55f).coerceIn(0f, 1f))
                            shrunkCard.setDimAlpha(0.10f * kotlin.math.sin(p * Math.PI).toFloat())
                        }
                        if (extraSlideViews.isNotEmpty()) {
                            val ep = ((p - 0.16f) / 0.68f).coerceIn(0f, 1f)
                            val eased = ORIGIN_DECEL_INTERPOLATOR.getInterpolation(ep)
                            for (i in extraSlideViews.indices) {
                                val v = extraSlideViews[i]
                                v.alpha = eased
                                v.translationY = startOffsetY * (1f - eased)
                            }
                        }
                    }
                    addListener(
                        object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                if (activeAnimator === animation) activeAnimator = null
                                finishTransitionWhenReady(
                                    incoming = activeEntry,
                                    outgoingTaskId = INVALID_TASK_ID,
                                    revealCard = activeCard,
                                    otherCard = shrunkCard,
                                    curtainBg = curtainBg,
                                    targetBounds = targetBoundsSnapshot,
                                    rebuildShelfBeforeReveal = false,
                                    switchGen = gen,
                                    startedAtMs = SystemClock.uptimeMillis(),
                                )
                            }
                        }
                    )
                }
            activeAnimator = anim
            anim.start()
        }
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

        // Capture fresh outgoing snapshot and missing incoming snapshot off the UI thread so
        // tapping a card never stalls Shell's main thread before frame 1 of the animation.
        ioExecutor.execute {
            val freshOut = loadTaskSnapshotBitmap(outgoing.taskId, preferFreshCapture = true)
            val freshIn =
                if (incoming.snapshot == null && incoming.taskId != INVALID_TASK_ID) {
                    loadTaskSnapshotBitmap(incoming.taskId, preferFreshCapture = false)
                } else {
                    null
                }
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
        val count = min(shelfApps.size, MAX_SHELF_APPS)
        val showAdd = count < MAX_SHELF_APPS
        val layout = currentShelfLayout ?: computeShelfLayout(layoutMode, count, showAdd)
        val slotRect = layout.cardRects.getOrNull(slotIndex)
        val overlay = createTransitionOverlay()
        if (slotRect == null || overlay == null) {
            commitSwitchedTasks(slotIndex, outgoing, incoming)
            rebuildShelfCards()
            isSwitching = false
            return
        }

        val isLeft = layoutMode == LayoutMode.LEFT_SHELF
        val slotRotY = if (isLeft) LEFT_CARD_TILT_Y else 0f
        val slotCamDp = if (isLeft) LEFT_CAM_DIST_DP else TOP_CAM_DIST_DP
        val topCamDist = WorkbenchUi.dp(context, TOP_CAM_DIST_DP)
        val slotCamDist = WorkbenchUi.dp(context, slotCamDp)
        val activeRadiusPx = WorkbenchUi.dp(context, ACTIVE_CORNER_RADIUS_DP)
        val shelfRadiusPx = WorkbenchUi.dp(context, SHELF_CORNER_RADIUS_DP)
        val targetBoundsSnapshot = Rect(activeBounds)
        val baseLeft = targetBoundsSnapshot.left.toFloat()
        val baseTop = targetBoundsSnapshot.top.toFloat()
        val baseW = targetBoundsSnapshot.width().toFloat().coerceAtLeast(1f)
        val baseH = targetBoundsSnapshot.height().toFloat().coerceAtLeast(1f)
        val activeCx = targetBoundsSnapshot.exactCenterX()
        val activeCy = targetBoundsSnapshot.exactCenterY()
        val slotCx = visualCenterXForSlot(slotRect, isLeft)
        val slotCy = slotRect.exactCenterY()
        val slotW = slotRect.width().toFloat()
        val slotH = slotRect.height().toFloat()

        // 1. Opaque blurred wallpaper + stationary shelf clones so zero background tasks can leak.
        val curtainBg = buildCurtainBackground()
        overlay.addView(
            curtainBg,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        curtainBgView = curtainBg
        for (i in 0 until count) {
            if (i == slotIndex) continue
            val r = layout.cardRects.getOrNull(i) ?: continue
            curtainBg.addView(buildStaticShelfCardClone(shelfApps[i], r, isLeft), rectToLayoutParams(r))
        }
        layout.addRect?.let { addRect ->
            curtainBg.addView(buildStaticAddCardClone(addRect, isLeft), rectToLayoutParams(addRect))
        }

        // 2. Outgoing app card (drawn behind incoming; initialized at exact p=0 resting bounds).
        val outgoingView =
            WorkbenchShelfCardView(context).apply {
                bind(outgoing.icon, outgoing.snapshot, badgeAtBottom = isLeft)
                cameraDistance = topCamDist
                rotationY = 0f
                setBadgeAlpha(0f)
                setDimAlpha(0f)
                applyMorphRect(
                    baseLeft = baseLeft,
                    baseTop = baseTop,
                    baseW = baseW,
                    baseH = baseH,
                    targetCenterX = activeCx,
                    targetCenterY = activeCy,
                    targetW = baseW,
                    targetH = baseH,
                    visualRadiusPx = activeRadiusPx,
                )
            }
        overlay.addView(outgoingView, rectToLayoutParams(targetBoundsSnapshot))

        // 3. Incoming app card (drawn in front; opaque throughout flight so zero double vision).
        val incomingView =
            WorkbenchShelfCardView(context).apply {
                bind(incoming.icon, incoming.snapshot, badgeAtBottom = isLeft)
                cameraDistance = slotCamDist
                rotationY = slotRotY
                setBadgeAlpha(1f)
                setDimAlpha(0f)
                applyMorphRect(
                    baseLeft = baseLeft,
                    baseTop = baseTop,
                    baseW = baseW,
                    baseH = baseH,
                    targetCenterX = slotCx,
                    targetCenterY = slotCy,
                    targetW = slotW,
                    targetH = slotH,
                    visualRadiusPx = shelfRadiusPx,
                )
            }
        overlay.addView(incomingView, rectToLayoutParams(targetBoundsSnapshot))

        val incomingTaskIdInitial = incoming.taskId
        val outgoingTaskId = outgoing.taskId
        val switchGen = generation.get()

        // Wait until Frame 0 of the opaque curtain has committed to SF before touching live task
        // leashes or triggering WM reorder, eliminating blank-wallpaper flashes completely.
        runAfterFrameCommitted(overlay) {
            if (switchGen != generation.get() || !isActive) {
                removeTransitionOverlay()
                isSwitching = false
                return@runAfterFrameCommitted
            }
            handleWindowView?.alpha = 0f
            cornerWindowView?.alpha = 0f

            switchingOutgoingTaskId = outgoingTaskId
            switchingIncomingTaskId = incomingTaskIdInitial
            switchingIncomingAlpha = 0f
            setTaskLeashAlpha(outgoingTaskId, 0f)
            setTaskLeashAlpha(incomingTaskIdInitial, 0f)

            commitSwitchedTasks(slotIndex, outgoing, incoming)
            var incomingBoundsApplied =
                incomingTaskIdInitial != INVALID_TASK_ID &&
                    taskOrganizer.getRunningTaskInfo(incomingTaskIdInitial) != null

            activeAnimator?.cancel()
            val anim =
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = SWITCH_ANIM_MS
                    interpolator = ORIGIN_DECEL_INTERPOLATOR
                    addUpdateListener { va ->
                        val p = va.animatedValue as Float
                        val outP = ORIGIN_OUT_INTERPOLATOR.getInterpolation(p)
                        val inv = 1f - p
                        val arc = kotlin.math.sin(p * Math.PI).toFloat()

                        val currentIncomingId =
                            if (activeApp === incoming) incoming.taskId else incomingTaskIdInitial
                        if (currentIncomingId != INVALID_TASK_ID) {
                            switchingIncomingTaskId = currentIncomingId
                            if (!incomingBoundsApplied) {
                                val info = taskOrganizer.getRunningTaskInfo(currentIncomingId)
                                if (info != null) {
                                    incomingBoundsApplied = true
                                    val wct = WindowContainerTransaction()
                                    wct.setWindowingMode(info.token, WINDOWING_MODE_MULTI_WINDOW)
                                    wct.setBounds(info.token, targetBoundsSnapshot)
                                    wct.reorder(info.token, true)
                                    taskOrganizer.applyTransaction(wct)
                                }
                            }
                        }

                        // Outgoing card recedes cleanly behind incoming with subtle dim and exact
                        // circular corner morph, staying fully opaque to prevent ghosting.
                        val outDepth = 1f - 0.03f * arc
                        outgoingView.cameraDistance =
                            WorkbenchUi.dp(context, lerp(TOP_CAM_DIST_DP, slotCamDp, outP))
                        outgoingView.rotationY = slotRotY * outP
                        outgoingView.applyMorphRect(
                            baseLeft = baseLeft,
                            baseTop = baseTop,
                            baseW = baseW,
                            baseH = baseH,
                            targetCenterX = lerp(activeCx, slotCx, outP),
                            targetCenterY = lerp(activeCy, slotCy, outP),
                            targetW = lerp(baseW, slotW, outP) * outDepth,
                            targetH = lerp(baseH, slotH, outP) * outDepth,
                            visualRadiusPx = lerp(activeRadiusPx, shelfRadiusPx, outP),
                        )
                        outgoingView.setBadgeAlpha(((outP - 0.45f) / 0.55f).coerceIn(0f, 1f))
                        outgoingView.setDimAlpha(0.14f * arc)

                        // Incoming card stays opaque and un-tilts cleanly early so it arrives
                        // pixel-locked onto activeBounds with zero double vision.
                        val tiltInv = Math.pow(inv.toDouble(), 1.6).toFloat()
                        incomingView.cameraDistance =
                            WorkbenchUi.dp(context, lerp(slotCamDp, TOP_CAM_DIST_DP, p))
                        incomingView.rotationY = slotRotY * tiltInv
                        incomingView.applyMorphRect(
                            baseLeft = baseLeft,
                            baseTop = baseTop,
                            baseW = baseW,
                            baseH = baseH,
                            targetCenterX = lerp(slotCx, activeCx, p),
                            targetCenterY = lerp(slotCy, activeCy, p),
                            targetW = lerp(slotW, baseW, p),
                            targetH = lerp(slotH, baseH, p),
                            visualRadiusPx = lerp(shelfRadiusPx, activeRadiusPx, p),
                        )
                        incomingView.setBadgeAlpha((1f - p / 0.45f).coerceIn(0f, 1f))
                    }
                    addListener(
                        object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                if (activeAnimator === animation) activeAnimator = null
                                if (!isActive || switchGen != generation.get()) {
                                    clearSwitchingTaskOverrides()
                                    removeTransitionOverlay()
                                    isSwitching = false
                                    return
                                }
                                finishTransitionWhenReady(
                                    incoming = incoming,
                                    outgoingTaskId = outgoingTaskId,
                                    revealCard = incomingView,
                                    otherCard = outgoingView,
                                    curtainBg = curtainBg,
                                    targetBounds = targetBoundsSnapshot,
                                    rebuildShelfBeforeReveal = true,
                                    switchGen = switchGen,
                                    startedAtMs = SystemClock.uptimeMillis(),
                                )
                            }
                        }
                    )
                }
            activeAnimator = anim
            anim.start()
        }
    }

    private fun isIncomingTaskReady(taskId: Int, targetBounds: Rect): Boolean {
        if (taskId == INVALID_TASK_ID) return false
        val leash = findTaskLeash(taskId)
        if (leash == null || !leash.isValid) return false
        val info = taskOrganizer.getRunningTaskInfo(taskId) ?: return false
        val b = info.configuration.windowConfiguration.bounds
        return !b.isEmpty &&
            kotlin.math.abs(b.width() - targetBounds.width()) <= 24 &&
            kotlin.math.abs(b.height() - targetBounds.height()) <= 24
    }

    private fun finishTransitionWhenReady(
        incoming: WorkbenchApp,
        outgoingTaskId: Int,
        revealCard: WorkbenchShelfCardView,
        otherCard: WorkbenchShelfCardView? = null,
        curtainBg: View,
        targetBounds: Rect,
        rebuildShelfBeforeReveal: Boolean,
        switchGen: Int,
        startedAtMs: Long,
    ) {
        if (!isActive || switchGen != generation.get()) {
            clearSwitchingTaskOverrides()
            removeTransitionOverlay()
            isSwitching = false
            return
        }
        val taskId = incoming.taskId
        val timedOut = SystemClock.uptimeMillis() - startedAtMs >= 550L
        if (taskId != INVALID_TASK_ID) {
            val info = taskOrganizer.getRunningTaskInfo(taskId)
            if (info != null) {
                val b = info.configuration.windowConfiguration.bounds
                if (b.isEmpty ||
                    kotlin.math.abs(b.width() - targetBounds.width()) > 24 ||
                    kotlin.math.abs(b.height() - targetBounds.height()) > 24
                ) {
                    val wct = WindowContainerTransaction()
                    wct.setWindowingMode(info.token, WINDOWING_MODE_MULTI_WINDOW)
                    wct.setBounds(info.token, targetBounds)
                    wct.reorder(info.token, true)
                    taskOrganizer.applyTransaction(wct)
                }
            }
        }
        val ready = isIncomingTaskReady(taskId, targetBounds)
        if (!ready && !timedOut) {
            mainHandler.postDelayed(
                {
                    finishTransitionWhenReady(
                        incoming,
                        outgoingTaskId,
                        revealCard,
                        otherCard,
                        curtainBg,
                        targetBounds,
                        rebuildShelfBeforeReveal,
                        switchGen,
                        startedAtMs,
                    )
                },
                24L,
            )
            return
        }

        // Update real shelf & anchor backdrop behind incoming task while the curtain is opaque.
        if (rebuildShelfBeforeReveal) {
            updateShelfAndControlPositions()
            rebuildShelfCards()
        }
        shelfWindowView?.alpha = 1f
        switchingIncomingAlpha = 1f
        if (taskId != INVALID_TASK_ID) {
            applyActiveLeashStyling(taskId, targetBounds)
            scheduleActiveLeashStyling(taskId, targetBounds)
        }

        // Wait 2 VSync frames so both the rebuilt shelf and live task buffer latch before reveal.
        val anchor: View = shelfWindowView ?: revealCard
        anchor.postOnAnimation {
            if (!isActive || switchGen != generation.get()) return@postOnAnimation
            anchor.postOnAnimation {
                if (!isActive || switchGen != generation.get()) return@postOnAnimation
                // Reveal pixel-identical resting shelf + wallpaper backdrop beneath revealCard.
                curtainBg.visibility = View.GONE
                otherCard?.visibility = View.GONE
                handleWindowView?.animate()?.alpha(1f)?.setDuration(120L)?.start()
                cornerWindowView?.animate()?.alpha(1f)?.setDuration(120L)?.start()

                val snap = incoming.snapshot
                val snapMatchesAspect =
                    if (snap != null && !snap.isRecycled && snap.height > 0 && targetBounds.height() > 0) {
                        val sRatio = snap.width.toFloat() / snap.height.toFloat()
                        val bRatio = targetBounds.width().toFloat() / targetBounds.height().toFloat()
                        kotlin.math.abs(sRatio - bRatio) <= 0.16f
                    } else {
                        false
                    }
                val dissolveMs = if (snapMatchesAspect) 65L else 45L
                revealCard.animate()
                    .alpha(0f)
                    .setDuration(dissolveMs)
                    .setInterpolator(LINEAR_INTERPOLATOR)
                    .withEndAction {
                        if (switchGen != generation.get()) return@withEndAction
                        if (taskId != INVALID_TASK_ID) {
                            applyActiveLeashStyling(taskId, activeBounds)
                        }
                        if (outgoingTaskId != INVALID_TASK_ID && outgoingTaskId != taskId) {
                            setTaskLeashAlpha(outgoingTaskId, 1f)
                        }
                        clearSwitchingTaskOverrides()
                        removeTransitionOverlay()
                        isSwitching = false
                    }
                    .start()
            }
        }
    }

    private fun clearSwitchingTaskOverrides() {
        val outId = switchingOutgoingTaskId
        val inId = switchingIncomingTaskId
        switchingIncomingTaskId = INVALID_TASK_ID
        switchingOutgoingTaskId = INVALID_TASK_ID
        switchingIncomingAlpha = 1f
        if (outId != INVALID_TASK_ID && outId != activeApp?.taskId) {
            setTaskLeashAlpha(outId, 1f)
        }
        if (inId != INVALID_TASK_ID && inId != activeApp?.taskId) {
            setTaskLeashAlpha(inId, 1f)
        }
    }

    private fun setTaskLeashAlpha(taskId: Int, alpha: Float) {
        if (taskId == INVALID_TASK_ID) return
        val leash = findTaskLeash(taskId) ?: return
        if (!leash.isValid) return
        tmpTx.setAlpha(leash, alpha).apply()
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

    /** Toggles between Top-shelf and Left-shelf 3D stack with a smooth OriginOS-style morph. */
    private fun toggleLayoutMode() {
        if (!isActive || isSwitching) return
        val currentActive = activeApp ?: return
        dismissMenus()
        isSwitching = true
        val switchGen = generation.get()

        val oldMode = layoutMode
        val oldIsLeft = oldMode == LayoutMode.LEFT_SHELF
        val oldActiveBounds = Rect(activeBounds)
        val count = min(shelfApps.size, MAX_SHELF_APPS)
        val showAdd = count < MAX_SHELF_APPS
        val oldLayout = currentShelfLayout ?: computeShelfLayout(oldMode, count, showAdd)

        val newMode =
            if (oldMode == LayoutMode.TOP_SHELF) LayoutMode.LEFT_SHELF
            else LayoutMode.TOP_SHELF
        val newIsLeft = newMode == LayoutMode.LEFT_SHELF

        ioExecutor.execute {
            val freshActive = loadTaskSnapshotBitmap(currentActive.taskId, preferFreshCapture = true)
            mainExecutor.execute {
                if (switchGen != generation.get() || !isActive || activeApp !== currentActive) {
                    isSwitching = false
                    return@execute
                }
                if (freshActive != null) currentActive.snapshot = freshActive

                layoutMode = newMode
                customWidthRatio = 1f
                customHeightRatio = 1f
                customOffsetX = 0
                customOffsetY = 0
                computeActiveBounds(activeBounds)
                val newActiveBounds = Rect(activeBounds)
                val newLayout = computeShelfLayout(newMode, count, showAdd)
                currentShelfLayout = newLayout

                val overlay = createTransitionOverlay()
                if (overlay == null) {
                    applyActiveTaskBounds(currentActive.taskId, newActiveBounds, bringToFront = false)
                    updateShelfAndControlPositions()
                    rebuildShelfCards()
                    isSwitching = false
                    return@execute
                }

                val curtainBg = buildCurtainBackground()
                overlay.addView(
                    curtainBg,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
                curtainBgView = curtainBg

                val oldRotY = if (oldIsLeft) LEFT_CARD_TILT_Y else 0f
                val newRotY = if (newIsLeft) LEFT_CARD_TILT_Y else 0f
                val oldCamDp = if (oldIsLeft) LEFT_CAM_DIST_DP else TOP_CAM_DIST_DP
                val newCamDp = if (newIsLeft) LEFT_CAM_DIST_DP else TOP_CAM_DIST_DP
                val activeRadiusPx = WorkbenchUi.dp(context, ACTIVE_CORNER_RADIUS_DP)
                val shelfRadiusPx = WorkbenchUi.dp(context, SHELF_CORNER_RADIUS_DP)

                val shelfClones = ArrayList<Pair<WorkbenchShelfCardView, Pair<Rect, Rect>>>()
                for (i in 0 until count) {
                    val oRect = oldLayout.cardRects.getOrNull(i) ?: continue
                    val nRect = newLayout.cardRects.getOrNull(i) ?: continue
                    val clone =
                        WorkbenchShelfCardView(context).apply {
                            bind(shelfApps[i].icon, shelfApps[i].snapshot, badgeAtBottom = oldIsLeft)
                            cameraDistance = WorkbenchUi.dp(context, oldCamDp)
                            rotationY = oldRotY
                            applyMorphRect(
                                baseLeft = nRect.left.toFloat(),
                                baseTop = nRect.top.toFloat(),
                                baseW = nRect.width().toFloat(),
                                baseH = nRect.height().toFloat(),
                                targetCenterX = visualCenterXForSlot(oRect, oldIsLeft),
                                targetCenterY = oRect.exactCenterY(),
                                targetW = oRect.width().toFloat(),
                                targetH = oRect.height().toFloat(),
                                visualRadiusPx = shelfRadiusPx,
                            )
                        }
                    curtainBg.addView(clone, rectToLayoutParams(nRect))
                    shelfClones.add(clone to (oRect to nRect))
                }

                val oldAdd = oldLayout.addRect
                val newAdd = newLayout.addRect
                val addClone =
                    if (oldAdd != null && newAdd != null) {
                        WorkbenchAddCardView(context).apply {
                            cameraDistance = WorkbenchUi.dp(context, oldCamDp)
                            rotationY = oldRotY
                            applyMorphRect(
                                baseLeft = newAdd.left.toFloat(),
                                baseTop = newAdd.top.toFloat(),
                                baseW = newAdd.width().toFloat(),
                                baseH = newAdd.height().toFloat(),
                                targetCenterX = visualCenterXForSlot(oldAdd, oldIsLeft),
                                targetCenterY = oldAdd.exactCenterY(),
                                targetW = oldAdd.width().toFloat(),
                                targetH = oldAdd.height().toFloat(),
                                visualRadiusPx = shelfRadiusPx,
                            )
                        }.also { curtainBg.addView(it, rectToLayoutParams(newAdd)) }
                    } else {
                        null
                    }

                val baseLeft = newActiveBounds.left.toFloat()
                val baseTop = newActiveBounds.top.toFloat()
                val baseW = newActiveBounds.width().toFloat().coerceAtLeast(1f)
                val baseH = newActiveBounds.height().toFloat().coerceAtLeast(1f)
                val activeCard =
                    WorkbenchShelfCardView(context).apply {
                        bind(currentActive.icon, currentActive.snapshot, badgeAtBottom = false)
                        cameraDistance = WorkbenchUi.dp(context, TOP_CAM_DIST_DP)
                        setBadgeAlpha(0f)
                        applyMorphRect(
                            baseLeft = baseLeft,
                            baseTop = baseTop,
                            baseW = baseW,
                            baseH = baseH,
                            targetCenterX = oldActiveBounds.exactCenterX(),
                            targetCenterY = oldActiveBounds.exactCenterY(),
                            targetW = oldActiveBounds.width().toFloat(),
                            targetH = oldActiveBounds.height().toFloat(),
                            visualRadiusPx = activeRadiusPx,
                        )
                    }
                overlay.addView(activeCard, rectToLayoutParams(newActiveBounds))

                val totalMorphItems = shelfClones.size + if (addClone != null) 1 else 0
                val staggerSpan = if (totalMorphItems > 1) 0.18f else 0f

                runAfterFrameCommitted(overlay) {
                    if (switchGen != generation.get() || !isActive) {
                        removeTransitionOverlay()
                        isSwitching = false
                        return@runAfterFrameCommitted
                    }
                    handleWindowView?.alpha = 0f
                    cornerWindowView?.alpha = 0f
                    applyActiveTaskBounds(currentActive.taskId, newActiveBounds, bringToFront = false)
                    updateShelfAndControlPositions()
                    rebuildShelfCards()

                    activeAnimator?.cancel()
                    val anim =
                        ValueAnimator.ofFloat(0f, 1f).apply {
                            duration = LAYOUT_ANIM_MS
                            interpolator = ORIGIN_DECEL_INTERPOLATOR
                            addUpdateListener { va ->
                                val p = va.animatedValue as Float
                                activeCard.applyMorphRect(
                                    baseLeft = baseLeft,
                                    baseTop = baseTop,
                                    baseW = baseW,
                                    baseH = baseH,
                                    targetCenterX = lerp(oldActiveBounds.exactCenterX(), newActiveBounds.exactCenterX(), p),
                                    targetCenterY = lerp(oldActiveBounds.exactCenterY(), newActiveBounds.exactCenterY(), p),
                                    targetW = lerp(oldActiveBounds.width().toFloat(), newActiveBounds.width().toFloat(), p),
                                    targetH = lerp(oldActiveBounds.height().toFloat(), newActiveBounds.height().toFloat(), p),
                                    visualRadiusPx = activeRadiusPx,
                                )
                                for (i in shelfClones.indices) {
                                    val (clone, rects) = shelfClones[i]
                                    val (oRect, nRect) = rects
                                    val startFrac =
                                        if (totalMorphItems > 1) staggerSpan * i / (totalMorphItems - 1)
                                        else 0f
                                    val cardP = ((p - startFrac) / (1f - staggerSpan)).coerceIn(0f, 1f)
                                    val eased = ORIGIN_DECEL_INTERPOLATOR.getInterpolation(cardP)
                                    clone.cameraDistance =
                                        WorkbenchUi.dp(context, lerp(oldCamDp, newCamDp, eased))
                                    clone.rotationY = lerp(oldRotY, newRotY, eased)
                                    clone.setBadgeAtBottom(if (eased >= 0.5f) newIsLeft else oldIsLeft)
                                    clone.applyMorphRect(
                                        baseLeft = nRect.left.toFloat(),
                                        baseTop = nRect.top.toFloat(),
                                        baseW = nRect.width().toFloat(),
                                        baseH = nRect.height().toFloat(),
                                        targetCenterX = lerp(
                                            visualCenterXForSlot(oRect, oldIsLeft),
                                            visualCenterXForSlot(nRect, newIsLeft),
                                            eased,
                                        ),
                                        targetCenterY = lerp(oRect.exactCenterY(), nRect.exactCenterY(), eased),
                                        targetW = lerp(oRect.width().toFloat(), nRect.width().toFloat(), eased),
                                        targetH = lerp(oRect.height().toFloat(), nRect.height().toFloat(), eased),
                                        visualRadiusPx = shelfRadiusPx,
                                    )
                                }
                                if (addClone != null && oldAdd != null && newAdd != null) {
                                    val startFrac = if (totalMorphItems > 1) staggerSpan else 0f
                                    val cardP = ((p - startFrac) / (1f - staggerSpan)).coerceIn(0f, 1f)
                                    val eased = ORIGIN_DECEL_INTERPOLATOR.getInterpolation(cardP)
                                    addClone.cameraDistance =
                                        WorkbenchUi.dp(context, lerp(oldCamDp, newCamDp, eased))
                                    addClone.rotationY = lerp(oldRotY, newRotY, eased)
                                    addClone.applyMorphRect(
                                        baseLeft = newAdd.left.toFloat(),
                                        baseTop = newAdd.top.toFloat(),
                                        baseW = newAdd.width().toFloat(),
                                        baseH = newAdd.height().toFloat(),
                                        targetCenterX = lerp(
                                            visualCenterXForSlot(oldAdd, oldIsLeft),
                                            visualCenterXForSlot(newAdd, newIsLeft),
                                            eased,
                                        ),
                                        targetCenterY = lerp(oldAdd.exactCenterY(), newAdd.exactCenterY(), eased),
                                        targetW = lerp(oldAdd.width().toFloat(), newAdd.width().toFloat(), eased),
                                        targetH = lerp(oldAdd.height().toFloat(), newAdd.height().toFloat(), eased),
                                        visualRadiusPx = shelfRadiusPx,
                                    )
                                }
                            }
                            addListener(
                                object : AnimatorListenerAdapter() {
                                    override fun onAnimationEnd(animation: Animator) {
                                        if (activeAnimator === animation) activeAnimator = null
                                        finishTransitionWhenReady(
                                            incoming = currentActive,
                                            outgoingTaskId = INVALID_TASK_ID,
                                            revealCard = activeCard,
                                            curtainBg = curtainBg,
                                            targetBounds = newActiveBounds,
                                            rebuildShelfBeforeReveal = false,
                                            switchGen = switchGen,
                                            startedAtMs = SystemClock.uptimeMillis(),
                                        )
                                    }
                                }
                            )
                        }
                    activeAnimator = anim
                    anim.start()
                }
            }
        }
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
                val top =
                    taskOrganizer.getRunningTasks(Display.DEFAULT_DISPLAY)
                        .firstOrNull { it.topActivity?.packageName == chosen.packageName }
                if (top != null) {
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
        clearSwitchingTaskOverrides()
        cancelPendingLeashStyling()
        unregisterTaskStackListener()
        activeAnimator?.cancel()
        activeAnimator = null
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
        if (!isActive || isSwitching) return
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

        // 2. Three-dot handle pill at top center of activeBounds (tap for menu, hold/drag to move)
        val handle =
            ThreeDotHandleView(context).apply {
                setOnClickListener { showWorkbenchMenu() }
                onDragStart = ::onHandleDragStart
                onDragMove = ::onHandleDragMove
                onDragEnd = ::onHandleDragEnd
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
            if (!isSwitching) {
                it.animate().cancel()
                it.alpha = 1f
            }
        }
        cornerWindowView?.let {
            try {
                wm.updateViewLayout(it, buildCornerWindowParams())
            } catch (_: Throwable) {
            }
            if (!isSwitching) {
                it.animate().cancel()
                it.alpha = 1f
            }
        }
    }

    private fun computeShelfLayout(mode: LayoutMode, count: Int, showAddCard: Boolean): ShelfLayout {
        val totalSlots = count + if (showAddCard) 1 else 0
        if (totalSlots == 0) return ShelfLayout(emptyList(), null, 0, 0)
        val rects = ArrayList<Rect>(count)
        if (mode == LayoutMode.TOP_SHELF) {
            val sideMargin = WorkbenchUi.dpPx(context, 16f)
            val gap = WorkbenchUi.dpPx(context, 10f)
            val shelfH = computeTopShelfHeightPx()
            val cardH = shelfH - WorkbenchUi.dpPx(context, 16f)
            val denom = max(totalSlots, 4)
            val maxCardW = (displayWidth - sideMargin * 2 - gap * (denom - 1)) / denom
            val cardW = min(maxCardW, (cardH * 0.68f).roundToInt())
            val totalW = totalSlots * cardW + (totalSlots - 1) * gap
            val startX = (displayWidth - totalW) / 2
            val topY = statusBarInset + WorkbenchUi.dpPx(context, 8f)
            for (i in 0 until count) {
                val left = startX + i * (cardW + gap)
                rects.add(Rect(left, topY, left + cardW, topY + cardH))
            }
            val addRect =
                if (showAddCard) {
                    val left = startX + count * (cardW + gap)
                    Rect(left, topY, left + cardW, topY + cardH)
                } else {
                    null
                }
            return ShelfLayout(rects, addRect, cardW, cardH)
        } else {
            val availH = displayHeight - statusBarInset - navBarInset - WorkbenchUi.dpPx(context, 36f)
            val gap = WorkbenchUi.dpPx(context, 12f)
            val cardH = min(WorkbenchUi.dpPx(context, 144f), (availH - gap * (totalSlots - 1)) / totalSlots)
            val cardW = WorkbenchUi.dpPx(context, 68f)
            val totalH = totalSlots * cardH + (totalSlots - 1) * gap
            val startY = statusBarInset + ((displayHeight - statusBarInset - navBarInset) - totalH) / 2
            val leftOffset = WorkbenchUi.dpPx(context, 6f)
            for (i in 0 until count) {
                val top = startY + i * (cardH + gap)
                rects.add(Rect(leftOffset, top, leftOffset + cardW, top + cardH))
            }
            val addRect =
                if (showAddCard) {
                    val top = startY + count * (cardH + gap)
                    Rect(leftOffset, top, leftOffset + cardW, top + cardH)
                } else {
                    null
                }
            return ShelfLayout(rects, addRect, cardW, cardH)
        }
    }

    private fun rebuildShelfCards() {
        val container = shelfWindowView ?: return
        container.removeAllViews()
        shelfCardViews.clear()
        shelfCardRects.clear()

        val count = min(shelfApps.size, MAX_SHELF_APPS)
        val showAddCard = count < MAX_SHELF_APPS
        val layout = computeShelfLayout(layoutMode, count, showAddCard)
        currentShelfLayout = layout
        if (layout.cardW <= 0 || layout.cardH <= 0) return

        val isLeft = layoutMode == LayoutMode.LEFT_SHELF
        val shelfOriginY = statusBarInset
        val camDist = WorkbenchUi.dp(context, if (isLeft) LEFT_CAM_DIST_DP else TOP_CAM_DIST_DP)
        val rotY = if (isLeft) LEFT_CARD_TILT_Y else 0f

        for (i in 0 until count) {
            val app = shelfApps[i]
            val rect = layout.cardRects[i]
            val card =
                WorkbenchShelfCardView(context).apply {
                    bind(
                        icon = app.icon,
                        snapshot = app.snapshot,
                        badgeAtBottom = isLeft,
                        onRemove = null,
                    )
                    cameraDistance = camDist
                    pivotX = if (isLeft) 0f else rect.width() * 0.5f
                    pivotY = rect.height() * 0.5f
                    rotationX = 0f
                    rotationY = rotY
                    setOnClickListener { switchWithShelfApp(i) }
                }
            val lp =
                FrameLayout.LayoutParams(rect.width(), rect.height()).apply {
                    leftMargin = rect.left
                    topMargin = rect.top - shelfOriginY
                }
            container.addView(card, lp)
            shelfCardViews.add(card)
            shelfCardRects.add(rect)
        }
        layout.addRect?.let { addRect ->
            val addCard =
                WorkbenchAddCardView(context).apply {
                    cameraDistance = camDist
                    pivotX = if (isLeft) 0f else addRect.width() * 0.5f
                    pivotY = addRect.height() * 0.5f
                    rotationX = 0f
                    rotationY = rotY
                    setOnClickListener { showAddShelfAppPicker() }
                }
            val lp =
                FrameLayout.LayoutParams(addRect.width(), addRect.height()).apply {
                    leftMargin = addRect.left
                    topMargin = addRect.top - shelfOriginY
                }
            container.addView(addCard, lp)
        }
    }

    // ---- Handle Drag-to-Move ----

    private fun onHandleDragStart(rawX: Float, rawY: Float) {
        dismissMenus()
        dragStartBounds.set(activeBounds)
        dragStartX = rawX
        dragStartY = rawY
    }

    private fun onHandleDragMove(rawX: Float, rawY: Float) {
        val dx = (rawX - dragStartX).roundToInt()
        val dy = (rawY - dragStartY).roundToInt()
        val margin = WorkbenchUi.dpPx(context, 4f)
        val w = dragStartBounds.width()
        val h = dragStartBounds.height()
        val minLeft =
            if (layoutMode == LayoutMode.LEFT_SHELF) WorkbenchUi.dpPx(context, 78f)
            else margin
        val maxLeft = max(minLeft, displayWidth - w - margin)
        val minTop = statusBarInset + margin
        val maxTop = max(minTop, displayHeight - navBarInset - h - margin)

        val newLeft = (dragStartBounds.left + dx).coerceIn(minLeft, maxLeft)
        val newTop = (dragStartBounds.top + dy).coerceIn(minTop, maxTop)
        activeBounds.offsetTo(newLeft, newTop)

        val leash = activeLeash ?: activeApp?.taskId?.let { findTaskLeash(it) }?.also { activeLeash = it }
        if (leash != null && leash.isValid) {
            tmpTx
                .setPosition(leash, newLeft.toFloat(), newTop.toFloat())
                .setCornerRadius(leash, WorkbenchUi.dp(context, ACTIVE_CORNER_RADIUS_DP))
                .apply()
        }
        val wm = windowManager ?: return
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

    private fun onHandleDragEnd(rawX: Float, rawY: Float) {
        val base = Rect()
        val savedOx = customOffsetX
        val savedOy = customOffsetY
        customOffsetX = 0
        customOffsetY = 0
        computeActiveBounds(base)
        customOffsetX = activeBounds.left - base.left
        customOffsetY = activeBounds.top - base.top
        if (activeBounds.width() <= 0 || activeBounds.height() <= 0) {
            customOffsetX = savedOx
            customOffsetY = savedOy
        }
        activeApp?.let { applyActiveTaskBounds(it.taskId, activeBounds, bringToFront = false) }
        updateShelfAndControlPositions()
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
        val leash = activeLeash ?: activeApp?.taskId?.let { findTaskLeash(it) }?.also { activeLeash = it }
        if (leash != null && leash.isValid && dragStartBounds.width() > 0 && dragStartBounds.height() > 0) {
            val sx = activeBounds.width().toFloat() / dragStartBounds.width().toFloat()
            val sy = activeBounds.height().toFloat() / dragStartBounds.height().toFloat()
            val scaledRadius = WorkbenchUi.dp(context, ACTIVE_CORNER_RADIUS_DP) / max(0.5f, min(sx, sy))
            tmpTx
                .setPosition(leash, activeBounds.left.toFloat(), activeBounds.top.toFloat())
                .setScale(leash, sx, sy)
                .setCornerRadius(leash, scaledRadius)
                .apply()
        }
        val wm = windowManager ?: return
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
        scheduleActiveLeashStyling(taskId, bounds)
    }

    private fun cancelPendingLeashStyling() {
        for (r in pendingLeashStyleRunnables) {
            mainHandler.removeCallbacks(r)
        }
        pendingLeashStyleRunnables.clear()
    }

    /**
     * Re-applies crop, corner radius and shadow several times so they survive
     * Task.resetSurfaceControlTransforms() when WM finishes the split-exit or resize transition.
     */
    private fun scheduleActiveLeashStyling(taskId: Int, bounds: Rect) {
        cancelPendingLeashStyling()
        val snapshotBounds = Rect(bounds)
        val delays = longArrayOf(0L, 16L, 50L, 120L, 240L, 400L, 600L, 850L)
        for (delay in delays) {
            val r = Runnable { applyActiveLeashStyling(taskId, snapshotBounds) }
            pendingLeashStyleRunnables.add(r)
            if (delay == 0L) {
                applyActiveLeashStyling(taskId, snapshotBounds)
            } else {
                mainHandler.postDelayed(r, delay)
            }
        }
    }

    private fun applyActiveLeashStyling(taskId: Int, bounds: Rect) {
        if (!isActive || activeApp?.taskId != taskId) return
        val leash = findTaskLeash(taskId) ?: return
        activeLeash = leash
        val radius = WorkbenchUi.dp(context, ACTIVE_CORNER_RADIUS_DP)
        val alpha =
            when (taskId) {
                switchingIncomingTaskId -> switchingIncomingAlpha
                switchingOutgoingTaskId -> 0f
                else -> 1f
            }
        tmpTx
            .setScale(leash, 1f, 1f)
            .setPosition(leash, bounds.left.toFloat(), bounds.top.toFloat())
            .setWindowCrop(leash, bounds.width(), bounds.height())
            .setCornerRadius(leash, radius)
            .setShadowRadius(leash, WorkbenchUi.dp(context, 16f))
            .setAlpha(leash, alpha)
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
                .setAlpha(leash, 1f)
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
            taskOrganizer.getRunningTaskLeash(taskId)
        } catch (_: Throwable) {
            null
        }
    }

    private fun registerTaskStackListener() {
        if (taskStackListenerRegistered) return
        try {
            activityTaskManager.registerTaskStackListener(taskStackListener)
            taskStackListenerRegistered = true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to register task stack listener", t)
        }
    }

    private fun unregisterTaskStackListener() {
        if (!taskStackListenerRegistered) return
        taskStackListenerRegistered = false
        try {
            activityTaskManager.unregisterTaskStackListener(taskStackListener)
        } catch (_: Throwable) {
        }
    }

    private fun resolveHomePackages(): Set<String> {
        val homes = HashSet<String>()
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        try {
            val resolved = context.packageManager.queryIntentActivities(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(0),
            )
            for (ri in resolved) {
                ri.activityInfo?.packageName?.let { homes.add(it) }
            }
        } catch (_: Throwable) {
        }
        return homes
    }

    private fun loadPreBlurredWallpaper(
        winContext: Context,
        userId: Int,
        reqW: Int,
        reqH: Int,
    ): Bitmap? {
        val drawable =
            WorkbenchWallpaperBackdrop.loadWallpaperDrawable(winContext, userId, reqW, reqH)
                ?: return null
        val dimAmount = WorkbenchWallpaperBackdrop.getWallpaperDimAmount(winContext)
        return WorkbenchWallpaperBackdrop.createBlurredBackdropBitmap(drawable, reqW, reqH, dimAmount)
    }

    private fun setCachedBlurredWallpaper(bmp: Bitmap?) {
        val old = cachedBlurredWallpaper
        cachedBlurredWallpaper = bmp
        if (old != null && old !== bmp && !old.isRecycled) {
            old.recycle()
        }
    }

    private fun createWallpaperBackdrop(
        winContext: Context?,
        display: Display?,
        userId: Int,
        preBlurred: Bitmap?,
    ) {
        releaseWallpaperBackdrop(recycleCached = false)
        if (winContext == null || display == null) return
        val backdrop = WorkbenchWallpaperBackdrop(winContext, display, rootTdaOrganizer)
        if (!backdrop.init(displayWidth, displayHeight, userId)) {
            backdrop.release(tmpTx)
            tmpTx.apply()
            return
        }
        wallpaperBackdrop = backdrop
        if (preBlurred != null && !preBlurred.isRecycled) {
            backdrop.setBlurredBitmap(preBlurred)
        }
        backdrop.getLeash()?.let { leash ->
            if (leash.isValid) {
                tmpTx.setLayer(leash, -1).show(leash).apply()
            }
        }
    }

    private fun releaseWallpaperBackdrop(recycleCached: Boolean = true) {
        val backdrop = wallpaperBackdrop
        wallpaperBackdrop = null
        if (backdrop != null && backdrop.release(tmpTx)) {
            tmpTx.apply()
        }
        if (recycleCached) {
            setCachedBlurredWallpaper(null)
        }
    }

    private fun buildCurtainBackground(): FrameLayout {
        val bg = FrameLayout(context)
        val bmp = cachedBlurredWallpaper
        if (bmp != null && !bmp.isRecycled) {
            val iv =
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(bmp)
                }
            bg.addView(
                iv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        } else {
            bg.setBackgroundColor(Color.rgb(20, 24, 34))
        }
        return bg
    }

    private fun buildStaticShelfCardClone(
        app: WorkbenchApp,
        rect: Rect,
        isLeft: Boolean,
    ): WorkbenchShelfCardView =
        WorkbenchShelfCardView(context).apply {
            bind(icon = app.icon, snapshot = app.snapshot, badgeAtBottom = isLeft, onRemove = null)
            cameraDistance = WorkbenchUi.dp(context, if (isLeft) LEFT_CAM_DIST_DP else TOP_CAM_DIST_DP)
            pivotX = if (isLeft) 0f else rect.width() * 0.5f
            pivotY = rect.height() * 0.5f
            rotationY = if (isLeft) LEFT_CARD_TILT_Y else 0f
        }

    private fun buildStaticAddCardClone(rect: Rect, isLeft: Boolean): WorkbenchAddCardView =
        WorkbenchAddCardView(context).apply {
            cameraDistance = WorkbenchUi.dp(context, if (isLeft) LEFT_CAM_DIST_DP else TOP_CAM_DIST_DP)
            pivotX = if (isLeft) 0f else rect.width() * 0.5f
            pivotY = rect.height() * 0.5f
            rotationY = if (isLeft) LEFT_CARD_TILT_Y else 0f
        }

    private fun rectToLayoutParams(rect: Rect): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(rect.width(), rect.height()).apply {
            leftMargin = rect.left
            topMargin = rect.top
        }

    private fun visualCenterXForSlot(rect: Rect, isLeft: Boolean): Float =
        if (isLeft) {
            rect.left +
                rect.width() * 0.5f * cos(Math.toRadians(LEFT_CARD_TILT_Y.toDouble())).toFloat()
        } else {
            rect.exactCenterX()
        }

    private fun lerp(start: Float, end: Float, fraction: Float): Float =
        start + (end - start) * fraction

    private fun runAfterFrameCommitted(view: View, action: () -> Unit) {
        val fired = AtomicBoolean(false)
        val fire = {
            if (fired.compareAndSet(false, true)) {
                action()
            }
        }
        val vto = view.viewTreeObserver
        if (vto.isAlive) {
            vto.registerFrameCommitCallback { mainExecutor.execute(fire) }
        }
        mainHandler.postDelayed(fire, 48L)
        view.invalidate()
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
        curtainBgView = null
        transitionOverlayView?.let { overlay ->
            for (i in 0 until overlay.childCount) {
                overlay.getChildAt(i)?.animate()?.cancel()
            }
            overlay.animate().cancel()
            try {
                wm.removeViewImmediate(overlay)
            } catch (_: Throwable) {
            }
            transitionOverlayView = null
        }
    }

    private fun removeShelfAndControls() {
        val wm = windowManager ?: return
        shelfWindowView?.let {
            it.animate().cancel()
            try {
                wm.removeViewImmediate(it)
            } catch (_: Throwable) {
            }
            shelfWindowView = null
        }
        handleWindowView?.let {
            it.animate().cancel()
            try {
                wm.removeViewImmediate(it)
            } catch (_: Throwable) {
            }
            handleWindowView = null
        }
        cornerWindowView?.let {
            it.animate().cancel()
            try {
                wm.removeViewImmediate(it)
            } catch (_: Throwable) {
            }
            cornerWindowView = null
        }
        shelfCardViews.clear()
        shelfCardRects.clear()
        currentShelfLayout = null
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
            val baseLeft = (displayWidth - w) / 2
            val left = (baseLeft + customOffsetX).coerceIn(marginH, max(marginH, displayWidth - marginH - w))
            val minTop = statusBarInset + WorkbenchUi.dpPx(context, 4f)
            val clampedTop = (top + customOffsetY).coerceIn(minTop, max(minTop, displayHeight - marginBottom - h))
            out.set(left, clampedTop, left + w, clampedTop + h)
        } else {
            val baseLeft = WorkbenchUi.dpPx(context, 80f)
            val right = displayWidth - marginH
            val top = statusBarInset + WorkbenchUi.dpPx(context, 8f)
            val fullW = right - baseLeft
            val fullH = displayHeight - top - marginBottom
            val w = (fullW * customWidthRatio).roundToInt()
            val h = (fullH * customHeightRatio).roundToInt()
            val minLeft = WorkbenchUi.dpPx(context, 78f)
            val left = (baseLeft + customOffsetX).coerceIn(minLeft, max(minLeft, displayWidth - marginH - w))
            val clampedTop = (top + customOffsetY).coerceIn(top, max(top, displayHeight - marginBottom - h))
            out.set(left, clampedTop, left + w, clampedTop + h)
        }
    }

    private fun buildShelfWindowParams(): WindowManager.LayoutParams {
        val isLeft = layoutMode == LayoutMode.LEFT_SHELF
        // Visual card right edge is 6dp + 68dp*cos(19deg) ~= 70.3dp; keep shelf window <= 78dp
        // so it strictly stays clear of activeBounds.left (80dp) with zero touch/visual overlap.
        val width = if (isLeft) WorkbenchUi.dpPx(context, 78f) else displayWidth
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
        val seenPkgs = HashSet<String>(resolveHomePackages())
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
        val seenPkgs = HashSet<String>(excludePackages).apply { addAll(resolveHomePackages()) }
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

    private fun loadTaskSnapshotBitmap(
        taskId: Int,
        preferFreshCapture: Boolean = false,
    ): Bitmap? {
        if (taskId <= 0) return null
        val tsm = TaskSnapshotManager.getInstance()
        val fetchers =
            buildList<() -> TaskSnapshot?> {
                if (preferFreshCapture) {
                    // updateCache=false always captures real content while the task is visible.
                    add { tsm.takeTaskSnapshot(taskId, false /* updateCache */) }
                }
                add { tsm.getTaskSnapshot(taskId, TaskSnapshotManager.RESOLUTION_ANY) }
                add { tsm.getTaskSnapshot(taskId, TaskSnapshotManager.RESOLUTION_LOW) }
                add { tsm.getTaskSnapshot(taskId, TaskSnapshotManager.RESOLUTION_HIGH) }
            }
        try {
            for (fetch in fetchers) {
                val snapshot =
                    try {
                        fetch()
                    } catch (_: Throwable) {
                        null
                    } ?: continue
                var closeBuffer = true
                try {
                    // TaskSnapshot.getHardwareBuffer() always returns null in Android 17; use wrapToBitmap().
                    val wrapped = snapshot.wrapToBitmap() ?: continue
                    val copy =
                        try {
                            wrapped.copy(Bitmap.Config.ARGB_8888, false)
                        } catch (_: Throwable) {
                            null
                        }
                    if (copy != null && copy !== wrapped) {
                        wrapped.recycle()
                        return copy
                    }
                    closeBuffer = false
                    return wrapped
                } finally {
                    if (closeBuffer) {
                        snapshot.closeBuffer()
                    }
                }
            }
            Log.w(TAG, "No usable snapshot available for task $taskId (fresh=$preferFreshCapture)")
            return null
        } catch (t: Throwable) {
            Log.w(TAG, "Snapshot load failed for task $taskId: ${t.message}")
            return null
        }
    }

    companion object {
        private const val TAG = "SplitWorkbenchCtrl"
        private const val MAX_SHELF_APPS = 4
        private const val ENTER_ANIM_MS = 340L
        private const val LAYOUT_ANIM_MS = 360L
        private const val SWITCH_ANIM_MS = 340L
        private const val LEFT_CARD_TILT_Y = 19f
        private const val LEFT_CAM_DIST_DP = 620f
        private const val TOP_CAM_DIST_DP = 1200f
        private const val SHELF_CORNER_RADIUS_DP = 18f
        private const val ACTIVE_CORNER_RADIUS_DP = 26f
        private val ORIGIN_DECEL_INTERPOLATOR = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
        private val ORIGIN_OUT_INTERPOLATOR = PathInterpolator(0.30f, 0.0f, 0.20f, 1.0f)
        private val LINEAR_INTERPOLATOR = LinearInterpolator()
    }
}
