/*
 * Copyright (C) 2026 Alai-CLO
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.common.ui.touchlight

import android.content.Context
import android.content.res.Configuration
import android.graphics.BlendMode as AndroidBlendMode
import android.graphics.Paint
import android.graphics.RuntimeShader
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.android.internal.graphics.drawable.AxBlurCustomization
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Alai 3D point-light illumination AGSL shader with smoothstep radial attenuation,
 * soft-light micro-grain and dual-hash dithering to eliminate 8-bit banding.
 */
internal const val ALAI_SPOTLIGHT_AGSL = """
    uniform vec4 u_lightPosAndHeight;
    uniform vec4 u_lightColorAndAmbient;
    uniform vec4 u_lightingParams;
    uniform vec2 resolution;

    float luminance(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

    float max3(vec3 v) { return max(max(v.r, v.g), v.b); }

    float noise(vec2 p) {
        return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);
    }

    float softLight(float A, float B) {
        float l = B - (1.0 - 2.0 * A) * B * (1.0 - B);
        float h = B + (2.0 * A - 1.0) * (sqrt(B) - B);
        return mix(l, h, step(0.5, A));
    }

    float dither(vec2 coord, float ditherN) {
        float n1 = fract(sin(dot(coord, vec2(12.9898, 78.233))) * 43758.5453);
        float n2 = fract(sin(dot(coord + vec2(1.0), vec2(12.9898, 78.233))) * 43758.5453);
        return (n1 + n2 - 1.0) * ditherN / 255.0;
    }

    half4 main(float2 fragCoord) {
        float2 lightP = u_lightPosAndHeight.xy;
        float radius = u_lightPosAndHeight.z;
        float intensity = u_lightPosAndHeight.w;

        vec3 lightCol = u_lightColorAndAmbient.rgb;
        float ambientStr = u_lightColorAndAmbient.w;

        float diffuseStr = u_lightingParams.x;
        float lightH = u_lightingParams.y;
        float noise_exp = u_lightingParams.z;
        float ditherN = u_lightingParams.w;

        const float lightIntensity = 1.5;

        vec2 delta = fragCoord - lightP;
        vec3 L = vec3(delta, lightH);
        float dist = length(L);
        L = normalize(L);

        vec3 N = vec3(0.0, 0.0, 1.0);
        float diff = max(dot(N, L), 0.0);
        vec3 lighting = (ambientStr + diffuseStr * diff) * lightCol;

        if (dist >= radius) {
            return half4(0.0, 0.0, 0.0, 0.0);
        }

        float att = smoothstep(1.0, 0.0, dist / radius) * step(dist, radius);

        lighting *= att * lightIntensity * intensity;
        float alpha = clamp(luminance(lighting), 0.0, 1.0);

        float postOn = max(step(0.001, noise_exp), step(0.001, ditherN));
        vec3 postLighting = lighting;
        float postAlpha = alpha;

        float noiseOn = step(0.001, noise_exp);
        vec2 uv_pos = fragCoord * 9.259e-4;
        float n = clamp((noise(uv_pos) - 0.5) * noise_exp + 0.5, 0.0, 1.0);
        float mask = max3(postLighting);
        float fadeAlpha = clamp(softLight(n, mask), 0.0, 1.0);
        float noiseDelta = clamp(abs(fadeAlpha - mask), 0.0, 1.0);
        postLighting += vec3(noiseDelta) * noiseOn;

        float ditherOn = step(0.001, ditherN);
        float d = dither(fragCoord, ditherN);
        postLighting += vec3(d) * ditherOn;
        postAlpha = mix(postAlpha, clamp(postAlpha + d, 0.0, 1.0), ditherOn);

        lighting = mix(lighting, postLighting, postOn);
        alpha = mix(alpha, postAlpha, postOn);

        return half4(lighting, alpha);
    }
"""

/**
 * Alai SpotLight parameter structure.
 */
data class SpotLightParams(
    val blendMode: AndroidBlendMode,
    val startIntensity: Float,
    val endIntensity: Float,
    val startRadius: Float,
    val endRadius: Float,
    val lightHeight: Float,
    val ambientStrength: Float,
    val diffuseStrength: Float,
    val ditherN: Float,
    val noise: Float,
)

/**
 * Surface presets for Alai SpotLight light/dark tables.
 */
enum class SpotLightPreset {
    /** QS tiles, compact cards, buttons (TYPE_TRANSLUCENT_SMALL_1) */
    TRANSLUCENT_SMALL,
    /** QS sliders, media cards, expanded Island cards (TYPE_TRANSLUCENT_MEDIUM_2) */
    TRANSLUCENT_MEDIUM,
    /** Large notification cards (TYPE_TRANSLUCENT_LARGE_1) */
    TRANSLUCENT_LARGE,
    /** Shade/keyguard notification cards (COS 17 TYPE_TRANSPARENT_MEDIUM_1 light-wrapped) */
    NOTIFICATION_CARD,
    /** Status bar / Now Bar capsule pills (TYPE_CAPSULE_2) */
    CAPSULE,
    /** Lockscreen PIN keypad circular buttons (TYPE_CIRCLE_1) */
    CIRCLE,
    ;

    fun resolve(isDark: Boolean): SpotLightParams =
        when (this) {
            TRANSLUCENT_SMALL -> if (isDark) SMALL_DARK else SMALL_LIGHT
            TRANSLUCENT_MEDIUM -> if (isDark) MEDIUM_DARK else MEDIUM_LIGHT
            TRANSLUCENT_LARGE -> if (isDark) LARGE_DARK else LARGE_LIGHT
            NOTIFICATION_CARD -> if (isDark) NOTIFICATION_CARD_DARK else NOTIFICATION_CARD_LIGHT
            CAPSULE -> if (isDark) CAPSULE_DARK else CAPSULE_LIGHT
            CIRCLE -> CIRCLE_BOTH
        }

    companion object {
        private val SMALL_DARK = SpotLightParams(AndroidBlendMode.OVERLAY, 0.0f, 0.2f, 100.0f, 500.0f, 200.0f, 0.4f, 0.4f, 0.0f, 0.08f)
        private val SMALL_LIGHT = SpotLightParams(AndroidBlendMode.OVERLAY, 0.0f, 0.4f, 100.0f, 500.0f, 200.0f, 0.4f, 0.4f, 0.0f, 0.08f)
        private val MEDIUM_DARK = SpotLightParams(AndroidBlendMode.OVERLAY, 0.0f, 0.3f, 100.0f, 500.0f, 200.0f, 0.4f, 0.4f, 0.0f, 0.08f)
        private val MEDIUM_LIGHT = SpotLightParams(AndroidBlendMode.OVERLAY, 0.0f, 0.4f, 100.0f, 500.0f, 200.0f, 0.4f, 0.4f, 0.0f, 0.08f)
        private val LARGE_DARK = SpotLightParams(AndroidBlendMode.OVERLAY, 0.0f, 0.25f, 100.0f, 800.0f, 200.0f, 0.4f, 0.4f, 0.0f, 0.08f)
        private val LARGE_LIGHT = SpotLightParams(AndroidBlendMode.OVERLAY, 0.0f, 0.6f, 100.0f, 800.0f, 200.0f, 0.4f, 0.4f, 0.0f, 0.08f)
        private val NOTIFICATION_CARD_DARK = SpotLightParams(AndroidBlendMode.OVERLAY, 0.0f, 0.65f, 100.0f, 500.0f, 200.0f, 0.4f, 0.4f, 0.0f, 0.08f)
        private val NOTIFICATION_CARD_LIGHT = SpotLightParams(AndroidBlendMode.OVERLAY, 0.0f, 0.70f, 100.0f, 500.0f, 200.0f, 0.4f, 0.4f, 0.0f, 0.08f)
        private val CAPSULE_DARK = SpotLightParams(AndroidBlendMode.PLUS, 0.0f, 0.15f, 100.0f, 500.0f, 200.0f, 0.4f, 0.4f, 0.0f, 0.1f)
        private val CAPSULE_LIGHT = SpotLightParams(AndroidBlendMode.OVERLAY, 0.0f, 1.0f, 100.0f, 500.0f, 200.0f, 0.4f, 0.4f, 1.0f, 0.3f)
        private val CIRCLE_BOTH = SpotLightParams(AndroidBlendMode.PLUS, 0.0f, 0.2f, 100.0f, 600.0f, 200.0f, 0.1f, 0.5f, 0.0f, 0.0f)
    }
}

private val sSpotLightShader =
    object : ThreadLocal<RuntimeShader>() {
        override fun initialValue(): RuntimeShader = RuntimeShader(ALAI_SPOTLIGHT_AGSL)
    }

internal fun sharedSpotLightShader(): RuntimeShader = sSpotLightShader.get()!!

/**
 * Returns whether system window blur is currently active.
 * Touch-point illumination is strictly gated on system blur being turned on.
 */
fun isSystemBlurActive(context: Context): Boolean {
    val state = AxBlurCustomization.getInstance(context).state
    return !state.windowBlursDisabled && !(state.radiusEnabled && state.radiusDp <= 0f)
}

internal fun isDarkTheme(context: Context): Boolean =
    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

@Composable
fun rememberSystemBlurActive(): Boolean {
    val context = LocalContext.current
    val customization = remember(context) { AxBlurCustomization.getInstance(context) }
    var active by remember(customization, context) { mutableStateOf(isSystemBlurActive(context)) }
    DisposableEffect(customization, context) {
        val listener = Runnable { active = isSystemBlurActive(context) }
        customization.addListener(listener)
        onDispose { customization.removeListener(listener) }
    }
    return active
}

/**
 * Alai Compose SpotLight touch-point illumination modifier.
 *
 * Passively tracks finger press/drag on [PointerEventPass.Initial] without consuming events and
 * renders the hardware-accelerated AGSL 3D point-light shader clipped to [shape].
 * Completely inactive (zero pointer/draw overhead) when [enabled] is false.
 */
@Composable
fun Modifier.touchPointIllumination(
    shape: Shape = RoundedCornerShape(24.dp),
    preset: SpotLightPreset = SpotLightPreset.TRANSLUCENT_SMALL,
    enabled: Boolean = rememberSystemBlurActive(),
    squishiness: (() -> Float)? = null,
): Modifier {
    if (!enabled) return this

    val isDark =
        (LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    val params = remember(preset, isDark) { preset.resolve(isDark) }
    val scope = rememberCoroutineScope()
    val state = remember { AlaiSpotLightState() }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val clipPath = remember { Path() }

    return this
        .pointerInput(state) {
            val touchSlop = viewConfiguration.touchSlop
            awaitPointerEventScope {
                var activePointerId = -1L
                var downPos = Offset.Zero
                var cancelledUntilUp = false
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val changes = event.changes
                        if (cancelledUntilUp) {
                            if (changes.none { it.pressed }) {
                                cancelledUntilUp = false
                            }
                            continue
                        }
                        if (activePointerId == -1L) {
                            val down = changes.firstOrNull { it.pressed }
                            if (down != null) {
                                activePointerId = down.id.value
                                downPos = down.position
                                state.onDown(down.position, scope)
                            }
                        } else {
                            val tracked = changes.firstOrNull { it.id.value == activePointerId }
                            if (tracked == null || !tracked.pressed) {
                                activePointerId = -1L
                                state.onUp(scope)
                            } else {
                                state.onMove(tracked.position, scope)
                                val mainEvent = awaitPointerEvent(PointerEventPass.Main)
                                val mainTracked =
                                    mainEvent.changes.firstOrNull { it.id.value == activePointerId }
                                val dx = tracked.position.x - downPos.x
                                val dy = tracked.position.y - downPos.y
                                val parentHijacked =
                                    mainTracked == null ||
                                        !mainTracked.pressed ||
                                        (mainTracked.isConsumed &&
                                            kotlin.math.hypot(dx, dy) > touchSlop)
                                if (parentHijacked) {
                                    activePointerId = -1L
                                    if (mainEvent.changes.any { it.pressed }) {
                                        cancelledUntilUp = true
                                    }
                                    state.onUp(scope)
                                }
                            }
                        }
                    }
                } finally {
                    if (activePointerId != -1L) {
                        activePointerId = -1L
                        state.onUp(scope)
                    }
                }
            }
        }
        .drawWithContent {
            drawContent()
            val progress = state.progress.floatValue.coerceIn(0f, 1f)
            if (progress <= 0.001f || size.width <= 1f || size.height <= 1f) {
                return@drawWithContent
            }
            val effectiveHeight =
                squishiness?.let { (size.height * it()).roundToInt().toFloat() } ?: size.height
            if (effectiveHeight <= 1f) return@drawWithContent
            val top = if (squishiness != null) ((size.height - effectiveHeight) * 0.5f) else 0f
            val targetSize = Size(size.width, effectiveHeight)
            val outline = shape.createOutline(targetSize, layoutDirection, this)

            val intensity =
                params.startIntensity + (params.endIntensity - params.startIntensity) * progress
            var radius =
                params.startRadius + (params.endRadius - params.startRadius) * progress
            if (state.isExtinguishing) {
                val extraRadius = params.endRadius * 2.0f
                radius += (1.0f - progress) * extraRadius
            }

            val lx = state.lightX.floatValue
            val ly = state.lightY.floatValue - top

            val shader = sharedSpotLightShader()
            shader.setFloatUniform("resolution", targetSize.width, targetSize.height)
            shader.setFloatUniform("u_lightPosAndHeight", lx, ly, radius, intensity)
            shader.setFloatUniform(
                "u_lightColorAndAmbient",
                1.0f,
                1.0f,
                1.0f,
                params.ambientStrength,
            )
            shader.setFloatUniform(
                "u_lightingParams",
                params.diffuseStrength,
                params.lightHeight,
                params.noise,
                params.ditherN,
            )
            paint.shader = shader
            paint.blendMode = params.blendMode

            clipPath.reset()
            clipPath.addOutline(outline)

            translate(top = top) {
                clipPath(clipPath) {
                    drawIntoCanvas { canvas ->
                        if (canvas.nativeCanvas.isHardwareAccelerated) {
                            canvas.nativeCanvas.drawPaint(paint)
                        }
                    }
                }
            }
        }
}

private class AlaiSpotLightState {
    val progress = mutableFloatStateOf(0f)
    val lightX = mutableFloatStateOf(0f)
    val lightY = mutableFloatStateOf(0f)
    var isExtinguishing = false

    private var isPressed = false
    private var progressVel = 0f
    private var targetProgress = 0f
    private var glowOmega = GLOW_APPEAR_OMEGA
    private var lightXVel = 0f
    private var lightYVel = 0f
    private var targetX = 0f
    private var targetY = 0f
    private var animJob: Job? = null

    fun onDown(position: Offset, scope: CoroutineScope) {
        isPressed = true
        isExtinguishing = false
        lightX.floatValue = position.x
        lightY.floatValue = position.y
        targetX = position.x
        targetY = position.y
        lightXVel = 0f
        lightYVel = 0f
        targetProgress = 1f
        glowOmega = GLOW_APPEAR_OMEGA
        ensureRunning(scope)
    }

    fun onMove(position: Offset, scope: CoroutineScope) {
        targetX = position.x
        targetY = position.y
        ensureRunning(scope)
    }

    fun onUp(scope: CoroutineScope) {
        isPressed = false
        isExtinguishing = true
        targetProgress = 0f
        glowOmega = GLOW_EXTINGUISH_OMEGA
        ensureRunning(scope)
    }

    private fun ensureRunning(scope: CoroutineScope) {
        if (animJob?.isActive == true) return
        animJob =
            scope.launch {
                var lastNanos = 0L
                while (true) {
                    val nowNanos = withFrameNanos { it }
                    val dt =
                        if (lastNanos == 0L) 0.016f
                        else ((nowNanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = nowNanos

                    stepCriticallyDamped(
                        progress.floatValue,
                        progressVel,
                        targetProgress,
                        glowOmega,
                        dt,
                    ) { v, vel ->
                        progress.floatValue = v.coerceIn(0f, 1f)
                        progressVel = vel
                    }
                    stepUnderdamped(
                        lightX.floatValue,
                        lightXVel,
                        targetX,
                        FOLLOW_OMEGA,
                        FOLLOW_ZETA,
                        dt,
                    ) { v, vel ->
                        lightX.floatValue = v
                        lightXVel = vel
                    }
                    stepUnderdamped(
                        lightY.floatValue,
                        lightYVel,
                        targetY,
                        FOLLOW_OMEGA,
                        FOLLOW_ZETA,
                        dt,
                    ) { v, vel ->
                        lightY.floatValue = v
                        lightYVel = vel
                    }

                    val moving =
                        abs(targetX - lightX.floatValue) > 0.25f ||
                            abs(targetY - lightY.floatValue) > 0.25f ||
                            abs(lightXVel) > 1f ||
                            abs(lightYVel) > 1f
                    val glowSettled =
                        abs(targetProgress - progress.floatValue) < 0.002f &&
                            abs(progressVel) < 0.01f
                    if (!moving && glowSettled) {
                        progress.floatValue = targetProgress
                        progressVel = 0f
                        lightX.floatValue = targetX
                        lightY.floatValue = targetY
                        lightXVel = 0f
                        lightYVel = 0f
                        if (!isPressed) {
                            isExtinguishing = false
                        }
                        break
                    }
                }
            }
    }

    private inline fun stepCriticallyDamped(
        current: Float,
        velocity: Float,
        target: Float,
        omega: Float,
        dt: Float,
        onResult: (Float, Float) -> Unit,
    ) {
        val diff = current - target
        val decay = exp(-omega * dt)
        val newDiff = (diff + (velocity + omega * diff) * dt) * decay
        val newVel = (velocity - (velocity + omega * diff) * omega * dt) * decay
        onResult(target + newDiff, newVel)
    }

    private inline fun stepUnderdamped(
        current: Float,
        velocity: Float,
        target: Float,
        omega: Float,
        zeta: Float,
        dt: Float,
        onResult: (Float, Float) -> Unit,
    ) {
        val diff = current - target
        val omegaD = omega * sqrt(1f - zeta * zeta)
        val decay = exp(-zeta * omega * dt)
        val cosTerm = cos(omegaD * dt)
        val sinTerm = sin(omegaD * dt)
        val b = (velocity + zeta * omega * diff) / omegaD
        val newDiff = (diff * cosTerm + b * sinTerm) * decay
        val newVel =
            ((b * omegaD - diff * zeta * omega) * cosTerm -
                (diff * omegaD + b * zeta * omega) * sinTerm) * decay
        onResult(target + newDiff, newVel)
    }

    companion object {
        // Alai SpotLight spring omegas: omega = 2 * pi / response
        private const val GLOW_APPEAR_OMEGA = (2.0 * PI / 0.15).toFloat()
        private const val GLOW_EXTINGUISH_OMEGA = (2.0 * PI / 0.40).toFloat()
        private const val FOLLOW_OMEGA = (2.0 * PI / 0.12).toFloat()
        private const val FOLLOW_ZETA = 0.88f
    }
}
