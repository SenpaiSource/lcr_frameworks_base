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

package com.android.settingslib.spa.framework.theme

import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun materialColorScheme(isDarkTheme: Boolean): ColorScheme {
    val context = LocalContext.current
    return remember(isDarkTheme, context.packageName) {
        when {
            context.packageName == "com.android.settings" -> {
                if (isDarkTheme) CommandDarkColorScheme else CommandLightColorScheme
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                if (isDarkTheme) dynamicDarkColorScheme(context)
                else dynamicLightColorScheme(context)
            }
            isDarkTheme -> darkColorScheme()
            else -> lightColorScheme()
        }
    }
}

private val CommandDarkColorScheme = darkColorScheme(
    primary = Color(0xFFF3F4F7),
    onPrimary = Color(0xFF08090C),
    primaryContainer = Color(0xFF1C2029),
    onPrimaryContainer = Color(0xFFF3F4F7),
    secondary = Color(0xFF939AAA),
    onSecondary = Color(0xFF08090C),
    secondaryContainer = Color(0xFF1E222B),
    onSecondaryContainer = Color(0xFFF3F4F7),
    background = Color(0xFF08090C),
    onBackground = Color(0xFFF3F4F7),
    surface = Color(0xFF08090C),
    onSurface = Color(0xFFF3F4F7),
    surfaceVariant = Color(0xFF191C23),
    onSurfaceVariant = Color(0xFF939AAA),
    surfaceContainerLowest = Color(0xFF0D0F14),
    surfaceContainerLow = Color(0xFF111318),
    surfaceContainer = Color(0xFF08090C),
    surfaceContainerHigh = Color(0xFF171A22),
    surfaceContainerHighest = Color(0xFF191C23),
    surfaceBright = Color(0xFF111318),
    surfaceDim = Color(0xFF06070A),
    outline = Color(0xFF3D4352),
    outlineVariant = Color(0x14FFFFFF),
)

private val CommandLightColorScheme = lightColorScheme(
    primary = Color(0xFF0F1116),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE9EBF0),
    onPrimaryContainer = Color(0xFF0F1116),
    secondary = Color(0xFF555C6B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFECEEF3),
    onSecondaryContainer = Color(0xFF0F1116),
    background = Color(0xFFF6F6F8),
    onBackground = Color(0xFF0F1116),
    surface = Color(0xFFF6F6F8),
    onSurface = Color(0xFF0F1116),
    surfaceVariant = Color(0xFFF2F3F6),
    onSurfaceVariant = Color(0xFF555C6B),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF6F6F8),
    surfaceContainerHigh = Color(0xFFF3F4F8),
    surfaceContainerHighest = Color(0xFFE7E9EF),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFECEEF3),
    outline = Color(0xFFAEB5C2),
    outlineVariant = Color(0x170F1219),
)

val ColorScheme.divider: Color
    get() = onSurface.copy(SettingsOpacity.Divider)

val ColorScheme.surfaceTone: Color
    get() = primary.copy(SettingsOpacity.SurfaceTone)

/** The overall background color in Settings. */
val ColorScheme.settingsBackground: Color
    get() = surfaceContainer
