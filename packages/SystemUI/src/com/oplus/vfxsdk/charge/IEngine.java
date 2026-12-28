package com.oplus.vfxsdk.charge;

import android.content.res.AssetManager;
import android.view.Surface;

public interface IEngine {
    void setAssetManager(AssetManager assetManager);

    void setDensity(float density);

    void setSurface(Surface surface);
}
