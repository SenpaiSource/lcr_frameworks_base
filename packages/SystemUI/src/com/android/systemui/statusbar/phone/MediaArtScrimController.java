/*
 * Copyright (C) 2024-2025 Lunaris AOSP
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
package com.android.systemui.statusbar.phone;

import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.TransitionDrawable;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Log;

import com.android.systemui.media.MediaSessionManager;
import com.android.systemui.scrim.ScrimView;
import com.android.systemui.util.ScrimUtils;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class MediaArtScrimController implements MediaSessionManager.MediaDataListener,
        ScrimUtils.ScrimEventListener {
    
    private static final String TAG = "MediaArtScrimController";
    private static final int BLUR_RADIUS_PX = 14;
    private static final float MIN_QS_EXPANSION_FOR_MEDIA_ART = 0.15f;
    private static final float MIN_QS_EXPANSION_FOR_REMOVAL = 0.05f;
    private static final int MAX_BITMAP_SIZE = 160;
    private static final int DEFAULT_DIM_AMOUNT = 10;
    
    private static final long ARTWORK_UPDATE_DEBOUNCE_MS = 200L;
    
    private static final int CROSSFADE_DURATION_MS = 300;
    private static final boolean ENABLE_CROSSFADE = true;
    
    private final Context mContext;
    private final ContentResolver mContentResolver;
    private final Handler mHandler;
    private final ExecutorService mBgExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger mApplyGeneration = new AtomicInteger();
    private final MediaSessionManager mMediaSessionManager;
    
    private ScrimView mNotificationsScrim;
    private ScrimView mScrimBehind;
    
    private boolean mMediaArtScrimEnabled = false;
    private int mMediaArtDimAmount = DEFAULT_DIM_AMOUNT;
    private Drawable mCurrentMediaArtwork;
    private boolean mHasActiveMedia = false;
    private boolean mListening = false;
    private boolean mIsApplied = false;
    private volatile boolean mDestroyed = false;
    
    private boolean mHasSavedOriginalState = false;
    private Drawable mOriginalScrimBackground = null;
    private int mOriginalTint = Color.TRANSPARENT;
    private boolean mKeyguardShowing = false;
    private boolean mBouncerShowing = false;
    private boolean mKeyguardGoingAway = false;
    private float mQsExpansion = 0f;
    private float mLastAppliedExpansion = 0f;
    private Bitmap mCurrentBitmap = null;
    private boolean mBrightnessMirrorShowing = false;
    
    private Runnable mPendingStateUpdate = null;
    private static final long STATE_UPDATE_DELAY_MS = 30;
    
    private Runnable mPendingArtworkUpdate = null;
    private Drawable mPendingArtwork = null;
    
    private Drawable mLastAppliedArtwork = null;

    private final ContentObserver mSettingsObserver = new ContentObserver(
            new Handler(Looper.getMainLooper())) {
        @Override
        public void onChange(boolean selfChange) {
            updateSettings();
        }
    };
    
    public MediaArtScrimController(Context context) {
        mContext = context;
        mContentResolver = context.getContentResolver();
        mHandler = new Handler(Looper.getMainLooper());
        
        mMediaSessionManager = MediaSessionManager.Companion.get();
        
        mContentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.QS_MEDIA_ART_SCRIM_ENABLED),
                false,
                mSettingsObserver,
                UserHandle.USER_ALL
        );
        
        mContentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.QS_MEDIA_ART_DIM_AMOUNT),
                false,
                mSettingsObserver,
                UserHandle.USER_ALL
        );
        
        updateSettings();
    }
    
    public void attachViews(ScrimView notificationsScrim, ScrimView scrimBehind) {
        mNotificationsScrim = notificationsScrim;
        mScrimBehind = scrimBehind;
        saveOriginalScrimState();
    }
    
    private void saveOriginalScrimState() {
        if (mNotificationsScrim != null && !mHasSavedOriginalState) {
            mOriginalTint = mNotificationsScrim.getTint();
            mOriginalScrimBackground = mNotificationsScrim.getBackground();
            mHasSavedOriginalState = true;
        }
    }
    
    private void updateSettings() {
        boolean enabled = Settings.System.getIntForUser(
                mContentResolver,
                Settings.System.QS_MEDIA_ART_SCRIM_ENABLED,
                0,
                UserHandle.USER_CURRENT
        ) == 1;
        
        int dimAmount = Settings.System.getIntForUser(
                mContentResolver,
                Settings.System.QS_MEDIA_ART_DIM_AMOUNT,
                DEFAULT_DIM_AMOUNT,
                UserHandle.USER_CURRENT
        );
        
        boolean enabledChanged = mMediaArtScrimEnabled != enabled;
        boolean dimChanged = mMediaArtDimAmount != dimAmount;
        
        mMediaArtScrimEnabled = enabled;
        mMediaArtDimAmount = dimAmount;
        
        if (enabledChanged) {
            if (enabled && !mListening) {
                mMediaSessionManager.addListener(this);
                ScrimUtils.get().addListener(this);
                mListening = true;
            } else if (!enabled && mListening) {
                mMediaSessionManager.removeListener(this);
                ScrimUtils.get().removeListener(this);
                mListening = false;
                restoreRegularScrim();
            }
            
            scheduleStateUpdate();
        } else if (dimChanged && mIsApplied) {
            mIsApplied = false;
            scheduleStateUpdate();
        }
    }
    
    private boolean shouldShowMediaArt() {
        if (!mMediaArtScrimEnabled) return false;
        if (mCurrentMediaArtwork == null || !mHasActiveMedia) return false;
        if (mKeyguardShowing) return false;
        if (mBouncerShowing) return false;
        if (mKeyguardGoingAway) return false;
        if (mBrightnessMirrorShowing) return true;
        if (mQsExpansion < MIN_QS_EXPANSION_FOR_MEDIA_ART) return false;
        return true;
    }
    
    private boolean canShowMediaArt() {
        return mMediaArtScrimEnabled 
            && mCurrentMediaArtwork != null 
            && mHasActiveMedia
            && !mKeyguardShowing
            && !mBouncerShowing
            && !mKeyguardGoingAway;
    }
    
    @Override
    public void onAlbumArtChanged(Drawable drawable) {
        if (mPendingArtworkUpdate != null) {
            mHandler.removeCallbacks(mPendingArtworkUpdate);
            mPendingArtworkUpdate = null;
        }
        
        mPendingArtwork = drawable;
        
        if (isSameArtwork(mPendingArtwork, mCurrentMediaArtwork)) {
            return;
        }
        
        mPendingArtworkUpdate = () -> {
            mCurrentMediaArtwork = mPendingArtwork;
            mPendingArtworkUpdate = null;
            
            if (mMediaArtScrimEnabled) {
                if (mIsApplied) {
                    if (mPendingStateUpdate != null) {
                        mHandler.removeCallbacks(mPendingStateUpdate);
                    }
                    
                    mPendingStateUpdate = () -> {
                        mPendingStateUpdate = null;
                        mIsApplied = false;
                        updateScrimState();
                    };
                    
                    mHandler.postDelayed(mPendingStateUpdate, 150);
                } else {
                    scheduleStateUpdate();
                }
            }
        };
        
        mHandler.postDelayed(mPendingArtworkUpdate, ARTWORK_UPDATE_DEBOUNCE_MS);
    }
    
    private boolean isSameArtwork(Drawable drawable1, Drawable drawable2) {
        if (drawable1 == drawable2) return true;
        if (drawable1 == null || drawable2 == null) return false;
        
        if (drawable1.getIntrinsicWidth() != drawable2.getIntrinsicWidth() ||
            drawable1.getIntrinsicHeight() != drawable2.getIntrinsicHeight()) {
            return false;
        }
        
        if (drawable1 instanceof BitmapDrawable && drawable2 instanceof BitmapDrawable) {
            Bitmap bitmap1 = ((BitmapDrawable) drawable1).getBitmap();
            Bitmap bitmap2 = ((BitmapDrawable) drawable2).getBitmap();
            return bitmap1 != null && bitmap1.sameAs(bitmap2);
        }
        
        return false;
    }
    
    @Override
    public void onPlaybackStateChanged(int state) {
        boolean wasActive = mHasActiveMedia;
        mHasActiveMedia = (state == PlaybackState.STATE_PLAYING);
        
        if (!mHasActiveMedia) {
            mApplyGeneration.incrementAndGet();
            mCurrentMediaArtwork = null;
            mLastAppliedArtwork = null;
            if (mIsApplied) {
                mHandler.post(() -> {
                    restoreRegularScrimImmediate();
                });
            } else {
                cleanupBitmap();
            }
            
            if (mPendingArtworkUpdate != null) {
                mHandler.removeCallbacks(mPendingArtworkUpdate);
                mPendingArtworkUpdate = null;
            }
        }
        
        if (mMediaArtScrimEnabled && wasActive != mHasActiveMedia) {
            scheduleStateUpdate();
        }
    }
    
    @Override
    public void onMediaColorsChanged(int color) {
    }
    
    @Override
    public void onMetadataChanged(String track, String artist) {
    }
    
    public void setBrightnessMirrorShowing(boolean showing) {
        Log.d(TAG, "setBrightnessMirrorShowing: " + showing + ", mIsApplied: " + mIsApplied);
        
        boolean wasShowing = mBrightnessMirrorShowing;
        mBrightnessMirrorShowing = showing;
        
        if (showing && mIsApplied) {
            if (mNotificationsScrim != null) {
                mNotificationsScrim.setAlpha(0f);
            }
        } else if (!showing && wasShowing && mIsApplied) {
            if (mNotificationsScrim != null) {
                mNotificationsScrim.setViewAlpha(mQsExpansion);
                mNotificationsScrim.setAlpha(mQsExpansion);
            }
        } else if (!showing && !mIsApplied && canShowMediaArt()) {
            scheduleStateUpdate();
        }
    }
    
    public void onPanelExpansionChanged(float expansion) {
        if (!mMediaArtScrimEnabled || mNotificationsScrim == null) {
            return;
        }
        
        float oldExpansion = mQsExpansion;
        mQsExpansion = expansion;
        
        if (mBrightnessMirrorShowing) {
            return;
        }
        
        if (!canShowMediaArt() && mIsApplied) {
            restoreRegularScrimImmediate();
            return;
        }
        
        boolean wasAboveThreshold = oldExpansion >= MIN_QS_EXPANSION_FOR_MEDIA_ART;
        boolean isAboveThreshold = expansion >= MIN_QS_EXPANSION_FOR_MEDIA_ART;
        
        if (expansion < MIN_QS_EXPANSION_FOR_REMOVAL && mIsApplied) {
            restoreRegularScrimImmediate();
            return;
        }
        
        if (wasAboveThreshold != isAboveThreshold) {
            if (mPendingStateUpdate != null) {
                mHandler.removeCallbacks(mPendingStateUpdate);
                mPendingStateUpdate = null;
            }
            updateScrimState();
        } else if (mIsApplied && shouldShowMediaArt()) {
            mNotificationsScrim.setAlpha(expansion);
            mLastAppliedExpansion = expansion;
        } else if (mIsApplied && !shouldShowMediaArt()) {
            restoreRegularScrimImmediate();
        }
    }

    private void scheduleStateUpdate() {
        if (mPendingStateUpdate != null) {
            mHandler.removeCallbacks(mPendingStateUpdate);
        }
        
        mPendingStateUpdate = () -> {
            mPendingStateUpdate = null;
            updateScrimState();
        };
        
        mHandler.postDelayed(mPendingStateUpdate, STATE_UPDATE_DELAY_MS);
    }
    
    private void updateScrimState() {
        if (mNotificationsScrim == null) {
            return;
        }
        
        if (shouldShowMediaArt()) {
            applyMediaArt();
        } else {
            restoreRegularScrimImmediate();
        }
    }
    
    private void applyMediaArt() {
        if (mDestroyed || !shouldShowMediaArt()) {
            if (mIsApplied) {
                restoreRegularScrimImmediate();
            }
            return;
        }

        if (!mHasSavedOriginalState) {
            saveOriginalScrimState();
        }

        final int generation = mApplyGeneration.incrementAndGet();
        final Drawable artwork = mCurrentMediaArtwork;
        final int dimAmount = mMediaArtDimAmount;
        final Bitmap sourceBitmap;
        final Bitmap nonBitmapCopy;
        if (artwork instanceof BitmapDrawable) {
            Bitmap bmp = ((BitmapDrawable) artwork).getBitmap();
            if (bmp == null || bmp.isRecycled()) {
                Log.e(TAG, "Failed to create bitmap from artwork");
                return;
            }
            sourceBitmap = bmp;
            nonBitmapCopy = null;
        } else {
            sourceBitmap = null;
            nonBitmapCopy = drawableToMutableBitmap(artwork);
            if (nonBitmapCopy == null) {
                Log.e(TAG, "Failed to create bitmap from artwork");
                return;
            }
        }

        mBgExecutor.execute(() -> {
            if (mDestroyed || generation != mApplyGeneration.get()) {
                recycleBitmapSafely(nonBitmapCopy);
                return;
            }

            Bitmap workBitmap = (nonBitmapCopy != null)
                    ? nonBitmapCopy
                    : scaleBitmapSafely(sourceBitmap);
            if (workBitmap == null) {
                Log.e(TAG, "Failed to scale artwork bitmap");
                return;
            }

            Bitmap processed = applyDimToBitmap(workBitmap, dimAmount);
            if (processed != workBitmap) {
                recycleBitmapSafely(workBitmap);
            }
            boxBlurInPlace(processed, BLUR_RADIUS_PX);

            if (mDestroyed || generation != mApplyGeneration.get()) {
                recycleBitmapSafely(processed);
                return;
            }

            mHandler.post(() -> {
                if (mDestroyed || generation != mApplyGeneration.get()
                        || mNotificationsScrim == null || !shouldShowMediaArt()) {
                    recycleBitmapSafely(processed);
                    return;
                }

                final boolean isReapplying = mIsApplied;
                final Bitmap oldBitmapToRecycle = mCurrentBitmap;
                mCurrentBitmap = processed;
                BitmapDrawable newDrawable = new BitmapDrawable(
                        mContext.getResources(), mCurrentBitmap);

                if (ENABLE_CROSSFADE && isReapplying
                        && mLastAppliedArtwork != null
                        && mNotificationsScrim.getBackground() != null
                        && !mBrightnessMirrorShowing) {
                    applyCrossfadeTransition(newDrawable);
                    if (oldBitmapToRecycle != null) {
                        mHandler.postDelayed(() -> recycleBitmapSafely(oldBitmapToRecycle),
                                CROSSFADE_DURATION_MS + 50);
                    }
                } else {
                    mNotificationsScrim.setBackground(newDrawable);
                    recycleBitmapSafely(oldBitmapToRecycle);
                }

                mLastAppliedArtwork = artwork;
                mNotificationsScrim.setMediaArtApplied(true);
                mNotificationsScrim.setTint(Color.TRANSPARENT);
                mNotificationsScrim.setViewAlpha(mQsExpansion);

                mIsApplied = true;
                mLastAppliedExpansion = mQsExpansion;

                Log.d(TAG, "Applied pre-blurred media art with dim amount: "
                        + dimAmount + (isReapplying && ENABLE_CROSSFADE ? " (with crossfade)" : ""));
            });
        });
    }
    
    private void applyCrossfadeTransition(Drawable newDrawable) {
        try {
            Drawable currentBackground = mNotificationsScrim.getBackground();
            
            if (currentBackground != null && currentBackground instanceof BitmapDrawable) {
                BitmapDrawable oldDrawable = (BitmapDrawable) currentBackground;
                Bitmap oldBitmap = oldDrawable.getBitmap();
                
                if (oldBitmap != null && !oldBitmap.isRecycled()) {
                    Drawable[] layers = new Drawable[] {
                        new BitmapDrawable(mContext.getResources(), oldBitmap),
                        newDrawable
                    };
                    
                    TransitionDrawable transition = new TransitionDrawable(layers);
                    transition.setCrossFadeEnabled(true);
                    
                    mNotificationsScrim.setBackground(transition);
                    
                    transition.startTransition(CROSSFADE_DURATION_MS);
                    
                    Log.d(TAG, "Started crossfade transition (" + CROSSFADE_DURATION_MS + "ms)");
                    return;
                }
            }
            
            mNotificationsScrim.setBackground(newDrawable);
        } catch (Exception e) {
            Log.e(TAG, "Error during crossfade transition, falling back to direct set", e);
            try {
                mNotificationsScrim.setBackground(newDrawable);
            } catch (Exception ex) {
                Log.e(TAG, "Critical error setting background", ex);
            }
        }
    }
    
    private Bitmap applyDimToBitmap(Bitmap source, int dimAmount) {
        if (source == null || dimAmount <= 0) {
            return source;
        }

        try {
            Bitmap target = source.isMutable()
                    ? source
                    : source.copy(Bitmap.Config.ARGB_8888, true);
            Canvas canvas = new Canvas(target);

            float dimFactor = dimAmount / 100f;
            int overlayAlpha = (int) (dimFactor * 200);

            canvas.drawColor(Color.argb(overlayAlpha, 0, 0, 0));

            Log.d(TAG, "Applied dim factor: " + dimFactor + " (alpha: " + overlayAlpha + ")");
            return target;
        } catch (Exception e) {
            Log.e(TAG, "Error applying dim to bitmap", e);
            return source;
        }
    }

    private Bitmap drawableToMutableBitmap(Drawable drawable) {
        if (drawable == null) return null;

        try {
            int width = drawable.getIntrinsicWidth();
            int height = drawable.getIntrinsicHeight();

            if (width <= 0 || height <= 0) {
                width = MAX_BITMAP_SIZE;
                height = MAX_BITMAP_SIZE;
            }

            if (width > MAX_BITMAP_SIZE || height > MAX_BITMAP_SIZE) {
                float scale = Math.min(
                    (float) MAX_BITMAP_SIZE / width,
                    (float) MAX_BITMAP_SIZE / height
                );
                width = Math.max(1, (int) (width * scale));
                height = Math.max(1, (int) (height * scale));
            }

            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            drawable.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
            drawable.draw(canvas);
            return bitmap;
        } catch (Exception e) {
            Log.e(TAG, "Error converting drawable to bitmap", e);
            return null;
        }
    }

    private Bitmap scaleBitmapSafely(Bitmap source) {
        if (source == null || source.isRecycled()) {
            return null;
        }

        int width = source.getWidth();
        int height = source.getHeight();

        if (width <= MAX_BITMAP_SIZE && height <= MAX_BITMAP_SIZE) {
            return source.copy(Bitmap.Config.ARGB_8888, true);
        }

        float scale = Math.min(
            (float) MAX_BITMAP_SIZE / width,
            (float) MAX_BITMAP_SIZE / height
        );

        int scaledWidth = Math.max(1, (int) (width * scale));
        int scaledHeight = Math.max(1, (int) (height * scale));

        try {
            Bitmap scaled = Bitmap.createScaledBitmap(
                source, scaledWidth, scaledHeight, true);

            if (scaled == source) {
                return source.copy(Bitmap.Config.ARGB_8888, true);
            }
            if (!scaled.isMutable() || scaled.getConfig() != Bitmap.Config.ARGB_8888) {
                Bitmap mutable = scaled.copy(Bitmap.Config.ARGB_8888, true);
                recycleBitmapSafely(scaled);
                scaled = mutable;
            }

            Log.d(TAG, "Scaled bitmap from " + width + "x" + height
                + " to " + scaledWidth + "x" + scaledHeight);
            return scaled;
        } catch (OutOfMemoryError e) {
            Log.e(TAG, "Out of memory scaling bitmap", e);
            try {
                int smallWidth = Math.max(1, Math.min(width / 2, MAX_BITMAP_SIZE));
                int smallHeight = Math.max(1, Math.min(height / 2, MAX_BITMAP_SIZE));
                Bitmap scaled = Bitmap.createScaledBitmap(source, smallWidth, smallHeight, true);
                if (scaled == source) {
                    return source.copy(Bitmap.Config.ARGB_8888, true);
                }
                if (!scaled.isMutable() || scaled.getConfig() != Bitmap.Config.ARGB_8888) {
                    Bitmap mutable = scaled.copy(Bitmap.Config.ARGB_8888, true);
                    recycleBitmapSafely(scaled);
                    scaled = mutable;
                }
                return scaled;
            } catch (Exception ex) {
                Log.e(TAG, "Failed to create fallback bitmap", ex);
                return null;
            }
        } catch (Exception e) {
            Log.e(TAG, "Error scaling bitmap", e);
            return null;
        }
    }

    private static void boxBlurInPlace(Bitmap bitmap, int radius) {
        if (bitmap == null || bitmap.isRecycled() || !bitmap.isMutable() || radius < 1) {
            return;
        }
        final int w = bitmap.getWidth();
        final int h = bitmap.getHeight();
        if (w < 2 || h < 2) {
            return;
        }
        final int[] src = new int[w * h];
        final int[] tmp = new int[w * h];
        bitmap.getPixels(src, 0, w, 0, 0, w, h);
        final int div = radius * 2 + 1;
        for (int pass = 0; pass < 3; pass++) {
            for (int y = 0; y < h; y++) {
                int rowOffset = y * w;
                int aSum = 0, rSum = 0, gSum = 0, bSum = 0;
                for (int i = -radius; i <= radius; i++) {
                    int px = src[rowOffset + Math.max(0, Math.min(w - 1, i))];
                    aSum += (px >>> 24) & 0xFF;
                    rSum += (px >>> 16) & 0xFF;
                    gSum += (px >>> 8) & 0xFF;
                    bSum += px & 0xFF;
                }
                for (int x = 0; x < w; x++) {
                    tmp[rowOffset + x] = ((aSum / div) << 24)
                            | ((rSum / div) << 16)
                            | ((gSum / div) << 8)
                            | (bSum / div);
                    int pOut = src[rowOffset + Math.max(0, Math.min(w - 1, x - radius))];
                    int pIn = src[rowOffset + Math.max(0, Math.min(w - 1, x + radius + 1))];
                    aSum += ((pIn >>> 24) & 0xFF) - ((pOut >>> 24) & 0xFF);
                    rSum += ((pIn >>> 16) & 0xFF) - ((pOut >>> 16) & 0xFF);
                    gSum += ((pIn >>> 8) & 0xFF) - ((pOut >>> 8) & 0xFF);
                    bSum += (pIn & 0xFF) - (pOut & 0xFF);
                }
            }
            for (int x = 0; x < w; x++) {
                int aSum = 0, rSum = 0, gSum = 0, bSum = 0;
                for (int i = -radius; i <= radius; i++) {
                    int py = Math.max(0, Math.min(h - 1, i));
                    int px = tmp[py * w + x];
                    aSum += (px >>> 24) & 0xFF;
                    rSum += (px >>> 16) & 0xFF;
                    gSum += (px >>> 8) & 0xFF;
                    bSum += px & 0xFF;
                }
                for (int y = 0; y < h; y++) {
                    src[y * w + x] = ((aSum / div) << 24)
                            | ((rSum / div) << 16)
                            | ((gSum / div) << 8)
                            | (bSum / div);
                    int outY = Math.max(0, Math.min(h - 1, y - radius));
                    int inY = Math.max(0, Math.min(h - 1, y + radius + 1));
                    int pOut = tmp[outY * w + x];
                    int pIn = tmp[inY * w + x];
                    aSum += ((pIn >>> 24) & 0xFF) - ((pOut >>> 24) & 0xFF);
                    rSum += ((pIn >>> 16) & 0xFF) - ((pOut >>> 16) & 0xFF);
                    gSum += ((pIn >>> 8) & 0xFF) - ((pOut >>> 8) & 0xFF);
                    bSum += (pIn & 0xFF) - (pOut & 0xFF);
                }
            }
        }
        bitmap.setPixels(src, 0, w, 0, 0, w, h);
    }

    private void recycleBitmapSafely(Bitmap bitmap) {
        if (bitmap == null || bitmap.isRecycled()) {
            return;
        }
        try {
            bitmap.recycle();
        } catch (Exception e) {
            Log.e(TAG, "Error recycling old artwork bitmap", e);
        }
    }
    
    private void restoreRegularScrimImmediate() {
        mApplyGeneration.incrementAndGet();

        if (mNotificationsScrim == null || !mIsApplied) {
            return;
        }
        
        if (mBrightnessMirrorShowing) {
            return;
        }
        
        if (mPendingStateUpdate != null) {
            mHandler.removeCallbacks(mPendingStateUpdate);
            mPendingStateUpdate = null;
        }
        
        if (mHasSavedOriginalState) {
            mNotificationsScrim.setBackground(mOriginalScrimBackground);
            mNotificationsScrim.setTint(mOriginalTint);
        } else {
            mNotificationsScrim.setBackground(null);
        }
        mNotificationsScrim.setMediaArtApplied(false);
        
        mIsApplied = false;
        mLastAppliedExpansion = 0f;
        mLastAppliedArtwork = null;
        
        cleanupBitmap();
        
        mHasSavedOriginalState = false;
        mOriginalTint = Color.TRANSPARENT;
        mOriginalScrimBackground = null;
        
        Log.d(TAG, "Restored regular scrim immediately");
    }
    
    private void restoreRegularScrim() {
        restoreRegularScrimImmediate();
    }

    private void cleanupBitmap() {
        if (mCurrentBitmap != null) {
            final int width = mCurrentBitmap.getWidth();
            final int height = mCurrentBitmap.getHeight();
            final boolean wasRecycled = mCurrentBitmap.isRecycled();
            if (!wasRecycled) {
                try {
                    mCurrentBitmap.recycle();
                    Log.d(TAG, "Recycled bitmap: " + width + "x" + height 
                        + " (~" + (width * height * 4 / 1024) + "KB)");
                } catch (Exception e) {
                    Log.e(TAG, "Error recycling bitmap", e);
                }
            } else {
                Log.w(TAG, "Attempted to recycle already recycled bitmap");
            }
            mCurrentBitmap = null;
        }
    }
    
    @Override
    public void onKeyguardShowingChanged(boolean showing) {
        mKeyguardShowing = showing;
        if (showing) {
            mHandler.post(this::restoreRegularScrimImmediate);
        } else {
            scheduleStateUpdate();
        }
    }
    
    @Override
    public void onPrimaryBouncerShowingChanged(boolean showing) {
        mBouncerShowing = showing;
        if (showing) {
            mHandler.post(this::restoreRegularScrimImmediate);
        } else {
            scheduleStateUpdate();
        }
    }
    
    @Override
    public void onKeyguardGoingAwayChanged(boolean goingAway) {
        mKeyguardGoingAway = goingAway;
        if (goingAway) {
            mHandler.post(this::restoreRegularScrimImmediate);
        } else {
            scheduleStateUpdate();
        }
    }
    
    @Override
    public void onKeyguardFadingAwayChanged(boolean fadingAway) {
        if (fadingAway) {
            mHandler.post(this::restoreRegularScrimImmediate);
        }
    }
    
    @Override
    public void onDozingChanged(boolean dozing) {
    }
    
    @Override
    public void setPulsing(boolean pulsing) {
    }
    
    @Override
    public void onExpandedFractionChanged(float expandedFraction) {
    }
    
    @Override
    public void onBarStateChanged(int state) {
    }
    
    @Override
    public void onQsVisibilityChanged(boolean visible) {
        if (!visible) {
            mHandler.post(this::restoreRegularScrimImmediate);
        }
    }
    
    @Override
    public void onScreenTurnedOff() {
        mHandler.post(this::restoreRegularScrimImmediate);
    }
    
    @Override
    public void onStartedWakingUp() {
        scheduleStateUpdate();
    }
    
    public boolean isEnabled() {
        return mMediaArtScrimEnabled;
    }
    
    public boolean isMediaArtApplied() {
        return mIsApplied;
    }
    
    public int getDimAmount() {
        return mMediaArtDimAmount;
    }
    
    public boolean shouldSkipNotificationsScrimUpdate() {
        return mIsApplied;
    }
    
    public void destroy() {
        mDestroyed = true;
        mApplyGeneration.incrementAndGet();
        if (mPendingStateUpdate != null) {
            mHandler.removeCallbacks(mPendingStateUpdate);
            mPendingStateUpdate = null;
        }
        
        if (mPendingArtworkUpdate != null) {
            mHandler.removeCallbacks(mPendingArtworkUpdate);
            mPendingArtworkUpdate = null;
        }
        
        mContentResolver.unregisterContentObserver(mSettingsObserver);
        if (mListening) {
            mMediaSessionManager.removeListener(this);
            ScrimUtils.get().removeListener(this);
            mListening = false;
        }
        restoreRegularScrim();
        cleanupBitmap();
        mBgExecutor.shutdown();
        mCurrentMediaArtwork = null;
        mLastAppliedArtwork = null;
        mPendingArtwork = null;
        mOriginalScrimBackground = null;
        mHasSavedOriginalState = false;
    }
}
