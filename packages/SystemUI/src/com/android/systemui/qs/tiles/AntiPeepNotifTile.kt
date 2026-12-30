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
import com.android.systemui.lunaris.AntiPeepController
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.plugins.qs.QSTile.BooleanState
import com.android.systemui.plugins.qs.QSTile.Icon
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.qs.QSHost
import com.android.systemui.qs.QsEventLogger
import com.android.systemui.qs.logging.QSLogger
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import com.android.systemui.qs.UserSettingObserver
import com.android.systemui.util.settings.SystemSettings
import javax.inject.Inject

class AntiPeepNotifTile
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
    private val systemSettings: SystemSettings,
    private val userTracker: UserTracker,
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
        const val TILE_SPEC = "anti_peep_notif"
    }

    private var tileIcon: Icon? = null

    private val setting =
        object :
            UserSettingObserver(
                systemSettings,
                mHandler,
                AntiPeepController.KEY_NOTIF_ENABLED,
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

    override fun newTileState(): BooleanState =
        BooleanState().apply { handlesLongClick = false }

    override fun handleSetListening(listening: Boolean) {
        super.handleSetListening(listening)
        setting.setListening(listening)
    }

    override fun handleUserSwitch(newUserId: Int) {
        setting.setUserId(newUserId)
        handleRefreshState(setting.value)
    }

    override fun handleClick(expandable: Expandable?) {
        val next = if (setting.value == 0) 1 else 0
        if (next == 1) {
            systemSettings.putIntForUser(
                AntiPeepController.KEY_ENABLED,
                0,
                userTracker.userId,
            )
        }
        setting.value = next
    }

    override fun getLongClickIntent(): Intent? = null

    override fun getTileLabel(): CharSequence =
        mContext.getString(R.string.quick_settings_anti_peep_notif_label)

    override fun handleUpdateState(state: BooleanState, arg: Any?) {
        val value = arg as? Int ?: setting.value
        val enabled = value != 0
        if (tileIcon == null) {
            tileIcon = maybeLoadResourceIcon(R.drawable.ic_qs_anti_peep_notif)
        }
        state.icon = tileIcon
        state.value = enabled
        state.label = mContext.getString(R.string.quick_settings_anti_peep_notif_label)
        state.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        state.contentDescription = mContext.getString(R.string.quick_settings_anti_peep_notif_label)
    }

    override fun getMetricsCategory(): Int = MetricsLogger.VIEW_UNKNOWN
}
