/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import static android.view.WindowManager.TRANSIT_CHANGE;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityTaskManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Handler;
import android.util.ArraySet;
import android.view.Display;
import android.view.DisplayInfo;
import android.view.IWindow;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.WindowManagerPolicyConstants.PointerEventListener;

/**
 * Package-private implementation of {@link PopUpViewWmBridge} residing in
 * {@code com.android.server.wm}. Registered by {@link WindowManagerService} during construction.
 *
 * <p>Install destination in {@code frameworks/base}:
 * {@code services/core/java/com/android/server/wm/PopUpViewWmBridgeImpl.java}
 */
final class PopUpViewWmBridgeImpl implements PopUpViewWmBridge {

    private final WindowManagerService mWms;
    private final ActivityTaskManagerService mAtms;

    PopUpViewWmBridgeImpl(@NonNull WindowManagerService wms) {
        mWms = wms;
        mAtms = wms.mAtmService;
    }

    @Override
    @NonNull
    public Object getGlobalLock() {
        return mWms.mGlobalLock;
    }

    @Override
    @NonNull
    public Context getContext() {
        return mWms.mContext;
    }

    @Override
    public boolean isSystemReady() {
        return mWms.mSystemReady;
    }

    @Override
    public boolean isSleepingOrShuttingDownLocked() {
        return mAtms.isSleepingOrShuttingDownLocked();
    }

    @Override
    public void deferWindowLayout() {
        mAtms.deferWindowLayout();
    }

    @Override
    public void continueWindowLayout() {
        mAtms.continueWindowLayout();
    }

    @Override
    @NonNull
    public SurfaceControl.Transaction createTransaction() {
        return mWms.mTransactionFactory.get();
    }

    @Override
    @NonNull
    public Handler getAnimationHandler() {
        return mWms.mAnimationHandler;
    }

    @Override
    @NonNull
    public Handler getSurfaceAnimationHandler() {
        return SurfaceAnimationThread.getHandler();
    }

    @Override
    public void registerPointerEventListener(@NonNull PointerEventListener listener, int displayId) {
        mWms.registerPointerEventListener(listener, displayId);
    }

    @Override
    public void setFocusedTask(int taskId) {
        mAtms.setFocusedTask(taskId);
    }

    @Override
    public void focusTopTask(int displayId) {
        mAtms.focusTopTask(displayId);
    }

    @Override
    public void updateFocusedAppOnDefaultDisplay() {
        final DisplayContent defaultDisplay = mWms.getDefaultDisplayContentLocked();
        if (defaultDisplay == null) {
            return;
        }
        defaultDisplay.mFocusedApp = null;
        final WindowState win = defaultDisplay.findFocusedWindow();
        if (win != null && win.getTask() != null) {
            mAtms.setFocusedTask(win.getTask().mTaskId);
        }
    }

    @Override
    public boolean isShellTransitionsEnabled() {
        return true;
    }

    @Override
    public boolean isTransitionControllerPlaying() {
        return mAtms.getTransitionController().isPlaying();
    }

    @Override
    public boolean isTransitionControllerCollecting() {
        return mAtms.getTransitionController().isCollecting();
    }

    @Override
    public void abortCollectingTransition() {
        final TransitionController tc = mAtms.getTransitionController();
        if (tc.isCollecting()) {
            final Transition t = tc.getCollectingTransition();
            if (t != null) {
                t.abort();
            }
        }
    }

    @Override
    public void snapshotTask(@NonNull Object taskObj) {
        if (taskObj instanceof Task) {
            final ArraySet<Task> tasks = new ArraySet<>(1);
            tasks.add((Task) taskObj);
            mWms.mTaskSnapshotController.snapshotTasks(tasks);
        }
    }

    // ---- DisplayContent / DisplayPolicy ----

    @Override
    @Nullable
    public Object getDefaultDisplayContent() {
        return mWms.getDefaultDisplayContentLocked();
    }

    @Override
    public int getDisplayId(@Nullable Object displayContent) {
        return displayContent instanceof DisplayContent
                ? ((DisplayContent) displayContent).getDisplayId()
                : Display.INVALID_DISPLAY;
    }

    @Override
    public void getDisplayBounds(@Nullable Object displayContent, @NonNull Rect outBounds) {
        if (displayContent instanceof DisplayContent) {
            ((DisplayContent) displayContent).getBounds(outBounds);
        } else {
            outBounds.setEmpty();
        }
    }

    @Override
    public int getDisplayRotation(@Nullable Object displayContent) {
        return displayContent instanceof DisplayContent
                ? ((DisplayContent) displayContent).getRotation()
                : Surface.ROTATION_0;
    }

    @Override
    public int getInitialDisplayDensity(@Nullable Object displayContent) {
        return displayContent instanceof DisplayContent
                ? ((DisplayContent) displayContent).mInitialDisplayDensity
                : 0;
    }

    @Override
    @Nullable
    public DisplayInfo getDisplayInfo(@Nullable Object displayContent) {
        return displayContent instanceof DisplayContent
                ? ((DisplayContent) displayContent).getDisplayInfo()
                : null;
    }

    @Override
    public int getBaseDisplayWidth(@Nullable Object displayContent) {
        return displayContent instanceof DisplayContent
                ? ((DisplayContent) displayContent).mBaseDisplayWidth
                : 0;
    }

    @Override
    public void assignWindowLayers(@Nullable Object displayContent, boolean setLayoutNeeded) {
        if (displayContent instanceof DisplayContent) {
            ((DisplayContent) displayContent).assignWindowLayers(setLayoutNeeded);
        }
    }

    @Override
    @Nullable
    public Object getTopRunningActivity(@Nullable Object displayContent) {
        return displayContent instanceof DisplayContent
                ? ((DisplayContent) displayContent).topRunningActivity()
                : null;
    }

    @Override
    public int getLeftGestureInset(@Nullable Object displayContent) {
        if (displayContent instanceof DisplayContent) {
            final DisplayPolicy policy = ((DisplayContent) displayContent).getDisplayPolicy();
            return policy != null ? policy.getLeftGestureInset() : 0;
        }
        return 0;
    }

    @Override
    public int getRightGestureInset(@Nullable Object displayContent) {
        if (displayContent instanceof DisplayContent) {
            final DisplayPolicy policy = ((DisplayContent) displayContent).getDisplayPolicy();
            return policy != null ? policy.getRightGestureInset() : 0;
        }
        return 0;
    }

    @Override
    public boolean isPointInSystemBars(@Nullable Object displayContent, int x, int y) {
        if (!(displayContent instanceof DisplayContent)) {
            return false;
        }
        final DisplayPolicy policy = ((DisplayContent) displayContent).getDisplayPolicy();
        if (policy == null) {
            return false;
        }
        final WindowState statusBar = policy.getStatusBar();
        if (statusBar != null && statusBar.getFrame().contains(x, y)) {
            return true;
        }
        final WindowState navBar = policy.getNavigationBar();
        return navBar != null && navBar.getFrame().contains(x, y);
    }

    @Override
    public boolean isNotificationShadeVisible(@Nullable Object displayContent) {
        if (!(displayContent instanceof DisplayContent)) {
            return false;
        }
        final DisplayPolicy policy = ((DisplayContent) displayContent).getDisplayPolicy();
        final WindowState shadeWindow = policy != null ? policy.getNotificationShade() : null;
        return shadeWindow != null && shadeWindow.isVisible();
    }

    @Override
    @Nullable
    public Object getCurrentFocusTask(@Nullable Object displayContent) {
        if (displayContent instanceof DisplayContent) {
            final WindowState focus = ((DisplayContent) displayContent).mCurrentFocus;
            return focus != null ? focus.getTask() : null;
        }
        return null;
    }

    @Override
    @Nullable
    public Object getFocusedAppTask(@Nullable Object displayContent) {
        if (displayContent instanceof DisplayContent) {
            final ActivityRecord focusApp = ((DisplayContent) displayContent).mFocusedApp;
            return focusApp != null ? focusApp.getTask() : null;
        }
        return null;
    }

    @Override
    @Nullable
    public Object getTopDisplayFocusedRootTask() {
        return mAtms.getTopDisplayFocusedRootTask();
    }

    // ---- WindowContainer / Task ----

    @Override
    @Nullable
    public Object getPopUpState(@Nullable Object container) {
        return container instanceof WindowContainer
                ? ((WindowContainer<?>) container).mPopUpState
                : null;
    }

    @Override
    public void setPopUpState(@Nullable Object container, @Nullable Object state) {
        if (container instanceof WindowContainer) {
            ((WindowContainer<?>) container).mPopUpState = state;
        }
    }

    @Override
    public boolean isTask(@Nullable Object container) {
        return container instanceof Task;
    }

    @Override
    public boolean isDisplayContent(@Nullable Object container) {
        return container instanceof DisplayContent;
    }

    @Override
    @Nullable
    public Object getRootTask(@Nullable Object task) {
        return task instanceof Task ? ((Task) task).getRootTask() : null;
    }

    @Override
    public int getTaskId(@Nullable Object task) {
        return task instanceof Task
                ? ((Task) task).mTaskId
                : ActivityTaskManager.INVALID_TASK_ID;
    }

    @Override
    @Nullable
    public Object getDisplayContent(@Nullable Object container) {
        return container instanceof WindowContainer
                ? ((WindowContainer<?>) container).getDisplayContent()
                : null;
    }

    @Override
    public void ensureTaskDisplayContent(@NonNull Object taskObj) {
        if (taskObj instanceof Task) {
            final Task task = (Task) taskObj;
            if (task.mDisplayContent == null) {
                task.mDisplayContent = mWms.getDefaultDisplayContentLocked();
            }
        }
    }

    @Override
    @Nullable
    public Configuration getConfiguration(@Nullable Object container) {
        return container instanceof ConfigurationContainer
                ? ((ConfigurationContainer<?>) container).getConfiguration()
                : null;
    }

    @Override
    @Nullable
    public Configuration getRequestedOverrideConfiguration(@Nullable Object container) {
        return container instanceof ConfigurationContainer
                ? ((ConfigurationContainer<?>) container).getRequestedOverrideConfiguration()
                : null;
    }

    @Override
    public void onRequestedOverrideConfigurationChanged(
            @NonNull Object container, @NonNull Configuration overrideConfig) {
        if (container instanceof ConfigurationContainer) {
            ((ConfigurationContainer<?>) container)
                    .onRequestedOverrideConfigurationChanged(overrideConfig);
        }
    }

    @Override
    public int getWindowingMode(@Nullable Object container) {
        return container instanceof ConfigurationContainer
                ? ((ConfigurationContainer<?>) container).getWindowingMode()
                : android.app.WindowConfiguration.WINDOWING_MODE_UNDEFINED;
    }

    @Override
    public int getContainerRotation(@Nullable Object container) {
        return container instanceof ConfigurationContainer
                ? ((ConfigurationContainer<?>) container).getWindowConfiguration().getRotation()
                : Surface.ROTATION_0;
    }

    @Override
    public int getRequestedConfigurationOrientation(@Nullable Object container) {
        return container instanceof WindowContainer
                ? ((WindowContainer<?>) container).getRequestedConfigurationOrientation()
                : Configuration.ORIENTATION_UNDEFINED;
    }

    @Override
    public int getRootConfigurationOrientation() {
        return mWms.mRoot.getConfiguration().orientation;
    }

    @Override
    public void getBounds(@Nullable Object container, @NonNull Rect outBounds) {
        if (container instanceof ConfigurationContainer) {
            ((ConfigurationContainer<?>) container).getBounds(outBounds);
        } else {
            outBounds.setEmpty();
        }
    }

    @Override
    public void setBounds(@NonNull Object taskObj, @Nullable Rect bounds) {
        if (taskObj instanceof Task) {
            ((Task) taskObj).setBounds(bounds);
        }
    }

    @Override
    public void setBoundsUnchecked(@NonNull Object task, @NonNull Rect bounds) {
        if (task instanceof Task) {
            ((Task) task).setBoundsUnchecked(bounds);
        }
    }

    @Override
    public boolean isRootTask(@Nullable Object task) {
        return task instanceof Task && ((Task) task).isRootTask();
    }

    @Override
    public boolean getWindowFrameIfReady(@Nullable Object windowState, @NonNull Rect outFrame) {
        if (windowState instanceof WindowState) {
            final WindowState ws = (WindowState) windowState;
            if (ws.mHaveFrame) {
                final Rect frame = ws.getFrame();
                if (!frame.isEmpty()) {
                    outFrame.set(frame);
                    return true;
                }
            }
        }
        outFrame.setEmpty();
        return false;
    }

    @Override
    public void setWindowingMode(@NonNull Object taskObj, int windowingMode) {
        if (taskObj instanceof Task) {
            ((Task) taskObj).setWindowingMode(windowingMode);
        }
    }

    @Override
    public void setAlwaysOnTop(@NonNull Object taskObj, boolean alwaysOnTop) {
        if (taskObj instanceof Task) {
            ((Task) taskObj).setAlwaysOnTop(alwaysOnTop);
        }
    }

    @Override
    public boolean isAlwaysOnTop(@Nullable Object taskObj) {
        return taskObj instanceof Task && ((Task) taskObj).isAlwaysOnTop();
    }

    @Override
    @Nullable
    public SurfaceControl getSurfaceControl(@Nullable Object container) {
        return container instanceof WindowContainer
                ? ((WindowContainer<?>) container).getSurfaceControl()
                : null;
    }

    @Override
    @Nullable
    public SurfaceControl.Transaction getSyncTransaction(@Nullable Object container) {
        return container instanceof WindowContainer
                ? ((WindowContainer<?>) container).getSyncTransaction()
                : null;
    }

    @Override
    public boolean hasSurfaceAnimationLeash(@Nullable Object container) {
        if (container instanceof WindowContainer) {
            final SurfaceAnimator animator = ((WindowContainer<?>) container).mSurfaceAnimator;
            return animator != null && animator.hasLeash();
        }
        return false;
    }

    @Override
    public void cancelAnimation(@NonNull Object container) {
        if (container instanceof WindowContainer) {
            ((WindowContainer<?>) container).cancelAnimation();
        }
    }

    @Override
    public void resetSurfaceControlTransforms(@NonNull Object taskObj) {
        if (taskObj instanceof Task) {
            final Task task = (Task) taskObj;
            task.resetSurfaceControlTransforms();
            final SurfaceControl sc = task.getSurfaceControl();
            if (sc != null && sc.isValid()) {
                task.getSyncTransaction()
                        .setPosition(sc, 0, 0)
                        .setAlpha(sc, 1.0f)
                        .setWindowCrop(sc, -1, -1);
            }
        }
    }

    @Override
    public void clearNoAnimActivities(@NonNull Object taskObj) {
        if (taskObj instanceof Task) {
            ((Task) taskObj).mTaskSupervisor.mNoAnimActivities.clear();
        }
    }

    @Override
    @Nullable
    public Object getTopRunningActivityForTask(@Nullable Object taskObj) {
        return taskObj instanceof Task ? ((Task) taskObj).topRunningActivity() : null;
    }

    @Override
    @Nullable
    public Object getTopVisibleAppMainWindow(@Nullable Object taskObj) {
        return taskObj instanceof Task ? ((Task) taskObj).getTopVisibleAppMainWindow() : null;
    }

    @Override
    public void removeTaskIfPossible(@NonNull Object taskObj, @NonNull String reason) {
        if (taskObj instanceof Task) {
            ((Task) taskObj).removeIfPossible(reason);
        }
    }

    @Override
    public void moveActivityTaskToBackLocked(@NonNull Object taskObj, @Nullable Object fullTaskObj) {
        if (!(taskObj instanceof Task)) {
            return;
        }
        final Task task = ((Task) taskObj).getRootTask();
        if (task == null) {
            return;
        }
        ActivityRecord fullTaskActivity = null;
        if (fullTaskObj instanceof Task && fullTaskObj != task) {
            final Task fullTask = (Task) fullTaskObj;
            fullTaskActivity = fullTask.getResumedActivity();
            if (fullTaskActivity == null) {
                fullTaskActivity = fullTask.getTopActivity(true, true);
            }
        }
        ActivityRecord taskActivity = task.getResumedActivity();
        if (taskActivity == null) {
            taskActivity = task.getTopActivity(true, true);
        }
        task.startPausing(true, false, fullTaskActivity,
                "PopUpWindowController.moveActivityTaskToBackInner");
        if (taskActivity != null && task.getDisplayContent() != null) {
            final Task activityTask = taskActivity.getTask();
            if (task.mCreatedByOrganizer
                    && activityTask != null
                    && activityTask != task
                    && activityTask.getParent() == task) {
                task.moveTaskToBack(activityTask);
            } else {
                task.moveTaskToBack(task);
            }
            final TaskDisplayArea displayArea = task.getDisplayArea();
            if (displayArea != null && task.isAttached()) {
                displayArea.positionTaskBehindHome(task);
            }
            mAtms.mRootWindowContainer.ensureVisibilityAndConfig(
                    null /* starting */, task.getDisplayContent(), false /* deferResume */);
            mAtms.mRootWindowContainer.resumeFocusedTasksTopActivities();
            final ActivityRecord resumedActivity = task.mRootWindowContainer.getTopResumedActivity();
            if (resumedActivity != null && !resumedActivity.isSleeping()) {
                mAtms.setLastResumedActivityUncheckLocked(
                        resumedActivity, "PopUpWindowController.moveActivityTaskToBackInner");
            }
        } else if (task.getDisplayContent() != null) {
            task.moveTaskToBack(task);
            final TaskDisplayArea displayArea = task.getDisplayArea();
            if (displayArea != null && task.isAttached()) {
                displayArea.positionTaskBehindHome(task);
            }
        }
    }

    @Override
    public void getTmpPrevBounds(@NonNull Object taskObj, @NonNull Rect outBounds) {
        if (taskObj instanceof Task) {
            outBounds.set(((Task) taskObj).mTmpPrevBounds);
        } else {
            outBounds.setEmpty();
        }
    }

    @Override
    public void setTmpPrevBounds(@NonNull Object taskObj, @NonNull Rect bounds) {
        if (taskObj instanceof Task) {
            ((Task) taskObj).mTmpPrevBounds.set(bounds);
        }
    }

    // ---- Transitions ----

    @Override
    @Nullable
    public Object prepareChangeTransition(@NonNull Object containerObj) {
        if (!(containerObj instanceof WindowContainer)) {
            return null;
        }
        final WindowContainer<?> wc = (WindowContainer<?>) containerObj;
        final TransitionController tc = wc.mTransitionController;
        if (tc.isCollecting()) {
            return null;
        }
        final Transition transition = tc.createTransition(TRANSIT_CHANGE);
        if ((wc.asWallpaperToken() != null && !transition.isInTransition(wc.mDisplayContent))
                || wc.getSyncGroup() == null
                || wc.getSyncGroup() == mWms.mSyncEngine.getSyncSet(transition.getSyncId())) {
            tc.collect(wc);
            transition.setReady(wc, true);
            return transition;
        }
        return transition;
    }

    @Override
    public void requestStartChangeTransition(@NonNull Object transitionObj, @Nullable Object taskObj) {
        if (transitionObj instanceof Transition) {
            final Task task = taskObj instanceof Task ? (Task) taskObj : null;
            mAtms.getTransitionController().requestStartTransition(
                    (Transition) transitionObj, task, null /* remoteTransition */, null /* displayChange */);
        }
    }

    @Override
    public void addChangeInfoReadyFlag(@NonNull Object changeInfoObj, int flag) {
        // AOSP 17 QPR2 removed Transition.ChangeInfo.mReadyFlags; flags are applied directly to
        // TransitionInfo.Change in PopUpWindowController.onCalculateTransitionInfo.
    }

    // ---- ActivityRecord / WindowState / WindowToken ----

    @Override
    public boolean isActivityRecord(@Nullable Object container) {
        return container instanceof ActivityRecord;
    }

    @Override
    @Nullable
    public Object getTaskForActivity(@Nullable Object activity) {
        return activity instanceof ActivityRecord ? ((ActivityRecord) activity).getTask() : null;
    }

    @Override
    @Nullable
    public ComponentName getActivityComponent(@Nullable Object activity) {
        return activity instanceof ActivityRecord
                ? ((ActivityRecord) activity).mActivityComponent
                : null;
    }

    @Override
    @Nullable
    public String getActivityPackageName(@Nullable Object activity) {
        return activity instanceof ActivityRecord
                ? ((ActivityRecord) activity).packageName
                : null;
    }

    @Override
    public boolean isActivityTypeHome(@Nullable Object activity) {
        return activity instanceof ActivityRecord && ((ActivityRecord) activity).isActivityTypeHome();
    }

    @Override
    @Nullable
    public Object getTaskForWindowState(@Nullable Object windowState) {
        return windowState instanceof WindowState ? ((WindowState) windowState).getTask() : null;
    }

    @Override
    @Nullable
    public Object getActivityRecordForWindowState(@Nullable Object windowState) {
        return windowState instanceof WindowState
                ? ((WindowState) windowState).mActivityRecord
                : null;
    }

    @Override
    @Nullable
    public Object getRootTaskForWindowState(@Nullable Object windowState) {
        if (windowState instanceof WindowState) {
            final ActivityRecord ar = ((WindowState) windowState).mActivityRecord;
            if (ar != null) {
                return ar.getRootTask(task -> task != null);
            }
        }
        return null;
    }

    @Override
    public int getWindowType(@Nullable Object windowState) {
        return windowState instanceof WindowState ? ((WindowState) windowState).mAttrs.type : 0;
    }

    @Override
    public int getWindowTokenType(@Nullable Object windowToken) {
        return windowToken instanceof WindowToken ? ((WindowToken) windowToken).windowType : 0;
    }

    @Override
    public void getWindowDisplayFrame(@NonNull Object windowState, @NonNull Rect outFrame) {
        if (windowState instanceof WindowState) {
            outFrame.set(((WindowState) windowState).getDisplayFrame());
        } else {
            outFrame.setEmpty();
        }
    }

    @Override
    @Nullable
    public IWindow getIWindow(@Nullable Object windowState) {
        return windowState instanceof WindowState
                ? ((WindowState) windowState).mClient
                : null;
    }

    @Override
    @Nullable
    public Object windowForClientLocked(@NonNull Object sessionObj, @NonNull IWindow window) {
        if (sessionObj instanceof Session) {
            return mWms.windowForClient((Session) sessionObj, window);
        }
        return null;
    }
}
