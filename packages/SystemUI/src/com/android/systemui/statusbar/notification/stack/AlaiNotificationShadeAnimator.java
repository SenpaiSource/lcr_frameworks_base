/*
 * Copyright (C) 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.notification.stack;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.ArrayMap;
import android.view.View;

import com.android.internal.dynamicanimation.animation.FloatValueHolder;
import com.android.internal.dynamicanimation.animation.SpringAnimation;
import com.android.internal.dynamicanimation.animation.SpringForce;
import com.android.systemui.qs.AlaiQsMotion;
import com.android.systemui.statusbar.NotificationShelf;
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow;
import com.android.systemui.statusbar.notification.row.ExpandableView;
import com.android.systemui.util.InteractionBoost;

/**
 * Applies Alai spring opening/closing animations to {@link NotificationStackScrollLayout} children
 * when MIUI shade animation is disabled.
 */
final class AlaiNotificationShadeAnimator {
    private static final float MIN_SCALE_CLAMP = 0.65f;
    private static final float MAX_SCALE_CLAMP = 1.08f;
    private static final int BOOST_DURATION_MS = 650;
    private static final long BOOST_REFRESH_MS = 450L;

    private final NotificationStackScrollLayout mHost;
    private final ArrayMap<View, ItemMotion> mItems = new ArrayMap<>();
    private final AlaiQsMotion.NotificationAppearance mAppearance =
            new AlaiQsMotion.NotificationAppearance();
    private final RectF mViewport = new RectF();
    private final RectF mChildBounds = new RectF();

    private float mExpansion;
    private float mLastExpansionForVelocity;
    private long mLastUpdateUptimeMs;
    private float mEstimatedVelocityPxPerSec;
    private float mExternalVelocityPxPerSec;
    private float mQsExpansion;
    private boolean mSeparateMode;
    private boolean mSplitShade;
    private boolean mEnabled;
    private boolean mShowing;
    private boolean mSwiping;
    private boolean mLaunching;
    private boolean mFinishedForInteraction;
    private boolean mRunning;
    private boolean mInvalidatePending;
    private long mLastBoostUptimeMs;

    AlaiNotificationShadeAnimator(NotificationStackScrollLayout host) {
        mHost = host;
    }

    private void invalidateHost() {
        if (mHost.getVisibility() != View.VISIBLE) return;
        if (!mInvalidatePending) {
            mInvalidatePending = true;
            mHost.invalidate();
        }
    }

    void setExpansion(float expansion, boolean enabled, boolean separateMode) {
        float clamped = AlaiQsMotion.clamp(expansion);
        if (!enabled && !mEnabled) {
            mExpansion = clamped;
            mLastExpansionForVelocity = clamped;
            mSeparateMode = separateMode;
            return;
        }
        long nowMs = SystemClock.uptimeMillis();
        if (mLastUpdateUptimeMs > 0L && nowMs > mLastUpdateUptimeMs) {
            float dtSec = Math.max(0.004f, Math.min(0.1f, (nowMs - mLastUpdateUptimeMs) / 1000f));
            float delta = clamped - mLastExpansionForVelocity;
            if (Math.abs(delta) > 0.0001f) {
                float height = Math.max(
                        mHost.getHeight(),
                        mHost.getResources().getDisplayMetrics().heightPixels);
                float instantVel = Math.max(-20000f, Math.min(20000f, (delta / dtSec) * height));
                mEstimatedVelocityPxPerSec = mEstimatedVelocityPxPerSec * 0.4f + instantVel * 0.6f;
            }
        }
        mLastUpdateUptimeMs = nowMs;
        mLastExpansionForVelocity = clamped;

        if (mExpansion == clamped && mEnabled == enabled && mSeparateMode == separateMode
                && !mRunning && mExpansion <= 0f) {
            return;
        }
        mExpansion = clamped;
        mEnabled = enabled;
        mSeparateMode = separateMode;
        updateAppearance();
    }

    void setSwiping(boolean swiping) {
        if (mSwiping == swiping) return;
        mSwiping = swiping;
        updateAppearance();
    }

    void setLaunching(boolean launching) {
        if (mLaunching == launching) return;
        mLaunching = launching;
        if (launching) cancel();
    }

    void refreshVisibility() {
        updateAppearance();
    }

    private float effectiveVelocity() {
        return Math.abs(mExternalVelocityPxPerSec) >= Math.abs(mEstimatedVelocityPxPerSec)
                ? mExternalVelocityPxPerSec
                : mEstimatedVelocityPxPerSec;
    }

    boolean finishForInteraction() {
        if (!mShowing || !mRunning) return false;
        mFinishedForInteraction = true;
        float qsFade = computeQsFade();
        for (int i = 0; i < mItems.size(); i++) {
            View child = mItems.keyAt(i);
            ItemMotion item = mItems.valueAt(i);
            item.snap(1f, 1f, 0f);
            item.targetShowing = true;
            item.applyAlpha(child, qsFade);
        }
        mRunning = false;
        invalidateHost();
        return true;
    }

    private void resetAllAlpha() {
        for (int i = 0; i < mItems.size(); i++) {
            mItems.valueAt(i).applyAlpha(mItems.keyAt(i), 1f);
        }
    }

    private float computeQsFade() {
        if (mSeparateMode || mSplitShade || mQsExpansion <= 0f) return 1f;
        return 1f - AlaiQsMotion.smoothStep(mQsExpansion / AlaiQsMotion.QS_EXPAND_NOTIF_FADE_END);
    }

    private void updateAppearance() {
        boolean visible = mHost.getVisibility() == View.VISIBLE;
        boolean prevShowing = mShowing;
        boolean prevRunning = mRunning;
        boolean showing = mAppearance.update(
                mExpansion, mEnabled && visible, mSwiping, effectiveVelocity());
        if (!showing || mSwiping) {
            mFinishedForInteraction = false;
        }
        if (mExpansion <= 0.001f || !mEnabled) {
            mEstimatedVelocityPxPerSec = 0f;
        }
        mShowing = showing;
        boolean inactive = !mEnabled || mExpansion <= 0f || mSwiping || !visible;
        boolean updatedAny = false;
        float density = mHost.getResources().getDisplayMetrics().density;
        float velocity = effectiveVelocity();
        for (int i = 0; i < mItems.size(); i++) {
            View child = mItems.keyAt(i);
            ItemMotion item = mItems.valueAt(i);
            if (inactive || !showing) {
                if (item.update(visible && item.active, false, item.index, mSeparateMode,
                        velocity, density)) {
                    updatedAny = true;
                }
            }
            if (inactive || mFinishedForInteraction) {
                item.applyAlpha(child, inactive ? 1f : computeQsFade());
            }
        }
        if (inactive || mFinishedForInteraction) {
            mRunning = false;
        }
        if (prevShowing != mShowing || prevRunning != mRunning || updatedAny
                || (mEnabled && visible && mExpansion > 0f && !mSwiping
                        && !mFinishedForInteraction)) {
            invalidateHost();
        }
    }

    void prepareFrame(float left, float top, float right, float bottom,
            float expandingVelocity, float qsExpansion, boolean splitShade) {
        mInvalidatePending = false;
        mExternalVelocityPxPerSec = expandingVelocity;
        mQsExpansion = AlaiQsMotion.clamp(qsExpansion);
        mSplitShade = splitShade;

        if (!mEnabled || mExpansion <= 0f || mSwiping || mLaunching
                || mHost.getVisibility() != View.VISIBLE) {
            if (mRunning) mRunning = false;
            resetAllAlpha();
            return;
        }
        float qsFade = computeQsFade();
        if (mFinishedForInteraction) {
            if (mRunning) mRunning = false;
            for (int i = 0; i < mItems.size(); i++) {
                mItems.valueAt(i).applyAlpha(mItems.keyAt(i), qsFade);
            }
            return;
        }

        mViewport.set(left, top, right, bottom);
        float density = mHost.getResources().getDisplayMetrics().density;
        float velocity = effectiveVelocity();
        int visibleIndex = 0;
        for (int i = 0; i < mHost.getChildCount(); i++) {
            View child = mHost.getChildAt(i);
            if (!(child instanceof ExpandableView expandable)
                    || child instanceof NotificationShelf
                    || (child instanceof ExpandableNotificationRow row && row.isPinned())) {
                remove(child);
                continue;
            }
            float childLeft = child.getX() + child.getPivotX() * (1f - child.getScaleX());
            float childTop = child.getY() + child.getPivotY() * (1f - child.getScaleY());
            mChildBounds.set(
                    childLeft,
                    childTop,
                    childLeft + child.getWidth() * child.getScaleX(),
                    childTop + expandable.getActualHeight() * child.getScaleY());
            ItemMotion item = mItems.get(child);
            boolean active = child.getVisibility() == View.VISIBLE
                    && !expandable.getViewState().hidden
                    && expandable.getViewState().getAlpha() > 0f
                    && mChildBounds.width() > 0f && mChildBounds.height() > 0f
                    && (RectF.intersects(mChildBounds, mViewport)
                            || (!mShowing && item != null && item.active));
            int itemIndex = active ? visibleIndex++ : (item != null ? item.index : 0);
            if (item == null) {
                if (!active) continue;
                float initAlpha = mExpansion >= 1f ? 1f : 0f;
                float initScale = mExpansion >= 1f ? 1f
                        : (mSeparateMode
                                ? AlaiQsMotion.separateNotifHideScale(itemIndex)
                                : AlaiQsMotion.TOGETHER_NOTIF_HIDE_SCALE);
                float initOffset = mExpansion >= 1f ? 0f
                        : (mSeparateMode
                                ? AlaiQsMotion.separateNotifHideOffsetPx(itemIndex, density)
                                : 0f);
                item = new ItemMotion(initAlpha, initScale, initOffset);
                mItems.put(child, item);
            }
            item.bounds.set(mChildBounds);
            item.index = itemIndex;
            item.update(active, true, itemIndex, mSeparateMode, velocity, density);
            float baseAlpha = (!item.active || item.isSettledAtShow())
                    ? 1f : AlaiQsMotion.clamp(item.alpha.value.getValue());
            item.applyAlpha(child, baseAlpha * qsFade);
        }
        mRunning = false;
        for (int i = 0; i < mItems.size(); i++) {
            if (mItems.valueAt(i).isRunning()) {
                mRunning = true;
                break;
            }
        }
        if (mRunning) {
            requestBoostIfNeeded();
        }
    }

    private void requestBoostIfNeeded() {
        long now = SystemClock.uptimeMillis();
        if (now - mLastBoostUptimeMs >= BOOST_REFRESH_MS) {
            mLastBoostUptimeMs = now;
            InteractionBoost.request(BOOST_DURATION_MS);
        }
    }

    boolean isSeparateMode() {
        return mSeparateMode;
    }

    boolean isRunning() {
        return mRunning;
    }

    boolean shouldDraw(View child) {
        if (!mEnabled || mExpansion <= 0f || mLaunching) return true;
        float qsFade = computeQsFade();
        if (qsFade <= 0.004f) {
            return (child instanceof NotificationShelf)
                    || (child instanceof ExpandableNotificationRow row && row.isPinned());
        }
        if (mSwiping || mFinishedForInteraction) return true;
        ItemMotion item = mItems.get(child);
        return item == null || ((!mRunning || item.active)
                && (!item.active || Math.round(255f * qsFade
                        * AlaiQsMotion.clamp(item.alpha.value.getValue())) > 0));
    }

    int prepareCanvas(Canvas canvas, View child) {
        if (!mEnabled || mExpansion <= 0f || mSwiping || mLaunching
                || mFinishedForInteraction) return -1;
        ItemMotion item = mItems.get(child);
        if (item == null || !item.active || item.isSettledAtShow()) return -1;
        float centerX = item.bounds.centerX();
        float centerY = item.bounds.centerY();
        float scale = Math.max(MIN_SCALE_CLAMP,
                Math.min(MAX_SCALE_CLAMP, item.scale.value.getValue()));
        float offsetY = item.offsetY.value.getValue();
        int saveCount = canvas.save();
        if (offsetY != 0f) {
            canvas.translate(0f, offsetY);
        }
        canvas.scale(scale, scale, centerX, centerY);
        return saveCount;
    }

    void getTouchPosition(View child, float x, float y, float[] out) {
        out[0] = x;
        out[1] = y;
        if (!mEnabled || mExpansion <= 0f || mSwiping || mLaunching
                || mFinishedForInteraction) return;
        ItemMotion item = mItems.get(child);
        if (item == null || !item.active || item.isSettledAtShow()) return;
        float scale = Math.max(MIN_SCALE_CLAMP,
                Math.min(MAX_SCALE_CLAMP, item.scale.value.getValue()));
        float offsetY = item.offsetY.value.getValue();
        float centerX = item.bounds.centerX();
        float centerY = item.bounds.centerY();
        out[0] = centerX + (x - centerX) / scale;
        out[1] = centerY + (y - offsetY - centerY) / scale;
    }

    void remove(View child) {
        ItemMotion item = mItems.remove(child);
        if (item != null) {
            item.snap(1f, 1f, 0f);
            item.applyAlpha(child, 1f);
        }
    }

    void cancel() {
        for (int i = 0; i < mItems.size(); i++) {
            View child = mItems.keyAt(i);
            ItemMotion item = mItems.valueAt(i);
            item.snap(1f, 1f, 0f);
            item.applyAlpha(child, 1f);
        }
        mItems.clear();
        mRunning = false;
        invalidateHost();
    }

    private final class ItemMotion {
        final RectF bounds = new RectF();
        final Progress alpha;
        final Progress scale;
        final Progress offsetY;
        final Runnable delayedReveal = this::startMotion;
        boolean active;
        boolean delaying;
        int index;
        boolean separateMode;
        boolean targetShowing;
        boolean hasTarget;
        float pendingVelocity;
        float pendingDensity;
        float appliedAlpha = 1f;

        ItemMotion(float initAlpha, float initScale, float initOffsetY) {
            Runnable invalidate = AlaiNotificationShadeAnimator.this::invalidateHost;
            alpha = new Progress(invalidate, initAlpha, AlaiQsMotion.ALPHA_MIN_CHANGE);
            scale = new Progress(invalidate, initScale, AlaiQsMotion.VISIBILITY_THRESHOLD);
            offsetY = new Progress(invalidate, initOffsetY, 0.25f);
        }

        void applyAlpha(View child, float value) {
            if (appliedAlpha != value) {
                appliedAlpha = value;
                child.setTransitionAlpha(value);
            }
        }

        boolean update(boolean visible, boolean allowAnimate, int idx, boolean separate,
                float velocityPx, float density) {
            active = visible;
            index = idx;
            separateMode = separate;
            boolean nextShowing = mFinishedForInteraction || !mEnabled
                    || mExpansion <= 0f ? !mEnabled || mFinishedForInteraction
                    : (mSwiping || mExpansion >= 1f || mShowing);
            if (!allowAnimate || !mEnabled || mExpansion <= 0f || mSwiping || !active
                    || mFinishedForInteraction || !ValueAnimator.areAnimatorsEnabled()) {
                float targetAlpha = nextShowing ? 1f : 0f;
                float targetScale = nextShowing ? 1f
                        : (separate ? AlaiQsMotion.separateNotifHideScale(idx)
                                : AlaiQsMotion.TOGETHER_NOTIF_HIDE_SCALE);
                float targetOffset = nextShowing ? 0f
                        : (separate ? AlaiQsMotion.separateNotifHideOffsetPx(idx, density) : 0f);
                boolean changed = !hasTarget || targetShowing != nextShowing
                        || alpha.value.getValue() != targetAlpha
                        || scale.value.getValue() != targetScale
                        || offsetY.value.getValue() != targetOffset;
                snap(targetAlpha, targetScale, targetOffset);
                targetShowing = nextShowing;
                hasTarget = true;
                return changed;
            }
            if (hasTarget && targetShowing == nextShowing) return false;
            boolean wasRunning = isSpringRunning();
            mHost.removeCallbacks(delayedReveal);
            delaying = false;
            hasTarget = true;
            targetShowing = nextShowing;
            pendingVelocity = velocityPx;
            pendingDensity = density;

            long delayMs = (separate && nextShowing && !wasRunning)
                    ? AlaiQsMotion.separateNotifShowDelayMs(idx) : 0L;
            if (delayMs > 0L) {
                delaying = true;
                mHost.postDelayed(delayedReveal, delayMs);
            } else {
                startMotion();
            }
            return true;
        }

        private void startMotion() {
            delaying = false;
            boolean nextShowing = targetShowing;
            float velocityPx = pendingVelocity;
            float density = pendingDensity > 0f
                    ? pendingDensity : mHost.getResources().getDisplayMetrics().density;
            float targetScale = nextShowing ? 1f
                    : (separateMode ? AlaiQsMotion.separateNotifHideScale(index)
                            : AlaiQsMotion.TOGETHER_NOTIF_HIDE_SCALE);
            float targetOffset = nextShowing ? 0f
                    : (separateMode ? AlaiQsMotion.separateNotifHideOffsetPx(index, density) : 0f);
            float velFactor = AlaiQsMotion.mapVelocityToSpringS(velocityPx);
            if (separateMode) {
                float scaleVel = nextShowing ? 0.55f * velFactor : 0f;
                float offsetVel = nextShowing ? 120f * density * velFactor : 0f;
                alpha.animate(
                        nextShowing ? 1f : 0f,
                        AlaiQsMotion.separateNotifAlphaSpring(nextShowing, velocityPx),
                        0f);
                scale.animate(
                        targetScale,
                        AlaiQsMotion.separateNotifScaleSpring(index, nextShowing, velocityPx),
                        scaleVel);
                offsetY.animate(
                        targetOffset,
                        AlaiQsMotion.separateNotifSpacingSpring(index, nextShowing, velocityPx),
                        offsetVel);
            } else {
                AlaiQsMotion.SpringParameters params =
                        AlaiQsMotion.togetherNotifSpring(nextShowing, index, velocityPx);
                scale.animate(targetScale, params, nextShowing ? 0.35f * velFactor : 0f);
                offsetY.snap(0f);
                alpha.animate(nextShowing ? 1f : 0f, params, 0f);
            }
        }

        void snap(float targetAlpha, float targetScale, float targetOffsetY) {
            mHost.removeCallbacks(delayedReveal);
            delaying = false;
            alpha.snap(targetAlpha);
            scale.snap(targetScale);
            offsetY.snap(targetOffsetY);
        }

        boolean isSpringRunning() {
            return alpha.animation.isRunning()
                    || scale.animation.isRunning()
                    || offsetY.animation.isRunning();
        }

        boolean isSettledAtShow() {
            return hasTarget && targetShowing && !delaying && !isSpringRunning()
                    && Math.abs(alpha.value.getValue() - 1f) < 0.005f
                    && Math.abs(scale.value.getValue() - 1f) < 0.005f
                    && Math.abs(offsetY.value.getValue()) < 0.75f;
        }

        boolean isRunning() {
            return active && (delaying || isSpringRunning()
                    || (hasTarget && targetShowing && !isSettledAtShow()));
        }
    }

    private static final class Progress {
        final FloatValueHolder value;
        final SpringAnimation animation;

        Progress(Runnable invalidate, float initial, float minChange) {
            value = new FloatValueHolder(initial);
            animation = new SpringAnimation(value);
            animation.setSpring(new SpringForce(initial));
            animation.setMinimumVisibleChange(minChange);
            animation.addUpdateListener((spring, current, velocity) -> invalidate.run());
        }

        void animate(
                float target, AlaiQsMotion.SpringParameters parameters, float startVelocity) {
            if (!animation.isRunning() && value.getValue() == target) return;
            animation.getSpring()
                    .setDampingRatio(parameters.dampingRatio)
                    .setStiffness(parameters.stiffness);
            if (!animation.isRunning() && startVelocity != 0f) {
                animation.setStartVelocity(startVelocity);
            }
            animation.animateToFinalPosition(target);
        }

        void snap(float target) {
            if (!animation.isRunning() && value.getValue() == target) return;
            animation.cancel();
            value.setValue(target);
            animation.setStartValue(target);
            animation.setStartVelocity(0f);
            animation.getSpring().setFinalPosition(target);
        }
    }
}
