/*
 * Copyright (C) 2022 The Android Open Source Project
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

package com.android.server.accessibility;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.accessibility.CaptioningManager;

/**
 * Implementation class for CaptioningManager's interface that need system server identity.
 */
public class CaptioningManagerImpl implements CaptioningManager.SystemAudioCaptioningAccessing {
    private static final boolean SYSTEM_AUDIO_CAPTIONING_UI_DEFAULT_ENABLED = false;
    private static final String KEY_ODI_CAPTIONS_USER_ENABLED = "odi_captions_user_enabled";
    private static final long BOOT_RESET_GUARD_MS = 120_000L;

    private final Context mContext;

    public CaptioningManagerImpl(Context context) {
        mContext = context;
    }

    /**
     * Sets the system audio caption enabled state.
     *
     * @param isEnabled The system audio captioning enabled state.
     * @param userId The user Id.
     */
    @Override
    public void setSystemAudioCaptioningEnabled(boolean isEnabled, int userId) {
        final int callingUid = Binder.getCallingUid();
        final long identity = Binder.clearCallingIdentity();
        try {
            final int appId = UserHandle.getAppId(callingUid);
            final boolean isSystemCaller = appId == Process.SYSTEM_UID || isSettingsOrSystemUi(callingUid);
            if (!isEnabled && !isSystemCaller
                    && SystemClock.elapsedRealtime() < BOOT_RESET_GUARD_MS) {
                final int userPref = Settings.Secure.getIntForUser(mContext.getContentResolver(),
                        KEY_ODI_CAPTIONS_USER_ENABLED, 0, userId);
                if (userPref == 1) {
                    return;
                }
            }
            if (isSystemCaller) {
                Settings.Secure.putIntForUser(mContext.getContentResolver(),
                        KEY_ODI_CAPTIONS_USER_ENABLED, isEnabled ? 1 : 0, userId);
            }
            Settings.Secure.putIntForUser(mContext.getContentResolver(),
                    Settings.Secure.ODI_CAPTIONS_ENABLED, isEnabled ? 1 : 0, userId);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private boolean isSettingsOrSystemUi(int uid) {
        final PackageManager pm = mContext.getPackageManager();
        if (pm == null) return false;
        final String[] pkgs = pm.getPackagesForUid(uid);
        if (pkgs == null) return false;
        for (String pkg : pkgs) {
            if ("com.android.settings".equals(pkg) || "com.android.systemui".equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Gets the system audio caption UI enabled state.
     *
     * @param userId The user Id.
     * @return the system audio caption UI enabled state.
     */
    @Override
    public boolean isSystemAudioCaptioningUiEnabled(int userId) {
        final long identity = Binder.clearCallingIdentity();
        try {
            return Settings.Secure.getIntForUser(mContext.getContentResolver(),
                    Settings.Secure.ODI_CAPTIONS_VOLUME_UI_ENABLED,
                    SYSTEM_AUDIO_CAPTIONING_UI_DEFAULT_ENABLED ? 1 : 0, userId) == 1;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    /**
     * Sets the system audio caption UI enabled state.
     *
     * @param isEnabled The system audio captioning UI enabled state.
     * @param userId The user Id.
     */
    @Override
    public void setSystemAudioCaptioningUiEnabled(boolean isEnabled, int userId) {
        final long identity = Binder.clearCallingIdentity();
        try {
            Settings.Secure.putIntForUser(mContext.getContentResolver(),
                    Settings.Secure.ODI_CAPTIONS_VOLUME_UI_ENABLED, isEnabled ? 1 : 0, userId);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }
}
