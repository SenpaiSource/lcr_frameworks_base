package com.oplus.vfxsdk.charge;

import android.util.Log;

public abstract class Debugger {
    public static void i(String tag, String msg) {
        Log.i("ChargingEffect_" + tag, msg);
    }
}
