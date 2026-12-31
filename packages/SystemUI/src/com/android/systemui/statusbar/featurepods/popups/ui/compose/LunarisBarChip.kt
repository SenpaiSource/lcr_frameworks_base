/*
 * Copyright (C) 2024-2026 Lunaris AOSP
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

package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.animation.ValueAnimator
import android.widget.TextClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.systemui.common.shared.model.Icon as IconModel
import com.android.systemui.common.ui.compose.Icon
import com.android.systemui.statusbar.featurepods.info.ui.compose.InfoChipLeading
import com.android.systemui.statusbar.featurepods.info.ui.compose.InfoChipTrailing
import com.android.systemui.statusbar.featurepods.info.ui.compose.accent
import com.android.systemui.statusbar.featurepods.popups.ui.model.BluetoothBatteryComponent
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupContentModel
import com.android.systemui.statusbar.featurepods.popups.ui.model.SystemEventKind
import com.android.systemui.statusbar.featurepods.screenrecord.shared.model.ScreenRecordPopupModel
import kotlin.math.roundToInt

@Composable
internal fun LunarisBarChip(
    viewModel: PopupChipModel.Shown,
    pageCount: Int,
    cutoutSpec: DynamicIslandCutoutSpec,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    onChipBoundsChanged: (Rect) -> Unit = {},
    popupAttached: Boolean = viewModel.isPopupShown,
    onPage: (Int) -> Unit = {},
    companion: Boolean = false,
    measuring: Boolean = false,
    collapseForShade: Boolean = false,
    shadeReveal: State<Float>? = null,
) {
    LunarisBarContentTheme(viewModel.popupContent, viewModel.chipId) {
        LunarisBarChipContent(
            viewModel,
            pageCount,
            cutoutSpec,
            onTap,
            modifier,
            onChipBoundsChanged,
            popupAttached,
            onPage,
            companion,
            measuring,
            collapseForShade,
            shadeReveal,
        )
    }
}

@Composable
private fun LunarisBarChipContent(
    viewModel: PopupChipModel.Shown,
    pageCount: Int,
    cutoutSpec: DynamicIslandCutoutSpec,
    onTap: () -> Unit,
    modifier: Modifier,
    onChipBoundsChanged: (Rect) -> Unit,
    popupAttached: Boolean,
    onPage: (Int) -> Unit,
    companion: Boolean,
    measuring: Boolean,
    collapseForShade: Boolean,
    shadeReveal: State<Float>?,
) {
    val state = LocalLunarisBarState.current
    val settings = state.settings
    val isShadeCollapsed by remember(shadeReveal) { derivedStateOf { shadeReveal?.value == 0f } }
    val isShadeFullyRevealed by
        remember(shadeReveal) {
            derivedStateOf { shadeReveal == null || shadeReveal.value >= 0.999f }
        }
    val alignment = LunarisBarAlignment.fromSetting(settings.alignment)
    val layoutDirection = LocalLayoutDirection.current
    val colors = LocalLunarisBarColors.current
    val context = LocalContext.current
    val view = LocalView.current
    val screenLocation = remember { IntArray(2) }
    val windowLocation = remember { IntArray(2) }
    val lastCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val boundsDeferred = remember { booleanArrayOf(false) }
    val currentOnChipBoundsChanged by rememberUpdatedState(onChipBoundsChanged)
    fun publishBounds(coordinates: LayoutCoordinates) {
        view.getLocationOnScreen(screenLocation)
        view.getLocationInWindow(windowLocation)
        currentOnChipBoundsChanged(
            coordinates
                .boundsInWindow()
                .translate(
                    androidx.compose.ui.geometry.Offset(
                        (screenLocation[0] - windowLocation[0]).toFloat(),
                        (screenLocation[1] - windowLocation[1]).toFloat(),
                    )
                )
        )
    }
    LaunchedEffect(isShadeFullyRevealed, collapseForShade, measuring) {
        if (!measuring && !collapseForShade && isShadeFullyRevealed && boundsDeferred[0]) {
            boundsDeferred[0] = false
            lastCoordinates[0]?.takeIf { it.isAttached }?.let(::publishBounds)
        }
    }
    val media = (viewModel.popupContent as? PopupContentModel.Media)?.model
    val resting = media != null && !settings.enabled("media_mini", true) && !companion
    val widthScale = state.widthScale
    val heightScale = state.heightScale
    val scale = settings.miniScale
    val sideCamera =
        !companion && alignment != LunarisBarAlignment.CENTER && cutoutSpec.cutoutBounds != null
    val gapAtStart =
        (alignment == LunarisBarAlignment.LEFT) == (layoutDirection == LayoutDirection.Ltr)
    val cameraGap = if (companion) 0.dp else cutoutSpec.embeddedGapWidth
    val appear = remember(companion) { Animatable(if (companion) 0.3f else 1f) }
    LaunchedEffect(companion, measuring) {
        if (measuring) appear.snapTo(1f)
        else appear.animateTo(1f, spring(dampingRatio = 0.68f, stiffness = 480f))
    }
    val hideForPopup = viewModel.isPopupShown
    val chipInteractive = !collapseForShade
    val collapse by
        animateFloatAsState(
            if (hideForPopup) 0f else 1f,
            tween(240),
            label = "lunarisbar_compact",
        )
    var rotation by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(
        media?.isPlaying,
        settings.isArtworkRotating,
        popupAttached,
        measuring,
        isShadeCollapsed,
    ) {
        if (
            measuring ||
                isShadeCollapsed ||
                media?.isPlaying != true ||
                !settings.isArtworkRotating ||
                popupAttached
        )
            return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) rotation = (rotation + (now - last) / 1e9f * 18f) % 360f
                last = now
            }
        }
    }
    val currentPerform by
        rememberUpdatedState<(String) -> Unit>({ action ->
            lunarisBarAction(action, context, viewModel, onTap, onPage)
        })
    fun perform(action: String) {
        view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
        currentPerform(action)
    }
    val ownMedia = media != null && settings.enabled("media_mini_custom", false)
    val event = viewModel.popupContent as? PopupContentModel.SystemEvent
    val info = (viewModel.popupContent as? PopupContentModel.Info)?.model
    val bluetoothBatteryLevel =
        event
            ?.takeIf {
                it.kind == SystemEventKind.Bluetooth &&
                    settings.enabled("feature_bluetooth_show_battery", true)
            }
            ?.let { bluetoothEvent ->
                val batteries = bluetoothEvent.bluetoothBatteries.filter { it.level in 0..100 }
                val earbuds = batteries.filter { it.component != BluetoothBatteryComponent.Case }
                earbuds.takeIf { it.isNotEmpty() }?.let { it.sumOf { it.level } / it.size }
                    ?: batteries
                        .firstOrNull { it.component == BluetoothBatteryComponent.Case }
                        ?.level
                    ?: bluetoothEvent.progress
                        ?.takeIf { it in 0f..1f }
                        ?.let { (it * 100).roundToInt() }
            }
    val bluetoothBatteryText = bluetoothBatteryLevel?.let { "$it%" }
    val progress =
        if (event?.kind == SystemEventKind.Bluetooth) bluetoothBatteryLevel?.div(100f)
        else event?.progress
    val recording = (viewModel.popupContent as? PopupContentModel.ScreenRecord)?.model
    val statusIconTint =
        when {
            recording != null -> IslandAccents.Recording
            event?.kind == SystemEventKind.Charging -> IslandAccents.Battery
            else -> null
        }
    val pulseIcon =
        !measuring &&
            !isShadeCollapsed &&
            !viewModel.isPopupShown &&
            !popupAttached &&
            (recording is ScreenRecordPopupModel.Recording ||
                (event?.kind == SystemEventKind.Charging && event.pulse))
    val styledFeature = viewModel.popupContent.lunarisBarFeature(viewModel.chipId) != null
    val ownLeft = ownMedia || (styledFeature && settings.integer("left_palette", -1, -1, 20) >= 0)
    val ownRight = ownMedia || (styledFeature && settings.integer("right_palette", -1, -1, 20) >= 0)
    val shape =
        lunarisBarIconShape(
            settings.integer(if (ownMedia) "media_mini_left_shape" else "mini_shape", 2, 0, 31)
        )
    val rightShape =
        lunarisBarIconShape(
            settings.integer(if (ownMedia) "media_mini_right_shape" else "right_shape", 2, 0, 31)
        )
    val leftPalette =
        rememberLunarisBarPalette(
            settings.integer(
                if (media != null) "media_mini_left_palette" else "left_palette",
                0,
                0,
                20,
            ),
            lunarisBarPartColors(
                if (media != null) "media_mini_left" else "left",
                colors.miniSurface to colors.miniContent,
            ),
        )
    val rightPalette =
        rememberLunarisBarPalette(
            settings.integer(
                if (media != null) "media_mini_right_palette" else "right_palette",
                0,
                0,
                20,
            ),
            lunarisBarPartColors(
                if (media != null) "media_mini_right" else "right",
                colors.miniSurface to colors.miniContent,
            ),
        )
    val legacy =
        if (!measuring) rememberDynamicIslandCollapseState(viewModel.isPopupShown, popupAttached)
        else null
    val artwork = media?.artworkIcon ?: viewModel.icons.firstOrNull()?.icon
    val dimensions =
        (if (resting) settings.integer("camera_height", 24, 8, 64).dp else 32.dp) *
            heightScale *
            scale
    val iconSize = (if (companion) 18.dp else 20.dp) * heightScale * scale
    LunarisBarSurface(
        mini = true,
        resting = resting,
        shape = if (companion) CircleShape else LunarisBarSquircle(settings.cornerRadius.dp),
        modifier =
            modifier
                .then(
                    if (companion)
                        Modifier.size(DynamicIslandCompanionDiameter * heightScale * scale)
                    else Modifier
                )
                .then(
                    if (measuring) Modifier
                    else
                        Modifier.onGloballyPositioned { coordinates ->
                            lastCoordinates[0] = coordinates
                            if (!collapseForShade && isShadeFullyRevealed) {
                                boundsDeferred[0] = false
                                publishBounds(coordinates)
                            } else {
                                boundsDeferred[0] = true
                            }
                        }
                )
                .graphicsLayer {
                    alpha = if (legacy != null) 1f else collapse
                    scaleX = appear.value * (if (legacy != null) 1f else 0.78f + 0.22f * collapse)
                    scaleY = scaleX
                    transformOrigin =
                        TransformOrigin(
                            0.5f,
                            when (settings.scaleAlignment) {
                                1 -> 0f
                                2 -> 1f
                                else -> 0.5f
                            },
                        )
                }
                .then(
                    if (legacy != null)
                        Modifier.islandCompactMorph(legacy, colors.outline, drawBackground = false)
                    else Modifier
                )
                .semantics {
                    contentDescription =
                        if (event?.kind == SystemEventKind.Bluetooth)
                            listOfNotNull(event.title, event.text, bluetoothBatteryText)
                                .distinct()
                                .filter { it.isNotBlank() }
                                .joinToString(": ")
                        else viewModel.contentDescription ?: viewModel.chipText.orEmpty()
                },
    ) {
        LunarisBarChipRow(
            centerCamera = !companion && !resting && alignment == LunarisBarAlignment.CENTER,
            spacing = 5.dp * scale,
            companion = companion,
            modifier =
                Modifier.graphicsLayer {
                        if (legacy != null) {
                            alpha = legacy.contentAlpha
                            scaleX = legacy.contentScale
                            scaleY = legacy.contentScale
                        }
                    }
                    .then(
                        if (companion) Modifier.defaultMinSize(minWidth = dimensions, minHeight = dimensions)
                        else Modifier.defaultMinSize(minHeight = dimensions)
                    )
                    .widthIn(max = 240.dp * widthScale + cameraGap)
                    .combinedClickable(
                        enabled = chipInteractive,
                        indication = LocalIndication.current,
                        interactionSource = null,
                        onClick = { perform(if (companion) "expand" else "expand") },
                        onLongClick = if (companion) null else ({ perform("open_app") }),
                    )
                    .padding(
                        start =
                            if (companion) 0.dp
                            else
                                5.dp * scale +
                                    if (sideCamera && !resting && gapAtStart) cameraGap else 0.dp,
                        end =
                            if (companion) 0.dp
                            else
                                5.dp * scale +
                                    if (sideCamera && !resting && !gapAtStart) cameraGap else 0.dp,
                        top = if (companion) 0.dp else 3.dp * scale,
                        bottom = if (companion) 0.dp else 3.dp * scale,
                    ),
        ) {
            if (resting) {
                Spacer(
                    Modifier.width(
                        if (cutoutSpec.cutoutBounds != null) cameraGap
                        else settings.integer("camera_width", 25, 0, 120).dp
                    )
                )
            } else {
                val equalizerShown =
                    media != null &&
                        !companion &&
                        settings.enabled("media_mini", true) &&
                        settings.integer("media_mini_right", 1, 0, 1) == 1 &&
                        settings.isEqualizerEnabled &&
                        media.isPlaying
                val equalizerColor = if (ownMedia) rightPalette.second else colors.miniContent
                @Composable
                fun LeadingPart(modifier: Modifier) {
                    if (companion) {
                        if (
                            !IosMinimalChipGlyph(
                                viewModel = viewModel,
                                size = iconSize,
                                animated = !measuring && !isShadeCollapsed,
                                batteryPercentOverride = bluetoothBatteryLevel,
                                modifier = modifier,
                            ) && artwork != null
                        ) {
                            Icon(
                                artwork,
                                modifier =
                                    modifier
                                        .size(iconSize)
                                        .lunarisBarStatusPulse(pulseIcon)
                                        .clip(shape),
                                tint =
                                    if (statusIconTint != null) statusIconTint
                                    else if (
                                        media != null ||
                                            viewModel.icons.firstOrNull()?.tint == false
                                    )
                                        Color.Unspecified
                                    else colors.miniContent,
                            )
                        }
                    } else if (
                        (!styledFeature || settings.integer("left_content", 0, 0, 2) != 2) &&
                            (media == null || settings.enabled("media_mini", true))
                    ) {
                        if (info != null) {
                            InfoChipLeading(
                                info = info,
                                size = iconSize,
                                color = if (ownLeft) leftPalette.second else colors.miniContent,
                                modifier =
                                    if (ownLeft)
                                        modifier
                                            .background(leftPalette.first, shape)
                                            .padding(horizontal = 4.dp)
                                    else modifier,
                            )
                            return
                        }
                        val handledIosGlyph =
                            !ownLeft &&
                                IosMinimalChipGlyph(
                                    viewModel = viewModel,
                                    size = iconSize,
                                    animated = !measuring && !isShadeCollapsed,
                                    batteryPercentOverride = bluetoothBatteryLevel,
                                    showRingNumber = false,
                                    modifier = modifier,
                                )
                        if (!handledIosGlyph && artwork != null) {
                            Icon(
                                artwork,
                                modifier =
                                    modifier
                                        .size(iconSize)
                                        .lunarisBarStatusPulse(pulseIcon)
                                        .graphicsLayer {
                                            rotationZ = if (media != null) rotation else 0f
                                        }
                                        .clip(shape)
                                        .then(
                                            if (ownLeft)
                                                Modifier.background(leftPalette.first, shape)
                                            else Modifier
                                        )
                                        .then(
                                            if (
                                                media != null &&
                                                    settings.enabled("media_thin_border", true)
                                            )
                                                Modifier.border(
                                                    0.5.dp,
                                                    colors.miniContent.copy(alpha = 0.35f),
                                                    shape,
                                                )
                                            else Modifier
                                        ),
                                tint =
                                    if (statusIconTint != null) statusIconTint
                                    else if (
                                        media != null ||
                                            viewModel.icons.firstOrNull()?.tint == false
                                    )
                                        androidx.compose.ui.graphics.Color.Unspecified
                                    else if (ownLeft) leftPalette.second else colors.miniContent,
                            )
                        }
                    }
                }
                @Composable
                fun TrailingPart(modifier: Modifier, textInset: Dp = 5.dp) {
                    if (!companion && media != null && settings.enabled("media_mini", true)) {
                        val appIcon = media.appIcon
                        if (equalizerShown) {
                            if (measuring) {
                                Spacer(modifier.size(width = 16.1.dp, height = 14.dp))
                            } else {
                                AudioReactiveBars(
                                    isPlaying = true,
                                    color = equalizerColor,
                                    modifier = modifier,
                                    artworkDrawable =
                                        (media.artworkIcon as? IconModel.Loaded)?.drawable,
                                    active = !isShadeCollapsed,
                                )
                            }
                        } else if (appIcon != null) {
                            Icon(
                                appIcon,
                                modifier =
                                    modifier
                                        .size(iconSize)
                                        .clip(rightShape)
                                        .then(
                                            if (ownMedia) Modifier.background(rightPalette.first)
                                            else Modifier
                                        ),
                                tint = androidx.compose.ui.graphics.Color.Unspecified,
                            )
                        }
                    } else if (
                        !companion &&
                            styledFeature &&
                            settings.integer("right_content", 0, 0, 3) == 1
                    ) {
                        (event?.icon ?: viewModel.icons.firstOrNull()?.icon)?.let {
                            Icon(
                                it,
                                modifier =
                                    modifier
                                        .size(iconSize)
                                        .lunarisBarStatusPulse(pulseIcon)
                                        .clip(rightShape)
                                        .then(
                                            if (ownRight) Modifier.background(rightPalette.first)
                                            else Modifier
                                        ),
                                tint =
                                    if (statusIconTint != null) statusIconTint
                                    else if (it is IconModel.Loaded) Color.Unspecified
                                    else if (ownRight) rightPalette.second else colors.miniContent,
                            )
                        }
                    } else if (
                        !companion &&
                            event != null &&
                            settings.integer("right_content", 0, 0, 3) == 2 &&
                            progress != null
                    ) {
                        CircularProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = modifier.size(24.dp),
                            color = if (ownRight) rightPalette.second else colors.miniContent,
                            strokeWidth = 3.dp,
                        )
                    } else if (
                        !companion &&
                            (!styledFeature || settings.integer("right_content", 0, 0, 3) != 3)
                    ) {
                        val value =
                            when {
                                viewModel.popupContent is PopupContentModel.Flashlight ->
                                    viewModel.chipText
                                event?.kind ==
                                    com.android.systemui.statusbar.featurepods.popups.ui.model
                                        .SystemEventKind
                                        .Timer -> rememberTimerText(event)
                                event?.kind ==
                                    com.android.systemui.statusbar.featurepods.popups.ui.model
                                        .SystemEventKind
                                        .Bluetooth -> bluetoothBatteryText
                                event?.kind in
                                    listOf(
                                        com.android.systemui.statusbar.featurepods.popups.ui.model
                                            .SystemEventKind
                                            .Charging,
                                        com.android.systemui.statusbar.featurepods.popups.ui.model
                                            .SystemEventKind
                                            .Notification,
                                        com.android.systemui.statusbar.featurepods.popups.ui.model
                                            .SystemEventKind
                                            .Ongoing,
                                        com.android.systemui.statusbar.featurepods.popups.ui.model
                                            .SystemEventKind
                                            .Hotspot,
                                    ) -> viewModel.chipText
                                else -> rememberChipText(viewModel)
                            }
                        val valueColor =
                            when {
                                ownRight -> rightPalette.second
                                event?.kind == SystemEventKind.Dnd -> IosColors.Lavender
                                else -> colors.miniContent
                            }
                        val valueModifier =
                            if (ownRight)
                                modifier
                                    .widthIn(max = 116.dp)
                                    .background(rightPalette.first, rightShape)
                                    .padding(horizontal = 6.dp, vertical = 3.dp)
                                    .padding(end = 5.dp)
                            else
                                Modifier.widthIn(max = 111.dp + textInset)
                                    .padding(end = textInset)
                                    .then(modifier)
                        if (info != null)
                            InfoChipTrailing(
                                info = info,
                                size = iconSize,
                                color = valueColor,
                                accented = !ownRight,
                                modifier = valueModifier,
                            )
                        else if (event?.live != null)
                            LiveActivityChipText(
                                live = event.live,
                                fallback = value,
                                color = valueColor,
                                animated = !measuring && !isShadeCollapsed,
                                modifier = valueModifier,
                            )
                        else if (!value.isNullOrBlank())
                            Text(
                                value,
                                color = valueColor,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = valueModifier,
                            )
                    }
                }
                LeadingPart(Modifier)
                if (!companion && alignment == LunarisBarAlignment.CENTER) {
                    Spacer(Modifier.layoutId(LunarisBarCameraGap).width(cameraGap))
                }
                TrailingPart(Modifier)
                if (!companion && pageCount > 1) {
                    Box(
                        Modifier.size(4.dp)
                            .background(colors.miniContent.copy(alpha = 0.65f), CircleShape)
                    )
                }
            }
        }
    }
}

@Composable
private fun Modifier.lunarisBarStatusPulse(enabled: Boolean): Modifier {
    if (!enabled) return this
    val transition = rememberInfiniteTransition(label = "lunarisbar_status_icon")
    val pulseAlpha by
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.45f,
            animationSpec =
                infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "lunarisbar_status_icon_alpha",
        )
    return graphicsLayer { alpha = pulseAlpha }
}
