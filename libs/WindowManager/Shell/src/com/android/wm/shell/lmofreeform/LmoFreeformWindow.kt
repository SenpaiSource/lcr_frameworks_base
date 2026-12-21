/*
 * SPDX-FileCopyrightText: Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.wm.shell.lmofreeform

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityManager.RunningTaskInfo
import android.app.ActivityOptions
import android.app.ActivityTaskManager.INVALID_TASK_ID
import android.app.PendingIntent
import android.app.WindowConfiguration.ACTIVITY_TYPE_STANDARD
import android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN
import android.app.WindowConfiguration.WINDOWING_MODE_MULTI_WINDOW
import android.app.WindowConfiguration.WINDOWING_MODE_UNDEFINED
import android.content.ComponentName
import android.content.Intent
import android.graphics.Insets
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.os.Binder
import android.os.UserHandle
import android.util.Slog
import android.util.SparseArray
import android.util.TypedValue
import android.view.Choreographer
import android.view.Display
import android.view.SurfaceControl
import android.view.WindowInsets
import android.view.WindowManager.TRANSIT_CHANGE
import android.view.WindowManager.TRANSIT_CLOSE
import android.view.WindowManager.TRANSIT_OPEN
import android.view.WindowManager.TRANSIT_TO_BACK
import android.view.WindowManager.TRANSIT_TO_FRONT
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.window.TaskOrganizer.CreateRootTaskRequest
import android.window.TransitionInfo
import android.window.WindowContainerToken
import android.window.WindowContainerTransaction
import com.android.wm.shell.ShellTaskOrganizer
import com.android.wm.shell.common.DisplayLayout
import com.android.wm.shell.lmofreeform.LmoFreeformController.Action
import com.android.wm.shell.shared.TransitionUtil
import com.android.wm.shell.transition.Transitions
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class LmoFreeformWindow(
    private val controller: LmoFreeformController,
    val request: LaunchRequest,
) : ShellTaskOrganizer.TaskListener {

    private enum class State { CREATING, OPENING, OPEN, MINIMIZED, CLOSING, FULLSCREEN, RELEASED }

    private val context = controller.context
    private var state = State.CREATING
    private var rootInfo: RunningTaskInfo? = null
    private var rootLeash: SurfaceControl? = null
    private val leaves = ArrayList<RunningTaskInfo>()
    private val leafLeashes = SparseArray<SurfaceControl>()
    private val bounds = Rect()
    private val visualBounds = Rect()
    private val gestureStartBounds = Rect()
    private var densityDpi = 0
    private var decor: LmoFreeformDecor? = null
    private var minimizedIcon: LmoFreeformMinimizedIcon? = null
    private var animator: ValueAnimator? = null
    private val transaction = SurfaceControl.Transaction()
    private val insetsOwner = Binder()
    private var pillScale = 1f
    private var pillOffsetY = 0f
    private var closeFromSwipe = false
    private var fullscreenTaskId = INVALID_TASK_ID
    var minimizedY: Int? = null
    private val cornerRadius = dp(CORNER_RADIUS_DP)
    private val shadowRadius = dp(SHADOW_RADIUS_DP)

    val rootTaskId: Int
        get() = rootInfo?.taskId ?: INVALID_TASK_ID

    val topLeafTaskId: Int
        get() = leaves.lastOrNull()?.taskId ?: INVALID_TASK_ID

    val canInteract: Boolean
        get() = state == State.OPEN

    val canMinimize: Boolean
        get() = !request.isSidebarAllApps

    val canEnterFullscreen: Boolean
        get() = !request.isSidebarAllApps

    val width: Int
        get() = visualBounds.width()

    val height: Int
        get() = visualBounds.height()

    fun matches(other: LaunchRequest): Boolean {
        if (state == State.CLOSING || state == State.RELEASED || state == State.FULLSCREEN) {
            return false
        }
        if (other.taskId != INVALID_TASK_ID && leaves.any { it.taskId == other.taskId }) {
            return true
        }
        return other.freeformId == request.freeformId
    }

    fun create() {
        val layout = controller.displayLayout()
        if (layout == null) {
            release()
            return
        }
        computeInitialBounds(layout)
        controller.taskOrganizer.createRootTask(
            CreateRootTaskRequest()
                .setName("LmoFreeform")
                .setDisplayId(Display.DEFAULT_DISPLAY)
                .setWindowingMode(WINDOWING_MODE_MULTI_WINDOW)
                .setRemoveWithTaskOrganizer(true),
            this
        )
    }

    private fun computeInitialBounds(layout: DisplayLayout) {
        val displayWidth = layout.width()
        val displayHeight = layout.height()
        val size = defaultSize(displayWidth, displayHeight)
        val baseDensity = if (request.densityDpi > 0) request.densityDpi else layout.densityDpi()
        val scale = min(
            min(displayWidth, displayHeight).toFloat() / min(size.x, size.y),
            max(displayWidth, displayHeight).toFloat() / max(size.x, size.y)
        ).coerceAtLeast(1f)
        densityDpi = (baseDensity / scale).roundToInt().coerceAtLeast(MIN_DENSITY_DPI)

        val stable = controller.stableBounds(layout)
        val left: Int
        val top: Int
        if (displayWidth > displayHeight) {
            left = stable.left + SIDE_MARGIN_PX
            top = stable.centerY() - size.y / 2
        } else {
            left = (displayWidth - size.x) / 2
            top = displayHeight / 2 - displayHeight / 8 - size.y / 2
        }
        bounds.set(left, top, left + size.x, top + size.y)
        clampInto(bounds, stable)
        visualBounds.set(bounds)
    }

    private fun defaultSize(displayWidth: Int, displayHeight: Int): Point {
        val portrait = displayHeight >= displayWidth
        val height = (displayHeight * if (portrait) 0.4 else 0.7).roundToInt()
        val width = if (portrait) {
            (displayWidth * 0.7).roundToInt()
        } else {
            (displayHeight.toDouble() * displayHeight / displayWidth * 1.6).roundToInt()
        }
        return Point(width, height)
    }

    override fun onTaskAppeared(taskInfo: RunningTaskInfo, leash: SurfaceControl) {
        val root = rootInfo
        when {
            root == null -> onRootAppeared(taskInfo, leash)
            taskInfo.taskId == root.taskId -> Unit
            taskInfo.parentTaskId == root.taskId -> {
                leafLeashes.put(taskInfo.taskId, leash)
                onLeafAppeared(taskInfo)
            }
        }
    }

    override fun attachChildSurfaceToTask(taskId: Int, b: SurfaceControl.Builder) {
        taskSurface(taskId)?.let { b.setParent(it) }
    }

    override fun reparentChildSurfaceToTask(
        taskId: Int,
        sc: SurfaceControl,
        t: SurfaceControl.Transaction,
    ) {
        taskSurface(taskId)?.let { t.reparent(sc, it) }
    }

    private fun taskSurface(taskId: Int): SurfaceControl? =
        leafLeashes.get(taskId) ?: rootLeash

    override fun onTaskInfoChanged(taskInfo: RunningTaskInfo) {
        if (taskInfo.taskId == rootTaskId) {
            rootInfo = taskInfo
            return
        }
        val index = leaves.indexOfFirst { it.taskId == taskInfo.taskId }
        if (index >= 0) leaves[index] = taskInfo
    }

    override fun onBackPressedOnTaskRoot(taskInfo: RunningTaskInfo) {
        if (!canInteract) return
        if (leaves.size <= 1) close() else controller.removeTask(taskInfo.taskId)
    }

    override fun onTaskVanished(taskInfo: RunningTaskInfo) {
        if (taskInfo.taskId == rootTaskId) {
            release()
            return
        }
        leafLeashes.remove(taskInfo.taskId)
        if (!leaves.removeIf { it.taskId == taskInfo.taskId } || leaves.isNotEmpty()) return
        when (state) {
            State.OPEN, State.MINIMIZED, State.OPENING -> {
                state = State.CLOSING
                decor?.dismissMenu()
                minimizedIcon?.remove()
                minimizedIcon = null
            }
            else -> Unit
        }
        deleteRootIfIdle()
    }

    private fun onRootAppeared(taskInfo: RunningTaskInfo, leash: SurfaceControl) {
        rootInfo = taskInfo
        rootLeash = leash
        if (state != State.CREATING) {
            deleteRoot()
            return
        }
        val decor = LmoFreeformDecor(this, controller)
        if (!decor.attach(leash, bounds.width(), bounds.height())) {
            Slog.e(TAG, "Could not create the window controls for ${request.freeformId}")
            abort()
            return
        }
        this.decor = decor

        val token = taskInfo.token
        val wct = WindowContainerTransaction()
            .setBounds(token, bounds)
            .setDensityDpi(token, densityDpi)
            .setDisablePip(token, true)
            .setDisableLaunchAdjacent(token, true)
            .setInterceptBackPressedOnTaskRoot(token, true)
            .addInsetsSource(
                token, insetsOwner, 0, WindowInsets.Type.captionBar(),
                Insets.of(0, decor.topInset, 0, 0), null, 0
            )
            .addInsetsSource(
                token, insetsOwner, 1, WindowInsets.Type.captionBar(),
                Insets.of(0, 0, 0, decor.bottomInset), null, 0
            )
            .setAlwaysOnTop(token, true)
            .reorder(token, true)
        val type = when {
            moveExistingTask(wct, token) -> TRANSIT_CHANGE
            launchActivity(wct, token) -> TRANSIT_OPEN
            else -> {
                abort()
                return
            }
        }
        state = State.OPENING
        controller.startTransition(type, wct, this, Action.OPEN)
    }

    private fun moveExistingTask(wct: WindowContainerTransaction, root: WindowContainerToken):
            Boolean {
        val task = existingTask() ?: return false
        wct.reparent(task.token, root, true)
            .setWindowingMode(task.token, WINDOWING_MODE_UNDEFINED)
            .setBounds(task.token, Rect())
        return true
    }

    private fun existingTask(): RunningTaskInfo? {
        val organizer = controller.taskOrganizer
        if (request.taskId != INVALID_TASK_ID) {
            return organizer.getRunningTaskInfo(request.taskId)?.takeIf { canFloat(it) }
        }
        if (request.pendingIntent != null) return null
        val component = ComponentName(request.packageName, request.activityName)
        return organizer.getRunningTasks(Display.DEFAULT_DISPLAY).firstOrNull {
            it.userId == request.userId && canFloat(it) &&
                    (it.baseActivity == component || it.realActivity == component)
        }
    }

    private fun canFloat(task: RunningTaskInfo): Boolean =
        task.displayId == Display.DEFAULT_DISPLAY &&
                task.parentTaskId == INVALID_TASK_ID &&
                task.activityType == ACTIVITY_TYPE_STANDARD &&
                (task.windowingMode == WINDOWING_MODE_FULLSCREEN ||
                        task.windowingMode == WINDOWING_MODE_UNDEFINED)

    private fun launchActivity(wct: WindowContainerTransaction, root: WindowContainerToken):
            Boolean {
        val pendingIntent = request.pendingIntent ?: createLaunchIntent() ?: return false
        val options = ActivityOptions.makeBasic()
            .setLaunchRootTask(root)
            .setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
            )
        wct.sendPendingIntent(pendingIntent, null, options.toBundle())
        return true
    }

    private fun createLaunchIntent(): PendingIntent? {
        if (request.userId < 0) return null
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(request.packageName, request.activityName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            PendingIntent.getActivityAsUser(
                context, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                null, UserHandle.of(request.userId)
            )
        }.onFailure { Slog.e(TAG, "Could not create the launch intent", it) }.getOrNull()
    }

    private fun onLeafAppeared(taskInfo: RunningTaskInfo) {
        leaves.removeIf { it.taskId == taskInfo.taskId }
        leaves.add(taskInfo)
        controller.taskOrganizer.applyTransaction(
            WindowContainerTransaction().setTaskForceExcludedFromRecents(taskInfo.token, true)
        )
    }

    fun startAnimation(
        action: Action,
        info: TransitionInfo,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
        finishCallback: Transitions.TransitionFinishCallback,
    ) {
        when (action) {
            Action.OPEN -> animateOpen(info, startT, finishT, finishCallback)
            Action.BOUNDS -> applyBounds(info, startT, finishT, finishCallback)
            Action.CLOSE, Action.TASK_GONE -> animateClose(startT, finishT, finishCallback)
            Action.TO_RECENTS -> animateClose(startT, finishT, finishCallback, ::releaseToRecents)
            Action.MINIMIZE -> animateMinimize(startT, finishT, finishCallback)
            Action.RESTORE -> animateRestore(info, startT, finishT, finishCallback)
            Action.FULLSCREEN -> animateFullscreen(info, startT, finishT, finishCallback)
        }
    }

    fun onTransitionConsumed(action: Action) {
        when (action) {
            Action.OPEN -> if (state == State.OPENING) {
                state = if (leaves.isEmpty()) State.CLOSING else State.OPEN
                deleteRootIfIdle()
            }
            Action.BOUNDS -> decor?.hideVeil(animate = false)
            Action.MINIMIZE -> if (state == State.MINIMIZED) showMinimizedIcon()
            Action.TO_RECENTS -> releaseToRecents()
            Action.RESTORE -> Unit
            Action.CLOSE, Action.TASK_GONE, Action.FULLSCREEN -> deleteRootIfIdle()
        }
    }

    fun onRootTransitionReady(
        change: TransitionInfo.Change,
        info: TransitionInfo,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
    ) {
        if (state == State.CLOSING || state == State.RELEASED || state == State.FULLSCREEN) return
        if (TransitionUtil.isClosingMode(change.mode)) return
        val leash = rootLeash ?: return
        val end = change.endAbsBounds
        if (!end.isEmpty && end != bounds && animator == null) {
            bounds.set(end)
            visualBounds.set(end)
        }
        decor?.setSize(bounds.width(), bounds.height(), startT)
        val leaving = info.changes.mapNotNullTo(HashSet()) { other ->
            other.taskInfo?.takeIf {
                it.parentTaskId != rootTaskId && leafLeashes.indexOfKey(it.taskId) >= 0
            }?.taskId
        }
        for (t in arrayOf(startT, finishT)) {
            cropLeaves(t, bounds.width(), bounds.height(), leaving)
            t.setWindowCrop(leash, bounds.width(), bounds.height())
                .setCornerRadius(leash, cornerRadius)
                .setShadowRadius(leash, shadowRadius)
        }
    }

    fun isClosedBy(info: TransitionInfo): Boolean {
        if (state != State.OPEN) return false
        val root = rootInfo ?: return false
        var closing = false
        for (change in info.changes) {
            val task = change.taskInfo
            if (task == null) {
                if (change.parent != root.token && leaves.none { it.token == change.parent }) {
                    return false
                }
                continue
            }
            val ours = task.taskId == root.taskId || task.parentTaskId == root.taskId ||
                    leaves.any { it.taskId == task.taskId }
            if (!ours) return false
            if (change.mode == TRANSIT_CLOSE &&
                (task.taskId == root.taskId || leaves.size <= 1)
            ) {
                closing = true
            }
        }
        if (closing) state = State.CLOSING
        return closing
    }

    private fun animateOpen(
        info: TransitionInfo,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
        finishCallback: Transitions.TransitionFinishCallback,
    ) {
        val leash = rootLeash
        val launched = info.changes.any {
            val task = it.taskInfo
            task != null && task.parentTaskId == rootTaskId && !TransitionUtil.isClosingMode(it.mode)
        }
        if (leash == null || state != State.OPENING || (!launched && leaves.isEmpty())) {
            startT.apply()
            finishCallback.onTransitionFinished(null)
            state = State.CLOSING
            deleteRootIfIdle()
            return
        }
        prepareTaskSurfaces(info, startT, finishT)
        applyWindowSurface(startT, visualBounds, OPEN_START_SCALE, 0f)
        applyWindowSurface(finishT, visualBounds, 1f, 1f)
        startT.show(leash)
        finishT.show(leash)
        startT.apply()
        state = State.OPEN
        runAnimation(OPEN_DURATION_MS, DecelerateInterpolator(2f), { fraction ->
            applyWindowSurface(
                transaction, visualBounds,
                OPEN_START_SCALE + (1f - OPEN_START_SCALE) * fraction, fraction
            )
        }) {
            finishCallback.onTransitionFinished(null)
        }
    }

    private fun applyBounds(
        info: TransitionInfo,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
        finishCallback: Transitions.TransitionFinishCallback,
    ) {
        prepareTaskSurfaces(info, startT, finishT)
        if (animator == null) {
            visualBounds.set(bounds)
            applyWindowSurface(startT, bounds, 1f, 1f)
            applyWindowSurface(finishT, bounds, 1f, 1f)
        }
        startT.apply()
        finishCallback.onTransitionFinished(null)
        decor?.hideVeil(animate = true)
    }

    private fun animateClose(
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
        finishCallback: Transitions.TransitionFinishCallback,
        onFinished: () -> Unit = ::deleteRootIfIdle,
    ) {
        state = State.CLOSING
        decor?.dismissMenu()
        val leash = rootLeash
        if (leash == null) {
            startT.apply()
            finishCallback.onTransitionFinished(null)
            onFinished()
            return
        }
        finishT.hide(leash)
        startT.apply()
        val swipe = closeFromSwipe
        val startScale = pillScale
        val startOffset = pillOffsetY
        val travel = -dp(SWIPE_CLOSE_TRAVEL_DP)
        cancelAnimation()
        runAnimation(
            if (swipe) SWIPE_CLOSE_DURATION_MS else CLOSE_DURATION_MS,
            CLOSE_INTERPOLATOR,
            { fraction ->
                if (swipe) {
                    applyPillTransform(
                        transaction,
                        startScale + (SWIPE_CLOSE_SCALE - startScale) * fraction,
                        startOffset + travel * fraction,
                        (1f - fraction) * min(startScale, 1f)
                    )
                } else {
                    applyWindowSurface(
                        transaction, visualBounds,
                        1f + (CLOSE_SCALE - 1f) * fraction, 1f - fraction
                    )
                }
            }
        ) {
            finishCallback.onTransitionFinished(null)
            onFinished()
        }
    }

    private fun animateMinimize(
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
        finishCallback: Transitions.TransitionFinishCallback,
    ) {
        val leash = rootLeash
        if (leash == null) {
            startT.apply()
            finishCallback.onTransitionFinished(null)
            return
        }
        finishT.hide(leash)
            .setMatrix(leash, 1f, 0f, 0f, 1f)
            .setAlpha(leash, 1f)
            .setPosition(leash, bounds.left.toFloat(), bounds.top.toFloat())
        startT.apply()
        val display = controller.displayLayout()
        val targetX = (display?.width() ?: visualBounds.right).toFloat()
        val targetY = visualBounds.exactCenterY()
        runAnimation(MINIMIZE_DURATION_MS, CLOSE_INTERPOLATOR, { fraction ->
            val scale = 1f + (MINIMIZE_SCALE - 1f) * fraction
            val width = visualBounds.width() * scale
            val height = visualBounds.height() * scale
            val centerX = visualBounds.exactCenterX() +
                    (targetX - visualBounds.exactCenterX()) * fraction
            val centerY = visualBounds.exactCenterY() +
                    (targetY - visualBounds.exactCenterY()) * fraction
            transaction.setMatrix(leash, scale, 0f, 0f, scale)
                .setPosition(leash, centerX - width / 2f, centerY - height / 2f)
                .setAlpha(leash, 1f - fraction)
            applyFrame(transaction)
        }) {
            finishCallback.onTransitionFinished(null)
            if (state == State.MINIMIZED) showMinimizedIcon()
        }
    }

    private fun animateRestore(
        info: TransitionInfo,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
        finishCallback: Transitions.TransitionFinishCallback,
    ) {
        val leash = rootLeash
        if (leash == null) {
            startT.apply()
            finishCallback.onTransitionFinished(null)
            return
        }
        prepareTaskSurfaces(info, startT, finishT)
        applyWindowSurface(startT, visualBounds, OPEN_START_SCALE, 0f)
        applyWindowSurface(finishT, visualBounds, 1f, 1f)
        startT.show(leash)
        finishT.show(leash)
        startT.apply()
        runAnimation(OPEN_DURATION_MS, DecelerateInterpolator(2f), { fraction ->
            applyWindowSurface(
                transaction, visualBounds,
                OPEN_START_SCALE + (1f - OPEN_START_SCALE) * fraction, fraction
            )
        }) {
            finishCallback.onTransitionFinished(null)
        }
    }

    private fun animateFullscreen(
        info: TransitionInfo,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
        finishCallback: Transitions.TransitionFinishCallback,
    ) {
        val root = rootLeash
        if (root != null) {
            startT.hide(root)
            finishT.hide(root)
        }
        val change = info.changes.firstOrNull {
            it.taskInfo?.taskId == fullscreenTaskId && !TransitionUtil.isClosingMode(it.mode)
        }
        if (change == null) {
            startT.apply()
            finishCallback.onTransitionFinished(null)
            deleteRootIfIdle()
            return
        }
        val leash = change.leash
        val end = Rect(change.endAbsBounds)
        val endOffset = change.endRelOffset
        val start = currentVisualRect()
        finishT.setMatrix(leash, 1f, 0f, 0f, 1f)
            .setPosition(leash, endOffset.x.toFloat(), endOffset.y.toFloat())
            .setWindowCrop(leash, end.width(), end.height())
            .setCornerRadius(leash, 0f)
            .setAlpha(leash, 1f)
            .show(leash)
        startT.show(leash).setAlpha(leash, 1f).setWindowCrop(leash, end.width(), end.height())
        applyExpandFrame(startT, leash, start, end, 0f)
        startT.apply()
        runAnimation(FULLSCREEN_DURATION_MS, EMPHASIZED_INTERPOLATOR, { fraction ->
            applyExpandFrame(transaction, leash, start, end, fraction)
            applyFrame(transaction)
        }) {
            finishCallback.onTransitionFinished(null)
            deleteRootIfIdle()
        }
    }

    private fun applyExpandFrame(
        t: SurfaceControl.Transaction,
        leash: SurfaceControl,
        start: RectF,
        end: Rect,
        fraction: Float,
    ) {
        val left = start.left + (end.left - start.left) * fraction
        val top = start.top + (end.top - start.top) * fraction
        val width = start.width() + (end.width() - start.width()) * fraction
        val height = start.height() + (end.height() - start.height()) * fraction
        val scaleX = width / end.width().coerceAtLeast(1)
        val scaleY = height / end.height().coerceAtLeast(1)
        t.setMatrix(leash, scaleX, 0f, 0f, scaleY)
            .setPosition(leash, left, top)
            .setCornerRadius(leash, cornerRadius * (1f - fraction) / max(scaleX, 0.01f))
    }

    private fun prepareTaskSurfaces(
        info: TransitionInfo,
        startT: SurfaceControl.Transaction,
        finishT: SurfaceControl.Transaction,
    ) {
        for (change in info.changes) {
            val task = change.taskInfo ?: continue
            if (task.parentTaskId != rootTaskId || TransitionUtil.isClosingMode(change.mode)) {
                continue
            }
            for (t in arrayOf(startT, finishT)) {
                t.show(change.leash)
                    .setAlpha(change.leash, 1f)
                    .setMatrix(change.leash, 1f, 0f, 0f, 1f)
                    .setPosition(change.leash, 0f, 0f)
                    .setWindowCrop(change.leash, bounds.width(), bounds.height())
            }
        }
    }

    private fun applyWindowSurface(
        t: SurfaceControl.Transaction,
        rect: Rect,
        scale: Float,
        alpha: Float,
    ) {
        val leash = rootLeash ?: return
        val left = rect.left + rect.width() * (1f - scale) / 2f
        val top = rect.top + rect.height() * (1f - scale) / 2f
        t.setPosition(leash, left, top)
            .setMatrix(leash, scale, 0f, 0f, scale)
            .setWindowCrop(leash, rect.width(), rect.height())
            .setCornerRadius(leash, cornerRadius)
            .setShadowRadius(leash, shadowRadius)
            .setAlpha(leash, alpha)
        cropLeaves(t, rect.width(), rect.height())
        if (t === transaction) applyFrame(t)
    }

    private fun cropLeaves(
        t: SurfaceControl.Transaction,
        width: Int,
        height: Int,
        skip: Set<Int> = emptySet(),
    ) {
        for (i in 0 until leafLeashes.size()) {
            if (leafLeashes.keyAt(i) in skip) continue
            t.setPosition(leafLeashes.valueAt(i), 0f, 0f)
                .setWindowCrop(leafLeashes.valueAt(i), width, height)
        }
    }

    private fun applyPillTransform(
        t: SurfaceControl.Transaction,
        scale: Float,
        offsetY: Float,
        alpha: Float,
    ) {
        val leash = rootLeash ?: return
        val width = visualBounds.width() * scale
        val height = visualBounds.height() * scale
        t.setMatrix(leash, scale, 0f, 0f, scale)
            .setPosition(
                leash,
                visualBounds.exactCenterX() - width / 2f,
                visualBounds.bottom - height + offsetY
            )
            .setAlpha(leash, alpha.coerceIn(0f, 1f))
        if (t === transaction) applyFrame(t)
    }

    private fun currentVisualRect(): RectF {
        if (pillScale == 1f && pillOffsetY == 0f) return RectF(visualBounds)
        val width = visualBounds.width() * pillScale
        val height = visualBounds.height() * pillScale
        val left = visualBounds.exactCenterX() - width / 2f
        val top = visualBounds.bottom - height + pillOffsetY
        return RectF(left, top, left + width, top + height)
    }

    private fun applyFrame(t: SurfaceControl.Transaction) {
        t.setFrameTimelineVsync(Choreographer.getInstance().vsyncId)
        t.apply()
    }

    private fun runAnimation(
        duration: Long,
        interpolator: Interpolator,
        update: (Float) -> Unit,
        end: (cancelled: Boolean) -> Unit,
    ) {
        cancelAnimation()
        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = duration
        anim.interpolator = interpolator
        anim.addUpdateListener { update(it.animatedValue as Float) }
        anim.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (animator === animation) animator = null
                if (!cancelled) update(1f)
                end(cancelled)
            }
        })
        animator = anim
        anim.start()
    }

    fun cancelAnimation() {
        animator?.let {
            animator = null
            it.cancel()
        }
    }

    fun onDecorTouched() {
        if (state != State.OPEN) return
        controller.focusTask(topLeafTaskId)
    }

    fun beginMove() {
        cancelAnimation()
        gestureStartBounds.set(visualBounds)
    }

    fun moveBy(dx: Int, dy: Int) {
        if (!canInteract) return
        visualBounds.offsetTo(gestureStartBounds.left + dx, gestureStartBounds.top + dy)
        rootLeash?.let {
            transaction.setPosition(it, visualBounds.left.toFloat(), visualBounds.top.toFloat())
            applyFrame(transaction)
        }
    }

    fun endMove() {
        if (!canInteract) return
        settleAndCommit()
    }

    private fun settleAndCommit() {
        val target = Rect(visualBounds)
        clampInto(target, controller.stableBounds())
        if (target == visualBounds) {
            commitBounds()
            return
        }
        val from = Rect(visualBounds)
        val leash = rootLeash ?: return
        runAnimation(SETTLE_DURATION_MS, DecelerateInterpolator(), { fraction ->
            visualBounds.offsetTo(
                from.left + ((target.left - from.left) * fraction).roundToInt(),
                from.top + ((target.top - from.top) * fraction).roundToInt()
            )
            transaction.setPosition(leash, visualBounds.left.toFloat(), visualBounds.top.toFloat())
            applyFrame(transaction)
        }) { cancelled ->
            if (!cancelled) commitBounds()
        }
    }

    private fun commitBounds() {
        if (state != State.OPEN) return
        val root = rootInfo ?: return
        if (visualBounds == bounds) {
            decor?.hideVeil(animate = true)
            return
        }
        bounds.set(visualBounds)
        controller.startTransition(
            TRANSIT_CHANGE,
            WindowContainerTransaction().setBounds(root.token, bounds),
            this, Action.BOUNDS
        )
    }

    fun beginResize() {
        cancelAnimation()
        gestureStartBounds.set(visualBounds)
        controller.displayLayout()?.let { decor?.beginResize(it.width()) }
    }

    fun resizeTo(width: Int, height: Int, anchorRight: Boolean) {
        if (!canInteract) return
        val left = if (anchorRight) gestureStartBounds.right - width else gestureStartBounds.left
        val bottom = gestureStartBounds.bottom
        visualBounds.set(left, bottom - height, left + width, bottom)
        val leash = rootLeash ?: return
        transaction.setPosition(leash, visualBounds.left.toFloat(), visualBounds.top.toFloat())
            .setWindowCrop(leash, width, height)
        cropLeaves(transaction, width, height)
        decor?.resizeTo(transaction, width, height)
        applyFrame(transaction)
    }

    fun endResize(minimize: Boolean) {
        if (!canInteract) return
        if (minimize) {
            visualBounds.set(bounds)
            applyWindowSurface(transaction, bounds, 1f, 1f)
            decor?.endResize(bounds.width(), bounds.height())
            decor?.hideVeil(animate = false)
            minimize()
            return
        }
        decor?.endResize(visualBounds.width(), visualBounds.height())
        settleAndCommit()
    }

    fun maxResizeWidth(): Int = controller.stableBounds().width()

    fun maxResizeHeight(): Int = (controller.stableBounds().height() * 0.9f).roundToInt()

    fun minResizeSize(): Int = dp(MIN_WINDOW_SIZE_DP).roundToInt()

    fun minimizeThreshold(): Int = dp(MINIMIZE_THRESHOLD_DP).roundToInt()

    fun updatePillDrag(deltaY: Float) {
        if (!canInteract) return
        cancelAnimation()
        val distance = max(visualBounds.height().toFloat(), dp(PILL_SCALE_DISTANCE_DP))
        val delta = if (canEnterFullscreen) deltaY else deltaY.coerceAtMost(0f)
        pillScale = max(0.01f, 1f + delta / distance)
        pillOffsetY = if (pillScale < 1f) deltaY * 0.12f else 0f
        applyPillTransform(transaction, pillScale, pillOffsetY, min(pillScale, 1f))
    }

    fun resetPillDrag() {
        val startScale = pillScale
        val startOffset = pillOffsetY
        if (startScale == 1f && startOffset == 0f) return
        runAnimation(PILL_RESET_DURATION_MS, DecelerateInterpolator(), { fraction ->
            pillScale = startScale + (1f - startScale) * fraction
            pillOffsetY = startOffset * (1f - fraction)
            applyPillTransform(transaction, pillScale, pillOffsetY, min(pillScale, 1f))
        }) { cancelled ->
            if (!cancelled) {
                pillScale = 1f
                pillOffsetY = 0f
            }
        }
    }

    fun goBack() {
        if (!canInteract) return
        controller.sendBack(topLeafTaskId)
    }

    fun showActions(anchorX: Int, anchorY: Int, anchorWidth: Int, anchorHeight: Int) {
        if (!canInteract) return
        decor?.showMenu(
            visualBounds.left + anchorX, visualBounds.top + anchorY, anchorWidth, anchorHeight
        )
    }

    fun bringToFront() {
        when (state) {
            State.MINIMIZED -> restore()
            State.OPEN -> {
                val root = rootInfo ?: return
                controller.taskOrganizer.applyTransaction(
                    WindowContainerTransaction().reorder(root.token, true)
                )
                controller.focusTask(topLeafTaskId)
            }
            else -> Unit
        }
    }

    fun minimize() {
        if (!canInteract || !canMinimize) return
        val root = rootInfo ?: return
        state = State.MINIMIZED
        decor?.dismissMenu()
        controller.startTransition(
            TRANSIT_TO_BACK,
            WindowContainerTransaction().setHidden(root.token, true),
            this, Action.MINIMIZE
        )
    }

    fun restore() {
        if (state != State.MINIMIZED) return
        val root = rootInfo ?: return
        cancelAnimation()
        minimizedIcon?.remove()
        minimizedIcon = null
        state = State.OPEN
        controller.startTransition(
            TRANSIT_TO_FRONT,
            WindowContainerTransaction()
                .setHidden(root.token, false)
                .reorder(root.token, true),
            this, Action.RESTORE
        )
        controller.focusTask(topLeafTaskId)
    }

    private fun showMinimizedIcon() {
        if (minimizedIcon != null) return
        val icon = LmoFreeformMinimizedIcon(controller, this)
        if (icon.show()) {
            minimizedIcon = icon
        } else {
            restore()
        }
    }

    @JvmOverloads
    fun close(fromSwipe: Boolean = false) {
        if (state != State.OPEN && state != State.MINIMIZED) return
        val root = rootInfo ?: return
        closeFromSwipe = fromSwipe && state == State.OPEN
        state = State.CLOSING
        minimizedIcon?.remove()
        minimizedIcon = null
        decor?.dismissMenu()
        val wct = WindowContainerTransaction()
        if (leaves.isEmpty()) {
            wct.removeRootTask(root.token)
        } else {
            leaves.forEach { wct.removeTask(it.token) }
        }
        controller.startTransition(TRANSIT_CLOSE, wct, this, Action.CLOSE)
    }

    fun minimizeToRecents() {
        if (!canInteract) return
        val root = rootInfo ?: return
        if (!canMinimize || leaves.isEmpty()) {
            close(fromSwipe = true)
            return
        }
        closeFromSwipe = true
        state = State.CLOSING
        decor?.dismissMenu()
        controller.startTransition(
            TRANSIT_TO_BACK,
            WindowContainerTransaction().setHidden(root.token, true),
            this, Action.TO_RECENTS
        )
    }

    /** Moves the hidden tasks behind everything else as regular tasks, then drops the window. */
    private fun releaseToRecents() {
        if (state != State.CLOSING) return
        if (leaves.isNotEmpty()) {
            // Only the root was hidden by the transition. Hide the tasks as well, like any other
            // background task, so that they can't show through a translucent launcher.
            val t = SurfaceControl.Transaction()
            for (i in 0 until leafLeashes.size()) {
                val leash = leafLeashes.valueAt(i)
                t.setPosition(leash, 0f, 0f).setWindowCrop(leash, null).hide(leash)
            }
            t.apply()
            val wct = WindowContainerTransaction()
            // Each task goes to the bottom, so start from the top one to keep their order.
            for (leaf in leaves.asReversed()) {
                wct.reparent(leaf.token, null, false)
                    .setWindowingMode(leaf.token, WINDOWING_MODE_UNDEFINED)
                    .setBounds(leaf.token, Rect())
                    .setTaskForceExcludedFromRecents(leaf.token, false)
            }
            controller.taskOrganizer.applyTransaction(wct)
        }
        // With tasks left, the root is deleted once they have all vanished from it.
        deleteRootIfIdle()
    }

    fun enterFullscreen(): Boolean {
        if (!canInteract || !canEnterFullscreen) return false
        val leaf = leaves.lastOrNull() ?: return false
        state = State.FULLSCREEN
        fullscreenTaskId = leaf.taskId
        decor?.dismissMenu()
        val wct = WindowContainerTransaction()
            .reparent(leaf.token, null, true)
            .setWindowingMode(leaf.token, WINDOWING_MODE_UNDEFINED)
            .setBounds(leaf.token, Rect())
            .setTaskForceExcludedFromRecents(leaf.token, false)
            .reorder(leaf.token, true)
        controller.startTransition(TRANSIT_CHANGE, wct, this, Action.FULLSCREEN)
        controller.focusTask(leaf.taskId)
        return true
    }

    fun onDisplayChanging(layout: DisplayLayout, wct: WindowContainerTransaction) {
        val root = rootInfo ?: return
        if (state != State.OPEN && state != State.MINIMIZED) return
        cancelAnimation()
        val size = defaultSize(layout.width(), layout.height())
        val stable = controller.stableBounds(layout)
        val oldLayout = controller.displayLayout()
        val oldWidth = oldLayout?.width()?.coerceAtLeast(1) ?: layout.width()
        val oldHeight = oldLayout?.height()?.coerceAtLeast(1) ?: layout.height()
        val centerX = bounds.exactCenterX() / oldWidth * layout.width()
        val centerY = bounds.exactCenterY() / oldHeight * layout.height()
        val left = (centerX - size.x / 2f).roundToInt()
        val top = (centerY - size.y / 2f).roundToInt()
        bounds.set(left, top, left + size.x, top + size.y)
        clampInto(bounds, stable)
        visualBounds.set(bounds)
        wct.setBounds(root.token, bounds)
        minimizedIcon?.onDisplayChanged(layout)
    }

    fun refreshChrome() {
        val leash = rootLeash ?: return
        if (state == State.CLOSING || state == State.RELEASED) return
        decor?.dismissMenu()
        val old = decor
        val next = LmoFreeformDecor(this, controller)
        if (!next.attach(leash, visualBounds.width(), visualBounds.height())) {
            next.release()
            return
        }
        decor = next
        old?.release()
        if (state == State.MINIMIZED) {
            minimizedIcon?.remove()
            minimizedIcon = null
            showMinimizedIcon()
        }
    }

    private fun abort() {
        state = State.CLOSING
        deleteRootIfIdle()
    }

    private fun deleteRootIfIdle() {
        if (state != State.CLOSING && state != State.FULLSCREEN) return
        if (leaves.isNotEmpty() || animator != null || controller.hasPendingTransition(this)) return
        deleteRoot()
    }

    private fun deleteRoot() {
        val root = rootInfo
        if (root == null) {
            release()
            return
        }
        if (!controller.taskOrganizer.deleteRootTask(root.token)) release()
    }

    private fun release() {
        if (state == State.RELEASED) return
        state = State.RELEASED
        cancelAnimation()
        decor?.release()
        decor = null
        minimizedIcon?.remove()
        minimizedIcon = null
        controller.mainExecutor.execute { controller.taskOrganizer.removeListener(this) }
        controller.onWindowReleased(this)
    }

    private fun clampInto(rect: Rect, area: Rect) {
        if (area.isEmpty) return
        val dx = when {
            rect.width() > area.width() || rect.left < area.left -> area.left - rect.left
            rect.right > area.right -> area.right - rect.right
            else -> 0
        }
        val dy = when {
            rect.height() > area.height() || rect.top < area.top -> area.top - rect.top
            rect.bottom > area.bottom -> area.bottom - rect.bottom
            else -> 0
        }
        rect.offset(dx, dy)
    }

    private fun dp(value: Int): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics
    )

    override fun toString(): String = "LmoFreeformWindow{${request.freeformId} root=$rootTaskId}"

    private companion object {
        const val TAG = LmoFreeformController.TAG
        const val MIN_DENSITY_DPI = 120
        const val SIDE_MARGIN_PX = 80
        const val CORNER_RADIUS_DP = 16
        const val SHADOW_RADIUS_DP = 24
        const val MIN_WINDOW_SIZE_DP = 110
        const val MINIMIZE_THRESHOLD_DP = 160
        const val PILL_SCALE_DISTANCE_DP = 180
        const val SWIPE_CLOSE_TRAVEL_DP = 24
        const val OPEN_START_SCALE = 0.9f
        const val CLOSE_SCALE = 0.85f
        const val SWIPE_CLOSE_SCALE = 0.01f
        const val MINIMIZE_SCALE = 0.3f
        const val OPEN_DURATION_MS = 300L
        const val CLOSE_DURATION_MS = 200L
        const val SWIPE_CLOSE_DURATION_MS = 120L
        const val MINIMIZE_DURATION_MS = 220L
        const val FULLSCREEN_DURATION_MS = 350L
        const val SETTLE_DURATION_MS = 250L
        const val PILL_RESET_DURATION_MS = 180L
        val CLOSE_INTERPOLATOR = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
        val EMPHASIZED_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
