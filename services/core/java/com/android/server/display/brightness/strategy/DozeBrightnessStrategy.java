/*
 * Copyright (C) 2022 The Android Open Source Project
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

package com.android.server.display.brightness.strategy;

import android.content.Context;
import android.service.dreams.DreamService;
import android.util.MathUtils;

import com.android.internal.R;
import com.android.internal.annotations.VisibleForTesting;
import com.android.server.display.DisplayBrightnessState;
import com.android.server.display.brightness.BrightnessEvent;
import com.android.server.display.brightness.BrightnessReason;
import com.android.server.display.brightness.BrightnessUtils;
import com.android.server.display.brightness.StrategyExecutionRequest;
import com.android.server.display.brightness.StrategySelectionNotifyRequest;
import com.android.server.display.feature.DisplayManagerFlags;

import org.json.JSONObject;

import java.io.File;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Manages the brightness of the display when the system is in the doze state. There are different
 * ways to determine the brightness:
 * - an override coming from Dream Manager (see {@link DreamService#setDozeScreenBrightnessFloat})
 * - the current brightness setting multiplied by the doze scale factor (if there is an offload
 *   session) (similar to how auto-brightness in doze is scaled)
 * - the default doze brightness
 */
public class DozeBrightnessStrategy implements DisplayBrightnessStrategy {
    private static final String[] LUX_AOD_CONFIG_PATHS = {
            "/odm/etc/sensor/config/lux_aod.json",
            "/vendor/etc/sensor/config/lux_aod.json"
    };
    private static final float DEFAULT_THRD_LOW = 12.0f;
    private static final float DEFAULT_THRD_HIGH = 50.0f;

    private final DisplayManagerFlags mFlags;
    private final float mDozeScaleFactor;
    private float mDefaultDozeBrightness;
    private final Injector mInjector;
    private final float mThrdLow;
    private final float mThrdHigh;
    private final boolean mDeployMultiAod;
    private volatile float mAmbientLux = Float.NaN;

    // The DisplayId of the associated logical display
    private final int mDisplayId;
    private float mLastDozeBrightness = Float.NaN;
    public DozeBrightnessStrategy(DisplayManagerFlags flags, Context context, int displayId,
            float defaultDozeBrightness) {
        this(/* injector= */ null, flags, context, displayId, defaultDozeBrightness);
    }

    @VisibleForTesting
    DozeBrightnessStrategy(Injector injector, DisplayManagerFlags flags, Context context,
            int displayId, float defaultDozeBrightness) {
        mFlags = flags;
        mDisplayId = displayId;
        mDozeScaleFactor = context.getResources().getFraction(
                R.fraction.config_screenAutoBrightnessDozeScaleFactor,
                1, 1);
        mDefaultDozeBrightness = defaultDozeBrightness;
        mInjector = (injector == null) ? new Injector() : injector;
        float thrdLow = DEFAULT_THRD_LOW;
        float thrdHigh = DEFAULT_THRD_HIGH;
        boolean deployMultiAod = true;
        for (String path : LUX_AOD_CONFIG_PATHS) {
            File file = new File(path);
            if (!file.isFile()) {
                continue;
            }
            try {
                String content = new String(Files.readAllBytes(file.toPath()),
                        StandardCharsets.UTF_8);
                JSONObject root = new JSONObject(content);
                JSONObject luxAod = root.optJSONObject("lux_aod");
                if (luxAod != null) {
                    thrdLow = parseLuxAodFloat(luxAod, "thrd-low", thrdLow);
                    thrdHigh = parseLuxAodFloat(luxAod, "thrd-high", thrdHigh);
                    deployMultiAod = parseLuxAodFloat(luxAod, "deploy-multi-aod", 1.0f) != 0.0f;
                }
                break;
            } catch (Exception ignored) {
                // Fall back to defaults when config cannot be read.
            }
        }
        mThrdLow = thrdLow;
        mThrdHigh = Math.max(thrdLow, thrdHigh);
        mDeployMultiAod = deployMultiAod;
    }

    private static float parseLuxAodFloat(JSONObject luxAod, String key, float fallback) {
        JSONObject entry = luxAod.optJSONObject(key);
        if (entry == null) {
            return fallback;
        }
        String data = entry.optString("data", "");
        if (data.isEmpty()) {
            return fallback;
        }
        try {
            return Float.parseFloat(data.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public void setAmbientLux(float ambientLux) {
        mAmbientLux = ambientLux;
    }

    public float getTieredDozeBrightness(float defaultDozeBrightness) {
        if (!mDeployMultiAod || !Float.isFinite(mAmbientLux) || mAmbientLux < 0.0f
                || !BrightnessUtils.isValidBrightnessValue(defaultDozeBrightness)) {
            return defaultDozeBrightness;
        }
        if (mAmbientLux < mThrdLow) {
            return MathUtils.constrain(defaultDozeBrightness * 0.5f, 0.015f,
                    defaultDozeBrightness);
        }
        if (mAmbientLux < mThrdHigh) {
            return defaultDozeBrightness;
        }
        return MathUtils.constrain(Math.max(defaultDozeBrightness * 2.5f, 0.14f),
                defaultDozeBrightness, 0.35f);
    }

    @Override
    public DisplayBrightnessState updateBrightness(
            StrategyExecutionRequest strategyExecutionRequest) {
        // Validate DreamManager's override
        float dozeScreenBrightness =
                strategyExecutionRequest.getDisplayPowerRequest().dozeScreenBrightness;
        if (BrightnessUtils.isValidBrightnessValue(dozeScreenBrightness)) {
            final boolean slowChange = BrightnessUtils.isValidBrightnessValue(mLastDozeBrightness)
                    && Math.abs(dozeScreenBrightness - mLastDozeBrightness) > 1e-4f;
            mLastDozeBrightness = dozeScreenBrightness;
            return BrightnessUtils.constructDisplayBrightnessState(
                    BrightnessReason.REASON_DOZE,
                    dozeScreenBrightness,
                    getName(), slowChange);
        }

        mLastDozeBrightness = Float.NaN;

        // TODO(b/329676661): Introduce a config property to choose between this brightness
        //  strategy and DOZE_DEFAULT
        // On some devices, when auto-brightness is disabled and the device is dozing, we use the
        // current brightness setting scaled by the doze scale factor.
        if (strategyExecutionRequest.getOffloadSession() != null) {
            BrightnessEvent brightnessEvent = mInjector.getBrightnessEvent(mDisplayId);
            brightnessEvent.setFlags(BrightnessEvent.FLAG_DOZE_SCALE);
            return new DisplayBrightnessState.Builder()
                    .setBrightness(getManualDozeBrightness(strategyExecutionRequest
                            .getCurrentScreenBrightness()))
                    .setBrightnessReason(BrightnessReason.REASON_DOZE_MANUAL)
                    .setDisplayBrightnessStrategyName(getName())
                    .setIsSlowChange(false)
                    .setBrightnessEvent(brightnessEvent)
                    .build();
        }

        // Use ambient-lux tiered brightness when dozing unless overridden.
        return BrightnessUtils.constructDisplayBrightnessState(BrightnessReason.REASON_DOZE_DEFAULT,
                getTieredDozeBrightness(mDefaultDozeBrightness), getName(),
                /* slowChange= */ false);
    }

    @Override
    public String getName() {
        return "DozeBrightnessStrategy";
    }

    @Override
    public void dump(PrintWriter writer) {
        writer.println("DozeBrightnessStrategy:");
        writer.println("  mDozeScaleFactor:" + mDozeScaleFactor);
        writer.println("  mDefaultDozeBrightness:" + mDefaultDozeBrightness);
    }

    @Override
    public void strategySelectionPostProcessor(
            StrategySelectionNotifyRequest strategySelectionNotifyRequest) {
        // DO NOTHING
    }

    @Override
    public int getReason() {
        return BrightnessReason.REASON_DOZE;
    }

    /**
     * @param currentScreenBrightness The current screen brightness
     * @return The brightness manually selected by the user, scaled for doze.
     */
    public float getManualDozeBrightness(float currentScreenBrightness) {
        return currentScreenBrightness * mDozeScaleFactor;
    }

    public void setDefaultDozeBrightness(float brightness) {
        mDefaultDozeBrightness = brightness;
    }

    static class Injector {
        public BrightnessEvent getBrightnessEvent(int displayId) {
            return new BrightnessEvent(displayId);
        }
    }
}
