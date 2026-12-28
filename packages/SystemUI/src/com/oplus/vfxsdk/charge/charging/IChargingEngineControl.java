package com.oplus.vfxsdk.charge.charging;

public interface IChargingEngineControl {
    void onRingAnimationStartedCallBack();

    default void onFlashAnimationFinishedCallBack() {}
}
