package com.oplus.vfxsdk.charge;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.view.Surface;

public abstract class BaseEngine implements IEngine {
    static final String TAG = "BaseEngine";
    protected long mHandle = 0;
    private static volatile boolean sLibraryLoaded;

    static {
        try {
            System.loadLibrary("nativeChargingRing");
            sLibraryLoaded = true;
        } catch (UnsatisfiedLinkError e) {
            Debugger.i(TAG, "Failed to load libnativeChargingRing: " + e.getMessage());
            sLibraryLoaded = false;
        }
    }

    public static boolean isLibraryLoaded() {
        return sLibraryLoaded;
    }

    public enum TextureID {
        BACKGROUND(0),
        FOREGROUND(1),
        TEXTURE3(2),
        TEXTURE4(3),
        TEXTURE5(4),
        TEXTURE6(5),
        TEXTURE7(6),
        TEXTURE8(7),
        TEXTURE9(8),
        TEXTURE10(9),
        TEXTURE11(10),
        TEXTURE12(11);

        public final int id;

        TextureID(int id) {
            this.id = id;
        }
    }

    public static native void nativeDestroySurface(long handle);

    public static native void nativeExit(long handle);

    public static native void nativeSetAssetManager(long handle, AssetManager assetManager);

    public static native void nativeSetBitmap(long handle, Bitmap bitmap, int textureId);

    public static native void nativeSetDensity(long handle, double density);

    public static native void nativeSetSurface(long handle, Surface surface);

    public void destroySurface() {
        if (mHandle != 0) {
            nativeDestroySurface(mHandle);
        }
    }

    public void exit() {
        if (mHandle != 0) {
            nativeExit(mHandle);
            mHandle = 0L;
        }
    }

    @Override
    public void setAssetManager(AssetManager assetManager) {
        if (mHandle != 0) {
            nativeSetAssetManager(mHandle, assetManager);
        }
    }

    public void setBitmap(Bitmap bitmap, TextureID textureID) {
        if (mHandle != 0 && bitmap != null) {
            nativeSetBitmap(mHandle, bitmap, textureID.id);
        }
    }

    @Override
    public void setDensity(float density) {
        if (mHandle != 0) {
            nativeSetDensity(mHandle, density);
        }
    }

    @Override
    public void setSurface(Surface surface) {
        if (mHandle != 0 && surface != null) {
            nativeSetSurface(mHandle, surface);
        }
    }
}
