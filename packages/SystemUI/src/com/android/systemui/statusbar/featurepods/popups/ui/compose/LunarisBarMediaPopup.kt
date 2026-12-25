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

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.widget.ImageView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.android.systemui.common.shared.model.ContentDescription
import com.android.systemui.common.shared.model.Icon as IconModel
import com.android.systemui.common.ui.compose.Icon
import com.android.systemui.media.controls.shared.MediaSeekBarStyle
import com.android.systemui.media.controls.shared.model.MediaAction
import com.android.systemui.media.controls.ui.composable.StyledMediaSeekBar
import com.android.systemui.qs.composefragment.cosMediaRipple
import com.android.systemui.res.R
import com.android.systemui.statusbar.featurepods.media.shared.model.MediaControlChipModel
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun LunarisBarMediaPopup(model: MediaControlChipModel, seekBarStyle: MediaSeekBarStyle) {
    val settings = LocalLunarisBarState.current.settings
    val colors = LocalLunarisBarColors.current
    val artwork = (model.artworkIcon as? IconModel.Loaded)?.drawable
    var scrubbing by remember(model.packageName, model.songName) { mutableStateOf(false) }
    var position by
        remember(model.packageName, model.songName) { mutableLongStateOf(model.currentPositionMs()) }
    var showSlider by
        remember(settings.isSliderVisible) { mutableStateOf(settings.isSliderVisible) }
    LaunchedEffect(
        model.packageName,
        model.songName,
        model.positionMs,
        model.positionUpdateTimeMs,
        model.durationMs,
        model.isPlaying,
        model.playbackSpeed,
        scrubbing,
    ) {
        if (scrubbing) return@LaunchedEffect
        val basePosition = model.currentPositionMs()
        val start = SystemClock.elapsedRealtime()
        do {
            position =
                (basePosition +
                        if (model.isPlaying)
                            ((SystemClock.elapsedRealtime() - start) * model.playbackSpeed).toLong()
                        else 0L)
                    .coerceIn(0L, model.durationMs.coerceAtLeast(0L))
            if (!model.isPlaying) break
            delay(200)
        } while (true)
    }
    val wavePhaseState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(settings.mediaBackground, settings.isReducedMotion, model.isPlaying) {
        if (settings.mediaBackground != 3 || settings.isReducedMotion || !model.isPlaying)
            return@LaunchedEffect
        var phase = wavePhaseState.floatValue
        var previous = 0L
        while (true) withFrameNanos { now ->
            if (previous != 0L) {
                phase = (phase + (now - previous) / 1e9f * 0.7f) % (2f * Math.PI.toFloat())
                wavePhaseState.floatValue = phase
            }
            previous = now
        }
    }
    val blurredArtwork by produceState<ImageBitmap?>(
        initialValue = null,
        key1 = artwork,
        key2 = settings.mediaBackground,
    ) {
        if (settings.mediaBackground != 2 || artwork == null) {
            value = null
            return@produceState
        }
        val nonBitmap = if (artwork is BitmapDrawable) null else drawableToSmallBitmap(artwork)
        value = withContext(Dispatchers.Default) {
            blurArtworkBitmap(artwork, nonBitmap)
        }?.asImageBitmap()
    }
    Box(
        Modifier.widthIn(max = 420.dp)
            .fillMaxWidth()
            .cosMediaRipple(
                trigger =
                    Triple(
                        model.packageName,
                        model.songName?.toString(),
                        model.artistName?.toString(),
                    ),
                cornerRadius =
                    if (settings.expandedShape == 0) 48.dp else settings.cornerRadius.dp,
                enabled = settings.enabled("status_glow", true) && !settings.isReducedMotion,
                origin = DpOffset(48.dp, 48.dp),
            )
    ) {
        when (settings.mediaBackground) {
            1,
            2 ->
                if (artwork != null) {
                    if (settings.mediaBackground == 2) {
                        blurredArtwork?.let { bmp ->
                            Image(
                                bitmap = bmp,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.matchParentSize(),
                            )
                        }
                    } else {
                        AndroidView(
                            factory = {
                                ImageView(it).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                            },
                            update = { it.setImageDrawable(artwork) },
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                    Box(
                        Modifier.matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        colors.surface.copy(alpha = 0.92f),
                                        colors.surface.copy(alpha = 0.55f),
                                    )
                                )
                            )
                    )
                }
            3,
            4 -> {
                val primary = MaterialTheme.colorScheme.primaryContainer
                val secondary = MaterialTheme.colorScheme.tertiaryContainer
                val bgBrush = remember(primary, secondary) {
                    Brush.linearGradient(listOf(primary, secondary))
                }
                val wavePaths = remember { Array(3) { Path() } }
                val waveColors = remember(colors.accent) {
                    Array(3) { layer -> colors.accent.copy(alpha = 0.08f + layer * 0.04f) }
                }
                Canvas(Modifier.matchParentSize()) {
                    drawRect(bgBrush)
                    if (settings.mediaBackground == 3) {
                        val phase = wavePhaseState.floatValue
                        val width = size.width
                        val height = size.height
                        val invWidth = 1f / width.coerceAtLeast(1f)
                        val step = 12.dp.toPx().coerceAtLeast(1f)
                        for (layer in 0..2) {
                            val baseY = height * (0.5f + layer * 0.12f)
                            val amp = height * 0.12f
                            val path = wavePaths[layer]
                            path.reset()
                            path.moveTo(0f, height)
                            var x = 0f
                            while (x < width) {
                                path.lineTo(
                                    x,
                                    baseY + sin(x * invWidth * 7f + layer + phase) * amp,
                                )
                                x += step
                            }
                            path.lineTo(width, baseY + sin(7f + layer + phase) * amp)
                            path.lineTo(width, height)
                            path.close()
                            drawPath(path, waveColors[layer])
                        }
                    }
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                (model.artworkIcon ?: model.appIcon)?.let {
                    Icon(
                        it,
                        modifier =
                            Modifier.size(56.dp)
                                .clip(lunarisBarIconShape(settings.artworkShape))
                                .combinedClickable(
                                    onClick = { model.openApp?.invoke() },
                                    onLongClick = { showSlider = !showSlider },
                                ),
                        tint = Color.Unspecified,
                    )
                }
                Column(
                    Modifier.weight(1f)
                        .combinedClickable(
                            onClick = { model.openApp?.invoke() },
                            onLongClick = { showSlider = !showSlider },
                        )
                ) {
                    Text(
                        model.songName?.toString().orEmpty(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.content,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!model.artistName.isNullOrEmpty()) {
                        Text(
                            model.artistName.toString(),
                            modifier = Modifier.padding(top = 4.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.content.copy(alpha = 0.6f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (settings.playerIcon == 0) {
                    model.appIcon?.let {
                        Icon(
                            it,
                            modifier =
                                Modifier.size(32.dp)
                                    .clip(lunarisBarIconShape(4))
                                    .combinedClickable(onClick = { model.openApp?.invoke() }),
                            tint = Color.Unspecified,
                        )
                    }
                }
            }
            if (settings.playerIcon == 1 && !model.appName.isNullOrEmpty()) {
                Text(
                    model.appName,
                    modifier =
                        Modifier.align(Alignment.CenterHorizontally)
                            .clip(lunarisBarIconShape(20))
                            .background(colors.content.copy(alpha = 0.12f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.content.copy(alpha = 0.6f),
                    maxLines = 1,
                )
            }
            AnimatedVisibility(showSlider && model.durationMs > 0L) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        android.text.format.DateUtils.formatElapsedTime(position / 1000),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.content.copy(alpha = 0.6f),
                    )
                    StyledMediaSeekBar(
                        style = seekBarStyle,
                        contentColor = colors.content.toArgb(),
                        artwork = artwork,
                        positionMs = position,
                        durationMs = model.durationMs,
                        isPlaying = model.isPlaying,
                        isScrubbing = scrubbing,
                        interactive = model.canBeScrubbed,
                        onScrubStart = { scrubbing = true },
                        onScrubStop = { scrubbing = false },
                        onSeek = {
                            position = it
                            model.seekTo?.invoke(it)
                        },
                        modifier = Modifier.weight(1f).height(34.dp),
                    )
                    Text(
                        android.text.format.DateUtils.formatElapsedTime(model.durationMs / 1000),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.content.copy(alpha = 0.6f),
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                LunarisBarMediaButton(
                    action = model.customActions.firstOrNull(),
                    fallbackIcon = Icons.Outlined.FavoriteBorder,
                    fallbackDescription = stringResource(R.string.lunaris_bar_media_favorite),
                )
                LunarisBarMediaButton(model.transportActions?.prevOrCustom ?: model.previousAction)
                LunarisBarMediaButton(
                    model.transportActions?.playOrPause ?: model.playOrPause,
                    primary = true,
                )
                LunarisBarMediaButton(model.transportActions?.nextOrCustom ?: model.nextAction)
                LunarisBarMediaButton(
                    action = null,
                    fallbackIcon = Icons.Outlined.Sensors,
                    fallbackDescription = stringResource(R.string.lunaris_bar_media_output),
                    onClick = model.openOutput,
                )
            }
        }
    }
}

@Composable
private fun LunarisBarMediaButton(
    action: MediaAction?,
    primary: Boolean = false,
    fallbackIcon: ImageVector? = null,
    fallbackDescription: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val settings = LocalLunarisBarState.current.settings
    val colors = LocalLunarisBarColors.current
    val view = LocalView.current
    val enabled = onClick != null || action?.action != null
    Surface(
        modifier = Modifier.size(if (primary) 56.dp else 48.dp),
        shape = lunarisBarIconShape(settings.integer("media_button_shape", 2, 0, 31)),
        color = if (primary) colors.content.copy(alpha = 0.12f) else Color.Transparent,
        border = if (primary) BorderStroke(0.5.dp, colors.content.copy(alpha = 0.25f)) else null,
    ) {
        IconButton(
            onClick = {
                if (settings.isHapticsEnabled)
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                if (onClick != null) onClick() else action?.action?.run()
            },
            enabled = enabled,
            modifier = Modifier.fillMaxSize(),
        ) {
            val tint = colors.content.copy(alpha = if (enabled) 1f else 0.35f)
            val icon = action?.icon
            if (icon != null) {
                Icon(
                    IconModel.Loaded(
                        icon,
                        action.contentDescription?.toString()?.let(ContentDescription::Loaded),
                    ),
                    modifier = Modifier.size(if (primary) 30.dp else 26.dp),
                    tint = tint,
                )
            } else if (fallbackIcon != null) {
                androidx.compose.material3.Icon(
                    fallbackIcon,
                    contentDescription = fallbackDescription,
                    modifier = Modifier.size(26.dp),
                    tint = tint,
                )
            } else if (!action?.contentDescription.isNullOrEmpty()) {
                Text(
                    action?.contentDescription.toString(),
                    maxLines = 1,
                    color = tint,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

private const val MEDIA_BLUR_MAX_SIZE = 128
private const val MEDIA_BLUR_RADIUS = 10

private fun drawableToSmallBitmap(drawable: Drawable): Bitmap? {
    return try {
        var width = drawable.intrinsicWidth
        var height = drawable.intrinsicHeight
        if (width <= 0 || height <= 0) {
            width = MEDIA_BLUR_MAX_SIZE
            height = MEDIA_BLUR_MAX_SIZE
        }
        if (width > MEDIA_BLUR_MAX_SIZE || height > MEDIA_BLUR_MAX_SIZE) {
            val scale = minOf(
                MEDIA_BLUR_MAX_SIZE.toFloat() / width,
                MEDIA_BLUR_MAX_SIZE.toFloat() / height,
            )
            width = (width * scale).toInt().coerceAtLeast(1)
            height = (height * scale).toInt().coerceAtLeast(1)
        }
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bmp ->
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
        }
    } catch (_: Exception) {
        null
    }
}

private fun blurArtworkBitmap(artwork: Drawable, nonBitmapCopy: Bitmap?): Bitmap? {
    val work = nonBitmapCopy ?: run {
        val src = (artwork as? BitmapDrawable)?.bitmap ?: return null
        if (src.isRecycled) return null
        val w = src.width
        val h = src.height
        try {
            val scaled = if (w > MEDIA_BLUR_MAX_SIZE || h > MEDIA_BLUR_MAX_SIZE) {
                val scale = minOf(
                    MEDIA_BLUR_MAX_SIZE.toFloat() / w,
                    MEDIA_BLUR_MAX_SIZE.toFloat() / h,
                )
                val sw = (w * scale).toInt().coerceAtLeast(1)
                val sh = (h * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(src, sw, sh, true).let { s ->
                    if (s === src) {
                        src.copy(Bitmap.Config.ARGB_8888, true)
                    } else if (!s.isMutable || s.config != Bitmap.Config.ARGB_8888) {
                        val m = s.copy(Bitmap.Config.ARGB_8888, true)
                        s.recycle()
                        m
                    } else {
                        s
                    }
                }
            } else {
                src.copy(Bitmap.Config.ARGB_8888, true)
            }
            scaled
        } catch (_: Exception) {
            null
        }
    } ?: return null

    if (work.isRecycled || !work.isMutable) return work
    val w = work.width
    val h = work.height
    if (w < 2 || h < 2) return work

    val src = IntArray(w * h)
    val tmp = IntArray(w * h)
    work.getPixels(src, 0, w, 0, 0, w, h)
    val r = MEDIA_BLUR_RADIUS
    val div = r * 2 + 1
    repeat(3) {
        for (y in 0 until h) {
            val row = y * w
            var aSum = 0
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (i in -r..r) {
                val px = src[row + i.coerceIn(0, w - 1)]
                aSum += (px ushr 24) and 0xFF
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (x in 0 until w) {
                tmp[row + x] = ((aSum / div) shl 24) or
                    ((rSum / div) shl 16) or
                    ((gSum / div) shl 8) or
                    (bSum / div)
                val pOut = src[row + (x - r).coerceIn(0, w - 1)]
                val pIn = src[row + (x + r + 1).coerceIn(0, w - 1)]
                aSum += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                bSum += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
        for (x in 0 until w) {
            var aSum = 0
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for (i in -r..r) {
                val px = tmp[i.coerceIn(0, h - 1) * w + x]
                aSum += (px ushr 24) and 0xFF
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (y in 0 until h) {
                src[y * w + x] = ((aSum / div) shl 24) or
                    ((rSum / div) shl 16) or
                    ((gSum / div) shl 8) or
                    (bSum / div)
                val pOut = tmp[(y - r).coerceIn(0, h - 1) * w + x]
                val pIn = tmp[(y + r + 1).coerceIn(0, h - 1) * w + x]
                aSum += ((pIn ushr 24) and 0xFF) - ((pOut ushr 24) and 0xFF)
                rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                bSum += (pIn and 0xFF) - (pOut and 0xFF)
            }
        }
    }
    work.setPixels(src, 0, w, 0, 0, w, h)
    return work
}
