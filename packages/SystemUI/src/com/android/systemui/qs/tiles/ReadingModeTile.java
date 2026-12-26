/*
 * SPDX-FileCopyrightText: 2018-2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles;

import static com.android.internal.logging.MetricsLogger.VIEW_UNKNOWN;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.ServiceManager;
import android.service.quicksettings.Tile;
import android.util.Log;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.systemui.animation.Expandable;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.ActivityStarter;
import com.android.systemui.plugins.FalsingManager;
import com.android.systemui.plugins.qs.QSTile.BooleanState;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.qs.QSHost;
import com.android.systemui.qs.QsEventLogger;
import com.android.systemui.qs.logging.QSLogger;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.res.R;

import vendor.lineage.livedisplay.IReadingEnhancement;

import javax.inject.Inject;

public class ReadingModeTile extends QSTileImpl<BooleanState> {

    public static final String TILE_SPEC = "reading_mode";
    private static final String TAG = "ReadingModeTile";
    private static final Intent DISPLAY_SETTINGS = new Intent("android.settings.DISPLAY_SETTINGS");

    @Nullable
    private final IReadingEnhancement mReadingEnhancement;

    @Inject
    public ReadingModeTile(
            QSHost host,
            QsEventLogger uiEventLogger,
            @Background Looper backgroundLooper,
            @Main Handler mainHandler,
            FalsingManager falsingManager,
            MetricsLogger metricsLogger,
            StatusBarStateController statusBarStateController,
            ActivityStarter activityStarter,
            QSLogger qsLogger
    ) {
        super(host, uiEventLogger, backgroundLooper, mainHandler, falsingManager, metricsLogger,
                statusBarStateController, activityStarter, qsLogger);
        mReadingEnhancement = getReadingEnhancement();
    }

    @Nullable
    private static IReadingEnhancement getReadingEnhancement() {
        final String fqName = IReadingEnhancement.DESCRIPTOR + "/default";
        try {
            if (!ServiceManager.isDeclared(fqName)) {
                return null;
            }
            return IReadingEnhancement.Stub.asInterface(ServiceManager.checkService(fqName));
        } catch (Exception e) {
            Log.w(TAG, "Failed to get ReadingEnhancement service", e);
            return null;
        }
    }

    private boolean isReadingModeEnabled() {
        if (mReadingEnhancement == null) {
            return false;
        }
        try {
            return mReadingEnhancement.getEnabled();
        } catch (Exception e) {
            Log.w(TAG, "Failed to read ReadingEnhancement state", e);
            return false;
        }
    }

    @Override
    public BooleanState newTileState() {
        return new BooleanState();
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        if (mReadingEnhancement == null) {
            return;
        }
        final boolean newState = !isReadingModeEnabled();
        try {
            mReadingEnhancement.setEnabled(newState);
        } catch (Exception e) {
            Log.w(TAG, "Failed to set ReadingEnhancement state", e);
        }
        refreshState(newState);
    }

    @Override
    public Intent getLongClickIntent() {
        return DISPLAY_SETTINGS;
    }

    @Override
    public boolean isAvailable() {
        return mReadingEnhancement != null;
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        final boolean enabled = arg instanceof Boolean ? (Boolean) arg : isReadingModeEnabled();
        state.value = enabled;
        state.state = mReadingEnhancement == null
                ? Tile.STATE_UNAVAILABLE
                : (enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        state.label = mContext.getString(R.string.quick_settings_reading_mode);
        state.icon = maybeLoadResourceIcon(R.drawable.ic_qs_reader);
    }

    @Override
    public int getMetricsCategory() {
        return VIEW_UNKNOWN;
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.quick_settings_reading_mode);
    }
}
