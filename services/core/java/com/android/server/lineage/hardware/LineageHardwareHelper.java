/*
 * SPDX-FileCopyrightText: 2025-2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.lineage.hardware;

import android.os.IBinder;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.util.Log;

import vendor.lineage.livedisplay.IReadingEnhancement;
import vendor.lineage.livedisplay.ISunlightEnhancement;
import vendor.lineage.touch.IGloveMode;
import vendor.lineage.touch.IHighTouchPollingRate;
import vendor.lineage.touch.IKeyDisabler;
import vendor.lineage.touch.IKeySwapper;
import vendor.lineage.touch.IStylusMode;

/**
 * Lightweight AIDL client helper replacing LineageHardwareManager for system_server.
 * Safely returns false when a device does not declare a given vendor.lineage.* HAL.
 */
public final class LineageHardwareHelper {

    private static final String TAG = "LineageHardwareHelper";

    private LineageHardwareHelper() {}

    private static IBinder getDeclaredService(String descriptor) {
        final String fqName = descriptor + "/default";
        try {
            if (!ServiceManager.isDeclared(fqName)) {
                return null;
            }
            return ServiceManager.checkService(fqName);
        } catch (Exception e) {
            Log.w(TAG, "Failed to query service " + fqName, e);
            return null;
        }
    }

    private static boolean isDeclared(String descriptor) {
        try {
            return ServiceManager.isDeclared(descriptor + "/default");
        } catch (Exception e) {
            Log.w(TAG, "isDeclared failed for " + descriptor, e);
            return false;
        }
    }

    public static boolean isHighTouchPollingRateSupported() {
        return isDeclared(IHighTouchPollingRate.DESCRIPTOR);
    }

    public static void setHighTouchPollingRate(boolean enabled) {
        IHighTouchPollingRate svc = IHighTouchPollingRate.Stub.asInterface(
                getDeclaredService(IHighTouchPollingRate.DESCRIPTOR));
        if (svc == null) {
            return;
        }
        try {
            svc.setEnabled(enabled);
        } catch (RemoteException e) {
            Log.w(TAG, "setHighTouchPollingRate failed", e);
        }
    }

    public static boolean isGloveModeSupported() {
        return isDeclared(IGloveMode.DESCRIPTOR);
    }

    public static void setGloveMode(boolean enabled) {
        IGloveMode svc = IGloveMode.Stub.asInterface(
                getDeclaredService(IGloveMode.DESCRIPTOR));
        if (svc == null) {
            return;
        }
        try {
            svc.setEnabled(enabled);
        } catch (RemoteException e) {
            Log.w(TAG, "setGloveMode failed", e);
        }
    }

    public static boolean isStylusModeSupported() {
        return isDeclared(IStylusMode.DESCRIPTOR);
    }

    public static void setStylusMode(boolean enabled) {
        IStylusMode svc = IStylusMode.Stub.asInterface(
                getDeclaredService(IStylusMode.DESCRIPTOR));
        if (svc == null) {
            return;
        }
        try {
            svc.setEnabled(enabled);
        } catch (RemoteException e) {
            Log.w(TAG, "setStylusMode failed", e);
        }
    }

    public static boolean isKeyDisablerSupported() {
        return isDeclared(IKeyDisabler.DESCRIPTOR);
    }

    public static void setKeyDisabler(boolean enabled) {
        IKeyDisabler svc = IKeyDisabler.Stub.asInterface(
                getDeclaredService(IKeyDisabler.DESCRIPTOR));
        if (svc == null) {
            return;
        }
        try {
            svc.setEnabled(enabled);
        } catch (RemoteException e) {
            Log.w(TAG, "setKeyDisabler failed", e);
        }
    }

    public static boolean isKeySwapperSupported() {
        return isDeclared(IKeySwapper.DESCRIPTOR);
    }

    public static void setKeySwapper(boolean enabled) {
        IKeySwapper svc = IKeySwapper.Stub.asInterface(
                getDeclaredService(IKeySwapper.DESCRIPTOR));
        if (svc == null) {
            return;
        }
        try {
            svc.setEnabled(enabled);
        } catch (RemoteException e) {
            Log.w(TAG, "setKeySwapper failed", e);
        }
    }

    public static boolean isReadingEnhancementSupported() {
        return isDeclared(IReadingEnhancement.DESCRIPTOR);
    }

    public static boolean isSunlightEnhancementSupported() {
        return isDeclared(ISunlightEnhancement.DESCRIPTOR);
    }
}
