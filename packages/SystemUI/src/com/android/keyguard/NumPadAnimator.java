/*
 * Copyright (C) 2021 The Android Open Source Project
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
package com.android.keyguard;

import static android.security.Flags.lockscreenTimeoutDeactivatePinPad;

import static com.android.keyguard.NumPadAnimatableKt.DISABLED_BACKGROUND_ALPHA;
import static com.android.keyguard.NumPadAnimatableKt.DISABLED_FOREGROUND_ALPHA;
import static com.android.systemui.bouncer.shared.constants.KeyguardBouncerConstants.ColorId.NUM_PAD_BACKGROUND;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.annotation.Nullable;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Looper;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.StyleRes;

import com.android.app.animation.Interpolators;
import com.android.internal.graphics.ColorUtils;
import com.android.systemui.Flags;
import com.android.systemui.bouncer.shared.constants.PinBouncerConstants.Color;
import com.android.systemui.bouncer.ui.BouncerColors;

/**
 * Provides background color and radius animations for key pad buttons.
 */
class NumPadAnimator {
    private static final long PRESS_COLOR_DURATION_MS = 160L;
    private static final long MIN_PRESS_COLOR_DURATION_MS = 40L;
    private static final long RELEASE_COLOR_HOLD_MS = 0L;
    private static final long RELEASE_COLOR_DURATION_MS = 240L;

    private final ArgbEvaluator mArgbEvaluator = new ArgbEvaluator();
    private ValueAnimator mPressAnimator;
    private float mPressProgress;
    private ValueAnimator mEnableAnimator;
    private ValueAnimator mDisableAnimator;
    private GradientDrawable mBackground;
    private Drawable mImageButton;
    private TextView mDigitTextView;
    private NumPadAnimatable mAnimatable;
    private int mNormalBackgroundColor;
    private int mPressedBackgroundColor;
    private int mTextColorPrimary;
    private int mTextColorPressed;
    private int mStyle;
    private float mStartRadius;
    private float mEndRadius;
    private int mHeight;
    private int mWidth;
    private final HardwareLayerResetListener mHardwareLayerResetListener =
            new HardwareLayerResetListener();
    private boolean mIsExpanded;

    NumPadAnimator(Context context, final Drawable drawable,
            @StyleRes int style, Drawable buttonImage, NumPadAnimatable animatable) {
        this(context, drawable, style, null, buttonImage, animatable);
    }

    NumPadAnimator(
            Context context,
            final Drawable drawable,
            @StyleRes int style,
            @Nullable TextView digitTextView,
            @Nullable Drawable buttonImage,
            NumPadAnimatable animatable
    ) {
        mStyle = style;
        mBackground = (GradientDrawable) drawable;
        mDigitTextView = digitTextView;
        mImageButton = buttonImage;
        mAnimatable = animatable;

        reloadColors(context);
    }

    public void expand() {
        mIsExpanded = true;
        animatePressProgressTo(1f, PRESS_COLOR_DURATION_MS, 0L, Interpolators.FAST_OUT_SLOW_IN);
    }

    public void contract() {
        if (!mIsExpanded) {
            return;
        }
        mIsExpanded = false;
        long delay = mPressProgress > 0.9f ? RELEASE_COLOR_HOLD_MS : 0L;
        animatePressProgressTo(0f, RELEASE_COLOR_DURATION_MS, delay,
                Interpolators.STANDARD_DECELERATE);
    }

    public void reset() {
        cancelAnimators();
        mPressProgress = 0f;
        applyPressProgress(0f);
    }

    private void animatePressProgressTo(
            float target,
            long fullDurationMs,
            long startDelayMs,
            android.animation.TimeInterpolator interpolator) {
        if (mPressAnimator != null) {
            mPressAnimator.cancel();
        }
        float start = mPressProgress;
        float delta = Math.abs(target - start);
        if (delta < 0.001f || !ValueAnimator.areAnimatorsEnabled()) {
            mPressProgress = target;
            applyPressProgress(target);
            return;
        }
        long duration = Math.max(MIN_PRESS_COLOR_DURATION_MS, Math.round(fullDurationMs * delta));
        mPressAnimator.setFloatValues(start, target);
        mPressAnimator.setDuration(duration);
        mPressAnimator.setStartDelay(startDelayMs);
        mPressAnimator.setInterpolator(interpolator);
        mPressAnimator.start();
    }

    private void applyPressProgress(float progress) {
        int bgColor = (int) mArgbEvaluator.evaluate(
                progress, mNormalBackgroundColor, mPressedBackgroundColor);
        int textColor = (int) mArgbEvaluator.evaluate(
                progress, mTextColorPrimary, mTextColorPressed);
        mBackground.setColor(bgColor);
        if (mDigitTextView != null) {
            mDigitTextView.setTextColor(textColor);
        }
        if (mImageButton != null) {
            mImageButton.setTint(textColor);
        }
    }

    private void cancelAnimators() {
        mIsExpanded = false;
        if (mPressAnimator != null && Looper.myLooper() != null && mPressAnimator.isRunning()) {
            mPressAnimator.cancel();
        }
    }

    int getNormalBackgroundColor() {
        return mNormalBackgroundColor;
    }

    int getPressedBackgroundColor() {
        return mPressedBackgroundColor;
    }

    int getTextColorPrimary() {
        return mTextColorPrimary;
    }

    public void setProgress(float progress, boolean isEnabled) {
        mBackground.setCornerRadius(mEndRadius + (mStartRadius - mEndRadius) * progress);
        int height = (int) (mHeight * 0.7f + mHeight * 0.3 * progress);
        int difference = mHeight - height;

        int left = 0;
        int top = difference / 2;
        int right = mWidth;
        int bottom = mHeight - difference / 2;
        mBackground.setBounds(left, top, right, bottom);

        if (lockscreenTimeoutDeactivatePinPad()) {
            float fgAlpha = progress * (isEnabled ? 1f : DISABLED_FOREGROUND_ALPHA);
            float bgAlpha = progress * (isEnabled ? 1f : DISABLED_BACKGROUND_ALPHA);
            mAnimatable.setAlpha(fgAlpha, bgAlpha);
        }
    }

    public void enable() {
        mEnableAnimator.cancel();
        mDisableAnimator.cancel();

        mHardwareLayerResetListener.onBeforeAnimation();
        mEnableAnimator.start();
    }

    public void disable() {
        mEnableAnimator.cancel();
        mDisableAnimator.cancel();

        mHardwareLayerResetListener.onBeforeAnimation();
        mDisableAnimator.start();
    }

    void onLayout(int width, int height) {
        boolean shouldUpdateHeight = height != mHeight;
        mWidth = width;
        mHeight = height;
        mStartRadius = height / 2f;
        mEndRadius = height / 4f;
        if (shouldUpdateHeight) {
            mBackground.setCornerRadius(mStartRadius);
        }
    }

    /**
     * Reload colors from resources.
     **/
    void reloadColors(Context context) {
        cancelAnimators();
        boolean isNumPadKey = mImageButton == null;

        if (!Flags.bouncerUiRevamp2()) {
            int[] customAttrs = {android.R.attr.colorControlNormal};
            ContextThemeWrapper ctw = new ContextThemeWrapper(context, mStyle);
            @SuppressLint("ResourceType") TypedArray a = ctw.obtainStyledAttributes(customAttrs);

            mNormalBackgroundColor = a.getColor(0, context.getColor(NUM_PAD_BACKGROUND));

            a.recycle();
        } else {
            mNormalBackgroundColor = isNumPadKey ? BouncerColors.pinDigitBg(context)
                            : BouncerColors.pinActionBg(context);
        }

        int rawPressed = context.getColor(Color.bgPressed);
        mTextColorPrimary = context.getColor(isNumPadKey ? Color.digit : Color.action);
        int normalAlpha = android.graphics.Color.alpha(mNormalBackgroundColor);
        if (normalAlpha < 230) {
            int blended = ColorUtils.blendARGB(mNormalBackgroundColor, rawPressed, 0.34f);
            int pressedAlpha = Math.min(255, Math.max(normalAlpha + 48, 124));
            mPressedBackgroundColor = ColorUtils.setAlphaComponent(blended, pressedAlpha);
            mTextColorPressed = mTextColorPrimary;
        } else {
            mPressedBackgroundColor = rawPressed;
            mTextColorPressed = context.getColor(Color.digitPressed);
        }

        mPressProgress = 0f;
        mBackground.setColor(mNormalBackgroundColor);
        createAnimators();
    }

    private void createAnimators() {
        mPressAnimator = new ValueAnimator();
        mPressAnimator.addUpdateListener(animator -> {
            mPressProgress = (float) animator.getAnimatedValue();
            applyPressProgress(mPressProgress);
        });

        mEnableAnimator = ValueAnimator.ofFloat(0f, 1f);
        mEnableAnimator.setInterpolator(Interpolators.STANDARD_DECELERATE);
        if (lockscreenTimeoutDeactivatePinPad()) {
            mEnableAnimator.addUpdateListener(this::setEnabledAlpha);
            mEnableAnimator.addListener(mHardwareLayerResetListener);
        }

        mDisableAnimator = ValueAnimator.ofFloat(1f, 0f);
        mDisableAnimator.setInterpolator(Interpolators.STANDARD_ACCELERATE);
        if (lockscreenTimeoutDeactivatePinPad()) {
            mDisableAnimator.addUpdateListener(this::setEnabledAlpha);
            mDisableAnimator.addListener(mHardwareLayerResetListener);
        }
    }

    private void setEnabledAlpha(ValueAnimator animator) {
        float progress = (float) animator.getAnimatedValue();
        float fgAlpha = progress + DISABLED_FOREGROUND_ALPHA * (1 - progress);
        float bgAlpha = progress + DISABLED_BACKGROUND_ALPHA * (1 - progress);
        mAnimatable.setAlpha(fgAlpha, bgAlpha);
    }

    /**
     * Handles setting the hardware layer type when animating the digit text view. This improves
     * efficiency of alpha animation.
     */
    private final class HardwareLayerResetListener extends AnimatorListenerAdapter {
        void onBeforeAnimation() {
            if (mDigitTextView != null
                    && mDigitTextView.getLayerType() != View.LAYER_TYPE_HARDWARE) {
                mDigitTextView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            }
        }

        @Override
        public void onAnimationEnd(Animator animation) {
            if (mDigitTextView != null && mDigitTextView.getLayerType() != View.LAYER_TYPE_NONE) {
                mDigitTextView.setLayerType(View.LAYER_TYPE_NONE, null);
            }
        }

        @Override
        public void onAnimationCancel(Animator animation) {
            if (mDigitTextView != null && mDigitTextView.getLayerType() != View.LAYER_TYPE_NONE) {
                mDigitTextView.setLayerType(View.LAYER_TYPE_NONE, null);
            }
        }
    }
}

