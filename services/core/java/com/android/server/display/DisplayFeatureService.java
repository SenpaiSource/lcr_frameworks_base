/*
 * SPDX-FileCopyrightText: 2026 Lunaris CLO Revived
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.display;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Slog;

import com.android.server.SystemService;

import java.io.FileWriter;
import java.io.IOException;

/**
 * Generic multi-device sysfs writer for HBM, DC dimming, and high touch polling rate.
 * Devices opt in by overriding the corresponding node/value strings in framework overlays;
 * when a node string is empty the feature is a no-op.
 */
public final class DisplayFeatureService extends SystemService {
    private static final String TAG = "DisplayFeatureService";

    private final Feature mHbm;
    private final Feature mDcDimming;
    private final Feature mHighTouchPolling;

    private static final class Feature {
        final String settingKey;
        final Uri uri;
        final String nodePath;
        final String enableValue;
        final String disableValue;

        Feature(String settingKey, String nodePath, String enableValue, String disableValue) {
            this.settingKey = settingKey;
            this.uri = Settings.System.getUriFor(settingKey);
            this.nodePath = nodePath;
            this.enableValue = enableValue;
            this.disableValue = disableValue;
        }

        boolean isSupported() {
            return !TextUtils.isEmpty(nodePath);
        }
    }

    public DisplayFeatureService(Context context) {
        super(context);
        final Resources res = context.getResources();
        mHbm = new Feature(
                Settings.System.HBM_ENABLED,
                res.getString(com.android.internal.R.string.config_hbmNode),
                res.getString(com.android.internal.R.string.config_hbmEnableValue),
                res.getString(com.android.internal.R.string.config_hbmDisableValue));
        mDcDimming = new Feature(
                Settings.System.DC_DIMMING_ENABLED,
                res.getString(com.android.internal.R.string.config_dcDimmingNode),
                res.getString(com.android.internal.R.string.config_dcDimmingEnableValue),
                res.getString(com.android.internal.R.string.config_dcDimmingDisableValue));
        mHighTouchPolling = new Feature(
                Settings.System.HIGH_TOUCH_POLLING_RATE_ENABLE,
                res.getString(com.android.internal.R.string.config_highTouchPollingRateNode),
                res.getString(com.android.internal.R.string.config_highTouchPollingRateEnableValue),
                res.getString(com.android.internal.R.string.config_highTouchPollingRateDisableValue));
    }

    @Override
    public void onStart() {
        // Nothing to publish over Binder; driven by Settings.System observers.
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase != PHASE_BOOT_COMPLETED) {
            return;
        }
        if (!mHbm.isSupported() && !mDcDimming.isSupported() && !mHighTouchPolling.isSupported()) {
            return;
        }
        final ContentResolver resolver = getContext().getContentResolver();
        final ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                if (mHbm.isSupported() && mHbm.uri.equals(uri)) {
                    applyFeature(mHbm);
                } else if (mDcDimming.isSupported() && mDcDimming.uri.equals(uri)) {
                    applyFeature(mDcDimming);
                } else if (mHighTouchPolling.isSupported() && mHighTouchPolling.uri.equals(uri)) {
                    applyFeature(mHighTouchPolling);
                }
            }
        };
        registerIfSupported(resolver, observer, mHbm);
        registerIfSupported(resolver, observer, mDcDimming);
        registerIfSupported(resolver, observer, mHighTouchPolling);
    }

    private void registerIfSupported(ContentResolver resolver, ContentObserver observer,
            Feature feature) {
        if (!feature.isSupported()) {
            return;
        }
        resolver.registerContentObserver(feature.uri, false, observer, UserHandle.USER_ALL);
        applyFeature(feature);
    }

    private void applyFeature(Feature feature) {
        final boolean enabled = Settings.System.getIntForUser(
                getContext().getContentResolver(),
                feature.settingKey, 0, UserHandle.USER_CURRENT) == 1;
        final String value = enabled ? feature.enableValue : feature.disableValue;
        try (FileWriter writer = new FileWriter(feature.nodePath)) {
            writer.write(value);
        } catch (IOException e) {
            Slog.w(TAG, "Failed to write " + value + " to " + feature.nodePath, e);
        }
    }
}
