/*
 * Copyright (C) 2023-2024 The Nameless-AOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import static android.app.ActivityTaskManager.INVALID_TASK_ID;

import android.app.WindowConfiguration;
import android.content.ComponentName;
import android.util.Slog;

public class TopActivityRecorder {

    private static final String TAG = "TopActivityRecorder";

    private static class InstanceHolder {
        private static TopActivityRecorder INSTANCE = new TopActivityRecorder();
    }

    public static TopActivityRecorder getInstance() {
        return InstanceHolder.INSTANCE;
    }

    private final Object mFocusLock = new Object();

    private ActivityInfo mTopFullscreenActivity = null;

    private WindowManagerService mWms;

    private TopActivityRecorder() {
    }

    void initWms(WindowManagerService wms) {
        mWms = wms;
    }

    void onAppFocusChanged(ActivityRecord focus, Task task) {
        final WindowManagerService wms = mWms;
        if (wms == null) {
            return;
        }
        final DisplayContent dc = wms.getDefaultDisplayContentLocked();
        final ActivityRecord newFocus = focus != null ? focus : (dc != null ? dc.topRunningActivity() : null);
        if (newFocus == null) {
            return;
        }
        final Task newTask = task != null ? task : newFocus.getTask();
        if (newTask == null) {
            return;
        }
        final int windowingMode = newTask.getWindowConfiguration().getWindowingMode();
        if (windowingMode != WindowConfiguration.WINDOWING_MODE_UNDEFINED
                && windowingMode != WindowConfiguration.WINDOWING_MODE_FULLSCREEN) {
            return;
        }
        final ComponentName newComponent = newFocus.mActivityComponent;
        final String newPackage = newFocus.packageName;
        final int newTaskId = newTask.mTaskId;
        final boolean isHome = newFocus.isActivityTypeHome();
        final boolean changed;
        synchronized (mFocusLock) {
            final ComponentName oldComponent = getTopFullscreenComponentLocked();
            changed = !newComponent.equals(oldComponent);
            if (changed) {
                if (mTopFullscreenActivity != null && mTopFullscreenActivity.taskId == newTaskId) {
                    mTopFullscreenActivity.componentName = newComponent;
                    mTopFullscreenActivity.packageName = newPackage;
                } else {
                    mTopFullscreenActivity = new ActivityInfo(
                            newComponent, newPackage, newTaskId, isHome);
                }
            }
        }
        if (changed) {
            logD("Top fullscreen window activity changed to " + newFocus);
        }
    }

    private ComponentName getTopFullscreenComponentLocked() {
        if (mTopFullscreenActivity == null) {
            return null;
        }
        return mTopFullscreenActivity.componentName;
    }

    int getTopFullscreenTaskId() {
        synchronized (mFocusLock) {
            return getTopFullscreenTaskIdLocked();
        }
    }

    int getTopFullscreenTaskIdLocked() {
        if (mTopFullscreenActivity == null) {
            return INVALID_TASK_ID;
        }
        return mTopFullscreenActivity.taskId;
    }

    private static final class ActivityInfo {
        ComponentName componentName;
        String packageName;
        int taskId;
        boolean isHome;

        ActivityInfo(ComponentName componentName, String packageName, int taskId, boolean isHome) {
            this.componentName = componentName;
            this.packageName = packageName;
            this.taskId = taskId;
            this.isHome = isHome;
        }

        @Override
        public String toString() {
            final StringBuilder sb = new StringBuilder();
            sb.append("componentName=").append(componentName);
            sb.append(", taskId=").append(taskId);
            sb.append(", isHome=").append(isHome);
            return sb.toString();
        }
    }

    private static void logD(String msg) {
        Slog.d(TAG, msg);
    }
}
