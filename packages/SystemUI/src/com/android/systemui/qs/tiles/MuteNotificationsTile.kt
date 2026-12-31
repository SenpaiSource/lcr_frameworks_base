/*
 * Copyright (C) 2026 Alai CLO
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import com.android.internal.logging.MetricsLogger
import com.android.systemui.animation.Expandable
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.plugins.qs.QSTile.BooleanState
import com.android.systemui.plugins.qs.QSTile.Icon
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.qs.QSHost
import com.android.systemui.qs.QsEventLogger
import com.android.systemui.qs.UserSettingObserver
import com.android.systemui.qs.logging.QSLogger
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.statusbar.notification.interruption.PeekMuteNotificationsSuppressor
import com.android.systemui.util.settings.SystemSettings
import javax.inject.Inject

class MuteNotificationsTile
@Inject
constructor(
    host: QSHost,
    uiEventLogger: QsEventLogger,
    @Background backgroundLooper: Looper,
    @Main mainHandler: Handler,
    falsingManager: FalsingManager,
    metricsLogger: MetricsLogger,
    statusBarStateController: StatusBarStateController,
    activityStarter: ActivityStarter,
    qsLogger: QSLogger,
    systemSettings: SystemSettings,
    userTracker: UserTracker,
) :
    QSTileImpl<BooleanState>(
        host,
        uiEventLogger,
        backgroundLooper,
        mainHandler,
        falsingManager,
        metricsLogger,
        statusBarStateController,
        activityStarter,
        qsLogger,
    ) {

    companion object {
        const val TILE_SPEC = "mute_notifications"
        private val NOTIFICATION_SETTINGS = Intent("android.settings.NOTIFICATION_SETTINGS")
    }

    private var tileIcon: Icon? = null

    private val setting =
        object :
            UserSettingObserver(
                systemSettings,
                mHandler,
                PeekMuteNotificationsSuppressor.MUTE_NOTIFICATIONS_SETTING,
                userTracker.userId,
            ) {
            override fun handleValueChanged(value: Int, observedChange: Boolean) {
                handleRefreshState(value)
            }
        }

    override fun handleDestroy() {
        super.handleDestroy()
        setting.setListening(false)
    }

    override fun isAvailable(): Boolean = true

    override fun newTileState(): BooleanState = BooleanState()

    override fun handleSetListening(listening: Boolean) {
        super.handleSetListening(listening)
        setting.setListening(listening)
    }

    override fun handleUserSwitch(newUserId: Int) {
        setting.setUserId(newUserId)
        handleRefreshState(setting.value)
    }

    override fun handleClick(expandable: Expandable?) {
        setting.value = if (setting.value == 0) 1 else 0
    }

    override fun getLongClickIntent(): Intent = NOTIFICATION_SETTINGS

    override fun getTileLabel(): CharSequence =
        mContext.getString(R.string.quick_settings_mute_notifications_label)

    override fun handleUpdateState(state: BooleanState, arg: Any?) {
        val value = arg as? Int ?: setting.value
        val muted = value != 0
        if (tileIcon == null) {
            tileIcon = maybeLoadResourceIcon(R.drawable.ic_notifications_off)
        }
        state.icon = tileIcon
        state.value = muted
        state.label = mContext.getString(R.string.quick_settings_mute_notifications_label)
        state.state = if (muted) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        state.contentDescription =
            mContext.getString(
                if (muted) R.string.accessibility_quick_settings_mute_notifications_on
                else R.string.accessibility_quick_settings_mute_notifications_off
            )
    }

    override fun getMetricsCategory(): Int = MetricsLogger.VIEW_UNKNOWN
}
