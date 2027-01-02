/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs;

/**
 * Alai spring physics and visibility thresholds for QS and notification shade opening/closing
 * animations.
 */
public final class AlaiQsMotion {
    public static final float VISIBILITY_THRESHOLD = 0.002f;
    public static final float ALPHA_MIN_CHANGE = 0.001f;

    // QS panel visibility thresholds
    public static final float FAST_VELOCITY_THRESHOLD = 1000f;
    public static final float FIXED_SHOW_THRESHOLD = 0.01f;
    public static final float FIRST_FAST_SHOW_THRESHOLD = 0.01f;
    public static final float FIRST_SLOW_SHOW_THRESHOLD = 0.02f;
    public static final float FIRST_HIDE_THRESHOLD = 0.94f;
    public static final float SECOND_FAST_SHOW_THRESHOLD = 0.015f;
    public static final float SECOND_SLOW_SHOW_THRESHOLD = 0.03f;
    public static final float SECOND_HIDE_THRESHOLD = 0.94f;

    // Notification shade thresholds
    public static final float NOTIF_FAST_SHOW_THRESHOLD = 0.01f;
    public static final float NOTIF_SLOW_SHOW_THRESHOLD = 0.02f;
    public static final float NOTIF_HIDE_THRESHOLD = 0.94f;

    // First-element (header) parameters
    public static final float FIRST_START_SCALE = 0.80f;
    public static final float FIRST_ALPHA_SHOW_RESPONSE = 0.19f;
    public static final float FIRST_ALPHA_HIDE_RESPONSE = 0.12f;
    public static final float FIRST_ALPHA_SHOW_BOUNCE = 0.0f;
    public static final float FIRST_ALPHA_HIDE_BOUNCE = 0.0f;
    public static final float FIRST_SCALE_SHOW_RESPONSE = 0.23f;
    public static final float FIRST_SCALE_HIDE_RESPONSE = 0.14f;
    public static final float FIRST_SCALE_SHOW_BOUNCE = 0.14f;
    public static final float FIRST_SCALE_HIDE_BOUNCE = 0.0f;

    // Second-element (controls, sliders, media, tile rows) parameters
    public static final float SECOND_BASE_START_SCALE = 0.86f;
    public static final float SECOND_SCALE_STEP = 0.03f;
    public static final float SECOND_MIN_START_SCALE = 0.70f;
    public static final float SECOND_ALPHA_SHOW_RESPONSE = 0.19f;
    public static final float SECOND_ALPHA_HIDE_RESPONSE = 0.12f;
    public static final float SECOND_ALPHA_BOUNCE = 0.0f;
    public static final float SECOND_BASE_SHOW_RESPONSE = 0.21f;
    public static final float SECOND_BASE_HIDE_RESPONSE = 0.14f;
    public static final float SECOND_RESPONSE_STEP = 0.02f;
    public static final float SECOND_MAX_RESPONSE_INDEX = 4;
    public static final float SECOND_SCALE_SHOW_BOUNCE = 0.16f;
    public static final float SECOND_OFFSET_Y_SHOW_BOUNCE = 0.14f;
    public static final long SECOND_STAGGER_DELAY_MS = 6L;
    public static final float QS_NEG_OFFSET_Y_BASE_DP = 22f;
    public static final float QS_NEG_OFFSET_Y_STEP_DP = 3f;

    // Separate and together notification shade parameters
    public static final float VELOCITY_NORM_PX_PER_SEC = 12000f;
    public static final float SEPARATE_NOTIF_ALPHA_SHOW_RESPONSE = 0.22f;
    public static final float SEPARATE_NOTIF_ALPHA_HIDE_RESPONSE = 0.12f;
    public static final float SEPARATE_NOTIF_BASE_HIDE_SCALE = 0.88f;
    public static final float SEPARATE_NOTIF_SCALE_STEP = 0.04f;
    public static final float SEPARATE_NOTIF_MIN_HIDE_SCALE = 0.72f;
    public static final int SEPARATE_NOTIF_MAX_SCALE_INDEX = 4;
    public static final float SEPARATE_NOTIF_SCALE_BASE_SHOW_RESPONSE = 0.24f;
    public static final float SEPARATE_NOTIF_SCALE_BASE_HIDE_RESPONSE = 0.16f;
    public static final float SEPARATE_NOTIF_SCALE_RESPONSE_STEP = 0.025f;
    public static final float SEPARATE_NOTIF_SCALE_BASE_BOUNCE = 0.14f;
    public static final float SEPARATE_NOTIF_SPACING_DP = -7.0f;
    public static final float SEPARATE_NOTIF_SPACING_BASE_SHOW_RESPONSE = 0.24f;
    public static final float SEPARATE_NOTIF_SPACING_BASE_HIDE_RESPONSE = 0.16f;
    public static final float SEPARATE_NOTIF_SPACING_RESPONSE_STEP = 0.02f;
    public static final float SEPARATE_NOTIF_SPACING_BOUNCE = 0.14f;
    public static final long SEPARATE_NOTIF_STAGGER_DELAY_MS = 6L;
    public static final int MAX_STAGGER_INDEX = 5;

    public static final float TOGETHER_NOTIF_HIDE_SCALE = 0.84f;
    public static final float TOGETHER_NOTIF_SHOW_RESPONSE = 0.20f;
    public static final float TOGETHER_NOTIF_HIDE_RESPONSE = 0.12f;
    public static final float TOGETHER_NOTIF_RESPONSE_STEP = 0.01f;
    public static final float VELOCITY_RESPONSE_REDUCTION = 0.05f;
    public static final float VELOCITY_BOUNCE_GAIN = 0.06f;
    public static final float MIN_SPRING_RESPONSE = 0.10f;

    public static final float QS_EXPAND_NOTIF_FADE_END = 0.30f;

    private static final float PROGRESS_EPSILON = 0.0001f;
    private static final float CLOSE_DELTA_EPSILON = -0.0015f;

    private AlaiQsMotion() {}

    /** Converts spring response (seconds) to stiffness: (2 * pi / response)^2. */
    public static float responseToStiffness(float response) {
        double r = (response == 0f) ? 1.0d : Math.max(0.05d, response);
        double omega = (2.0d * Math.PI) / r;
        return (float) (omega * omega);
    }

    /** Converts spring bounce to damping ratio: 1.0 - bounce. */
    public static float bounceToDampingRatio(float bounce) {
        return Math.max(0.0f, Math.min(1.5f, 1.0f - bounce));
    }

    /** Maps drag/fling velocity (px/s) onto a smooth [0, 1] factor. */
    public static float mapVelocityToSpringS(float velocityPxPerSec) {
        float t = clamp(Math.abs(velocityPxPerSec) / VELOCITY_NORM_PX_PER_SEC);
        return t * t * (3.0f - 2.0f * t);
    }

    public static SpringParameters firstAlphaSpring(boolean showing) {
        return firstAlphaSpring(showing, 0f);
    }

    public static SpringParameters firstAlphaSpring(boolean showing, float velocityPx) {
        float s = mapVelocityToSpringS(velocityPx);
        float base = showing ? FIRST_ALPHA_SHOW_RESPONSE : FIRST_ALPHA_HIDE_RESPONSE;
        return new SpringParameters(
                Math.max(MIN_SPRING_RESPONSE, base - VELOCITY_RESPONSE_REDUCTION * s),
                showing ? FIRST_ALPHA_SHOW_BOUNCE : FIRST_ALPHA_HIDE_BOUNCE);
    }

    public static SpringParameters firstScaleSpring(boolean showing) {
        return firstScaleSpring(showing, 0f);
    }

    public static SpringParameters firstScaleSpring(boolean showing, float velocityPx) {
        float s = mapVelocityToSpringS(velocityPx);
        float base = showing ? FIRST_SCALE_SHOW_RESPONSE : FIRST_SCALE_HIDE_RESPONSE;
        return new SpringParameters(
                Math.max(MIN_SPRING_RESPONSE, base - VELOCITY_RESPONSE_REDUCTION * s),
                showing ? FIRST_SCALE_SHOW_BOUNCE + VELOCITY_BOUNCE_GAIN * s
                        : FIRST_SCALE_HIDE_BOUNCE);
    }

    public static SpringParameters secondAlphaSpring(boolean showing) {
        return secondAlphaSpring(showing, 0f);
    }

    public static SpringParameters secondAlphaSpring(boolean showing, float velocityPx) {
        float s = mapVelocityToSpringS(velocityPx);
        float base = showing ? SECOND_ALPHA_SHOW_RESPONSE : SECOND_ALPHA_HIDE_RESPONSE;
        return new SpringParameters(
                Math.max(MIN_SPRING_RESPONSE, base - VELOCITY_RESPONSE_REDUCTION * s),
                SECOND_ALPHA_BOUNCE);
    }

    public static SpringParameters secondScaleSpring(int rowIndex, boolean showing) {
        return secondScaleSpring(rowIndex, showing, 0f);
    }

    public static SpringParameters secondScaleSpring(
            int rowIndex, boolean showing, float velocityPx) {
        float s = mapVelocityToSpringS(velocityPx);
        int clamped = Math.max(0, Math.min((int) SECOND_MAX_RESPONSE_INDEX, rowIndex));
        float base = showing ? SECOND_BASE_SHOW_RESPONSE : SECOND_BASE_HIDE_RESPONSE;
        float step = showing ? SECOND_RESPONSE_STEP : 0.01f;
        float response = (base + clamped * step) - VELOCITY_RESPONSE_REDUCTION * s;
        return new SpringParameters(
                Math.max(MIN_SPRING_RESPONSE, response),
                showing ? SECOND_SCALE_SHOW_BOUNCE + VELOCITY_BOUNCE_GAIN * s : 0f);
    }

    public static SpringParameters secondOffsetYSpring(int rowIndex, boolean showing) {
        return secondOffsetYSpring(rowIndex, showing, 0f);
    }

    public static SpringParameters secondOffsetYSpring(
            int rowIndex, boolean showing, float velocityPx) {
        float s = mapVelocityToSpringS(velocityPx);
        int clamped = Math.max(0, Math.min((int) SECOND_MAX_RESPONSE_INDEX, rowIndex));
        float base = showing ? SECOND_BASE_SHOW_RESPONSE : SECOND_BASE_HIDE_RESPONSE;
        float step = showing ? SECOND_RESPONSE_STEP : 0.01f;
        float response = (base + clamped * step) - VELOCITY_RESPONSE_REDUCTION * s;
        return new SpringParameters(
                Math.max(MIN_SPRING_RESPONSE, response),
                showing ? SECOND_OFFSET_Y_SHOW_BOUNCE + VELOCITY_BOUNCE_GAIN * s : 0f);
    }

    public static float secondStartScale(int nodeIndex) {
        return Math.max(
                SECOND_MIN_START_SCALE,
                SECOND_BASE_START_SCALE - Math.max(0, nodeIndex) * SECOND_SCALE_STEP);
    }

    public static long secondShowDelayMs(int nodeIndex) {
        return Math.max(0, Math.min(MAX_STAGGER_INDEX, nodeIndex)) * SECOND_STAGGER_DELAY_MS;
    }

    public static float secondNegOffsetPx(int nodeIndex, float density) {
        int clamped = Math.max(0, Math.min(6, nodeIndex));
        return -(QS_NEG_OFFSET_Y_BASE_DP + clamped * QS_NEG_OFFSET_Y_STEP_DP) * density;
    }

    // Notification area — separate shade
    public static SpringParameters separateNotifAlphaSpring(boolean showing, float velocityPx) {
        float s = mapVelocityToSpringS(velocityPx);
        float base = showing ? SEPARATE_NOTIF_ALPHA_SHOW_RESPONSE : SEPARATE_NOTIF_ALPHA_HIDE_RESPONSE;
        return new SpringParameters(
                Math.max(MIN_SPRING_RESPONSE, base - VELOCITY_RESPONSE_REDUCTION * s),
                0f);
    }

    public static SpringParameters separateNotifScaleSpring(
            int index, boolean showing, float velocityPx) {
        float s = mapVelocityToSpringS(velocityPx);
        int i = Math.max(0, Math.min(SEPARATE_NOTIF_MAX_SCALE_INDEX, index));
        float base = showing
                ? SEPARATE_NOTIF_SCALE_BASE_SHOW_RESPONSE
                : SEPARATE_NOTIF_SCALE_BASE_HIDE_RESPONSE;
        float step = showing ? SEPARATE_NOTIF_SCALE_RESPONSE_STEP : 0.01f;
        float response = (base + i * step) - VELOCITY_RESPONSE_REDUCTION * s;
        return new SpringParameters(
                Math.max(MIN_SPRING_RESPONSE, response),
                showing ? SEPARATE_NOTIF_SCALE_BASE_BOUNCE + VELOCITY_BOUNCE_GAIN * s : 0f);
    }

    public static float separateNotifHideScale(int index) {
        return Math.max(
                SEPARATE_NOTIF_MIN_HIDE_SCALE,
                Math.min(1.0f, SEPARATE_NOTIF_BASE_HIDE_SCALE - Math.max(0, index) * SEPARATE_NOTIF_SCALE_STEP));
    }

    public static SpringParameters separateNotifSpacingSpring(
            int index, boolean showing, float velocityPx) {
        float s = mapVelocityToSpringS(velocityPx);
        int i = Math.max(0, Math.min(MAX_STAGGER_INDEX, index));
        float base = showing
                ? SEPARATE_NOTIF_SPACING_BASE_SHOW_RESPONSE
                : SEPARATE_NOTIF_SPACING_BASE_HIDE_RESPONSE;
        float step = showing ? SEPARATE_NOTIF_SPACING_RESPONSE_STEP : 0.01f;
        float response = (base + i * step) - VELOCITY_RESPONSE_REDUCTION * s;
        return new SpringParameters(
                Math.max(MIN_SPRING_RESPONSE, response),
                showing ? SEPARATE_NOTIF_SPACING_BOUNCE + VELOCITY_BOUNCE_GAIN * s : 0f);
    }

    public static float separateNotifHideOffsetPx(int index, float density) {
        int i = Math.max(0, Math.min(SEPARATE_NOTIF_MAX_SCALE_INDEX, index));
        float base = SEPARATE_NOTIF_SPACING_DP * i * density;
        float hideScale = Math.max(0f, SEPARATE_NOTIF_BASE_HIDE_SCALE - i * SEPARATE_NOTIF_SCALE_STEP);
        return base - (1.0f - hideScale) * Math.abs(base);
    }

    public static long separateNotifShowDelayMs(int index) {
        return Math.max(0, Math.min(MAX_STAGGER_INDEX, index)) * SEPARATE_NOTIF_STAGGER_DELAY_MS;
    }

    // Notification area — together / split shade
    public static SpringParameters togetherNotifSpring(boolean showing, int index, float velocityPx) {
        float s = mapVelocityToSpringS(velocityPx);
        int i = Math.max(0, Math.min(MAX_STAGGER_INDEX, index));
        float base = showing ? TOGETHER_NOTIF_SHOW_RESPONSE : TOGETHER_NOTIF_HIDE_RESPONSE;
        float response = base + i * TOGETHER_NOTIF_RESPONSE_STEP - VELOCITY_RESPONSE_REDUCTION * s;
        return new SpringParameters(
                Math.max(MIN_SPRING_RESPONSE, response),
                showing ? VELOCITY_BOUNCE_GAIN * s : 0f);
    }

    public static float smoothStep(float value) {
        float t = clamp(value);
        return t * t * (3.0f - 2.0f * t);
    }

    public static float clamp(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    public static float lerp(float start, float end, float progress) {
        return start + (end - start) * progress;
    }

    public static final class SpringParameters {
        public final float response;
        public final float bounce;
        public final float dampingRatio;
        public final float stiffness;

        public SpringParameters(float response, float bounce) {
            this.response = response;
            this.bounce = bounce;
            this.dampingRatio = bounceToDampingRatio(bounce);
            this.stiffness = responseToStiffness(response);
        }
    }

    /**
     * Tracks Alai QS panel visibility thresholds with hysteresis so slow drags remain visible
     * while fast swipes trigger immediately.
     */
    public static final class QsVisibilityState {
        public boolean fixedVisible;
        public boolean firstVisible;
        public boolean secondVisible;
        public boolean fastOpen;
        private float mLastExpansion;
        private boolean mWasVisible;

        public boolean update(float expansion, boolean visible, boolean swiping,
                float velocityPxPerSec) {
            boolean prevFixed = fixedVisible;
            boolean prevFirst = firstVisible;
            boolean prevSecond = secondVisible;

            float e = clamp(expansion);
            if (!visible || e <= 0.001f) {
                fixedVisible = false;
                firstVisible = false;
                secondVisible = false;
                fastOpen = false;
            } else if (swiping || e >= 0.999f) {
                fixedVisible = true;
                firstVisible = true;
                secondVisible = true;
                if (e >= 0.999f) {
                    fastOpen = false;
                }
            } else {
                float delta = e - mLastExpansion;
                boolean opening = !mWasVisible || delta > PROGRESS_EPSILON;
                boolean closing = mWasVisible && delta < CLOSE_DELTA_EPSILON;
                boolean fast = Math.abs(velocityPxPerSec) > FAST_VELOCITY_THRESHOLD;
                if (fast && opening) {
                    fastOpen = true;
                } else if (closing) {
                    fastOpen = false;
                }
                fixedVisible = e > FIXED_SHOW_THRESHOLD;
                if (opening) {
                    float firstThreshold = fastOpen
                            ? FIRST_FAST_SHOW_THRESHOLD : FIRST_SLOW_SHOW_THRESHOLD;
                    float secondThreshold = fastOpen
                            ? SECOND_FAST_SHOW_THRESHOLD : SECOND_SLOW_SHOW_THRESHOLD;
                    if (e >= firstThreshold) firstVisible = true;
                    if (e >= secondThreshold) secondVisible = true;
                } else if (closing) {
                    if (e < FIRST_HIDE_THRESHOLD) firstVisible = false;
                    if (e < SECOND_HIDE_THRESHOLD) secondVisible = false;
                }
            }
            mLastExpansion = e;
            mWasVisible = visible;
            return prevFixed != fixedVisible
                    || prevFirst != firstVisible
                    || prevSecond != secondVisible;
        }

        public void reset() {
            fixedVisible = false;
            firstVisible = false;
            secondVisible = false;
            fastOpen = false;
            mLastExpansion = 0f;
            mWasVisible = false;
        }
    }

    /** Tracks Alai notification shade visibility hysteresis. */
    public static final class NotificationAppearance {
        private float mLastExpansion;
        private boolean mShowing;
        private boolean mWasVisible;
        private boolean mFastOpen;

        public boolean update(float expansion, boolean visible, boolean swiping,
                float velocityPxPerSec) {
            float e = clamp(expansion);
            if (!visible || e <= 0.001f) {
                mShowing = false;
                mFastOpen = false;
            } else if (swiping || e >= 0.999f) {
                mShowing = true;
                if (e >= 0.999f) mFastOpen = false;
            } else {
                float delta = e - mLastExpansion;
                boolean opening = !mWasVisible || delta > PROGRESS_EPSILON;
                boolean closing = mWasVisible && delta < CLOSE_DELTA_EPSILON;
                if (Math.abs(velocityPxPerSec) > FAST_VELOCITY_THRESHOLD && opening) {
                    mFastOpen = true;
                } else if (closing) {
                    mFastOpen = false;
                }
                if (opening && e >= (mFastOpen ? NOTIF_FAST_SHOW_THRESHOLD : NOTIF_SLOW_SHOW_THRESHOLD)) {
                    mShowing = true;
                } else if (closing && e < NOTIF_HIDE_THRESHOLD) {
                    mShowing = false;
                }
            }
            mLastExpansion = e;
            mWasVisible = visible;
            return mShowing;
        }
    }
}
