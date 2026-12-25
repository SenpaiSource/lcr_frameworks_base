/*
 * Copyright (C) 2025-2026 AxionOS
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
package com.android.internal.util;

import android.content.ComponentName;
import android.content.Context;
import android.os.SystemProperties;
import android.util.SparseArray;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewRootImpl;
import android.view.ViewBackgroundThread;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

public class ViewCacheManager {
    private static final String TAG = "ViewCacheManager";
    private static final boolean ENABLED = SystemProperties.getBoolean(
            "persist.sys.perf.view_cache", false);
    private static volatile ViewCacheManager sInstance;

    private final SparseArray<List<View>> mViewCache = new SparseArray<>();
    private final Object mLock = new Object();
    private volatile ViewCacheData mData;
    private volatile boolean mActive;
    private volatile String mCurrentActivity;
    private int mGeneration;

    public static boolean isFeatureEnabled() {
        return ENABLED;
    }

    public static ViewCacheManager getInstance() {
        if (sInstance == null) {
            synchronized (ViewCacheManager.class) {
                if (sInstance == null) {
                    sInstance = new ViewCacheManager();
                }
            }
        }
        return sInstance;
    }

    public boolean isEnable() {
        return ENABLED && mActive;
    }

    public void onActivityAttached(Context context, ComponentName component) {
        if (!ENABLED || context == null || component == null) return;
        final String activityName = component.getClassName();
        final int generation;
        synchronized (mLock) {
            mActive = false;
            mCurrentActivity = activityName;
            mGeneration++;
            generation = mGeneration;
            mViewCache.clear();
        }
        final Context appContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        final WeakReference<Context> contextRef = new WeakReference<>(context);
        ViewBackgroundThread.getHandler().post(() -> {
            ViewCacheData data = mData;
            if (data == null) {
                synchronized (ViewCacheManager.class) {
                    if (mData == null) {
                        mData = new ViewCacheData(appContext);
                    }
                    data = mData;
                }
            }
            List<Integer> layoutIds = data.getLayoutsForActivity(activityName);
            if (layoutIds == null || layoutIds.isEmpty()) return;
            synchronized (mLock) {
                if (mGeneration != generation) return;
                mActive = true;
            }
            Context inflateContext = contextRef.get();
            if (inflateContext != null) {
                preInflateLayouts(inflateContext, layoutIds, generation);
            }
        });
    }

    private void preInflateLayouts(Context context, List<Integer> layoutIds, int generation) {
        final ViewCacheData data = mData;
        LayoutInflater inflater = LayoutInflater.from(context)
                .cloneInContext(context);
        for (int id : layoutIds) {
            if (Thread.interrupted()) break;
            synchronized (mLock) {
                if (mGeneration != generation) break;
            }
            if (data != null && !data.isValid(id)) continue;
            try {
                View view = inflater.inflate(id, null, false);
                if (view != null) {
                    put(id, view, generation);
                }
            } catch (Exception e) {
                if (data != null) {
                    data.recordDependUi(id);
                }
            }
        }
    }

    public View tryGet(int layoutId) {
        if (!ENABLED) return null;
        synchronized (mLock) {
            List<View> entries = mViewCache.get(layoutId);
            if (entries != null && !entries.isEmpty()) {
                return entries.remove(0);
            }
        }
        return null;
    }

    public void put(int layoutId, View view) {
        if (!ENABLED || view == null) return;
        synchronized (mLock) {
            putLocked(layoutId, view);
        }
    }

    private void put(int layoutId, View view, int generation) {
        synchronized (mLock) {
            if (mGeneration != generation) return;
            putLocked(layoutId, view);
        }
    }

    private void putLocked(int layoutId, View view) {
        List<View> entries = mViewCache.get(layoutId);
        if (entries == null) {
            entries = new ArrayList<>();
            mViewCache.put(layoutId, entries);
        }
        entries.add(view);
    }

    public void recordLayoutRes(int resource) {
        if (!ENABLED) return;
        final ViewCacheData data = mData;
        final String activity = mCurrentActivity;
        if (data != null && activity != null) {
            data.record(activity, resource);
        }
    }

    public void onTraversalEnd(ViewRootImpl vri) {
        if (!ENABLED) return;
        final ViewCacheData data = mData;
        final String activity;
        synchronized (mLock) {
            activity = mCurrentActivity;
            mActive = false;
            mCurrentActivity = null;
            mGeneration++;
            mViewCache.clear();
        }
        if (data != null && activity != null) {
            data.sync(activity);
        }
    }
}
