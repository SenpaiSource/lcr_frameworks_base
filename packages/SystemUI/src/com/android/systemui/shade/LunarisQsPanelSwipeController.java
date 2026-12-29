/*
 * Copyright (C) 2024-2026 Lunaris AOSP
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

package com.android.systemui.shade;

import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;

import com.android.systemui.qs.LunarisQsMotion;
import com.android.systemui.util.InteractionBoost;

final class LunarisQsPanelSwipeController {
    private static final int DRAG_BOOST_DURATION_MS = 300;
    private static final long SETTLE_SAFETY_TIMEOUT_NS = 950_000_000L;
    private static final int WAVE_SLOTS = LunarisQsMotion.WAVE_SLOTS;

    interface Callback {
        boolean canStart(MotionEvent event);
        boolean canSwipeHorizontally(float dx);
        boolean isShowingQs();
        int width();
        int height();
        void onStarted(float progress);
        void onProgress(float progress);
        void onFinished(boolean showQs);
    }

    private final Callback mCallback;
    private final int mTouchSlop;
    private final float mMinFlingDisplacement;
    private final float mMinFlingVelocity;
    private final float mCommitMinDisplacement;
    private final int mMaxFlingVelocity;
    private final Choreographer mChoreographer = Choreographer.getInstance();
    private final LunarisQsMotion.SpringState[] mSprings =
            new LunarisQsMotion.SpringState[WAVE_SLOTS];
    private final float[] mRowOffsetsPx = new float[WAVE_SLOTS];

    private VelocityTracker mVelocityTracker;
    private boolean mFrameScheduled;
    private boolean mSettling;
    private long mLastFrameNanos;
    private long mSettleStartNanos;
    private boolean mCandidate;
    private boolean mDragging;
    private boolean mActive;
    private boolean mConsumeUntilUp;
    private boolean mDraggedPastTouchSlop;
    private boolean mStartedMidFlight;
    private boolean mOriginalQs;
    private boolean mSettlingToQs;
    private long mDownTime = -1;
    private float mDownX;
    private float mDownY;
    private float mTouchDownX;
    private float mStartProgress;
    private float mProgress;
    private float mLogicalOffsetPx;
    private float mRubberbandPx;
    private float mTargetOffsetPx;
    private float mLastReportedProgress = -1f;
    private float mLastReportedRubberband;
    private int mTriggerSlot;
    private int mWidth;
    private int mHeight;

    private final Choreographer.FrameCallback mFrameCallback =
            new Choreographer.FrameCallback() {
                @Override
                public void doFrame(long frameTimeNanos) {
                    mFrameScheduled = false;
                    if (!mActive) {
                        return;
                    }
                    long dtNanos = mLastFrameNanos > 0L
                            ? Math.max(1L, frameTimeNanos - mLastFrameNanos)
                            : 8_333_333L;
                    mLastFrameNanos = frameTimeNanos;
                    boolean settled = stepSprings(dtNanos);
                    if (mSettling) {
                        boolean timedOut = (frameTimeNanos - mSettleStartNanos)
                                >= SETTLE_SAFETY_TIMEOUT_NS;
                        if (settled || timedOut) {
                            finish(mSettlingToQs);
                            return;
                        }
                        scheduleFrame();
                    } else if (!settled) {
                        scheduleFrame();
                    }
                }
            };

    LunarisQsPanelSwipeController(
            ViewConfiguration configuration, float density, Callback callback) {
        mCallback = callback;
        mTouchSlop = Math.max(1, Math.round(configuration.getScaledTouchSlop() * 1.6f));
        mMinFlingDisplacement = LunarisQsMotion.MIN_FLING_DISPLACEMENT_DP * density;
        mMinFlingVelocity = LunarisQsMotion.MIN_FLING_VELOCITY_DP_PER_SEC * density;
        mCommitMinDisplacement = LunarisQsMotion.COMMIT_MIN_DISPLACEMENT_DP * density;
        mMaxFlingVelocity = configuration.getScaledMaximumFlingVelocity();
        for (int i = 0; i < WAVE_SLOTS; i++) {
            mSprings[i] = new LunarisQsMotion.SpringState();
        }
    }

    boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (mDownTime == event.getDownTime()) return mDragging;
                mDownTime = event.getDownTime();
                mConsumeUntilUp = false;
                mDraggedPastTouchSlop = false;
                mCandidate = mCallback.canStart(event) && mCallback.width() > 0;
                if (!mCandidate) {
                    resetTouch();
                    return false;
                }
                boolean catchingAnimation = mActive;
                stopFrameLoop();
                mSettling = false;
                mStartedMidFlight = catchingAnimation;
                if (catchingAnimation) {
                    InteractionBoost.request(DRAG_BOOST_DURATION_MS);
                }
                if (!mActive) {
                    mOriginalQs = mCallback.isShowingQs();
                    mSettlingToQs = mOriginalQs;
                    mProgress = mOriginalQs ? 1f : 0f;
                    mRubberbandPx = 0f;
                    mLastReportedProgress = -1f;
                    mLastReportedRubberband = 0f;
                }
                mWidth = mCallback.width();
                mHeight = Math.max(1, mCallback.height());
                mLogicalOffsetPx = -mProgress * mWidth;
                mTargetOffsetPx = mLogicalOffsetPx + mRubberbandPx;
                mDownX = event.getRawX();
                mDownY = event.getRawY();
                mTouchDownX = mDownX;
                mStartProgress = mProgress;
                updateTriggerSlot(event.getRawY());
                recycleVelocityTracker();
                mVelocityTracker = VelocityTracker.obtain();
                mVelocityTracker.addMovement(event);
                mDragging = catchingAnimation;
                if (catchingAnimation) {
                    retargetDragSprings();
                    scheduleFrame();
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (mDragging || mConsumeUntilUp) return true;
                if (!mCandidate) return false;
                float dx = event.getRawX() - mDownX;
                float dy = event.getRawY() - mDownY;
                mVelocityTracker.addMovement(event);
                if (Math.abs(dy) >= mTouchSlop && Math.abs(dy) >= Math.abs(dx)) {
                    resetTouch();
                    return false;
                }
                if (Math.abs(dx) >= mTouchSlop && Math.abs(dx) > Math.abs(dy)) {
                    if (mOriginalQs && !mCallback.canSwipeHorizontally(dx)) {
                        resetTouch();
                        return false;
                    }
                    mDownX += Math.copySign(mTouchSlop, dx);
                    mActive = true;
                    mDragging = true;
                    mSettling = false;
                    updateTriggerSlot(event.getRawY());
                    initSpringsAtRest(mLogicalOffsetPx + mRubberbandPx);
                    retargetDragSprings();
                    InteractionBoost.request(DRAG_BOOST_DURATION_MS);
                    mCallback.onStarted(mProgress);
                    if (mActive) {
                        updateDragTarget(event);
                        scheduleFrame();
                    }
                }
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (mDragging) {
                    mConsumeUntilUp = true;
                    settle(mOriginalQs, 0f);
                } else {
                    resetTouch();
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!mDragging) resetTouch();
                break;
        }
        return mDragging || mConsumeUntilUp;
    }

    boolean onTouchEvent(MotionEvent event) {
        if (mConsumeUntilUp) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                mConsumeUntilUp = false;
            }
            return true;
        }
        boolean wasDragging = mDragging;
        if (!wasDragging && !onInterceptTouchEvent(event)) return false;
        if (wasDragging && mVelocityTracker != null) mVelocityTracker.addMovement(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                updateDragTarget(event);
                scheduleFrame();
                break;
            case MotionEvent.ACTION_UP:
                updateDragTarget(event);
                if (!mActive) return true;
                mVelocityTracker.computeCurrentVelocity(1000, mMaxFlingVelocity);
                float velocityPx = mVelocityTracker.getXVelocity();
                float totalDx = event.getRawX() - mTouchDownX;
                boolean showQs;
                if (!mDraggedPastTouchSlop) {
                    showQs = mSettlingToQs;
                } else if (Math.abs(velocityPx) >= mMinFlingVelocity
                        && Math.abs(totalDx) >= mMinFlingDisplacement) {
                    showQs = velocityPx < 0f;
                } else if (Math.abs(totalDx) >= mCommitMinDisplacement) {
                    showQs = totalDx < 0f;
                } else if (mStartedMidFlight) {
                    showQs = mProgress >= 0.5f;
                } else {
                    showQs = mOriginalQs;
                }
                settle(showQs, mDraggedPastTouchSlop ? velocityPx : 0f);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                mConsumeUntilUp = true;
                settle(mOriginalQs, 0f);
                break;
            case MotionEvent.ACTION_CANCEL:
                settle(mOriginalQs, 0f);
                break;
        }
        return true;
    }

    void cancel() {
        stopFrameLoop();
        mSettling = false;
        resetTouch();
        mConsumeUntilUp = false;
        LunarisQsMotion.clearPanelSwipeWave();
        if (mActive) {
            mActive = false;
            mRubberbandPx = 0f;
            mCallback.onFinished(mOriginalQs);
        }
    }

    private void updateTriggerSlot(float rawY) {
        float yFrac = Math.max(0f, Math.min(1f, rawY / Math.max(1, mHeight)));
        mTriggerSlot = Math.round(yFrac * (WAVE_SLOTS - 1));
    }

    private void initSpringsAtRest(float value) {
        for (int i = 0; i < WAVE_SLOTS; i++) {
            mSprings[i].reset(
                    value, LunarisQsMotion.DRAG_BASE_RESPONSE, LunarisQsMotion.DRAG_BOUNCE);
            mRowOffsetsPx[i] = 0f;
        }
    }

    private int maxTriggerDistance() {
        return Math.max(mTriggerSlot, WAVE_SLOTS - 1 - mTriggerSlot);
    }

    private void retargetDragSprings() {
        int maxDist = maxTriggerDistance();
        float step = LunarisQsMotion.effectiveStep(
                LunarisQsMotion.DRAG_BASE_RESPONSE,
                LunarisQsMotion.DRAG_RESPONSE_STEP,
                LunarisQsMotion.MAX_DRAG_RESPONSE,
                maxDist);
        for (int i = 0; i < WAVE_SLOTS; i++) {
            int dist = Math.abs(i - mTriggerSlot);
            float response = LunarisQsMotion.DRAG_BASE_RESPONSE + dist * step;
            mSprings[i].retarget(response, LunarisQsMotion.DRAG_BOUNCE, 0L);
        }
    }

    private void retargetReleaseSprings(float velocityPx) {
        boolean landscape = mWidth > mHeight;
        float baseResponse = landscape
                ? LunarisQsMotion.RELEASE_RESPONSE_LANDSCAPE
                : LunarisQsMotion.RELEASE_RESPONSE_PORTRAIT;
        float maxResponse = baseResponse + LunarisQsMotion.RELEASE_MAX_RESPONSE_DELTA;
        float vNorm = Math.min(
                1f, Math.abs(velocityPx) / LunarisQsMotion.MAX_RELEASE_VELOCITY_PX_PER_SEC);
        float adjustedBase = Math.max(
                0.01f, baseResponse - LunarisQsMotion.RELEASE_RESPONSE_VELOCITY_DELTA * vNorm);
        float adjustedBounce =
                LunarisQsMotion.RELEASE_BOUNCE
                        + LunarisQsMotion.RELEASE_BOUNCE_VELOCITY_DELTA * vNorm;
        int maxDist = maxTriggerDistance();
        float step = LunarisQsMotion.effectiveStep(
                baseResponse,
                LunarisQsMotion.RELEASE_RESPONSE_STEP,
                maxResponse,
                maxDist);
        for (int i = 0; i < WAVE_SLOTS; i++) {
            int dist = Math.abs(i - mTriggerSlot);
            float response = adjustedBase + dist * step;
            mSprings[i].retarget(
                    response, adjustedBounce, LunarisQsMotion.RELEASE_BLEND_DURATION_NS);
        }
    }

    private void updateDragTarget(MotionEvent event) {
        if (mWidth <= 0) return;
        float dx = event.getRawX() - mDownX;
        mDraggedPastTouchSlop |= Math.abs(event.getRawX() - mTouchDownX) >= mTouchSlop;
        float rawOffset = -mStartProgress * mWidth + dx;
        float clampedOffset = Math.max(-mWidth, Math.min(0f, rawOffset));
        float overPx = rawOffset - clampedOffset;
        mRubberbandPx = LunarisQsMotion.rubberbandOffset(overPx, mWidth);
        mLogicalOffsetPx = clampedOffset;
        mTargetOffsetPx = clampedOffset + mRubberbandPx;
        mProgress = Math.max(0f, Math.min(1f, -clampedOffset / mWidth));
        if (!mFrameScheduled) {
            mLastFrameNanos = 0L;
        }
        if (Math.abs(overPx) > 0f) {
            // Keep row offsets aligned when dragging into the rubberband edge.
            for (int i = 0; i < WAVE_SLOTS; i++) {
                if ((rawOffset > 0f && mSprings[i].position < 0.0)
                        || (rawOffset < -mWidth && mSprings[i].position > -mWidth)) {
                    mSprings[i].position = mTargetOffsetPx;
                }
            }
        }
        reportWave();
    }

    private void settle(boolean showQs, float velocityPx) {
        resetTouch();
        mSettlingToQs = showQs;
        mSettling = true;
        mProgress = showQs ? 1f : 0f;
        mLogicalOffsetPx = -mProgress * mWidth;
        mRubberbandPx = 0f;
        mTargetOffsetPx = mLogicalOffsetPx;
        double clampedVel = Math.max(
                -LunarisQsMotion.MAX_RELEASE_VELOCITY_PX_PER_SEC,
                Math.min(LunarisQsMotion.MAX_RELEASE_VELOCITY_PX_PER_SEC, velocityPx));
        boolean allSettled = true;
        for (int i = 0; i < WAVE_SLOTS; i++) {
            // Preserve live spring velocity when catching/reversing; inject finger flick velocity
            // scaled softly so dragging and releasing never snap discontinuously.
            if (Math.abs(clampedVel) > 1.0 && Math.abs(mSprings[i].velocity) < Math.abs(clampedVel)) {
                mSprings[i].velocity = mSprings[i].velocity * 0.35 + clampedVel * 0.65;
            }
            if (Math.abs(mSprings[i].position - mTargetOffsetPx) >= 0.75
                    || Math.abs(mSprings[i].velocity) >= 12.0) {
                allSettled = false;
            }
        }
        if (allSettled) {
            finish(showQs);
            return;
        }
        retargetReleaseSprings(velocityPx);
        mSettleStartNanos = System.nanoTime();
        mLastFrameNanos = mSettleStartNanos;
        InteractionBoost.request(DRAG_BOOST_DURATION_MS);
        scheduleFrame();
    }

    private boolean stepSprings(long dtNanos) {
        boolean allSettled = true;
        for (int i = 0; i < WAVE_SLOTS; i++) {
            boolean done = mSprings[i].step(mTargetOffsetPx, dtNanos);
            if (!done) {
                allSettled = false;
            }
        }
        float triggerPos = mSprings[mTriggerSlot].position == mSprings[mTriggerSlot].position
                ? (float) mSprings[mTriggerSlot].position
                : mTargetOffsetPx;
        float clampedBase = Math.max(-mWidth, Math.min(0f, triggerPos));
        if (mSettling) {
            mRubberbandPx = triggerPos - clampedBase;
            mLogicalOffsetPx = clampedBase;
            mProgress = mWidth > 0 ? Math.max(0f, Math.min(1f, -clampedBase / mWidth)) : 0f;
        }
        float baseForRow = mLogicalOffsetPx + mRubberbandPx;
        for (int i = 0; i < WAVE_SLOTS; i++) {
            mRowOffsetsPx[i] = (float) mSprings[i].position - baseForRow;
        }
        reportWave();
        return allSettled;
    }

    private void reportWave() {
        LunarisQsMotion.updatePanelSwipeWave(mRowOffsetsPx, mRubberbandPx);
        boolean progressChanged = mLastReportedProgress != mProgress;
        boolean rubberChanged = Math.abs(mLastReportedRubberband - mRubberbandPx) > 0.05f;
        boolean waveMoving = LunarisQsMotion.getMaxAbsRowOffsetPx() > 0;
        if (progressChanged || rubberChanged || waveMoving || mSettling) {
            mLastReportedProgress = mProgress;
            mLastReportedRubberband = mRubberbandPx;
            mCallback.onProgress(mProgress);
        }
    }

    private void scheduleFrame() {
        if (!mFrameScheduled) {
            mFrameScheduled = true;
            mChoreographer.postFrameCallback(mFrameCallback);
        }
    }

    private void finish(boolean showQs) {
        stopFrameLoop();
        mSettling = false;
        mRubberbandPx = 0f;
        LunarisQsMotion.clearPanelSwipeWave();
        if (!mActive) return;
        mProgress = showQs ? 1f : 0f;
        mLogicalOffsetPx = -mProgress * mWidth;
        mTargetOffsetPx = mLogicalOffsetPx;
        mLastReportedProgress = mProgress;
        mLastReportedRubberband = 0f;
        mActive = false;
        mCallback.onFinished(showQs);
    }

    private void stopFrameLoop() {
        if (mFrameScheduled) {
            mChoreographer.removeFrameCallback(mFrameCallback);
            mFrameScheduled = false;
        }
    }

    private void resetTouch() {
        mCandidate = false;
        mDragging = false;
        recycleVelocityTracker();
    }

    private void recycleVelocityTracker() {
        if (mVelocityTracker != null) {
            mVelocityTracker.recycle();
            mVelocityTracker = null;
        }
    }
}
