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

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ViewCacheData {
    private static final String FILE_NAME = "view-cache-data";
    private static final String KEY_DEPEND_UI = "depend_ui";
    private static final int MAX_LAYOUTS_PER_ACTIVITY = 64;
    private static final int MAX_DEPEND_UI = 256;
    private static final int MAX_ACTIVITIES = 64;

    private final SharedPreferences mPrefs;
    private final LinkedHashMap<String, String> mCachedData = new LinkedHashMap<>();
    private final Set<Integer> mPendingIds = new LinkedHashSet<>();
    private String mPendingActivity;
    private boolean mDirty;
    private final Set<Integer> mDependUiSet = new LinkedHashSet<>();

    public ViewCacheData(Context context) {
        mPrefs = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE);
        load();
    }

    private void load() {
        Map<String, ?> all = mPrefs.getAll();
        for (Map.Entry<String, ?> e : all.entrySet()) {
            Object raw = e.getValue();
            if (!(raw instanceof String)) continue;
            String val = (String) raw;
            String key = e.getKey();
            if (KEY_DEPEND_UI.equals(key)) {
                parseDependUi(val);
            } else if (mCachedData.size() < MAX_ACTIVITIES) {
                mCachedData.put(key, val);
            }
        }
    }

    private void parseDependUi(String val) {
        for (String s : val.split("/")) {
            if (mDependUiSet.size() >= MAX_DEPEND_UI) break;
            try {
                mDependUiSet.add(Integer.parseInt(s));
            } catch (NumberFormatException ignored) {
            }
        }
    }

    public synchronized List<Integer> getLayoutsForActivity(String activityName) {
        if (activityName == null) return null;
        String val = mCachedData.get(activityName);
        if (val == null) return null;
        Set<Integer> ids = new LinkedHashSet<>();
        for (String s : val.split("/")) {
            if (ids.size() >= MAX_LAYOUTS_PER_ACTIVITY) break;
            try {
                ids.add(Integer.parseInt(s));
            } catch (NumberFormatException ignored) {
            }
        }
        return new ArrayList<>(ids);
    }

    public synchronized boolean isValid(int layoutId) {
        return !mDependUiSet.contains(layoutId);
    }

    public synchronized void recordDependUi(int layoutId) {
        if (mDependUiSet.size() >= MAX_DEPEND_UI) return;
        if (mDependUiSet.add(layoutId)) {
            mPrefs.edit().putString(KEY_DEPEND_UI, joinIds(mDependUiSet)).apply();
        }
    }

    public synchronized void record(int layoutId) {
        if (mPendingActivity != null) {
            record(mPendingActivity, layoutId);
        }
    }

    public synchronized void record(String activityName, int layoutId) {
        if (activityName == null || layoutId == 0) return;
        if (!activityName.equals(mPendingActivity)) {
            mPendingIds.clear();
            mPendingActivity = activityName;
            mDirty = false;
        }
        if (mPendingIds.size() < MAX_LAYOUTS_PER_ACTIVITY && mPendingIds.add(layoutId)) {
            mDirty = true;
        }
    }

    public synchronized void sync() {
        sync(mPendingActivity);
    }

    public synchronized void sync(String activityName) {
        if (!mDirty || activityName == null || !activityName.equals(mPendingActivity)) {
            mPendingIds.clear();
            mPendingActivity = null;
            mDirty = false;
            return;
        }
        String current = joinIds(mPendingIds);
        String old = mCachedData.get(activityName);
        if (!current.equals(old)) {
            SharedPreferences.Editor editor = mPrefs.edit();
            if (!mCachedData.containsKey(activityName) && mCachedData.size() >= MAX_ACTIVITIES) {
                String oldestKey = mCachedData.keySet().iterator().next();
                mCachedData.remove(oldestKey);
                editor.remove(oldestKey);
            }
            mCachedData.put(activityName, current);
            editor.putString(activityName, current).apply();
        }
        mPendingIds.clear();
        mPendingActivity = null;
        mDirty = false;
    }

    private static String joinIds(Collection<Integer> ids) {
        StringBuilder sb = new StringBuilder();
        for (int id : ids) {
            if (sb.length() > 0) sb.append("/");
            sb.append(id);
        }
        return sb.toString();
    }
}
