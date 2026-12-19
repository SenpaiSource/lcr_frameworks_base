/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.ComponentName;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Handler;
import android.view.DisplayInfo;
import android.view.IWindow;
import android.view.SurfaceControl;
import android.view.WindowManagerPolicyConstants.PointerEventListener;

/**
 * Strongly-typed bridge exposing package-private {@code com.android.server.wm} operations to
 * the {@code com.avium.popupview} APEX ({@code org.avium.server.popupview}).
 *
 * <p>Eliminates all cross-package reflection and remains safe under {@code SYSTEM_OPTIMIZE_JAVA}
 * (R8 shrinking). Registered by {@link WindowManagerService} via {@link com.android.server.LocalServices}.
 *
 * <p>Install destination in {@code frameworks/base}:
 * {@code services/core/java/com/android/server/wm/PopUpViewWmBridge.java}
 */
public interface PopUpViewWmBridge {

    // ---- Core WMS / ATM services & locking ----

    @NonNull
    Object getGlobalLock();

    @NonNull
    Context getContext();

    boolean isSystemReady();

    boolean isSleepingOrShuttingDownLocked();

    void deferWindowLayout();

    void continueWindowLayout();

    @NonNull
    SurfaceControl.Transaction createTransaction();

    @NonNull
    Handler getAnimationHandler();

    @NonNull
    Handler getSurfaceAnimationHandler();

    void registerPointerEventListener(@NonNull PointerEventListener listener, int displayId);

    void setFocusedTask(int taskId);

    void focusTopTask(int displayId);

    void updateFocusedAppOnDefaultDisplay();

    boolean isShellTransitionsEnabled();

    boolean isTransitionControllerPlaying();

    boolean isTransitionControllerCollecting();

    void abortCollectingTransition();

    void snapshotTask(@NonNull Object task);

    // ---- DisplayContent / DisplayPolicy ----

    @Nullable
    Object getDefaultDisplayContent();

    int getDisplayId(@Nullable Object displayContent);

    void getDisplayBounds(@Nullable Object displayContent, @NonNull Rect outBounds);

    int getDisplayRotation(@Nullable Object displayContent);

    int getInitialDisplayDensity(@Nullable Object displayContent);

    @Nullable
    DisplayInfo getDisplayInfo(@Nullable Object displayContent);

    int getBaseDisplayWidth(@Nullable Object displayContent);

    void assignWindowLayers(@Nullable Object displayContent, boolean setLayoutNeeded);

    @Nullable
    Object getTopRunningActivity(@Nullable Object displayContent);

    int getLeftGestureInset(@Nullable Object displayContent);

    int getRightGestureInset(@Nullable Object displayContent);

    boolean isPointInSystemBars(@Nullable Object displayContent, int x, int y);

    boolean isNotificationShadeVisible(@Nullable Object displayContent);

    @Nullable
    Object getCurrentFocusTask(@Nullable Object displayContent);

    @Nullable
    Object getFocusedAppTask(@Nullable Object displayContent);

    @Nullable
    Object getTopDisplayFocusedRootTask();

    // ---- WindowContainer / Task ----

    @Nullable
    Object getPopUpState(@Nullable Object container);

    void setPopUpState(@Nullable Object container, @Nullable Object state);

    boolean isTask(@Nullable Object container);

    boolean isDisplayContent(@Nullable Object container);

    @Nullable
    Object getRootTask(@Nullable Object task);

    int getTaskId(@Nullable Object task);

    @Nullable
    Object getDisplayContent(@Nullable Object container);

    void ensureTaskDisplayContent(@NonNull Object task);

    @Nullable
    Configuration getConfiguration(@Nullable Object container);

    @Nullable
    Configuration getRequestedOverrideConfiguration(@Nullable Object container);

    void onRequestedOverrideConfigurationChanged(
            @NonNull Object container, @NonNull Configuration overrideConfig);

    int getWindowingMode(@Nullable Object container);

    int getContainerRotation(@Nullable Object container);

    int getRequestedConfigurationOrientation(@Nullable Object container);

    int getRootConfigurationOrientation();

    void getBounds(@Nullable Object container, @NonNull Rect outBounds);

    void setBounds(@NonNull Object task, @Nullable Rect bounds);

    void setBoundsUnchecked(@NonNull Object task, @NonNull Rect bounds);

    boolean isRootTask(@Nullable Object task);

    boolean getWindowFrameIfReady(@Nullable Object windowState, @NonNull Rect outFrame);

    void setWindowingMode(@NonNull Object task, int windowingMode);

    void setAlwaysOnTop(@NonNull Object task, boolean alwaysOnTop);

    boolean isAlwaysOnTop(@Nullable Object task);

    @Nullable
    SurfaceControl getSurfaceControl(@Nullable Object container);

    @Nullable
    SurfaceControl.Transaction getSyncTransaction(@Nullable Object container);

    boolean hasSurfaceAnimationLeash(@Nullable Object container);

    void cancelAnimation(@NonNull Object container);

    void resetSurfaceControlTransforms(@NonNull Object task);

    void clearNoAnimActivities(@NonNull Object task);

    @Nullable
    Object getTopRunningActivityForTask(@Nullable Object task);

    @Nullable
    Object getTopVisibleAppMainWindow(@Nullable Object task);

    void removeTaskIfPossible(@NonNull Object task, @NonNull String reason);

    void moveActivityTaskToBackLocked(@NonNull Object task, @Nullable Object fullTask);

    void getTmpPrevBounds(@NonNull Object task, @NonNull Rect outBounds);

    void setTmpPrevBounds(@NonNull Object task, @NonNull Rect bounds);

    // ---- Transitions ----

    /**
     * Creates a {@code TRANSIT_CHANGE} transition and collects {@code container} if Shell
     * transitions are enabled and no transition is currently collecting.
     *
     * @return opaque {@code Transition} handle, or {@code null} if skipped.
     */
    @Nullable
    Object prepareChangeTransition(@NonNull Object container);

    /** Requests start of a transition previously returned by {@link #prepareChangeTransition}. */
    void requestStartChangeTransition(@NonNull Object transition, @Nullable Object task);

    void addChangeInfoReadyFlag(@NonNull Object changeInfo, int flag);

    // ---- ActivityRecord / WindowState / WindowToken ----

    boolean isActivityRecord(@Nullable Object container);

    @Nullable
    Object getTaskForActivity(@Nullable Object activity);

    @Nullable
    ComponentName getActivityComponent(@Nullable Object activity);

    @Nullable
    String getActivityPackageName(@Nullable Object activity);

    boolean isActivityTypeHome(@Nullable Object activity);

    @Nullable
    Object getTaskForWindowState(@Nullable Object windowState);

    @Nullable
    Object getActivityRecordForWindowState(@Nullable Object windowState);

    @Nullable
    Object getRootTaskForWindowState(@Nullable Object windowState);

    int getWindowType(@Nullable Object windowState);

    int getWindowTokenType(@Nullable Object windowToken);

    void getWindowDisplayFrame(@NonNull Object windowState, @NonNull Rect outFrame);

    @Nullable
    IWindow getIWindow(@Nullable Object windowState);

    @Nullable
    Object windowForClientLocked(@NonNull Object session, @NonNull IWindow window);
}
