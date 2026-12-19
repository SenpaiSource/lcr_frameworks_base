/*
 * Copyright (C) 2026 The AviumUI Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityOptions;
import android.content.Intent;
import android.graphics.Point;
import android.graphics.Rect;
import android.view.IWindow;
import android.view.InsetsState;
import android.view.SurfaceControl;
import android.window.TransitionInfo;

import com.android.server.LocalServices;

import java.util.List;

/**
 * Bidirectional SPI between {@code frameworks/base} ({@code com.android.server.wm}) and the
 * standalone {@code com.avium.popupview} platform APEX ({@code org.avium.server.popupview}).
 *
 * <p>When the APEX is absent or has not yet started, {@link #get()} returns {@link #NO_OP},
 * keeping {@code services.jar} fully buildable and zero-overhead without the module.
 *
 * <p>Install destination in {@code frameworks/base}:
 * {@code services/core/java/com/android/server/wm/PopUpViewManagerInternal.java}
 */
public interface PopUpViewManagerInternal {

    int MOVE_TO_BACK_TOUCH_OUTSIDE = 0;
    int MOVE_TO_BACK_FROM_LEAVE_BUTTON = 1;
    int MOVE_TO_BACK_NEW_MINI = 2;
    int MOVE_TO_BACK_NEW_PIN = 3;
    int MOVE_TO_BACK_NON_USER = 4;

    /**
     * Value object carrying transition geometry from the APEX server engine into
     * {@link TransitionInfo.Change#setPopUpViewInfo}.
     */
    final class TransitionData {
        public final Point startPos = new Point();
        public final Point endPos = new Point();
        public float startScale = 1.0f;
        public float endScale = 1.0f;
        public float startCornerRadius = 0.0f;
        public float endCornerRadius = 0.0f;
        public final Rect appBounds = new Rect();
        public final Rect windowCrop = new Rect();
        public final Rect startDragBounds = new Rect();
    }

    /**
     * Mutable request descriptor passed from {@link ActivityStarter#execute()} before execution.
     */
    final class ActivityStartRequestData {
        @Nullable public final String callingPackage;
        @Nullable public final Intent intent;
        public final boolean hasOptions;
        public final int launchWindowingMode;
        public final boolean isFromNotification;

        public boolean overrideLaunchWindowingMode;
        public int newLaunchWindowingMode;
        public boolean createOptionsIfNull;

        public ActivityStartRequestData(
                @Nullable String callingPackage,
                @Nullable Intent intent,
                boolean hasOptions,
                int launchWindowingMode,
                boolean isFromNotification) {
            this.callingPackage = callingPackage;
            this.intent = intent;
            this.hasOptions = hasOptions;
            this.launchWindowingMode = launchWindowingMode;
            this.isFromNotification = isFromNotification;
        }
    }

    /**
     * Output carrier for {@link #computeChangeFlags}.
     */
    final class ChangeFlagsResult {
        public int flags;
        public int popUpFlags;
        public boolean shouldSkipTransition;
    }

    /**
     * Returns the registered Pop-Up View implementation, or {@link #NO_OP} if the
     * {@code com.avium.popupview} APEX is not present or not yet started.
     */
    @NonNull
    static PopUpViewManagerInternal get() {
        final PopUpViewManagerInternal service =
                LocalServices.getService(PopUpViewManagerInternal.class);
        return service != null ? service : NO_OP;
    }

    // ---- Lifecycle ----

    default void onSystemReady() {}

    default void onUserSwitched() {}

    default void onForceStopPackage(@NonNull String packageName) {}

    // ---- Task & WindowContainer lifecycle ----

    default void onTaskCreated(@NonNull Object task) {}

    default void onTaskConfigurationChanged(@NonNull Object container) {}

    default void onTaskWindowingModeChanged(@NonNull Object task, int prevWindowingMode) {}

    default void onTaskRotationChanged(@NonNull Object task) {}

    default void onTaskPrepareSurfaces(@NonNull Object task, @NonNull SurfaceControl.Transaction t) {}

    default void onTaskRemoveChild(@NonNull Object task) {}

    default void onTaskResetBounds(@NonNull Object task, int currentMode, int preferredMode) {}

    default void onTaskSetFinishTopTask(@NonNull Object task, boolean finishTopTask) {}

    default boolean setOrientationForPopUp(@NonNull Object container, @NonNull Object parent) {
        return false;
    }

    // ---- Window / Layer / Insets ----

    default void onWindowAdd(@Nullable Object newParent, @NonNull Object windowState) {}

    default void onWindowRemove(@NonNull Object windowState) {}

    default boolean onWindowTokenAssignLayer(
            @NonNull Object windowToken, @NonNull SurfaceControl.Transaction t, int layer) {
        return false;
    }

    @Nullable
    default Object getDimWinState() {
        return null;
    }

    default boolean hasMiniWindow() {
        return false;
    }

    @NonNull
    default InsetsState adjustInsetsForWindow(
            @Nullable Object windowState, @NonNull InsetsState state) {
        return state;
    }

    default void getPopUpViewTouchOffset(
            @NonNull Object session, @NonNull IWindow window, @Nullable float[] offsets) {
        if (offsets != null && offsets.length >= 4) {
            offsets[0] = 0.0f;
            offsets[1] = 0.0f;
            offsets[2] = 1.0f;
            offsets[3] = 1.0f;
        }
    }

    // ---- Focus & Back Navigation ----

    default void onTopAppFocusChanged(@Nullable Object newFocus, @Nullable Object newTask) {}

    default boolean shouldSkipAppFocusChanged(@Nullable Object newTask) {
        return false;
    }

    default void onAppFocusChanged(@Nullable Object newFocus, @Nullable Object newTask) {}

    default boolean shouldMiniWindowHandleInput() {
        return false;
    }

    @Nullable
    default Object getTopFullscreenTaskBelowMini() {
        return null;
    }

    // ---- Activity Launch / Recents / LockTask ----

    default void computeBeforeExecuteRequest(@NonNull ActivityStartRequestData requestData) {}

    /**
     * Checks whether a pinned task should exit to fullscreen during launch param calculation.
     *
     * @return {@code true} if the caller should force launch windowing mode to fullscreen.
     */
    default boolean computeLaunchParams(
            int paramsWindowingMode, @Nullable ActivityOptions options, @Nullable Object task) {
        return false;
    }

    default boolean getOrCreateRootTask(
            @NonNull Object candidateTask, @Nullable Object displayContent, int windowingMode) {
        return false;
    }

    default void setUpRootTask(
            @NonNull Object rootTask, @Nullable Object displayContent, int windowingMode) {}

    default boolean startActivityFromRecents(
            @NonNull Object task, @Nullable ActivityOptions options) {
        return false;
    }

    default void startLockTaskMode(@NonNull Object task) {}

    default void moveActivityTaskToBack(@NonNull Object task, int reason) {}

    // ---- Shell Transitions ----

    default void onTaskTransitionFreeze(@NonNull Object task) {}

    default boolean shouldInitializeChangeTransition(@NonNull Object task, int prevWinMode) {
        return false;
    }

    default boolean shouldStartChangeTransition(int prevWinMode, int newWinMode) {
        return false;
    }

    default boolean isTryExitWindowingMode() {
        return false;
    }

    default void setTryExitWindowingMode(boolean isExit) {}

    default boolean isLaunchPopUpViewFromRecents() {
        return false;
    }

    default boolean shouldSkipRemoteAnimation(boolean isChanging) {
        return false;
    }

    default void computeChangeFlags(
            int prevWindowingMode,
            int currentWindowingMode,
            boolean isKeyguardGoingAway,
            boolean isMoveTaskToBack,
            int initialFlags,
            @NonNull ChangeFlagsResult outResult) {
        outResult.flags = initialFlags;
        outResult.shouldSkipTransition = false;
    }

    @Nullable
    default TransitionData getPopUpViewTransitionData(@NonNull Object container) {
        return null;
    }

    default void onCalculateTransitionInfo(
            @NonNull List<Object> sortedTargetContainers,
            @NonNull int[] sortedTargetStartRotations,
            @NonNull List<Object> sortedTargetChangeInfos,
            @NonNull TransitionInfo out) {}

    default void onFinishTransition() {}

    default boolean applyPinnedSurfaceGeometryForTransition(
            @NonNull Object task,
            int prevWindowingMode,
            int changeMode,
            @NonNull SurfaceControl.Transaction t,
            @NonNull SurfaceControl targetLeash) {
        return false;
    }

    /**
     * Applies live Pop-Up View surface geometry (Mini or Pinned, normal or edge-docked)
     * into a transition finish transaction so {@code resetSurfaceTransform} never resets
     * an active Pop-Up View back to (0, 0) / scale 1.0.
     */
    default boolean applyPopUpSurfaceGeometryForTransition(
            @NonNull Object task,
            int prevWindowingMode,
            int changeMode,
            @NonNull SurfaceControl.Transaction t,
            @NonNull SurfaceControl targetLeash) {
        return applyPinnedSurfaceGeometryForTransition(
                task, prevWindowingMode, changeMode, t, targetLeash);
    }

    /** Zero-overhead default no-op implementation used when the APEX is not installed. */
    PopUpViewManagerInternal NO_OP = new PopUpViewManagerInternal() {};
}
