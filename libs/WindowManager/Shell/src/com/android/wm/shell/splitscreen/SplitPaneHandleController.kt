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

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.ActivityTaskManager.INVALID_TASK_ID
import android.app.IActivityTaskManager
import android.app.PendingIntent
import android.app.WindowConfiguration.WINDOWING_MODE_FREEFORM
import android.app.WindowConfiguration.WINDOWING_MODE_MINI_WINDOW_EXT
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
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
import android.widget.FrameLayout
import com.android.wm.shell.R
import com.android.wm.shell.common.DisplayController
import com.android.wm.shell.common.ShellExecutor
import com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_INDEX_UNDEFINED
import com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_POSITION_BOTTOM_OR_RIGHT
import com.android.wm.shell.shared.split.SplitScreenConstants.SPLIT_POSITION_TOP_OR_LEFT
import com.android.wm.shell.splitscreen.SplitScreenController.EXIT_REASON_FULLSCREEN_SHORTCUT
import com.android.wm.shell.splitscreen.SplitScreenController.EXIT_REASON_UNKNOWN
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Displays the three-dot (`•••`) handle at the top center of each split-screen pane and
 * presents the 2-card action menu (Full screen, Small window, Workbench, Replace app, Close app).
 */
class SplitPaneHandleController(
    private val context: Context,
    private val splitScreenController: SplitScreenController,
    private val workbenchController: SplitWorkbenchController,
    private val displayController: DisplayController,
    private val activityTaskManager: IActivityTaskManager,
    private val mainExecutor: ShellExecutor,
    private val mainHandler: Handler,
) {
    private val ioExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "SplitMenuIO").apply { isDaemon = true }
        }
    private val windowManager: WindowManager? = context.getSystemService(WindowManager::class.java)

    private var topHandleView: ThreeDotHandleView? = null
    private var bottomHandleView: ThreeDotHandleView? = null
    private var menuBackdropView: FrameLayout? = null

    private val topBounds = Rect()
    private val bottomBounds = Rect()
    private var splitVisible = false
    private var openMenuPosition = -1

    private val splitListener =
        object : SplitScreen.SplitScreenListener {
            override fun onSplitVisibilityChanged(visible: Boolean) {
                mainExecutor.execute {
                    splitVisible = visible
                    if (!visible || workbenchController.isActive) {
                        dismissMenu()
                        removeHandles()
                    } else {
                        refreshBoundsAndHandles()
                    }
                }
            }

            override fun onSplitBoundsChanged(rootBounds: Rect, mainBounds: Rect, sideBounds: Rect) {
                mainExecutor.execute {
                    if (!splitVisible || workbenchController.isActive) return@execute
                    refreshBoundsAndHandles()
                }
            }
        }

    init {
        splitScreenController.registerSplitScreenListener(splitListener)
        workbenchController.setOnStateChangedListener { active ->
            if (active) {
                dismissMenu()
                removeHandles()
            } else if (splitVisible && splitScreenController.isSplitScreenVisible()) {
                refreshBoundsAndHandles()
            }
        }
    }

    fun onKeyguardOrSleep() {
        mainExecutor.execute {
            dismissMenu()
            workbenchController.onKeyguardOrSleep()
        }
    }

    private fun refreshBoundsAndHandles() {
        if (!splitScreenController.isSplitScreenVisible() || workbenchController.isActive) {
            removeHandles()
            return
        }
        splitScreenController.getStageBounds(topBounds, bottomBounds)
        if (topBounds.isEmpty || bottomBounds.isEmpty) {
            removeHandles()
            return
        }
        val wm = windowManager ?: return
        val statusInset = getStatusBarInset()

        val topLp = buildHandleParams(topBounds, statusInset, "SplitTopThreeDotHandle")
        val bottomLp = buildHandleParams(bottomBounds, 0, "SplitBottomThreeDotHandle")

        if (topHandleView == null) {
            topHandleView =
                ThreeDotHandleView(context).apply {
                    setOnClickListener { toggleSplitMenu(SPLIT_POSITION_TOP_OR_LEFT) }
                }
            try {
                wm.addView(topHandleView, topLp)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to add top split handle", t)
                topHandleView = null
            }
        } else {
            try {
                wm.updateViewLayout(topHandleView, topLp)
            } catch (_: Throwable) {
            }
        }

        if (bottomHandleView == null) {
            bottomHandleView =
                ThreeDotHandleView(context).apply {
                    setOnClickListener { toggleSplitMenu(SPLIT_POSITION_BOTTOM_OR_RIGHT) }
                }
            try {
                wm.addView(bottomHandleView, bottomLp)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to add bottom split handle", t)
                bottomHandleView = null
            }
        } else {
            try {
                wm.updateViewLayout(bottomHandleView, bottomLp)
            } catch (_: Throwable) {
            }
        }
    }

    private fun toggleSplitMenu(splitPosition: Int) {
        if (openMenuPosition == splitPosition && menuBackdropView != null) {
            dismissMenu()
            return
        }
        dismissMenu()

        val targetTask = splitScreenController.getTaskInfo(splitPosition) ?: return
        val otherPos =
            if (splitPosition == SPLIT_POSITION_TOP_OR_LEFT) SPLIT_POSITION_BOTTOM_OR_RIGHT
            else SPLIT_POSITION_TOP_OR_LEFT
        val otherTask = splitScreenController.getTaskInfo(otherPos)
        val paneBounds =
            if (splitPosition == SPLIT_POSITION_TOP_OR_LEFT) Rect(topBounds) else Rect(bottomBounds)
        val otherBounds =
            if (splitPosition == SPLIT_POSITION_TOP_OR_LEFT) Rect(bottomBounds) else Rect(topBounds)

        val wm = windowManager ?: return
        openMenuPosition = splitPosition
        topHandleView?.active = splitPosition == SPLIT_POSITION_TOP_OR_LEFT
        bottomHandleView?.active = splitPosition == SPLIT_POSITION_BOTTOM_OR_RIGHT

        val backdrop =
            FrameLayout(context).apply {
                setOnClickListener { dismissMenu() }
            }
        val menu =
            SplitActionMenuBuilder.buildSplitMenu(
                context = context,
                onFullscreen = {
                    dismissMenu()
                    splitScreenController.moveTaskToFullscreen(
                        targetTask.taskId,
                        EXIT_REASON_FULLSCREEN_SHORTCUT,
                    )
                },
                onSmallWindow = {
                    dismissMenu()
                    launchIntoSmallWindow(targetTask.taskId, otherTask?.taskId ?: INVALID_TASK_ID)
                },
                onWorkbench = {
                    dismissMenu()
                    workbenchController.enterWorkbench(
                        activeTask = targetTask,
                        shrunkTask = otherTask,
                        activeStartBounds = paneBounds,
                        shrunkStartBounds = otherBounds,
                    )
                },
                onReplaceApp = {
                    dismissMenu()
                    showReplaceAppPicker(splitPosition, targetTask.taskId)
                },
                onCloseApp = {
                    dismissMenu()
                    splitScreenController.closeTask(targetTask.taskId)
                },
                fullscreenLabel = context.getString(R.string.split_menu_full_screen),
                smallWindowLabel = context.getString(R.string.split_menu_small_window),
                workbenchLabel = context.getString(R.string.split_menu_workbench),
                replaceLabel = context.getString(R.string.split_menu_replace_app),
                closeLabel = context.getString(R.string.split_menu_close_app),
            )

        val displayW = context.resources.displayMetrics.widthPixels
        val estW = WorkbenchUi.dpPx(context, 286f)
        val topAnchorOffset =
            if (splitPosition == SPLIT_POSITION_TOP_OR_LEFT) getStatusBarInset() + WorkbenchUi.dpPx(context, 34f)
            else WorkbenchUi.dpPx(context, 34f)
        val lp =
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START,
            ).apply {
                leftMargin =
                    (paneBounds.centerX() - estW / 2)
                        .coerceIn(WorkbenchUi.dpPx(context, 12f), max(12, displayW - estW - 12))
                topMargin = paneBounds.top + topAnchorOffset
            }
        backdrop.addView(menu, lp)

        menu.alpha = 0f
        menu.scaleX = 0.92f
        menu.scaleY = 0.92f
        menu.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180L).start()

        menuBackdropView = backdrop
        try {
            wm.addView(backdrop, buildOverlayParams("SplitPaneActionMenu", focusable = false))
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to show split pane menu", t)
            menuBackdropView = null
            openMenuPosition = -1
        }
    }

    private fun launchIntoSmallWindow(targetTaskId: Int, keepTaskId: Int) {
        if (keepTaskId != INVALID_TASK_ID) {
            splitScreenController.exitSplitScreen(keepTaskId, EXIT_REASON_UNKNOWN)
        } else {
            splitScreenController.exitSplitScreen(INVALID_TASK_ID, EXIT_REASON_UNKNOWN)
        }
        val backend = Settings.System.getInt(context.contentResolver, "freeform_backend", 0)
        val windowingMode =
            if (backend == 1) WINDOWING_MODE_MINI_WINDOW_EXT else WINDOWING_MODE_FREEFORM
        mainHandler.postDelayed({
            try {
                val opts =
                    ActivityOptions.makeBasic().apply {
                        setLaunchWindowingMode(windowingMode)
                    }
                activityTaskManager.startActivityFromRecents(targetTaskId, opts.toBundle())
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to launch task $targetTaskId into small window", t)
            }
        }, 180L)
    }

    @SuppressLint("MissingPermission")
    private fun showReplaceAppPicker(splitPosition: Int, excludeTaskId: Int) {
        val wm = windowManager ?: return
        val userId = ActivityManager.getCurrentUser()
        ioExecutor.execute {
            val entries = loadPickerApps(userId, excludeTaskId)
            mainExecutor.execute {
                if (!splitScreenController.isSplitScreenVisible()) return@execute
                val backdrop =
                    FrameLayout(context).apply {
                        setBackgroundColor(Color.argb(96, 0, 0, 0))
                        setOnClickListener { dismissMenu() }
                    }
                val card =
                    WorkbenchAppPickerBuilder.buildPickerCard(
                        context = context,
                        title = context.getString(R.string.split_menu_replace_app),
                        entries = entries,
                    ) { chosen ->
                        dismissMenu()
                        replaceSplitPane(splitPosition, chosen)
                    }
                val displayW = context.resources.displayMetrics.widthPixels
                val lp =
                    FrameLayout.LayoutParams(
                        min(displayW - WorkbenchUi.dpPx(context, 40f), WorkbenchUi.dpPx(context, 340f)),
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER,
                    )
                backdrop.addView(card, lp)
                menuBackdropView = backdrop
                try {
                    wm.addView(backdrop, buildOverlayParams("SplitReplacePicker", focusable = true))
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to show split replace picker", t)
                    menuBackdropView = null
                }
            }
        }
    }

    private fun replaceSplitPane(splitPosition: Int, chosen: WorkbenchAppPickerBuilder.AppEntry) {
        if (chosen.taskId != INVALID_TASK_ID) {
            splitScreenController.startTask(chosen.taskId, splitPosition, null, null)
            return
        }
        val intent = context.packageManager.getLaunchIntentForPackage(chosen.packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            val pi =
                PendingIntent.getActivity(
                    context,
                    chosen.packageName.hashCode(),
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            splitScreenController.startIntent(
                pi,
                chosen.userId,
                null,
                splitPosition,
                null,
                null,
                SPLIT_INDEX_UNDEFINED,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to replace split pane with ${chosen.packageName}", t)
        }
    }

    @SuppressLint("MissingPermission")
    private fun loadPickerApps(userId: Int, excludeTaskId: Int): List<WorkbenchAppPickerBuilder.AppEntry> {
        val entries = ArrayList<WorkbenchAppPickerBuilder.AppEntry>()
        val seenPkgs = HashSet<String>()
        val pm = context.packageManager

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

    private fun dismissMenu() {
        openMenuPosition = -1
        topHandleView?.active = false
        bottomHandleView?.active = false
        val wm = windowManager ?: return
        menuBackdropView?.let {
            try {
                wm.removeViewImmediate(it)
            } catch (_: Throwable) {
            }
            menuBackdropView = null
        }
    }

    private fun removeHandles() {
        val wm = windowManager ?: return
        topHandleView?.let {
            try {
                wm.removeViewImmediate(it)
            } catch (_: Throwable) {
            }
            topHandleView = null
        }
        bottomHandleView?.let {
            try {
                wm.removeViewImmediate(it)
            } catch (_: Throwable) {
            }
            bottomHandleView = null
        }
    }

    private fun getStatusBarInset(): Int {
        val layout = displayController.getDisplayLayout(Display.DEFAULT_DISPLAY)
        if (layout != null) {
            val stable = Rect()
            layout.getStableBounds(stable)
            return max(stable.top, WorkbenchUi.dpPx(context, 32f))
        }
        return WorkbenchUi.dpPx(context, 36f)
    }

    private fun buildHandleParams(
        bounds: Rect,
        topInset: Int,
        titleName: String,
    ): WindowManager.LayoutParams {
        val w = WorkbenchUi.dpPx(context, 56f)
        val h = WorkbenchUi.dpPx(context, 26f)
        return WindowManager.LayoutParams(
            w,
            h,
            bounds.centerX() - w / 2,
            bounds.top + topInset + WorkbenchUi.dpPx(context, 2f),
            TYPE_APPLICATION_OVERLAY,
            FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = titleName
            layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            privateFlags = privateFlags or PRIVATE_FLAG_NO_MOVE_ANIMATION or PRIVATE_FLAG_TRUSTED_OVERLAY
        }
    }

    private fun buildOverlayParams(titleName: String, focusable: Boolean): WindowManager.LayoutParams {
        var flags = FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS or FLAG_WATCH_OUTSIDE_TOUCH
        if (!focusable) flags = flags or FLAG_NOT_FOCUSABLE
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

    companion object {
        private const val TAG = "SplitPaneHandleCtrl"
    }
}
