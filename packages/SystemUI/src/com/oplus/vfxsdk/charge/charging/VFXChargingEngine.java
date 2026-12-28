package com.oplus.vfxsdk.charge.charging;

import android.util.Log;

import com.oplus.vfxsdk.charge.BaseEngine;
import com.oplus.vfxsdk.charge.Debugger;
import com.oplus.vfxsdk.charge.IEngine;

public class VFXChargingEngine extends BaseEngine {
    static final String TAG = "VFXChargingEngine";
    static final String VERSION = "1.0.9";
    private IChargingEngineControl mChargingEngineControl = null;

    public static native long nativeInit(IEngine engine);

    public static native void nativeSetAnimationDuration(
            long handle, float total, float fadeIn, float fadeOut, float hold);

    public static native void nativeSetBlurWeight(long handle, float w1, float w2);

    public static native void nativeSetCenter(long handle, float x, float y);

    public static native void nativeSetDensityScale(long handle, float scale);

    public static native void nativeSetFlashDuration(long handle, float duration);

    public static native void nativeSetFlashEnabled(long handle, boolean enabled);

    public static native void nativeSetFlashSize(long handle, int size);

    public static native void nativeSetFrameInterval(long handle, int interval);

    public static native void nativeSetParticles(
            long handle, int count, int life, float speed, float size);

    public static native void nativeSetParticlesCircle(long handle, float min, float max);

    public static native void nativeSetParticlesDistortion(long handle, float distortion);

    public static native void nativeSetParticlesLuminance(long handle, float luminance);

    public static native void nativeSetParticlesMoveType(long handle, int moveType);

    public static native void nativeSetParticlesRing(long handle, float inner, float outer);

    public static native void nativeSetRingAndParticlesCDDisplacement(
            long handle, int min, int max, float cd1, float cd2);

    public static native void nativeSetRingFadeInCurve(
            long handle, float x1, float y1, float x2, float y2);

    public static native void nativeSetRingFadeOutCurve(
            long handle, float x1, float y1, float x2, float y2);

    public static native void nativeSetRingGlowTime(
            long handle, float t1, float t2, float t3, float t4);

    public static native void nativeSetRingGlowWeight(long handle, float weight);

    public static native void nativeSetRingLineWeight(long handle, float weight);

    public static native void nativeSetRingRadius(long handle, int radius);

    public static native void nativeSetRingRingWeight(long handle, float weight);

    public static native void nativeSetRingRotateSpeed(long handle, float s1, float s2);

    public static native void nativeSetRingStartOffset(long handle, float offset);

    public static native void nativeStart(long handle);

    public static native void nativeStop(long handle);

    // Called from native libnativeChargingRing.so
    private void onFlashAnimationFinishedCallBack() {
        IChargingEngineControl control = mChargingEngineControl;
        if (control != null) {
            control.onFlashAnimationFinishedCallBack();
        }
    }

    // Called from native libnativeChargingRing.so
    private void onRingAnimationStartedCallBack() {
        IChargingEngineControl control = mChargingEngineControl;
        if (control != null) {
            control.onRingAnimationStartedCallBack();
        }
    }

    public void init() {
        if (!isLibraryLoaded()) {
            return;
        }
        if (mHandle != 0) {
            Log.e("ChargingEffect_VFXChargingEngine", "A render thread already exists.");
            return;
        }
        mHandle = nativeInit(this);
        Debugger.i(TAG, VERSION);
    }

    public void release() {
        mChargingEngineControl = null;
    }

    public void setAnimationDuration(float total, float fadeIn, float fadeOut, float hold) {
        if (mHandle != 0) {
            nativeSetAnimationDuration(mHandle, total, fadeIn, fadeOut, hold);
        }
    }

    public void setBlurWeight(float w1, float w2) {
        if (mHandle != 0) {
            nativeSetBlurWeight(mHandle, w1, w2);
        }
    }

    public void setCenter(float x, float y) {
        if (mHandle != 0) {
            nativeSetCenter(mHandle, x, y);
        }
    }

    public void setChargingEngineControl(IChargingEngineControl control) {
        mChargingEngineControl = control;
    }

    public void setDensityScale(float scale) {
        if (mHandle != 0) {
            nativeSetDensityScale(mHandle, scale);
        }
    }

    public void setFlashDuration(float duration) {
        if (mHandle != 0) {
            nativeSetFlashDuration(mHandle, duration);
        }
    }

    public void setFlashEnabled(boolean enabled) {
        if (mHandle != 0) {
            nativeSetFlashEnabled(mHandle, enabled);
        }
    }

    public void setFlashSize(int size) {
        if (mHandle != 0) {
            nativeSetFlashSize(mHandle, size);
        }
    }

    public void setFrameInterval(int interval) {
        if (mHandle != 0) {
            nativeSetFrameInterval(mHandle, interval);
        }
    }

    public void setParticles(int count, int life, float speed, float size) {
        if (mHandle != 0) {
            nativeSetParticles(mHandle, count, life, speed, size);
        }
    }

    public void setParticlesCircle(float min, float max) {
        if (mHandle != 0) {
            nativeSetParticlesCircle(mHandle, min, max);
        }
    }

    public void setParticlesDistortion(float distortion) {
        if (mHandle != 0) {
            nativeSetParticlesDistortion(mHandle, distortion);
        }
    }

    public void setParticlesLuminance(float luminance) {
        if (mHandle != 0) {
            nativeSetParticlesLuminance(mHandle, luminance);
        }
    }

    public void setParticlesMoveType(int moveType) {
        if (mHandle != 0) {
            nativeSetParticlesMoveType(mHandle, moveType);
        }
    }

    public void setParticlesRing(float inner, float outer) {
        if (mHandle != 0) {
            nativeSetParticlesRing(mHandle, inner, outer);
        }
    }

    public void setRingAndParticlesCDDisplacement(int min, int max, float cd1, float cd2) {
        if (mHandle != 0) {
            nativeSetRingAndParticlesCDDisplacement(mHandle, min, max, cd1, cd2);
        }
    }

    public void setRingFadeInCurve(float x1, float y1, float x2, float y2) {
        if (mHandle != 0) {
            nativeSetRingFadeInCurve(mHandle, x1, y1, x2, y2);
        }
    }

    public void setRingFadeOutCurve(float x1, float y1, float x2, float y2) {
        if (mHandle != 0) {
            nativeSetRingFadeOutCurve(mHandle, x1, y1, x2, y2);
        }
    }

    public void setRingGlowTime(float t1, float t2, float t3, float t4) {
        if (mHandle != 0) {
            nativeSetRingGlowTime(mHandle, t1, t2, t3, t4);
        }
    }

    public void setRingGlowWeight(float weight) {
        if (mHandle != 0) {
            nativeSetRingGlowWeight(mHandle, weight);
        }
    }

    public void setRingLineWeight(float weight) {
        if (mHandle != 0) {
            nativeSetRingLineWeight(mHandle, weight);
        }
    }

    public void setRingRadius(int radius) {
        if (mHandle != 0) {
            nativeSetRingRadius(mHandle, radius);
        }
    }

    public void setRingRingWeight(float weight) {
        if (mHandle != 0) {
            nativeSetRingRingWeight(mHandle, weight);
        }
    }

    public void setRingRotateSpeed(float s1, float s2) {
        if (mHandle != 0) {
            nativeSetRingRotateSpeed(mHandle, s1, s2);
        }
    }

    public void setRingStartOffset(float offset) {
        if (mHandle != 0) {
            nativeSetRingStartOffset(mHandle, offset);
        }
    }

    public void start() {
        if (mHandle != 0) {
            nativeStart(mHandle);
        }
    }

    public void stop() {
        if (mHandle != 0) {
            nativeStop(mHandle);
        }
    }
}
