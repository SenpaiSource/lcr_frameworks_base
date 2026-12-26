/*
 * SPDX-FileCopyrightText: 2018-2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.internal.lineage.applications;

import android.content.Context;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** @hide */
public final class LineageActivityManager {

    private static final String LONG_SCREEN_APPS = "long_screen_apps";

    private final Context mContext;

    public LineageActivityManager(Context context) {
        mContext = context;
    }

    public boolean shouldForceLongScreen(String packageName) {
        if (TextUtils.isEmpty(packageName) || mContext == null) {
            return false;
        }
        String value = Settings.System.getStringForUser(
                mContext.getContentResolver(),
                LONG_SCREEN_APPS,
                UserHandle.USER_CURRENT);
        if (TextUtils.isEmpty(value)) {
            return false;
        }
        Set<String> apps = new HashSet<>(Arrays.asList(value.split(",")));
        return apps.contains(packageName);
    }
}
