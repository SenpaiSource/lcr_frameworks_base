/*
 * Copyright (C) 2026 Alai-CLO
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.common.ui.elasticity

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Alai touch elasticity physics: hyperbolic rubber-band translation, adaptive area scaling,
 * area-preserving squash/stretch deformation, and ColorOS 17 analytical blended spring math.
 */
object AlaiElasticity {
    const val SETTING_KEY = "alai_elasticity_enabled"

    const val DEAD_ZONE_DP = 5.0f
    const val CAPSULE_DEAD_ZONE_PX = 8.0f
    const val CAPSULE_TRANS_X_CURVE_RATIO = 0.5f
    const val BASE_MAX_SCALE = 1.2f
    const val MIN_ADAPTIVE_SCALE = 1.03f
    const val AREA_THRESHOLD_PX = 38416
    const val K1 = 350000.0
    const val K2 = 15.0

    const val MAX_STRETCH_DISTANCE_DP = 28.0f
    const val PIN_ENLARGE_SCALE = 1.17f
    const val PIN_RUBBER_CURVE_RATIO = 0.05f
    const val MAX_DEFORM_RUBBER_DISTANCE_DP = 150.0f
    const val DEFORM_RUBBER_CURVE_RATIO = 0.55f

    // Spring conversions: stiffness = (2 * pi / response)^2, COS 17 ji.java uses damping = 1 - bounce
    // (NumPadJellyController constants below keep pre-halved legacy ratios for key feel continuity)
    val PRESS_STIFFNESS = ((2.0 * PI / 0.25).let { it * it }).toFloat()
    val ENLARGE_PRESS_STIFFNESS = ((2.0 * PI / 0.20).let { it * it }).toFloat()
    const val ENLARGE_PRESS_DAMPING_RATIO = 1.0f
    val ENLARGE_RELEASE_STIFFNESS = ((2.0 * PI / 0.45).let { it * it }).toFloat()
    const val ENLARGE_RELEASE_DAMPING_RATIO = 0.65f
    val DRAG_STIFFNESS = ((2.0 * PI / 0.15).let { it * it }).toFloat()
    const val DRAG_DAMPING_RATIO = 0.925f
    val RELEASE_STIFFNESS = ((2.0 * PI / 0.42).let { it * it }).toFloat()
    const val RELEASE_DAMPING_RATIO = 0.675f

    fun isEnabled(context: Context): Boolean =
        Settings.System.getIntForUser(
            context.contentResolver,
            SETTING_KEY,
            1,
            UserHandle.USER_CURRENT,
        ) != 0

    /** Hyperbolic rubber-band curve: sign(d) * (1 - 1 / ((|d| * k / max) + 1)) * max. */
    fun rubberBand(delta: Float, curveRatio: Float, maxDistPx: Float): Float {
        if (maxDistPx <= 0f) return 0f
        return sign(delta) * (1f - (1f / (((abs(delta) * curveRatio) / maxDistPx) + 1f))) * maxDistPx
    }

    /** Area- and aspect-ratio-adaptive maximum elastic deformation scale. */
    fun computeMaxScale(widthPx: Float, heightPx: Float): Float {
        val area = (widthPx * heightPx).toInt()
        val maxDim = max(widthPx, heightPx)
        val minDim = min(widthPx, heightPx)
        if (area <= AREA_THRESHOLD_PX || minDim <= 0f) {
            return BASE_MAX_SCALE
        }
        val aspectTerm = (K2 / 1000.0) * ((maxDim / minDim) - 1.0)
        val areaTerm = (K1 / 1_000_000.0) * ln(area.toDouble() / AREA_THRESHOLD_PX.toDouble())
        val attenuation = 1.0 - min(aspectTerm + areaTerm, 1.0)
        return max(
            ((BASE_MAX_SCALE - MIN_ADAPTIVE_SCALE) * attenuation.toFloat()) + MIN_ADAPTIVE_SCALE,
            MIN_ADAPTIVE_SCALE,
        )
    }

    /**
     * Area-preserving squash/stretch deformation with COS 17 log-space directional blending
     * across both axes up to [computeMaxScale].
     */
    fun computeDeformScale(
        deltaX: Float,
        deltaY: Float,
        widthPx: Float,
        heightPx: Float,
        density: Float,
    ): Pair<Float, Float> {
        val absX = abs(deltaX)
        val absY = abs(deltaY)
        val sum = absX + absY
        val maxDeformPx = MAX_DEFORM_RUBBER_DISTANCE_DP * density
        if (maxDeformPx <= 0f || sum <= 0.5f) {
            return 1f to 1f
        }
        val maxScale = computeMaxScale(widthPx, heightPx)
        val ratioX = rubberBand(absX, DEFORM_RUBBER_CURVE_RATIO, maxDeformPx) / maxDeformPx
        val sx1 = 1f + (maxScale - 1f) * ratioX
        val sy1 = if (sx1 > 0f) 1f / sx1 else 1f
        val ratioY = rubberBand(absY, DEFORM_RUBBER_CURVE_RATIO, maxDeformPx) / maxDeformPx
        val sy2 = 1f + (maxScale - 1f) * ratioY
        val sx2 = if (sy2 > 0f) 1f / sy2 else 1f
        if (absY <= 0f) {
            return sx1 to sy1
        }
        if (absX <= 0f) {
            return sx2 to sy2
        }
        val wX = absX / sum
        val wY = absY / sum
        return exp(wX * ln(sx1) + wY * ln(sx2)) to exp(wX * ln(sy1) + wY * ln(sy2))
    }
}

/**
 * Analytical damped harmonic oscillator with smooth response-time blending on mid-flight
 * retargeting, ported from ColorOS 17 SpringValueCalculator.
 */
class AlaiBlendedSpring(
    initialValue: Float = 0f,
    private var response: Float = 0.32f,
    private var bounce: Float = 0.0f,
    private val minVisibleChange: Float = 0.001f,
) {
    var value: Float = initialValue
        private set
    var velocity: Float = 0f
        private set
    var target: Float = initialValue
        private set
    var isFinished: Boolean = true
        private set

    private var currentResponse: Double = response.coerceAtLeast(MIN_RESPONSE).toDouble()
    private var finalResponse: Double = currentResponse
    private var remainingBlendNanos: Long = 0L
    private var dampingRatio: Double = (1f - bounce).coerceAtLeast(MIN_DAMPING).toDouble()
    private var naturalFreq: Double = 0.0
    private var dampedFreq: Double = 0.0
    private var gammaHigh: Double = 0.0
    private var gammaLow: Double = 0.0
    private var overdamped: Boolean = false

    init {
        updateParameters()
    }

    fun snapTo(newValue: Float) {
        value = newValue
        target = newValue
        velocity = 0f
        remainingBlendNanos = 0L
        currentResponse = finalResponse
        updateParameters()
        isFinished = true
    }

    fun animateTo(
        newTarget: Float,
        newResponse: Float = response,
        newBounce: Float = bounce,
        blendDurationNanos: Long = 0L,
        initialVelocity: Float? = null,
    ) {
        val nextResponse = newResponse.coerceAtLeast(MIN_RESPONSE).toDouble()
        val nextDamping = (1f - newBounce).coerceAtLeast(MIN_DAMPING).toDouble()
        if (initialVelocity != null) {
            velocity = initialVelocity
        }
        val responseChanged = abs(nextResponse - currentResponse) > 1e-4
        if (blendDurationNanos > 0L && responseChanged && !isFinished) {
            finalResponse = nextResponse
            remainingBlendNanos = blendDurationNanos
        } else {
            currentResponse = nextResponse
            finalResponse = nextResponse
            remainingBlendNanos = 0L
        }
        response = newResponse
        bounce = newBounce
        dampingRatio = nextDamping
        target = newTarget
        updateParameters()
        isFinished = false
    }

    fun step(dtNanos: Long): Boolean {
        if (isFinished) return false
        val clampedNanos = dtNanos.coerceIn(0L, MAX_STEP_NANOS)
        val dt = clampedNanos / 1_000_000_000.0
        if (dt > 0.0) {
            if (remainingBlendNanos > 0L) {
                if (clampedNanos < remainingBlendNanos) {
                    val frac = clampedNanos.toDouble() / remainingBlendNanos.toDouble()
                    currentResponse += (finalResponse - currentResponse) * frac
                    remainingBlendNanos -= clampedNanos
                } else {
                    currentResponse = finalResponse
                    remainingBlendNanos = 0L
                }
                if (currentResponse < MIN_RESPONSE) currentResponse = MIN_RESPONSE.toDouble()
                updateParameters()
            }

            val disp = value.toDouble() - target.toDouble()
            val vel = velocity.toDouble()
            val newDisp: Double
            val newVel: Double
            if (overdamped) {
                val c2 = (gammaLow * disp - vel) / (gammaLow - gammaHigh)
                val c1 = disp - c2
                val e1 = exp(gammaLow * dt)
                val e2 = exp(gammaHigh * dt)
                newDisp = c1 * e1 + c2 * e2
                newVel = c1 * gammaLow * e1 + c2 * gammaHigh * e2
            } else {
                val wdDt = dampedFreq * dt
                val s = sin(wdDt)
                val c = cos(wdDt)
                val sOverWd = if (dampedFreq < 1e-9) dt else s / dampedFreq
                val negZeta = -dampingRatio
                val decay = exp(negZeta * naturalFreq * dt)
                val term = dampingRatio * naturalFreq * disp + vel
                newDisp = (disp * c + term * sOverWd) * decay
                newVel = (term * c - dampedFreq * s * disp) * decay + negZeta * naturalFreq * newDisp
            }
            value = (newDisp + target.toDouble()).toFloat()
            velocity = newVel.toFloat()
        }

        val threshold = minVisibleChange.toDouble()
        if (abs(value.toDouble() - target.toDouble()) < threshold &&
            abs(velocity.toDouble()) < threshold * 10.0
        ) {
            value = target
            velocity = 0f
            remainingBlendNanos = 0L
            currentResponse = finalResponse
            updateParameters()
            isFinished = true
            return false
        }
        return true
    }

    private fun updateParameters() {
        val omega = (2.0 * PI) / currentResponse.coerceAtLeast(MIN_RESPONSE.toDouble())
        naturalFreq = omega
        val z = dampingRatio
        if (z <= 1.0) {
            overdamped = false
            gammaHigh = 0.0
            gammaLow = 0.0
            val disc = max(0.0, 1.0 - z * z)
            dampedFreq = omega * sqrt(disc)
        } else {
            overdamped = true
            val root = sqrt(z * z - 1.0)
            gammaHigh = omega * (-z + root)
            gammaLow = omega * (-z - root)
            dampedFreq = 0.0
        }
    }

    companion object {
        private const val MIN_RESPONSE = 0.01f
        private const val MIN_DAMPING = 0.01f
        private const val MAX_STEP_NANOS = 50_000_000L
    }
}

private object AlaiElasticityState {
    private val listeners = LinkedHashSet<(Boolean) -> Unit>()
    private var appContext: Context? = null
    private var cachedEnabled: Boolean = true
    private var registered: Boolean = false
    private val observer =
        object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                val ctx = appContext ?: return
                val next = AlaiElasticity.isEnabled(ctx)
                if (next == cachedEnabled) return
                cachedEnabled = next
                for (listener in listeners) {
                    listener(next)
                }
            }
        }

    fun subscribe(context: Context, listener: (Boolean) -> Unit): Boolean {
        val ctx = appContext ?: context.applicationContext.also { appContext = it }
        if (!registered) {
            cachedEnabled = AlaiElasticity.isEnabled(ctx)
            ctx.contentResolver.registerContentObserver(
                Settings.System.getUriFor(AlaiElasticity.SETTING_KEY),
                false,
                observer,
                UserHandle.USER_ALL,
            )
            registered = true
        }
        listeners.add(listener)
        return cachedEnabled
    }

    fun unsubscribe(listener: (Boolean) -> Unit) {
        if (!listeners.remove(listener) || listeners.isNotEmpty() || !registered) return
        appContext?.contentResolver?.unregisterContentObserver(observer)
        registered = false
    }
}

@Composable
fun rememberAlaiElasticityEnabled(): Boolean {
    val context = LocalContext.current
    var enabled by remember(context) { mutableStateOf(AlaiElasticity.isEnabled(context)) }
    DisposableEffect(context) {
        val listener: (Boolean) -> Unit = { enabled = it }
        enabled = AlaiElasticityState.subscribe(context, listener)
        onDispose { AlaiElasticityState.unsubscribe(listener) }
    }
    return enabled
}

/**
 * Stock ColorOS 17 QS tile/card press feedback: passive instant scale-down on ACTION_DOWN
 * with spring rebound on UP, cancel, touch-slop exit, or parent scroll intercept.
 * Never consumes pointer events and never conflicts with QS paging or swipes.
 */
@Composable
fun Modifier.alaiPressScale(
    enabled: Boolean = rememberAlaiElasticityEnabled(),
    pressScale: Float = 0.94f,
): Modifier {
    if (!enabled) return this
    val scope = rememberCoroutineScope()
    val state = remember { PressScaleState() }
    val currentPressScale by rememberUpdatedState(pressScale)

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
                            val down = changes.firstOrNull { it.pressed } ?: continue
                            activePointerId = down.id.value
                            downPos = down.position
                            state.onDown(currentPressScale, scope)
                        } else {
                            val tracked = changes.firstOrNull { it.id.value == activePointerId }
                            if (tracked == null || !tracked.pressed) {
                                activePointerId = -1L
                                state.onRelease(scope)
                                continue
                            }
                            val movedPastSlop =
                                hypot(
                                    tracked.position.x - downPos.x,
                                    tracked.position.y - downPos.y,
                                ) > touchSlop
                            if (movedPastSlop) {
                                activePointerId = -1L
                                cancelledUntilUp = true
                                state.onRelease(scope)
                                continue
                            }
                            val mainEvent = awaitPointerEvent(PointerEventPass.Main)
                            val mainTracked =
                                mainEvent.changes.firstOrNull { it.id.value == activePointerId }
                            if (mainTracked == null || !mainTracked.pressed || mainTracked.isConsumed) {
                                activePointerId = -1L
                                if (mainEvent.changes.any { it.pressed }) {
                                    cancelledUntilUp = true
                                }
                                state.onRelease(scope)
                            }
                        }
                    }
                } finally {
                    if (activePointerId != -1L) {
                        activePointerId = -1L
                        state.onRelease(scope)
                    }
                }
            }
        }
        .graphicsLayer {
            val s = state.scale.floatValue
            scaleX = s
            scaleY = s
        }
}

private class PressScaleState {
    val scale = mutableFloatStateOf(1f)
    private val spring = AlaiBlendedSpring(initialValue = 1f, response = 0.22f, bounce = 0f)
    private var animJob: Job? = null

    fun onDown(targetScale: Float, scope: CoroutineScope) {
        spring.animateTo(
            newTarget = targetScale,
            newResponse = PRESS_RESPONSE,
            newBounce = 0f,
            blendDurationNanos = BLEND_NANOS,
        )
        ensureRunning(scope)
    }

    fun onRelease(scope: CoroutineScope) {
        spring.animateTo(
            newTarget = 1f,
            newResponse = RELEASE_RESPONSE,
            newBounce = RELEASE_BOUNCE,
            blendDurationNanos = BLEND_NANOS,
        )
        ensureRunning(scope)
    }

    private fun ensureRunning(scope: CoroutineScope) {
        if (animJob?.isActive == true) return
        animJob =
            scope.launch {
                var lastNanos = 0L
                while (true) {
                    val nowNanos = withFrameNanos { it }
                    val dtNanos = if (lastNanos == 0L) 16_000_000L else (nowNanos - lastNanos)
                    lastNanos = nowNanos
                    val running = spring.step(dtNanos)
                    scale.floatValue = spring.value
                    if (!running) break
                }
            }
    }

    companion object {
        private const val PRESS_RESPONSE = 0.22f
        private const val RELEASE_RESPONSE = 0.34f
        private const val RELEASE_BOUNCE = 0.15f
        private const val BLEND_NANOS = 60_000_000L
    }
}

/**
 * Stock ColorOS 17 QS slider overscroll feedback: subtle hyperbolic rubber-band translation
 * and area-preserving stretch ONLY when dragging past the 0% or 100% boundary.
 */
@Composable
fun Modifier.alaiSliderOverscroll(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    vertical: Boolean,
    enabled: Boolean = rememberAlaiElasticityEnabled(),
): Modifier {
    if (!enabled) return this
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    val state = remember { SliderOverscrollState() }
    val currentValue by rememberUpdatedState(value)
    val currentRange by rememberUpdatedState(valueRange)
    val currentVertical by rememberUpdatedState(vertical)

    return this
        .pointerInput(state, density) {
            awaitPointerEventScope {
                var activePointerId = -1L
                var prevPos = Offset.Zero
                var overPullPx = 0f
                val maxPullPx = MAX_OVERSCROLL_DP * density
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val changes = event.changes
                        if (activePointerId == -1L) {
                            val down = changes.firstOrNull { it.pressed } ?: continue
                            activePointerId = down.id.value
                            prevPos = down.position
                            overPullPx = 0f
                        } else {
                            val tracked = changes.firstOrNull { it.id.value == activePointerId }
                            if (tracked == null || !tracked.pressed) {
                                activePointerId = -1L
                                overPullPx = 0f
                                state.release(scope)
                                continue
                            }
                            val delta = tracked.position - prevPos
                            prevPos = tracked.position
                            // Slider content is rotated -90deg for vertical, so local X is always the drag axis.
                            val dx = delta.x
                            val range = currentRange
                            val span = (range.endInclusive - range.start).coerceAtLeast(1e-4f)
                            val frac = ((currentValue - range.start) / span).coerceIn(0f, 1f)
                            val atStart = frac <= 0.002f
                            val atEnd = frac >= 0.998f
                            overPullPx =
                                when {
                                    atStart && dx < 0f -> overPullPx + dx
                                    atEnd && dx > 0f -> overPullPx + dx
                                    overPullPx < 0f && dx > 0f -> (overPullPx + dx).coerceAtMost(0f)
                                    overPullPx > 0f && dx < 0f -> (overPullPx + dx).coerceAtLeast(0f)
                                    !atStart && !atEnd -> 0f
                                    else -> overPullPx
                                }
                            if (abs(overPullPx) > 0.5f) {
                                val tx = AlaiElasticity.rubberBand(overPullPx, OVERSCROLL_RATIO, maxPullPx)
                                val pullRatio = abs(tx) / maxPullPx.coerceAtLeast(1f)
                                val stretch = 1f + (MAX_OVERSCROLL_SCALE - 1f) * pullRatio
                                val squash = 1f / stretch
                                state.drag(tx, stretch, squash, scope)
                            } else {
                                state.release(scope)
                            }
                        }
                    }
                } finally {
                    if (activePointerId != -1L) {
                        activePointerId = -1L
                        state.release(scope)
                    }
                }
            }
        }
        .graphicsLayer {
            val _v = currentVertical
            translationX = state.tx.floatValue
            scaleX = state.scaleX.floatValue
            scaleY = state.scaleY.floatValue
        }
}

private class SliderOverscrollState {
    val tx = mutableFloatStateOf(0f)
    val scaleX = mutableFloatStateOf(1f)
    val scaleY = mutableFloatStateOf(1f)
    private val txSpring = AlaiBlendedSpring(0f, response = 0.24f, bounce = 0.12f)
    private val sxSpring = AlaiBlendedSpring(1f, response = 0.24f, bounce = 0.12f)
    private val sySpring = AlaiBlendedSpring(1f, response = 0.24f, bounce = 0.12f)
    private var animJob: Job? = null

    fun drag(targetTx: Float, targetSx: Float, targetSy: Float, scope: CoroutineScope) {
        txSpring.animateTo(targetTx, newResponse = 0.14f, newBounce = 0.10f)
        sxSpring.animateTo(targetSx, newResponse = 0.14f, newBounce = 0.10f)
        sySpring.animateTo(targetSy, newResponse = 0.14f, newBounce = 0.10f)
        ensureRunning(scope)
    }

    fun release(scope: CoroutineScope) {
        if (txSpring.target == 0f && sxSpring.target == 1f && sySpring.target == 1f &&
            txSpring.isFinished && sxSpring.isFinished && sySpring.isFinished
        ) {
            return
        }
        txSpring.animateTo(0f, newResponse = 0.36f, newBounce = 0.18f, blendDurationNanos = 50_000_000L)
        sxSpring.animateTo(1f, newResponse = 0.36f, newBounce = 0.18f, blendDurationNanos = 50_000_000L)
        sySpring.animateTo(1f, newResponse = 0.36f, newBounce = 0.18f, blendDurationNanos = 50_000_000L)
        ensureRunning(scope)
    }

    private fun ensureRunning(scope: CoroutineScope) {
        if (animJob?.isActive == true) return
        animJob =
            scope.launch {
                var lastNanos = 0L
                while (true) {
                    val nowNanos = withFrameNanos { it }
                    val dtNanos = if (lastNanos == 0L) 16_000_000L else (nowNanos - lastNanos)
                    lastNanos = nowNanos
                    val r1 = txSpring.step(dtNanos)
                    val r2 = sxSpring.step(dtNanos)
                    val r3 = sySpring.step(dtNanos)
                    tx.floatValue = txSpring.value
                    scaleX.floatValue = sxSpring.value
                    scaleY.floatValue = sySpring.value
                    if (!r1 && !r2 && !r3) break
                }
            }
    }
}

private const val MAX_OVERSCROLL_DP = 10.0f
private const val OVERSCROLL_RATIO = 0.35f
private const val MAX_OVERSCROLL_SCALE = 1.05f
