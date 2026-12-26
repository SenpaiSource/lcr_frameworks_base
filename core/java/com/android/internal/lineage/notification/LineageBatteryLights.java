/*
 * SPDX-FileCopyrightText: 2017-2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.internal.lineage.notification;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;

/** @hide */
public final class LineageBatteryLights {

    public interface LedUpdater {
        void update();
    }

    private final Context mContext;
    private final LedUpdater mLedUpdater;
    private final boolean mSupported;
    private final boolean mMultiColorBatteryLed;
    private final boolean mCanAdjustBrightness;
    private final int mBatteryLowARGB;
    private final int mBatteryMediumARGB;
    private final int mBatteryFullARGB;

    private boolean mLightEnabled = true;
    private int mLowColor;
    private int mMediumColor;
    private int mFullColor;
    private int mBrightnessLevel = LedValues.LIGHT_BRIGHTNESS_MAXIMUM;

    public LineageBatteryLights(Context context, LedUpdater ledUpdater) {
        mContext = context;
        mLedUpdater = ledUpdater;

        final Resources res = context.getResources();
        mSupported = LightsCapabilities.supports(context, LightsCapabilities.LIGHTS_BATTERY_LED);
        mMultiColorBatteryLed = LightsCapabilities.supports(
                context, LightsCapabilities.LIGHTS_RGB_BATTERY_LED);
        mCanAdjustBrightness = LightsCapabilities.supports(
                context, LightsCapabilities.LIGHTS_ADJUSTABLE_BATTERY_LED_BRIGHTNESS);

        mBatteryLowARGB = res.getInteger(com.android.internal.R.integer.config_notificationsBatteryLowARGB);
        mBatteryMediumARGB = res.getInteger(com.android.internal.R.integer.config_notificationsBatteryMediumARGB);
        mBatteryFullARGB = res.getInteger(com.android.internal.R.integer.config_notificationsBatteryFullARGB);

        mLowColor = mBatteryLowARGB;
        mMediumColor = mBatteryMediumARGB;
        mFullColor = mBatteryFullARGB;

        if (mSupported) {
            new SettingsObserver(new Handler(Looper.getMainLooper())).observe();
        }
    }

    public boolean isSupported() {
        return mSupported;
    }

    public void calcLights(LedValues ledValues, int level, int status, boolean low) {
        if (!mSupported || !mLightEnabled) {
            ledValues.setEnabled(false);
            return;
        }

        if (status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL) {
            if (status == BatteryManager.BATTERY_STATUS_FULL || level >= 90) {
                ledValues.setColor(mFullColor);
            } else {
                ledValues.setColor(low ? mLowColor : mMediumColor);
            }
            ledValues.setSolid();
        } else if (low) {
            ledValues.setColor(mLowColor);
        } else {
            ledValues.setEnabled(false);
            return;
        }

        ledValues.setBrightness(mBrightnessLevel);
        if (mCanAdjustBrightness) {
            ledValues.applyAlphaToBrightness();
        } else if (mMultiColorBatteryLed) {
            ledValues.applyBrightnessToColor();
        }
    }

    private final class SettingsObserver extends ContentObserver {
        SettingsObserver(Handler handler) {
            super(handler);
        }

        void observe() {
            ContentResolver resolver = mContext.getContentResolver();
            resolver.registerContentObserver(Settings.System.getUriFor(
                    Settings.System.BATTERY_LIGHT_ENABLED), false, this, UserHandle.USER_ALL);
            if (mMultiColorBatteryLed) {
                resolver.registerContentObserver(Settings.System.getUriFor(
                        Settings.System.BATTERY_LIGHT_LOW_COLOR), false, this, UserHandle.USER_ALL);
                resolver.registerContentObserver(Settings.System.getUriFor(
                        Settings.System.BATTERY_LIGHT_MEDIUM_COLOR), false, this, UserHandle.USER_ALL);
                resolver.registerContentObserver(Settings.System.getUriFor(
                        Settings.System.BATTERY_LIGHT_FULL_COLOR), false, this, UserHandle.USER_ALL);
            }
            if (mCanAdjustBrightness || mMultiColorBatteryLed) {
                resolver.registerContentObserver(Settings.System.getUriFor(
                        Settings.System.BATTERY_LIGHT_BRIGHTNESS_LEVEL), false, this, UserHandle.USER_ALL);
            }
            update();
        }

        @Override
        public void onChange(boolean selfChange) {
            update();
        }

        private void update() {
            ContentResolver resolver = mContext.getContentResolver();
            mLightEnabled = Settings.System.getIntForUser(resolver,
                    Settings.System.BATTERY_LIGHT_ENABLED, 1, UserHandle.USER_CURRENT) != 0;
            if (mMultiColorBatteryLed) {
                mLowColor = Settings.System.getIntForUser(resolver,
                        Settings.System.BATTERY_LIGHT_LOW_COLOR, mBatteryLowARGB, UserHandle.USER_CURRENT);
                mMediumColor = Settings.System.getIntForUser(resolver,
                        Settings.System.BATTERY_LIGHT_MEDIUM_COLOR, mBatteryMediumARGB, UserHandle.USER_CURRENT);
                mFullColor = Settings.System.getIntForUser(resolver,
                        Settings.System.BATTERY_LIGHT_FULL_COLOR, mBatteryFullARGB, UserHandle.USER_CURRENT);
            }
            if (mCanAdjustBrightness || mMultiColorBatteryLed) {
                mBrightnessLevel = Settings.System.getIntForUser(resolver,
                        Settings.System.BATTERY_LIGHT_BRIGHTNESS_LEVEL,
                        LedValues.LIGHT_BRIGHTNESS_MAXIMUM, UserHandle.USER_CURRENT);
            }
            if (mLedUpdater != null) {
                mLedUpdater.update();
            }
        }
    }
}
