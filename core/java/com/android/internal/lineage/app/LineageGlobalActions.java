/*
 * SPDX-FileCopyrightText: 2021 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.internal.lineage.app;

import android.content.Context;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class LineageGlobalActions {

    private static final String POWER_MENU_ACTIONS = "power_menu_actions";
    private static final String DELIMITER = "|";

    private final Context mContext;

    private static LineageGlobalActions sLineageGlobalActionsInstance;

    private LineageGlobalActions(Context context) {
        Context appContext = context.getApplicationContext();
        mContext = appContext != null ? appContext : context;
    }

    /**
     * Get or create an instance of {@link LineageGlobalActions}.
     */
    public static LineageGlobalActions getInstance(Context context) {
        if (sLineageGlobalActionsInstance == null) {
            sLineageGlobalActionsInstance = new LineageGlobalActions(context);
        }
        return sLineageGlobalActionsInstance;
    }

    /**
     * Update the action to the state.
     */
    public void updateUserConfig(boolean enabled, String action) {
        if (TextUtils.isEmpty(action)) {
            return;
        }
        List<String> actions = new ArrayList<>(getLocalUserConfig());
        if (enabled && !actions.contains(action)) {
            actions.add(action);
        } else if (!enabled) {
            actions.remove(action);
        }
        Settings.Secure.putStringForUser(
                mContext.getContentResolver(),
                POWER_MENU_ACTIONS,
                TextUtils.join(DELIMITER, actions),
                UserHandle.USER_CURRENT);
    }

    /**
     * Get the user configuration as {@link List<String>}.
     */
    public List<String> getLocalUserConfig() {
        String[] actions = getUserActionsArray();
        return actions.length == 0 ? new ArrayList<>() : Arrays.asList(actions);
    }

    /**
     * Get the user configuration as {@link String[]} in the same order as in the power menu.
     * Actions are separated with | delimiter.
     */
    public String[] getUserActionsArray() {
        String value = Settings.Secure.getStringForUser(
                mContext.getContentResolver(),
                POWER_MENU_ACTIONS,
                UserHandle.USER_CURRENT);
        if (value == null) {
            return mContext.getResources().getStringArray(
                    com.android.internal.R.array.config_globalActionsList);
        }
        if (TextUtils.isEmpty(value)) {
            return new String[0];
        }
        return value.split("\\|");
    }

    /**
     * Check if user configuration contains preference.
     */
    public boolean userConfigContains(String preference) {
        return getLocalUserConfig().contains(preference);
    }
}
