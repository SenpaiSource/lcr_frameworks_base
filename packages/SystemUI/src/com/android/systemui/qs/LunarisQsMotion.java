/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs;

public final class LunarisQsMotion {
    // OnePlus 13 OxygenOS 17 HorizontalProgressiveConfig values (portrait phone high-end).
    public static final int WAVE_SLOTS = 12;
    public static final float DRAG_BASE_RESPONSE = 0.20f;
    public static final float DRAG_BOUNCE = 0.25f;
    public static final float DRAG_RESPONSE_STEP = 0.02f;
    public static final float MAX_DRAG_RESPONSE = 0.65f;
    public static final float RELEASE_RESPONSE_PORTRAIT = 0.50f;
    public static final float RELEASE_RESPONSE_LANDSCAPE = 0.66f;
    public static final float RELEASE_BOUNCE = 0.10f;
    public static final float RELEASE_RESPONSE_STEP = 0.015f;
    public static final float RELEASE_MAX_RESPONSE_DELTA = 0.15f;
    public static final float MAX_RELEASE_VELOCITY_PX_PER_SEC = 12000f;
    public static final float RELEASE_RESPONSE_VELOCITY_DELTA = 0.20f;
    public static final float RELEASE_BOUNCE_VELOCITY_DELTA = 0.20f;
    public static final long RELEASE_BLEND_DURATION_NS = 120_000_000L;
    public static final float RUBBERBAND_CURVE_RATIO = 0.55f;
    public static final float RUBBERBAND_MAX_SCALE = 0.25f;
    public static final float MIN_FLING_DISPLACEMENT_DP = 30f;
    public static final float MIN_FLING_VELOCITY_DP_PER_SEC = 250f;
    public static final float COMMIT_MIN_DISPLACEMENT_DP = 90f;

    private static final float[] sRowOffsetsPx = new float[WAVE_SLOTS];
    private static boolean sWaveActive;
    private static float sRubberbandPx;
    private static int sMaxAbsRowOffsetPx;

    private LunarisQsMotion() {}

    public static final class SpringState {
        private static final double TWO_PI = Math.PI * 2.0;

        public double position;
        public double velocity;
        public float currentResponse;
        public float finalResponse;
        public float dampingRatio;
        public long remainingBlendNanos;

        public void reset(double value, float response, float bounce) {
            position = value;
            velocity = 0.0;
            float clamped = Math.max(0.01f, response);
            currentResponse = clamped;
            finalResponse = clamped;
            dampingRatio = Math.max(0.01f, 1.0f - bounce);
            remainingBlendNanos = 0L;
        }

        public void retarget(float response, float bounce, long blendDurationNanos) {
            float targetResponse = Math.max(0.01f, response);
            dampingRatio = Math.max(0.01f, 1.0f - bounce);
            if (blendDurationNanos > 0L && currentResponse != targetResponse) {
                if (finalResponse != targetResponse) {
                    finalResponse = targetResponse;
                    remainingBlendNanos = blendDurationNanos;
                }
            } else {
                currentResponse = targetResponse;
                finalResponse = targetResponse;
                remainingBlendNanos = 0L;
            }
        }

        public boolean step(double target, long dtNanos) {
            double dt = dtNanos / 1_000_000_000.0;
            if (dt > 0.0) {
                if (dt > 0.05) {
                    dt = 0.05;
                }
                if (remainingBlendNanos > 0L) {
                    if (dtNanos < remainingBlendNanos) {
                        float frac = (float) dtNanos / (float) remainingBlendNanos;
                        currentResponse = currentResponse + (finalResponse - currentResponse) * frac;
                        remainingBlendNanos -= dtNanos;
                    } else {
                        currentResponse = finalResponse;
                        remainingBlendNanos = 0L;
                    }
                }
                double resp = Math.max(0.01, currentResponse);
                double omega = TWO_PI / resp;
                double zeta = dampingRatio;
                double disp = position - target;
                double vel = velocity;
                double newDisp;
                double newVel;
                if (zeta <= 1.0) {
                    double omegaD = omega * Math.sqrt(Math.max(0.0, 1.0 - zeta * zeta));
                    double sinVal = Math.sin(omegaD * dt);
                    double cosVal = Math.cos(omegaD * dt);
                    double sinc = omegaD < 1e-9 ? dt : sinVal / omegaD;
                    double decay = Math.exp(-zeta * omega * dt);
                    double coeff = zeta * omega * disp + vel;
                    newDisp = (disp * cosVal + sinc * coeff) * decay;
                    newVel = (coeff * cosVal - omegaD * sinVal * disp) * decay
                            - zeta * omega * newDisp;
                } else {
                    double root = Math.sqrt(zeta * zeta - 1.0);
                    double gammaHigh = omega * (-zeta + root);
                    double gammaLow = omega * (-zeta - root);
                    double c2 = (gammaLow * disp - vel) / (gammaLow - gammaHigh);
                    double c1 = disp - c2;
                    double e1 = Math.exp(gammaLow * dt);
                    double e2 = Math.exp(gammaHigh * dt);
                    newDisp = c1 * e1 + c2 * e2;
                    newVel = c1 * gammaLow * e1 + c2 * gammaHigh * e2;
                }
                position = newDisp + target;
                velocity = newVel;
            }
            return Math.abs(position - target) < 0.75 && Math.abs(velocity) < 12.0;
        }
    }

    public static float effectiveStep(float base, float step, float maxResponse, int maxDistance) {
        float safeStep = Math.max(0f, step);
        if (maxDistance <= 0) {
            return safeStep;
        }
        if (base + maxDistance * safeStep > maxResponse) {
            return Math.max(0f, maxResponse - base) / maxDistance;
        }
        return safeStep;
    }

    public static float rubberbandOffset(float rawOverPx, float widthPx) {
        if (rawOverPx == 0f || widthPx <= 0f) {
            return 0f;
        }
        float maxDist = widthPx * 0.5f;
        float absOver = Math.abs(rawOverPx);
        float damped = maxDist * (1f - 1f / (1f + (RUBBERBAND_CURVE_RATIO * absOver) / maxDist));
        damped = Math.min(damped, widthPx * RUBBERBAND_MAX_SCALE);
        return Math.copySign(damped, rawOverPx);
    }

    public static void updatePanelSwipeWave(float[] slotOffsetsPx, float rubberbandPx) {
        int maxAbs = 0;
        for (int i = 0; i < WAVE_SLOTS; i++) {
            float v = slotOffsetsPx[i];
            sRowOffsetsPx[i] = v;
            int abs = (int) Math.ceil(Math.abs(v));
            if (abs > maxAbs) {
                maxAbs = abs;
            }
        }
        sRubberbandPx = rubberbandPx;
        sMaxAbsRowOffsetPx = maxAbs;
        sWaveActive = true;
    }

    public static void clearPanelSwipeWave() {
        for (int i = 0; i < WAVE_SLOTS; i++) {
            sRowOffsetsPx[i] = 0f;
        }
        sRubberbandPx = 0f;
        sMaxAbsRowOffsetPx = 0;
        sWaveActive = false;
    }

    public static boolean isPanelSwipeWaveActive() {
        return sWaveActive;
    }

    public static float panelRubberbandOffset() {
        return sWaveActive ? sRubberbandPx : 0f;
    }

    public static int getMaxAbsRowOffsetPx() {
        return sWaveActive ? sMaxAbsRowOffsetPx : 0;
    }

    public static float panelWaveRowOffset(float yFraction) {
        if (!sWaveActive) {
            return 0f;
        }
        float pos = clamp(yFraction) * (WAVE_SLOTS - 1);
        int lo = (int) Math.floor(pos);
        int hi = Math.min(WAVE_SLOTS - 1, lo + 1);
        float frac = pos - lo;
        return sRowOffsetsPx[lo] + (sRowOffsetsPx[hi] - sRowOffsetsPx[lo]) * frac;
    }

    public static float panelSwipeRowOffset(
            float progress, boolean fromQs, float yFraction, float width) {
        if (sWaveActive) {
            return sRubberbandPx + panelWaveRowOffset(yFraction);
        }
        return panelRowOffset(progress, fromQs, yFraction, width);
    }

    public static float entranceAlpha(float expansion, float depth) {
        float delay = 0.04f + 0.14f * clamp(depth);
        return smoothStep((expansion - delay) / 0.62f);
    }

    public static float entranceTranslation(float expansion, float depth) {
        float remaining = 1f - clamp(expansion);
        return -(56f + 32f * clamp(depth)) * remaining * remaining;
    }

    public static float entranceScale(float expansion) {
        float remaining = 1f - clamp(expansion);
        return 1f - 0.06f * remaining * remaining;
    }

    public static float panelSwipeAlpha(float progress) {
        return smoothStep(progress);
    }

    public static float panelSwipeInAlpha(float progress) {
        return smoothStep(progress / 0.25f);
    }

    public static float panelSwipeOutAlpha(float progress) {
        return 1f - smoothStep((progress - 0.72f) / 0.28f);
    }

    public static float panelRowOffset(float progress, boolean fromQs, float depth, float width) {
        float p = clamp(progress);
        float direction = fromQs ? 1f : -1f;
        return direction * Math.max(0f, width) * 0.22f * clamp(depth) * 4f * p * (1f - p);
    }

    public static long settleDuration(float distance, float velocity) {
        float duration = Math.abs(velocity) > 0.01f
                ? 2500f * Math.abs(distance / velocity)
                : 360f * (float) Math.sqrt(Math.abs(distance));
        return Math.round(Math.max(180f, Math.min(420f, duration)));
    }

    public static float settleInterpolation(float fraction, float initialSlope) {
        float t = clamp(fraction);
        float slope = Math.max(0f, Math.min(3f, initialSlope));
        return t * t * (3f - 2f * t) + slope * t * (1f - t) * (1f - t);
    }

    private static float smoothStep(float fraction) {
        float t = clamp(fraction);
        return t * t * (3f - 2f * t);
    }

    private static float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
