package com.oplus.vfxsdk.charge.charging;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.SurfaceTexture;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.TextureView;

import com.oplus.vfxsdk.charge.BaseEngine;
import com.oplus.vfxsdk.charge.Debugger;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

public class VFXChargingTextureView extends TextureView
        implements TextureView.SurfaceTextureListener {
    private static final String TAG = "VFXChargingTextureView";

    public enum ChargineType {
        HIGH,
        MEDIUM,
        LOW
    }

    private final VFXChargingEngine mInstance = new VFXChargingEngine();
    private final BlockingQueue<Runnable> mQueue = new ArrayBlockingQueue<>(10);
    private final Thread mResourceLoadThread;
    private volatile boolean mIsResourceLoaded = false;
    private volatile boolean mIsSurfaceDestroyed = false;
    private Surface mSurface = null;
    private int mWidth = 0;
    private int mHeight = 0;

    public VFXChargingTextureView(Context context) {
        this(context, null);
    }

    public VFXChargingTextureView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public VFXChargingTextureView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setSurfaceTextureListener(this);
        setOpaque(false);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        mInstance.init();
        mInstance.setDensity(dm.density);
        mResourceLoadThread = new Thread(this::loadResources, "VFXChargeResLoader");
        mResourceLoadThread.start();
    }

    private void loadResources() {
        try {
            AssetManager assets = getContext().getAssets();
            try (InputStream ringStream = assets.open("ring_4_in_1.png");
                 InputStream glowStream = assets.open("glow.png");
                 InputStream flashStream = assets.open("flash.png")) {
                Bitmap ring = BitmapFactory.decodeStream(ringStream);
                Bitmap glow = BitmapFactory.decodeStream(glowStream);
                Bitmap flash = BitmapFactory.decodeStream(flashStream);
                if (!mIsSurfaceDestroyed) {
                    mInstance.setBitmap(ring, BaseEngine.TextureID.TEXTURE3);
                    mInstance.setBitmap(glow, BaseEngine.TextureID.TEXTURE5);
                    mInstance.setBitmap(flash, BaseEngine.TextureID.TEXTURE9);
                }
                if (ring != null) ring.recycle();
                if (glow != null) glow.recycle();
                if (flash != null) flash.recycle();
            }
            mIsResourceLoaded = true;
            Debugger.i(TAG, "resources loaded");
            Runnable pending;
            while ((pending = mQueue.poll()) != null) {
                post(pending);
            }
        } catch (IOException e) {
            Debugger.i(TAG, "load resources failed: " + e.getMessage());
        }
    }

    private void setSurfaceAsync() {
        if (mIsSurfaceDestroyed || mSurface == null) {
            return;
        }
        if (!mResourceLoadThread.isAlive()) {
            mInstance.setSurface(mSurface);
            return;
        }
        if (!mIsResourceLoaded) {
            mQueue.offer(() -> {
                if (!mIsSurfaceDestroyed && mSurface != null) {
                    mInstance.setSurface(mSurface);
                }
            });
            return;
        }
        try {
            mResourceLoadThread.join();
            if (!mIsSurfaceDestroyed && mSurface != null) {
                mInstance.setSurface(mSurface);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        mIsSurfaceDestroyed = false;
        mSurface = new Surface(surface);
        mWidth = width;
        mHeight = height;
        setSurfaceAsync();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
        if (mWidth == width && mHeight == height) {
            return;
        }
        mWidth = width;
        mHeight = height;
        if (mSurface != null) {
            mSurface.release();
        }
        mSurface = new Surface(surface);
        setSurfaceAsync();
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        mIsSurfaceDestroyed = true;
        mQueue.clear();
        mInstance.destroySurface();
        mInstance.release();
        mInstance.exit();
        if (mSurface != null) {
            mSurface.release();
            mSurface = null;
        }
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture surface) {}

    public void setChargineType(ChargineType type) {
        switch (type) {
            case HIGH:
                mInstance.setParticles(256, 30, 0.003f, 15.0f);
                mInstance.setParticlesCircle(0.0f, 0.4f);
                mInstance.setParticlesMoveType(0);
                mInstance.setParticlesRing(93.0f, 135.0f);
                mInstance.setRingAndParticlesCDDisplacement(2, 12, 0.08f, 0.08f);
                mInstance.setRingGlowWeight(1.0f);
                mInstance.setParticlesLuminance(1.11f);
                mInstance.setParticlesDistortion(1.8f);
                mInstance.setRingGlowTime(6.0f, 5.0f, 3.0f, 0.6f);
                mInstance.setRingRotateSpeed(0.5f, 0.3f);
                mInstance.setBlurWeight(0.01f, 1.0f);
                mInstance.setRingRadius(190);
                mInstance.setFlashSize(60);
                mInstance.setRingStartOffset(0.98f);
                mInstance.setFlashDuration(1.28f);
                mInstance.setAnimationDuration(20.0f, 1.0f, 0.5f, 0.0f);
                break;
            case MEDIUM:
                mInstance.setParticles(120, 30, 0.002f, 15.0f);
                mInstance.setParticlesCircle(0.0f, 0.36f);
                mInstance.setParticlesMoveType(0);
                mInstance.setParticlesLuminance(1.0f);
                mInstance.setParticlesRing(93.0f, 135.0f);
                mInstance.setRingAndParticlesCDDisplacement(0, 4, 0.03f, 0.03f);
                mInstance.setRingGlowWeight(1.0f);
                mInstance.setParticlesDistortion(1.5f);
                mInstance.setRingGlowTime(6.0f, 3.0f, 3.0f, 0.6f);
                mInstance.setRingRotateSpeed(0.45f, 0.3f);
                mInstance.setBlurWeight(0.01f, 1.0f);
                mInstance.setFlashSize(60);
                mInstance.setRingStartOffset(0.98f);
                mInstance.setFlashDuration(1.28f);
                mInstance.setAnimationDuration(20.0f, 1.0f, 0.5f, 0.0f);
                mInstance.setRingRadius(190);
                break;
            case LOW:
                mInstance.setParticles(196, 20, 6.0E-4f, 6.0f);
                mInstance.setParticlesCircle(0.1f, 0.15f);
                mInstance.setParticlesMoveType(1);
                mInstance.setParticlesRing(93.0f, 135.0f);
                mInstance.setRingAndParticlesCDDisplacement(0, 1, 0.03f, 0.03f);
                mInstance.setRingGlowWeight(1.0f);
                mInstance.setParticlesDistortion(1.1f);
                mInstance.setRingGlowTime(6.0f, 3.0f, 3.0f, 0.3f);
                mInstance.setBlurWeight(0.02f, 1.0f);
                mInstance.setRingRotateSpeed(0.35f, 0.3f);
                mInstance.setRingRadius(190);
                mInstance.setParticlesLuminance(1.0f);
                mInstance.setFlashSize(60);
                mInstance.setRingStartOffset(0.98f);
                mInstance.setFlashDuration(1.28f);
                mInstance.setAnimationDuration(20.0f, 1.0f, 0.5f, 0.0f);
                break;
        }
        mInstance.setRingLineWeight(1.0f);
        mInstance.setRingRingWeight(1.0f);
        mInstance.setRingFadeInCurve(0.35f, 0.75f, 0.0f, 1.0f);
        mInstance.setRingFadeOutCurve(0.36f, 0.36f, 0.59f, 0.59f);
    }

    public void setChargingEngineControl(IChargingEngineControl control) {
        mInstance.setChargingEngineControl(control);
    }

    public void setCenter(float x, float y) {
        mInstance.setCenter(x, y);
    }

    public void setDensityScale(float scale) {
        mInstance.setDensityScale(scale);
    }

    public void setFlashEnabled(boolean enabled) {
        mInstance.setFlashEnabled(enabled);
    }

    public void setRingStartOffset(float offset) {
        mInstance.setRingStartOffset(offset);
    }

    public void start() {
        mInstance.start();
    }

    public void stop() {
        mInstance.stop();
    }
}
