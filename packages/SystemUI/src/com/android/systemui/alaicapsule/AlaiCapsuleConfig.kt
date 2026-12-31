/*
 * Copyright (C) 2026 Alai CLO
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.alaicapsule

import android.content.Context
import android.content.res.Configuration
import android.os.UserHandle
import android.provider.Settings
import com.android.internal.util.lunaris.LunarisBarSettings
import com.android.systemui.statusbar.featurepods.popups.shared.DynamicIslandFeatureSettings
import com.android.systemui.statusbar.featurepods.popups.shared.DynamicIslandFeatureSettings.readDynamicIslandFeatureEnabled
import com.android.systemui.statusbar.notification.interruption.PeekMuteNotificationsSuppressor

/** Runtime configuration for Alai Capsule backed by existing LunarisBarSettings keys. */
data class AlaiCapsuleConfig(
    val style: Style,
    val eye: Eye,
    val eyeWideAdj: Int,
    val eyeHighAdj: Int,
    val extraWidthPx: Float,
    val shiftXPx: Float,
    val shiftYPx: Float,
    val haptics: Boolean,
    val tapOpensApp: Boolean,
    val autoOpen: Boolean,
    val glass: Boolean,
    val oneCards: Int,
    val oneGrey: Boolean,
    val originGlow: Boolean,
    val iosIdle: Boolean,
    val mediaBackground: Int,
    val mediaMini: Boolean,
    val equalizer: Boolean,
    val rotateArtwork: Boolean,
    val showLyrics: Boolean,
    val lockscreenEnabled: Boolean,
    val disableInLandscape: Boolean,
    val hideNotificationContentOnLockscreen: Boolean,
    val notificationsMuted: Boolean,
    val settings: LunarisBarSettings,
) {
    companion object {
        fun read(context: Context): AlaiCapsuleConfig {
            val resolver = context.contentResolver
            val density = context.resources.displayMetrics.density
            val cfg = context.resources.configuration
            val widthDp =
                (cfg.windowConfiguration.maxBounds.width() / density.coerceAtLeast(0.5f)).toInt()
            val heightDp =
                (cfg.windowConfiguration.maxBounds.height() / density.coerceAtLeast(0.5f)).toInt()
            val settings = LunarisBarSettings.read(resolver).forScreen(widthDp, heightDp)
            val styleIndex = settings.capsuleStyle.coerceIn(0, Style.entries.lastIndex)
            val nativeMediaBg =
                Settings.System.getIntForUser(
                    resolver,
                    LunarisBarSettings.ALTERNATIVE_MEDIA,
                    1,
                    UserHandle.USER_CURRENT,
                ) != 0
            return AlaiCapsuleConfig(
                style = Style.entries[styleIndex],
                eye = Eye.of(settings.eyeShape),
                eyeWideAdj = settings.eyeWideAdj,
                eyeHighAdj = settings.eyeHighAdj,
                extraWidthPx = settings.extraWidth * density,
                shiftXPx = settings.offsetX * density,
                shiftYPx = settings.offsetY * density,
                haptics = settings.isHapticsEnabled,
                tapOpensApp = settings.isTapOpensApp,
                autoOpen = settings.isAutoOpen,
                glass = settings.isCapsuleBlur,
                oneCards = settings.oneCards,
                oneGrey = settings.isOneGrey,
                originGlow = settings.isOriginGlow,
                iosIdle = settings.isIosIdle,
                mediaBackground =
                    if (nativeMediaBg) BarView.MEDIA_BG_DEFAULT else settings.mediaBackground,
                mediaMini = settings.enabled("media_mini", true),
                equalizer = settings.isEqualizerEnabled,
                rotateArtwork = settings.isArtworkRotating,
                showLyrics =
                    resolver.readDynamicIslandFeatureEnabled(
                        DynamicIslandFeatureSettings.SHOW_LYRICS,
                        defaultValue = false,
                    ),
                lockscreenEnabled =
                    resolver.readDynamicIslandFeatureEnabled(
                        DynamicIslandFeatureSettings.LOCKSCREEN,
                        defaultValue = false,
                    ),
                disableInLandscape =
                    resolver.readDynamicIslandFeatureEnabled(
                        DynamicIslandFeatureSettings.DISABLE_IN_LANDSCAPE,
                        defaultValue = false,
                    ),
                hideNotificationContentOnLockscreen =
                    resolver.readDynamicIslandFeatureEnabled(
                        DynamicIslandFeatureSettings.HIDE_NOTIFICATION_CONTENT_ON_LOCKSCREEN,
                        defaultValue = true,
                    ),
                notificationsMuted =
                    Settings.System.getIntForUser(
                        resolver,
                        PeekMuteNotificationsSuppressor.MUTE_NOTIFICATIONS_SETTING,
                        0,
                        UserHandle.USER_CURRENT,
                    ) != 0,
                settings = settings,
            )
        }

        fun isLandscape(context: Context): Boolean =
            context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }
}
