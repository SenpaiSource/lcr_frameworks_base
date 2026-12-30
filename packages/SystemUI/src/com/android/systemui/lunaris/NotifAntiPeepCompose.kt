/*
 * Copyright (C) 2026 Alai CLO
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.lunaris

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer

private const val NOTIF_ANTI_PEEP_ANIM_MS = 220

@Composable
internal fun rememberNotifAntiPeepFraction(): Pair<Float, Float> {
    val state by AntiPeepController.notifStateFlow.collectAsState()
    val fraction by
        animateFloatAsState(
            targetValue = if (state.enabled) 1f else 0f,
            animationSpec = tween(durationMillis = NOTIF_ANTI_PEEP_ANIM_MS, easing = FastOutSlowInEasing),
            label = "notifAntiPeepFraction",
        )
    val strength by
        animateFloatAsState(
            targetValue = state.strength.toFloat(),
            animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
            label = "notifAntiPeepStrength",
        )
    return fraction to strength
}

@Composable
internal fun Modifier.notifAntiPeepDim(
    fraction: Float,
    strength: Float,
): Modifier {
    if (fraction <= 0.005f) return this
    val scrimAlpha = (AntiPeepController.computeNotifScrimAlpha(strength.toInt()) / 255f) * fraction
    val targetAlpha = (1f - scrimAlpha).coerceIn(0.18f, 1f)
    return this.graphicsLayer { alpha = targetAlpha }
}

@Composable
internal fun NotifAntiPeepBox(
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val (rawFraction, strength) = rememberNotifAntiPeepFraction()
    val fraction = if (enabled) rawFraction else 0f
    val scrimAlpha =
        if (fraction > 0.005f) {
            (AntiPeepController.computeNotifScrimAlpha(strength.toInt()) / 255f) * fraction
        } else {
            0f
        }
    Box(
        modifier =
            modifier
                .then(if (shape != RectangleShape) Modifier.clip(shape) else Modifier)
                .drawWithContent {
                    drawContent()
                    if (scrimAlpha > 0.002f) {
                        drawRect(Color.Black.copy(alpha = scrimAlpha))
                    }
                },
        content = content,
    )
}
