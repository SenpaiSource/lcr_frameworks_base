/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.server.display.brightness.clamper;

import static com.android.server.display.DisplayBrightnessState.CUSTOM_ANIMATION_RATE_NOT_SET;
import static com.android.server.display.brightness.clamper.LightSensorController.INVALID_LUX;

import android.annotation.Nullable;
import android.annotation.SuppressLint;
import android.content.Context;
import android.database.ContentObserver;
import android.hardware.display.DisplayManagerInternal;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.MathUtils;
import android.view.SurfaceControlHdrLayerInfoListener;

import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.display.BrightnessSynchronizer;
import com.android.server.display.DisplayBrightnessState;
import com.android.server.display.DisplayDeviceConfig;
import com.android.server.display.brightness.BrightnessReason;
import com.android.server.display.config.HdrBrightnessData;
import com.android.server.display.feature.DisplayManagerFlags;
import com.android.server.display.plugin.PluginManager;
import com.android.server.display.plugin.PluginType;
import com.android.server.display.plugin.types.HdrBoostOverride;


import java.io.PrintWriter;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

public class HdrBrightnessModifier implements BrightnessStateModifier,
        BrightnessClamperController.DisplayDeviceDataListener,
        BrightnessClamperController.StatefulModifier {

    static final float DEFAULT_MAX_HDR_SDR_RATIO = 1.0f;
    private static final float DEFAULT_HDR_LAYER_SIZE = -1.0f;
    private static final float MAX_BRIGHTNESS_DEADBAND = 0.015f;
    private static final long REVERSAL_COOLDOWN_MILLIS = 2000L;

    private final SurfaceControlHdrLayerInfoListener mHdrListener =
            new SurfaceControlHdrLayerInfoListener() {
                @Override
                public void onHdrInfoChanged(IBinder displayToken, int numberOfHdrLayers, int maxW,
                        int maxH, int flags, float maxDesiredHdrSdrRatio) {
                    boolean hdrLayerPresent = numberOfHdrLayers > 0;
                    mHandler.post(() -> HdrBrightnessModifier.this.onHdrInfoChanged(
                            hdrLayerPresent ? (float) (maxW * maxH) : DEFAULT_HDR_LAYER_SIZE,
                            hdrLayerPresent ? Math.max(maxDesiredHdrSdrRatio,
                                    DEFAULT_MAX_HDR_SDR_RATIO) : DEFAULT_MAX_HDR_SDR_RATIO));
                }
            };
    private final PluginManager.PluginChangeListener<HdrBoostOverride> mHdrOverrideListener =
            new PluginManager.PluginChangeListener<>() {
                @Override
                public void onChanged(@Nullable HdrBoostOverride value) {
                    mHandler.post(() -> HdrBrightnessModifier.this.onHdrBoostOverride(value));
                }
            };

    private final Handler mHandler;
    private final BrightnessClamperController.ClamperChangeListener mClamperChangeListener;
    private final Injector mInjector;
    private final DisplayManagerFlags mFlags;
    private final Runnable mDebouncer;

    // display token for HDRLayerListener subscription
    private IBinder mRegisteredDisplayToken;
    // unique displayId for PluginChangeListener subscription
    private String mRegisteredUniqueDisplayId;

    private DisplayDeviceConfig mDisplayDeviceConfig;
    @Nullable
    private HdrBrightnessData mHdrBrightnessData;
    private float mScreenSize;

    private float mMaxDesiredHdrRatio = DEFAULT_MAX_HDR_SDR_RATIO;
    private float mHdrLayerSize = DEFAULT_HDR_LAYER_SIZE;

    private float mAmbientLux = INVALID_LUX;

    private boolean mLowPowerMode = false;
    private final LowPowerModeSettingObserver mLowPowerModeSettingObserver;

    private @Nullable HdrBoostOverride mHdrBoostOverride = null;
    private Mode mMode = Mode.NO_HDR;
    // The maximum brightness allowed for current lux
    private float mMaxBrightness = PowerManager.BRIGHTNESS_MAX;
    private float mPendingMaxBrightness = PowerManager.BRIGHTNESS_MAX;
    private @Nullable float[] mSortedLuxPoints;
    private @Nullable float[] mSortedLimitPoints;
    private long mLastCapChangeTimeMs = -REVERSAL_COOLDOWN_MILLIS;
    private int mLastCapDirection = 0;
    // brightness change speed, in units per seconds. Applied only on ambient lux changes
    private float mTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
    private float mPendingTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;

    private boolean mHdrBrightnessEnabled = true;
    private float mHdrBrightnessBoostLevel = 1;
    private final HdrSettingsObserver mHdrSettingsObserver;

    HdrBrightnessModifier(Handler handler, Context context, DisplayManagerFlags flags,
            PluginManager pluginManager,
            BrightnessClamperController.ClamperChangeListener clamperChangeListener,
            BrightnessClamperController.DisplayDeviceData displayData) {
        this(new Handler(handler.getLooper()), flags, clamperChangeListener,
                new Injector(context, pluginManager), displayData);
    }

    @VisibleForTesting
    HdrBrightnessModifier(Handler handler, DisplayManagerFlags flags,
            BrightnessClamperController.ClamperChangeListener clamperChangeListener,
            Injector injector, BrightnessClamperController.DisplayDeviceData displayData) {
        mFlags = flags;
        mHandler = handler;
        mClamperChangeListener = clamperChangeListener;
        mInjector = injector;
        mDebouncer = () -> {
            mTransitionRate = mPendingTransitionRate;
            mLastCapDirection = Float.compare(mPendingMaxBrightness, mMaxBrightness);
            mLastCapChangeTimeMs = SystemClock.uptimeMillis();
            mMaxBrightness = mPendingMaxBrightness;
            mClamperChangeListener.onChanged();
        };
        mLowPowerModeSettingObserver = new LowPowerModeSettingObserver(mHandler);
        mHdrSettingsObserver = new HdrSettingsObserver(mHandler);
        mHandler.post(() -> onDisplayChanged(displayData));
    }

    // Called in DisplayControllerHandler
    @Override
    public void apply(DisplayManagerInternal.DisplayPowerRequest request,
            DisplayBrightnessState.Builder stateBuilder) {
        if (mHdrBrightnessData  == null) { // no hdr data
            return;
        }
        if (mMode == Mode.NO_HDR) {
            if (mTransitionRate > 0) {
                stateBuilder.setCustomAnimationRate(mTransitionRate);
                mTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
            }
            return;
        }
        if (mMode == Mode.OVERRIDE_HDR && mHdrBoostOverride != null) {
            float hdrBrightness = mDisplayDeviceConfig.getHdrBrightnessFromSdr(
                    stateBuilder.getBrightness(), mHdrBoostOverride.sdrHdrRatio());
            hdrBrightness = Math.min(hdrBrightness, mHdrBoostOverride.maxHdrBrightness());

            stateBuilder.setHdrBrightness(hdrBrightness);
            stateBuilder.setCustomAnimationRate(mTransitionRate);
            stateBuilder.getBrightnessReason().addModifier(BrightnessReason.MODIFIER_HDR);
            // transition rate applied, reset
            mTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
        } else if (isNbmOrHbmHdr()) {
            float hdrBrightness = mDisplayDeviceConfig.getHdrBrightnessFromSdr(
                    stateBuilder.getBrightness(), mMaxDesiredHdrRatio, getRatioScaleFactor(),
                    mHdrBrightnessData.sdrToHdrRatioSpline);
            float maxBrightness = getMaxBrightness(mMode, mMaxBrightness, mHdrBrightnessData);
            if (hdrBrightness != PowerManager.BRIGHTNESS_INVALID) {
                hdrBrightness = Math.max(stateBuilder.getBrightness(),
                        Math.min(hdrBrightness, maxBrightness));
            }

            stateBuilder.setHdrBrightness(hdrBrightness);
            stateBuilder.setCustomAnimationRate(mTransitionRate);
            stateBuilder.getBrightnessReason().addModifier(BrightnessReason.MODIFIER_HDR);
            // transition rate applied, reset
            mTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
        }
    }

    @Override
    public void dump(PrintWriter pw) {
        pw.println("HdrBrightnessModifier:");
        pw.println("  mHdrBrightnessData=" + mHdrBrightnessData);
        pw.println("  mScreenSize=" + mScreenSize);
        pw.println("  mMaxDesiredHdrRatio=" + mMaxDesiredHdrRatio);
        pw.println("  mHdrLayerSize=" + mHdrLayerSize);
        pw.println("  mAmbientLux=" + mAmbientLux);
        pw.println("  mLowPowerMode=" + mLowPowerMode);
        pw.println("  mMode=" + mMode);
        pw.println("  mMaxBrightness=" + mMaxBrightness);
        pw.println("  mPendingMaxBrightness=" + mPendingMaxBrightness);
        pw.println("  mTransitionRate=" + mTransitionRate);
        pw.println("  mPendingTransitionRate=" + mPendingTransitionRate);
        pw.println("  mHdrListener registered=" + (mRegisteredDisplayToken != null));
        pw.println("  mHdrOverrideListener registered=" + (mRegisteredUniqueDisplayId != null));
        pw.println("  mLowPowerModeSettingObserver.mRegistered="
                + mLowPowerModeSettingObserver.mRegistered);
        pw.println("  mHdrSettingsObserver.mRegistered=" + mHdrSettingsObserver.mRegistered);
        pw.println("  mHdrBrightnessEnabled=" + mHdrBrightnessEnabled);
        pw.println("  mHdrBrightnessBoostLevel=" + mHdrBrightnessBoostLevel);
        pw.println("  ratioScaleFactor=" + getRatioScaleFactor());
        pw.println("  mHdrBoostOverride=" + mHdrBoostOverride);
    }

    // Called in DisplayControllerHandler
    @Override
    public void stop() {
        unregisterHdrListener();
        unregisterHdrBoostOverrideListener();
        mLowPowerModeSettingObserver.unregister();
        mHdrSettingsObserver.unregister();
        mHandler.removeCallbacksAndMessages(null);
    }

    // Called in DisplayControllerHandler
    @Override
    public boolean shouldListenToLightSensor() {
        return hasBrightnessLimits();
    }

    // Called in DisplayControllerHandler
    @Override
    public void setAmbientLux(float lux) {
        mAmbientLux = lux;
        if (!hasBrightnessLimits()) {
            return;
        }
        float desiredMaxBrightness = findBrightnessLimit(mHdrBrightnessData, lux);
        if (!isNbmOrHbmHdr()) {
            mMaxBrightness = desiredMaxBrightness;
        } else {
            scheduleMaxBrightnessUpdate(desiredMaxBrightness, mHdrBrightnessData);
        }
    }

    // Called in DisplayControllerHandler
    @Override
    public void onDisplayChanged(BrightnessClamperController.DisplayDeviceData displayData) {
        mDisplayDeviceConfig = displayData.mDisplayDeviceConfig;
        mScreenSize = (float) displayData.mWidth * displayData.mHeight;
        HdrBrightnessData data = mDisplayDeviceConfig.getHdrBrightnessData();
        if (data == null) {
            unregisterHdrListener();
            unregisterHdrBoostOverrideListener();
            mHdrSettingsObserver.unregister();
        } else {
            registerHdrListener(displayData.mDisplayToken);
            registerHdrBoostOverrideListener(displayData.getUniqueDisplayId());
            mHdrSettingsObserver.register();
        }
        if (data == null || data.allowInLowPowerMode) {
            mLowPowerModeSettingObserver.unregister();
        } else {
            mLowPowerModeSettingObserver.register();
        }

        Mode newMode = recalculateMode(data, mHdrBoostOverride);
        // mode changed, or mode was HDR  and HdrBrightnessData changed
        boolean needToNotifyChange = mMode != newMode
                || (isNbmOrHbmHdr() && data != mHdrBrightnessData);
        mMode = newMode;
        mHdrBrightnessData = data;
        buildSortedLimitTable(mHdrBrightnessData);
        mMaxBrightness = findBrightnessLimit(mHdrBrightnessData, mAmbientLux);
        mLastCapDirection = 0;

        if (needToNotifyChange) {
            // data changed, reset custom transition rate
            mTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
            mClamperChangeListener.onChanged();
        }
    }

    // Called in DisplayControllerHandler, when any modifier state changes
    @Override
    public void applyStateChange(
            BrightnessClamperController.ModifiersAggregatedState aggregatedState) {
        if (mMode == Mode.OVERRIDE_HDR && mHdrBoostOverride != null) {
            aggregatedState.mMaxDesiredHdrRatio = mHdrBoostOverride.sdrHdrRatio();
            aggregatedState.mMaxHdrBrightness = mHdrBoostOverride.maxHdrBrightness();
        } else if (isNbmOrHbmHdr() && mHdrBrightnessData != null) {
            aggregatedState.mMaxDesiredHdrRatio = mMaxDesiredHdrRatio;
            aggregatedState.mSdrHdrRatioSpline = mHdrBrightnessData.sdrToHdrRatioSpline;
            aggregatedState.mMaxHdrBrightness = getMaxBrightness(
                    mMode, mMaxBrightness, mHdrBrightnessData);
            aggregatedState.mHdrRatioScaleFactor = getRatioScaleFactor();
        }
    }

    // Called in DisplayControllerHandler
    private void onHdrBoostOverride(@Nullable HdrBoostOverride hdrBoostOverride) {
        Mode newMode = recalculateMode(mHdrBrightnessData, hdrBoostOverride);
        boolean needToNotifyChange = newMode != mMode
                || !Objects.equals(mHdrBoostOverride, hdrBoostOverride);
        mMode = newMode;
        mHdrBoostOverride = hdrBoostOverride;
        if (needToNotifyChange) {
            if (mHdrBoostOverride != null) {
                mTransitionRate = mHdrBoostOverride.customTransitionRate();
            }
            mClamperChangeListener.onChanged();
        }
    }

    private boolean hasBrightnessLimits() {
        return mHdrBrightnessData != null && !mHdrBrightnessData.maxBrightnessLimits.isEmpty();
    }

    private void scheduleMaxBrightnessUpdate(float desiredMaxBrightness, HdrBrightnessData data) {
        if (Math.abs(desiredMaxBrightness - mMaxBrightness) < MAX_BRIGHTNESS_DEADBAND
                && !isBoundaryEndpoint(desiredMaxBrightness)) {
            desiredMaxBrightness = mMaxBrightness;
        }
        if (mMaxBrightness == desiredMaxBrightness) {
            mPendingMaxBrightness = mMaxBrightness;
            mPendingTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
            mTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
            mHandler.removeCallbacks(mDebouncer);
        } else if (mPendingMaxBrightness != desiredMaxBrightness) {
            mPendingMaxBrightness = desiredMaxBrightness;
            int direction = Float.compare(mPendingMaxBrightness, mMaxBrightness);
            long debounceTime;
            if (direction > 0) {
                debounceTime = data.brightnessIncreaseDebounceMillis;
                mPendingTransitionRate = data.screenBrightnessRampIncrease;
            } else {
                debounceTime = data.brightnessDecreaseDebounceMillis;
                mPendingTransitionRate = data.screenBrightnessRampDecrease;
            }
            long now = SystemClock.uptimeMillis();
            if (mLastCapDirection != 0 && direction != mLastCapDirection
                    && (now - mLastCapChangeTimeMs) < REVERSAL_COOLDOWN_MILLIS) {
                debounceTime = Math.max(debounceTime, REVERSAL_COOLDOWN_MILLIS);
            }

            mHandler.removeCallbacks(mDebouncer);
            mHandler.postDelayed(mDebouncer, debounceTime);
        }
        // do nothing if expectedMaxBrightness == mDesiredMaxBrightness
        // && expectedMaxBrightness != mMaxBrightness
    }

    private boolean isBoundaryEndpoint(float limit) {
        if (limit == PowerManager.BRIGHTNESS_MAX) {
            return true;
        }
        if (mSortedLimitPoints == null || mSortedLimitPoints.length == 0) {
            return false;
        }
        return BrightnessSynchronizer.floatEquals(limit, mSortedLimitPoints[0])
                || BrightnessSynchronizer.floatEquals(
                        limit, mSortedLimitPoints[mSortedLimitPoints.length - 1]);
    }

    // Called in DisplayControllerHandler
    private Mode recalculateMode(@Nullable HdrBrightnessData data,
            @Nullable HdrBoostOverride hdrBoostOverride) {
        // no config
        if (data == null) {
            return Mode.NO_HDR;
        }
        // no HDR layer present
        if (mHdrLayerSize == DEFAULT_HDR_LAYER_SIZE) {
            return Mode.NO_HDR;
        }
        // low power mode and not allowed in low power mode
        if (!data.allowInLowPowerMode && mLowPowerMode) {
            return Mode.NO_HDR;
        }
        // HDR layer < minHdr % for Nbm
        if (mHdrLayerSize < mScreenSize * data.minimumHdrPercentOfScreenForNbm) {
            return Mode.NO_HDR;
        }
        // HDR brightness boost disabled from settings
        if (!mHdrBrightnessEnabled) {
            return Mode.NO_HDR;
        }
        // HDR boost overridden and OFF
        if (hdrBoostOverride != null && hdrBoostOverride.sdrHdrRatio() < 1) {
            return Mode.NO_HDR;
        }
        // HDR boost overridden
        if (hdrBoostOverride != null) {
            return Mode.OVERRIDE_HDR;
        }
        // HDR layer < minHdr % for Hbm, and HDR layer >= that minHdr % for Nbm
        if (mHdrLayerSize < mScreenSize * data.minimumHdrPercentOfScreenForHbm) {
            return Mode.NBM_HDR;
        }
        // HDR layer > that minHdr % for Hbm
        return Mode.HBM_HDR;
    }

    private float getMaxBrightness(Mode mode, float maxBrightness, HdrBrightnessData data) {
        if (mode == Mode.NBM_HDR) {
            return Math.min(data.hbmTransitionPoint, maxBrightness);
        } else if (mode == Mode.HBM_HDR) {
            return maxBrightness;
        } else {
            return PowerManager.BRIGHTNESS_MAX;
        }
    }

    // Called in DisplayControllerHandler
    private void buildSortedLimitTable(@Nullable HdrBrightnessData data) {
        if (data == null || data.maxBrightnessLimits.isEmpty()) {
            mSortedLuxPoints = null;
            mSortedLimitPoints = null;
            return;
        }
        TreeMap<Float, Float> sorted = new TreeMap<>(data.maxBrightnessLimits);
        int count = sorted.size();
        mSortedLuxPoints = new float[count];
        mSortedLimitPoints = new float[count];
        int index = 0;
        for (Map.Entry<Float, Float> entry : sorted.entrySet()) {
            mSortedLuxPoints[index] = entry.getKey();
            mSortedLimitPoints[index] = entry.getValue();
            index++;
        }
    }

    // Called in DisplayControllerHandler
    private float findBrightnessLimit(@Nullable HdrBrightnessData data, float ambientLux) {
        if (data == null || ambientLux == INVALID_LUX
                || mSortedLuxPoints == null || mSortedLuxPoints.length == 0) {
            return PowerManager.BRIGHTNESS_MAX;
        }
        int count = mSortedLuxPoints.length;
        if (count == 1) {
            return ambientLux >= mSortedLuxPoints[0]
                    ? PowerManager.BRIGHTNESS_MAX : mSortedLimitPoints[0];
        }
        if (ambientLux <= mSortedLuxPoints[0]) {
            return mSortedLimitPoints[0];
        }
        if (ambientLux >= mSortedLuxPoints[count - 1]) {
            return mSortedLimitPoints[count - 1];
        }
        for (int i = 0; i < count - 1; i++) {
            if (ambientLux < mSortedLuxPoints[i + 1]) {
                float loLux = Math.max(mSortedLuxPoints[i], 1e-3f);
                float hiLux = Math.max(mSortedLuxPoints[i + 1], loLux + 1e-3f);
                float curLux = Math.max(ambientLux, loLux);
                float t = (float) ((Math.log10(curLux) - Math.log10(loLux))
                        / (Math.log10(hiLux) - Math.log10(loLux)));
                t = Math.max(0f, Math.min(1f, t));
                return mSortedLimitPoints[i]
                        + t * (mSortedLimitPoints[i + 1] - mSortedLimitPoints[i]);
            }
        }
        return mSortedLimitPoints[count - 1];
    }

    // Called in DisplayControllerHandler
    private void onHdrInfoChanged(float hdrLayerSize, float maxDesiredHdrSdrRatio) {
        Mode oldMode = mMode;
        float oldDesiredRatio = mMaxDesiredHdrRatio;
        mHdrLayerSize = hdrLayerSize;
        Mode newMode = recalculateMode(mHdrBrightnessData, mHdrBoostOverride);
        // mode changed, or mode was HDR  and maxDesiredHdrRatio changed
        boolean needToNotifyChange = oldMode != newMode
                || (isNbmOrHbmHdr()
                && !BrightnessSynchronizer.floatEquals(oldDesiredRatio, maxDesiredHdrSdrRatio));
        mMode = newMode;
        mMaxDesiredHdrRatio = maxDesiredHdrSdrRatio;
        if (needToNotifyChange) {
            float transitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
            if (mHdrBrightnessData != null) {
                boolean isIncreasing = newMode != Mode.NO_HDR
                        && (oldMode == Mode.NO_HDR
                        || (newMode == Mode.HBM_HDR && oldMode == Mode.NBM_HDR)
                        || (oldMode == newMode && maxDesiredHdrSdrRatio > oldDesiredRatio));
                float configuredRate = isIncreasing
                        ? mHdrBrightnessData.screenBrightnessRampIncrease
                        : mHdrBrightnessData.screenBrightnessRampDecrease;
                if (configuredRate > 0) {
                    transitionRate = configuredRate;
                }
            }
            mTransitionRate = transitionRate;
            mClamperChangeListener.onChanged();
        }
    }

    // Called in DisplayControllerHandler
    private void registerHdrListener(IBinder displayToken) {
        if (mRegisteredDisplayToken == displayToken) {
            return;
        }
        unregisterHdrListener();
        if (displayToken != null) {
            mInjector.registerHdrListener(mHdrListener, displayToken);
            mRegisteredDisplayToken = displayToken;
        }
    }

    // Called in DisplayControllerHandler
    private void unregisterHdrListener() {
        if (mRegisteredDisplayToken != null) {
            mInjector.unregisterHdrListener(mHdrListener, mRegisteredDisplayToken);
            mRegisteredDisplayToken = null;
            mHdrLayerSize = DEFAULT_HDR_LAYER_SIZE;
        }
    }

    // Called in DisplayControllerHandler
    private void registerHdrBoostOverrideListener(String uniqueDisplayId) {
        if (Objects.equals(mRegisteredUniqueDisplayId, uniqueDisplayId)) {
            return;
        }
        unregisterHdrBoostOverrideListener();
        if (uniqueDisplayId != null) {
            mInjector.registerHdrBoostOverrideListener(uniqueDisplayId, mHdrOverrideListener);
            mRegisteredUniqueDisplayId = uniqueDisplayId;
        }
    }

    // Called in DisplayControllerHandler
    private void unregisterHdrBoostOverrideListener() {
        if (mRegisteredUniqueDisplayId != null) {
            mInjector.unregisterHdrBoostOverrideListener(
                    mRegisteredUniqueDisplayId, mHdrOverrideListener);
            mRegisteredUniqueDisplayId = null;
            mHdrBoostOverride = null;
        }

    }

    private float getRatioScaleFactor() {
        return MathUtils.sq(mHdrBrightnessBoostLevel);
    }

    private boolean isNbmOrHbmHdr() {
        return mMode == Mode.NBM_HDR || mMode == Mode.HBM_HDR;
    }

    private enum Mode {
        NO_HDR, NBM_HDR, HBM_HDR, OVERRIDE_HDR
    }

    private final class LowPowerModeSettingObserver extends ContentObserver {
        private static final Uri LOW_POWER_MODE_SETTING = Settings.Global.getUriFor(
                Settings.Global.LOW_POWER_MODE);
        boolean mRegistered;

        LowPowerModeSettingObserver(Handler handler) {
            super(handler);
        }

        @Override
        public void onChange(boolean selfChange) {
            onLowPowerModeChange();
        }

        void register() {
            if (!mRegistered) {
                mInjector.registerLowPowerModeSettingObserver(this);
                mLowPowerMode = mInjector.isLowPowerMode();
                mRegistered = true;
            }
        }

        void unregister() {
            if (mRegistered) {
                mInjector.unregisterLowPowerModeSettingObserver(this);
                mLowPowerMode = false;
                mRegistered = false;
            }
        }

        // Called in DisplayControllerHandler
        private void onLowPowerModeChange() {
            mLowPowerMode = mInjector.isLowPowerMode();
            Mode newMode = recalculateMode(mHdrBrightnessData, mHdrBoostOverride);
            if (newMode != mMode) {
                mMode = newMode;
                mTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
                mClamperChangeListener.onChanged();
            }
        }
    }

    private final class HdrSettingsObserver extends ContentObserver {
        private static final Uri HDR_BRIGHTNESS_ENABLED_SETTING = Settings.Secure.getUriFor(
                Settings.Secure.HDR_BRIGHTNESS_ENABLED);
        private static final Uri HDR_BRIGHTNESS_BOOST_LEVEL_SETTING = Settings.Secure.getUriFor(
                Settings.Secure.HDR_BRIGHTNESS_BOOST_LEVEL);

        boolean mRegistered;

        HdrSettingsObserver(Handler handler) {
            super(handler);
        }

        @Override
        public void onChange(boolean selfChange, Uri uri) {
            if (HDR_BRIGHTNESS_ENABLED_SETTING.equals(uri)) {
                updateHdrBrightnessEnabled();
            } else if (HDR_BRIGHTNESS_BOOST_LEVEL_SETTING.equals(uri)) {
                updateHdrBrightnessBoostLevel();
            }
        }

        void register() {
            if (!mRegistered) {
                mInjector.registerHdrSettingsObserver(this);
                mHdrBrightnessEnabled = mInjector.isHdrBrightnessEnabled();
                mHdrBrightnessBoostLevel = mInjector.getHdrBrightnessBoostLevel();
                mRegistered = true;
            }
        }

        void unregister() {
            if (mRegistered) {
                mInjector.unregisterHdrSettingObserver(this);
                mHdrBrightnessEnabled = true;
                mHdrBrightnessBoostLevel = 1;
                mRegistered = false;
            }
        }

        // Called in DisplayControllerHandler
        private void updateHdrBrightnessEnabled() {
            mHdrBrightnessEnabled = mInjector.isHdrBrightnessEnabled();
            Mode newMode = recalculateMode(mHdrBrightnessData, mHdrBoostOverride);
            if (newMode != mMode) {
                mMode = newMode;
                mTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
                mClamperChangeListener.onChanged();
            }
        }

        // Called in DisplayControllerHandler
        private void updateHdrBrightnessBoostLevel() {
            mHdrBrightnessBoostLevel = mInjector.getHdrBrightnessBoostLevel();
            // boost level changed from settings
            if (isNbmOrHbmHdr()) {
                mTransitionRate = CUSTOM_ANIMATION_RATE_NOT_SET;
                mClamperChangeListener.onChanged();
            }
        }
    }

    @SuppressLint("MissingPermission")
    static class Injector {
        private final Context mContext;
        private final PluginManager mPluginManager;

        Injector(Context context, PluginManager pluginManager) {
            mContext = context;
            mPluginManager = pluginManager;
        }

        void registerHdrBoostOverrideListener(String uniqueDisplayId,
                PluginManager.PluginChangeListener<HdrBoostOverride> hdrOverrideListener) {
            // TODO(b/426122363): subscribe with handler
            mPluginManager.subscribe(
                    PluginType.HDR_BOOST_OVERRIDE, uniqueDisplayId, hdrOverrideListener);
        }

        void unregisterHdrBoostOverrideListener(String uniqueDisplayId,
                PluginManager.PluginChangeListener<HdrBoostOverride> hdrOverrideListener) {
            mPluginManager.unsubscribe(
                    PluginType.HDR_BOOST_OVERRIDE, uniqueDisplayId, hdrOverrideListener);
        }

        void registerHdrListener(SurfaceControlHdrLayerInfoListener listener, IBinder token) {
            listener.register(token);
        }

        void unregisterHdrListener(SurfaceControlHdrLayerInfoListener listener, IBinder token) {
            listener.unregister(token);
        }

        void registerLowPowerModeSettingObserver(ContentObserver observer) {
            mContext.getContentResolver().registerContentObserver(
                    LowPowerModeSettingObserver.LOW_POWER_MODE_SETTING, false, observer,
                    UserHandle.USER_CURRENT);
        }

        void unregisterLowPowerModeSettingObserver(ContentObserver observer) {
            mContext.getContentResolver().unregisterContentObserver(observer);
        }

        void registerHdrSettingsObserver(ContentObserver observer) {
            mContext.getContentResolver().registerContentObserver(
                    HdrSettingsObserver.HDR_BRIGHTNESS_ENABLED_SETTING, false, observer,
                    UserHandle.USER_CURRENT);
            mContext.getContentResolver().registerContentObserver(
                    HdrSettingsObserver.HDR_BRIGHTNESS_BOOST_LEVEL_SETTING, false, observer,
                    UserHandle.USER_CURRENT);
        }

        void unregisterHdrSettingObserver(ContentObserver observer) {
            mContext.getContentResolver().unregisterContentObserver(observer);
        }

        boolean isLowPowerMode() {
            return Settings.Global.getInt(
                    mContext.getContentResolver(), Settings.Global.LOW_POWER_MODE, 0) != 0;
        }

        boolean isHdrBrightnessEnabled() {
            return Settings.Secure.getIntForUser(mContext.getContentResolver(),
                    Settings.Secure.HDR_BRIGHTNESS_ENABLED, /* def= */ 1, UserHandle.USER_CURRENT)
                    != 0;
        }

        float getHdrBrightnessBoostLevel() {
            return Settings.Secure.getFloatForUser(mContext.getContentResolver(),
                    Settings.Secure.HDR_BRIGHTNESS_BOOST_LEVEL, /* def= */ 1,
                    UserHandle.USER_CURRENT);
        }
    }
}
