/*
 * Copyright (C) 2026 Lunaris AOSP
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

package com.android.systemui.qs.panels.ui.compose

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.android.systemui.qs.AlaiQsMotion
import com.android.systemui.qs.LunarisQsMotion
import com.android.systemui.util.InteractionBoost
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private const val HALF_PI = (PI * 0.5).toFloat()
private const val LAYER_GAP_RATIO = 0.2f
private const val LAYER_GAP_DECAY = 0.9
private const val MAX_LAYERED_ROWS = 12
private const val MAX_ALAI_ROWS = 10
private const val MAX_SHADE_OVERSCROLL_DRAG_DP = 340f
private const val MAX_SHADE_OVERSCROLL_VISUAL_DP = 40f
private const val MAX_SCROLL_OVERSCROLL_DRAG_DP = 280f
private const val MAX_SCROLL_OVERSCROLL_VISUAL_DP = 44f
private const val MAX_PAGER_OVERSCROLL_DRAG_DP = 260f
private const val MAX_PAGER_OVERSCROLL_VISUAL_DP = 38f
private const val OVERSCROLL_REBOUND_DAMPING = 0.78f
private const val OVERSCROLL_REBOUND_STIFFNESS = 320f
private const val VELOCITY_UNIT_PX_PER_SEC = 6666f
private const val MAX_VELOCITY_PX_PER_SEC = 20000f

internal val LocalOnePlusQsVerticalPagerEdges =
    staticCompositionLocalOf<(() -> Pair<Boolean, Boolean>)?> { null }

internal val LocalAlaiQsHeaderMotion = staticCompositionLocalOf<OnePlusQsPanelMotion?> { null }

internal object OnePlusQsPhysics {
    private val GAP_FACTORS =
        FloatArray(MAX_LAYERED_ROWS + 1) { row ->
            if (row == 0) {
                1f
            } else {
                var cumulative = 1f
                for (i in 1..row) {
                    cumulative +=
                        if (i == 1) LAYER_GAP_RATIO
                        else (LAYER_GAP_RATIO * LAYER_GAP_DECAY.pow(i - 1)).toFloat()
                }
                cumulative
            }
        }

    fun dampedOverscroll(rawDragPx: Float, maxDragPx: Float, maxVisualPx: Float): Float {
        if (rawDragPx == 0f || maxDragPx <= 0f || maxVisualPx <= 0f) return 0f
        val dir = sign(rawDragPx)
        val fraction = (abs(rawDragPx) / maxDragPx).coerceIn(0f, 1f)
        return dir * maxVisualPx * sin(fraction * HALF_PI)
    }

    fun rawDragFromDamped(dampedPx: Float, maxDragPx: Float, maxVisualPx: Float): Float {
        if (dampedPx == 0f || maxDragPx <= 0f || maxVisualPx <= 0f) return 0f
        val dir = sign(dampedPx)
        val ratio = (abs(dampedPx) / maxVisualPx).coerceIn(0f, 0.9999f)
        return dir * maxDragPx * (asin(ratio) / HALF_PI)
    }

    fun gapFactorForRow(row: Int): Float {
        if (row <= 0) return 1f
        return GAP_FACTORS[row.coerceAtMost(MAX_LAYERED_ROWS)]
    }

    fun layeredRowOffset(row: Int, totalRows: Int, baseOffsetPx: Float): Float {
        if (baseOffsetPx == 0f) return 0f
        val effectiveRow =
            if (baseOffsetPx >= 0f) {
                row.coerceAtLeast(0)
            } else {
                (totalRows.coerceAtLeast(1) - 1 - row).coerceAtLeast(0)
            }
        return baseOffsetPx * gapFactorForRow(effectiveRow)
    }
}

private class AlaiQsRowState(initial: Float, rowIndex: Int) {
    val startScale = AlaiQsMotion.secondStartScale(rowIndex)
    val alpha = Animatable(initial, AlaiQsMotion.ALPHA_MIN_CHANGE)
    val scale = Animatable(if (initial >= 1f) 1f else startScale, AlaiQsMotion.VISIBILITY_THRESHOLD)
    val offset = Animatable(initial, AlaiQsMotion.VISIBILITY_THRESHOLD)
    var delaying by mutableStateOf(false)

    val isRunning: Boolean
        get() = delaying || alpha.isRunning || scale.isRunning || offset.isRunning
}

/**
 * Drives Alai opening/closing spring animations for QS elements and header items when MIUI QS
 * animation is disabled. Also preserves overflow state for spring overshoot.
 */
@Stable
internal class OnePlusQsPanelMotion(
    private val rawExpansion: () -> Float,
    private val swipingProvider: () -> Boolean,
    private val visibleProvider: () -> Boolean,
    private val resetSequenceProvider: () -> Int,
    initialExpanded: Boolean,
) {
    private val initial = if (initialExpanded) 1f else 0f
    internal val firstAlpha = Animatable(initial, AlaiQsMotion.ALPHA_MIN_CHANGE)
    internal val firstScale =
        Animatable(
            if (initialExpanded) 1f else AlaiQsMotion.FIRST_START_SCALE,
            AlaiQsMotion.VISIBILITY_THRESHOLD,
        )
    private val rows = Array(MAX_ALAI_ROWS) { index -> AlaiQsRowState(initial, index) }
    private var snapJob: Job? = null
    private var firstAnimJob: Job? = null
    private var secondAnimJob: Job? = null
    private var firstTargetVisible by mutableStateOf(initialExpanded)
    private var secondTargetVisible by mutableStateOf(initialExpanded)

    val expansion: Float
        get() = rawExpansion()

    val swiping: Boolean
        get() = swipingProvider()

    val visible: Boolean
        get() = visibleProvider()

    val resetSequence: Int
        get() = resetSequenceProvider()

    val isSettling: Boolean by derivedStateOf {
        firstAlpha.isRunning || firstScale.isRunning || rows.any { it.isRunning }
    }

    private fun closeAlphaCap(): Float {
        val e = AlaiQsMotion.clamp(expansion)
        return AlaiQsMotion.smoothStep((e - 0.04f) / 0.42f)
    }

    fun firstAlphaValue(): Float {
        val base = AlaiQsMotion.clamp(firstAlpha.value)
        return if (!firstTargetVisible) minOf(base, closeAlphaCap()) else base
    }

    fun firstScaleValue(): Float = firstScale.value.coerceIn(0.4f, 1.15f)

    fun rowAlphaValue(row: Int): Float {
        val base = AlaiQsMotion.clamp(rowAt(row).alpha.value)
        return if (!secondTargetVisible) minOf(base, closeAlphaCap()) else base
    }

    fun rowScaleValue(row: Int): Float = rowAt(row).scale.value.coerceIn(0.4f, 1.15f)

    fun rowOffsetProgress(row: Int): Float = rowAt(row).offset.value

    private fun rowAt(row: Int): AlaiQsRowState = rows[row.coerceIn(0, MAX_ALAI_ROWS - 1)]

    fun snapAll(scope: CoroutineScope, show: Boolean) {
        snapJob?.cancel()
        firstAnimJob?.cancel()
        secondAnimJob?.cancel()
        firstAnimJob = null
        secondAnimJob = null
        firstTargetVisible = show
        secondTargetVisible = show
        val targetAlpha = if (show) 1f else 0f
        val targetFirstScale = if (show) 1f else AlaiQsMotion.FIRST_START_SCALE
        snapJob =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                launch(start = CoroutineStart.UNDISPATCHED) { firstAlpha.snapTo(targetAlpha) }
                launch(start = CoroutineStart.UNDISPATCHED) { firstScale.snapTo(targetFirstScale) }
                for (i in rows.indices) {
                    val r = rows[i]
                    r.delaying = false
                    launch(start = CoroutineStart.UNDISPATCHED) { r.alpha.snapTo(targetAlpha) }
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        r.scale.snapTo(if (show) 1f else r.startScale)
                    }
                    launch(start = CoroutineStart.UNDISPATCHED) { r.offset.snapTo(targetAlpha) }
                }
            }
    }

    fun animateFirstElement(scope: CoroutineScope, show: Boolean, velocityPx: Float = 0f) {
        if (firstTargetVisible == show && (firstAlpha.isRunning || firstScale.isRunning)) return
        snapJob?.cancel()
        firstTargetVisible = show
        firstAnimJob?.cancel()
        val velFactor = AlaiQsMotion.mapVelocityToSpringS(velocityPx)
        val alphaSpec =
            AlaiQsMotion.firstAlphaSpring(show, velocityPx).toSpec(AlaiQsMotion.ALPHA_MIN_CHANGE)
        val scaleSpec =
            AlaiQsMotion.firstScaleSpring(show, velocityPx)
                .toSpec(AlaiQsMotion.VISIBILITY_THRESHOLD)
        val scaleVel = if (show && !firstScale.isRunning) 0.55f * velFactor else 0f
        firstAnimJob =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    firstAlpha.animateTo(if (show) 1f else 0f, alphaSpec)
                }
                launch(start = CoroutineStart.UNDISPATCHED) {
                    firstScale.animateTo(
                        if (show) 1f else AlaiQsMotion.FIRST_START_SCALE,
                        scaleSpec,
                        initialVelocity = scaleVel,
                    )
                }
            }
    }

    fun animateSecondElements(scope: CoroutineScope, show: Boolean, velocityPx: Float = 0f) {
        val anyRunning = rows.any { it.isRunning }
        if (secondTargetVisible == show && anyRunning) return
        snapJob?.cancel()
        val skipDelay = !show || anyRunning
        secondTargetVisible = show
        secondAnimJob?.cancel()
        val velFactor = AlaiQsMotion.mapVelocityToSpringS(velocityPx)
        val alphaSpec =
            AlaiQsMotion.secondAlphaSpring(show, velocityPx).toSpec(AlaiQsMotion.ALPHA_MIN_CHANGE)
        val targetAlpha = if (show) 1f else 0f
        secondAnimJob =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                for (i in rows.indices) {
                    val r = rows[i]
                    val scaleSpec =
                        AlaiQsMotion.secondScaleSpring(i, show, velocityPx)
                            .toSpec(AlaiQsMotion.VISIBILITY_THRESHOLD)
                    val offsetSpec =
                        AlaiQsMotion.secondOffsetYSpring(i, show, velocityPx)
                            .toSpec(AlaiQsMotion.VISIBILITY_THRESHOLD)
                    val scaleVel = if (show && !r.scale.isRunning) 0.55f * velFactor else 0f
                    val offsetVel = if (show && !r.offset.isRunning) 1.6f * velFactor else 0f
                    val delayMs = if (skipDelay) 0L else AlaiQsMotion.secondShowDelayMs(i)
                    if (delayMs > 0L) {
                        r.delaying = true
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            try {
                                delay(delayMs)
                            } finally {
                                r.delaying = false
                            }
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                r.alpha.animateTo(targetAlpha, alphaSpec)
                            }
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                r.scale.animateTo(
                                    if (show) 1f else r.startScale,
                                    scaleSpec,
                                    initialVelocity = scaleVel,
                                )
                            }
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                r.offset.animateTo(
                                    targetAlpha,
                                    offsetSpec,
                                    initialVelocity = offsetVel,
                                )
                            }
                        }
                    } else {
                        r.delaying = false
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            r.alpha.animateTo(targetAlpha, alphaSpec)
                        }
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            r.scale.animateTo(
                                if (show) 1f else r.startScale,
                                scaleSpec,
                                initialVelocity = scaleVel,
                            )
                        }
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            r.offset.animateTo(
                                targetAlpha,
                                offsetSpec,
                                initialVelocity = offsetVel,
                            )
                        }
                    }
                }
            }
    }
}

private fun AlaiQsMotion.SpringParameters.toSpec(threshold: Float): SpringSpec<Float> =
    spring(dampingRatio = dampingRatio, stiffness = stiffness, visibilityThreshold = threshold)

private data class AlaiQsMotionInput(
    val expansion: Float,
    val visible: Boolean,
    val swiping: Boolean,
    val resetSequence: Int,
)

@Composable
internal fun rememberOnePlusQsPanelMotion(
    expansion: () -> Float,
    isTracking: () -> Boolean = { false },
    visible: () -> Boolean,
    swiping: () -> Boolean = { false },
    resetSequence: () -> Int = { 0 },
): OnePlusQsPanelMotion {
    val currentExpansion by rememberUpdatedState(expansion)
    val currentVisible by rememberUpdatedState(visible)
    val currentSwiping by rememberUpdatedState(swiping)
    val currentResetSequence by rememberUpdatedState(resetSequence)
    val view = LocalView.current
    val motion =
        remember(view) {
            val initExp = currentExpansion().coerceIn(0f, 1f)
            OnePlusQsPanelMotion(
                rawExpansion = { currentExpansion() },
                swipingProvider = { currentSwiping() },
                visibleProvider = { currentVisible() },
                resetSequenceProvider = { currentResetSequence() },
                initialExpanded = initExp >= 0.999f || currentSwiping(),
            )
        }

    LaunchedEffect(motion) {
        snapshotFlow { motion.isSettling }
            .collectLatest { settling ->
                if (settling) {
                    while (true) {
                        InteractionBoost.request(650)
                        delay(450L)
                    }
                }
            }
    }
    LaunchedEffect(motion) {
        val visibilityState = AlaiQsMotion.QsVisibilityState()
        val initExp = motion.expansion.coerceIn(0f, 1f)
        if (initExp >= 0.999f || motion.swiping) {
            visibilityState.update(1f, true, motion.swiping, 0f)
        }
        var lastExp = initExp
        var lastTimeNs = System.nanoTime()
        var lastResetSeq = motion.resetSequence
        var estimatedVelPx = 0f

        snapshotFlow {
            AlaiQsMotionInput(
                expansion = motion.expansion.coerceIn(0f, 1f),
                visible = motion.visible,
                swiping = motion.swiping,
                resetSequence = motion.resetSequence,
            )
        }.collect { input ->
            val nowNs = System.nanoTime()
            val dtSec = ((nowNs - lastTimeNs) / 1_000_000_000f).coerceIn(0.004f, 0.1f)
            val delta = input.expansion - lastExp
            if (abs(delta) > 0.0001f) {
                val height =
                    maxOf(view.height, view.resources.displayMetrics.heightPixels).toFloat()
                val instantVel = ((delta / dtSec) * height).coerceIn(-20000f, 20000f)
                estimatedVelPx = estimatedVelPx * 0.4f + instantVel * 0.6f
            }
            lastExp = input.expansion
            lastTimeNs = nowNs

            if (input.resetSequence != lastResetSeq) {
                lastResetSeq = input.resetSequence
                visibilityState.reset()
                estimatedVelPx = 0f
                if (!input.swiping) {
                    motion.snapAll(this, show = false)
                }
            }

            if (input.swiping) {
                visibilityState.update(1f, true, true, 0f)
                motion.snapAll(this, show = true)
                return@collect
            }

            if (!input.visible || input.expansion <= 0.001f) {
                visibilityState.reset()
                estimatedVelPx = 0f
                motion.snapAll(this, show = false)
                return@collect
            }

            val prevFirst = visibilityState.firstVisible
            val prevSecond = visibilityState.secondVisible
            visibilityState.update(
                input.expansion,
                input.visible,
                false,
                estimatedVelPx,
            )
            if (visibilityState.firstVisible != prevFirst) {
                motion.animateFirstElement(this, visibilityState.firstVisible, estimatedVelPx)
            }
            if (visibilityState.secondVisible != prevSecond) {
                motion.animateSecondElements(this, visibilityState.secondVisible, estimatedVelPx)
            }
        }
    }
    return motion
}

@Stable
internal class OnePlusQsOverScrollState(
    private val scope: CoroutineScope,
    private val maxScrollDragPx: Float,
    private val maxScrollVisualPx: Float,
    private val maxShadeDragPx: Float,
    private val maxShadeVisualPx: Float,
    private val shadeOverScrollPx: () -> Float,
    private val isShadeActive: () -> Boolean,
    private val isScrollActive: () -> Boolean,
) {
    private val reboundAnim = Animatable(0f)
    private var activeScrollOffsetPx by mutableFloatStateOf(0f)
    private var rawScrollDragPx = 0f
    private var reboundJob: Job? = null

    val shadeDampedPx: Float
        get() {
            if (!isShadeActive()) return 0f
            val raw = shadeOverScrollPx()
            if (raw == 0f) return 0f
            return OnePlusQsPhysics.dampedOverscroll(raw, maxShadeDragPx, maxShadeVisualPx)
        }

    val totalOffsetPx: Float
        get() =
            (activeScrollOffsetPx + shadeDampedPx).coerceIn(
                -maxScrollVisualPx * 1.15f,
                maxScrollVisualPx * 1.15f,
            )

    val isOverscrolling: Boolean by derivedStateOf {
        abs(activeScrollOffsetPx) > 0.5f || abs(shadeDampedPx) > 0.5f
    }

    fun rowOverScrollY(row: Int, totalRows: Int): Float {
        val base = totalOffsetPx
        if (abs(base) < 0.05f) return 0f
        return OnePlusQsPhysics.layeredRowOffset(row, totalRows, base)
    }

    fun headerOverScrollY(): Float {
        val base = totalOffsetPx
        if (base <= 0.05f) return 0f
        return base * 0.55f
    }

    fun resetImmediate() {
        reboundJob?.cancel()
        reboundJob = null
        rawScrollDragPx = 0f
        activeScrollOffsetPx = 0f
    }

    fun createScrollConnection(
        scrollState: ScrollState,
        verticalPagerEdges: (() -> Pair<Boolean, Boolean>)? = null,
    ): NestedScrollConnection =
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || !isScrollActive()) return Offset.Zero
                val current = activeScrollOffsetPx
                if (abs(current) < 0.5f) return Offset.Zero
                val dy = available.y
                val unwindingDown = current > 0f && dy < 0f
                val unwindingUp = current < 0f && dy > 0f
                if (!unwindingDown && !unwindingUp) return Offset.Zero

                catchReboundIfNeeded()
                val previousRaw = rawScrollDragPx
                val updatedRaw = previousRaw + dy
                val crossedZero =
                    (previousRaw > 0f && updatedRaw <= 0f) ||
                        (previousRaw < 0f && updatedRaw >= 0f)
                return if (crossedZero) {
                    rawScrollDragPx = 0f
                    activeScrollOffsetPx = 0f
                    Offset(0f, -previousRaw)
                } else {
                    rawScrollDragPx = updatedRaw
                    activeScrollOffsetPx =
                        OnePlusQsPhysics.dampedOverscroll(
                            rawScrollDragPx,
                            maxScrollDragPx,
                            maxScrollVisualPx,
                        )
                    Offset(0f, dy)
                }
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source != NestedScrollSource.UserInput || !isScrollActive()) return Offset.Zero
                val dy = available.y
                if (dy == 0f) return Offset.Zero

                val (allowTop, allowBottom) = verticalPagerEdges?.invoke() ?: (true to true)
                val atTopPullDown = allowTop && dy > 0f && scrollState.value == 0
                val atBottomPullUp =
                    allowBottom &&
                        dy < 0f &&
                        scrollState.maxValue > 0 &&
                        scrollState.value >= scrollState.maxValue
                if (!atTopPullDown && !atBottomPullUp) return Offset.Zero

                catchReboundIfNeeded()
                rawScrollDragPx =
                    (rawScrollDragPx + dy).coerceIn(-maxScrollDragPx, maxScrollDragPx)
                activeScrollOffsetPx =
                    OnePlusQsPhysics.dampedOverscroll(
                        rawScrollDragPx,
                        maxScrollDragPx,
                        maxScrollVisualPx,
                    )
                return Offset(0f, dy)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (abs(activeScrollOffsetPx) > 0.5f) {
                    launchRebound(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (reboundJob?.isActive != true && abs(activeScrollOffsetPx) > 0.5f) {
                    launchRebound(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }
        }

    private fun catchReboundIfNeeded() {
        if (reboundJob?.isActive == true) {
            reboundJob?.cancel()
            reboundJob = null
            rawScrollDragPx =
                OnePlusQsPhysics.rawDragFromDamped(
                    activeScrollOffsetPx,
                    maxScrollDragPx,
                    maxScrollVisualPx,
                )
        }
    }

    private fun launchRebound(velocityYPxPerSec: Float) {
        reboundJob?.cancel()
        val startOffset = activeScrollOffsetPx
        rawScrollDragPx = 0f
        val clampedVel =
            velocityYPxPerSec.coerceIn(-MAX_VELOCITY_PX_PER_SEC, MAX_VELOCITY_PX_PER_SEC)
        val scaledInitialVel = (clampedVel / VELOCITY_UNIT_PX_PER_SEC) * maxScrollVisualPx * 3.2f
        reboundJob =
            scope.launch {
                reboundAnim.snapTo(startOffset)
                reboundAnim.animateTo(
                    targetValue = 0f,
                    animationSpec =
                        spring(
                            dampingRatio = OVERSCROLL_REBOUND_DAMPING,
                            stiffness = OVERSCROLL_REBOUND_STIFFNESS,
                            visibilityThreshold = 0.25f,
                        ),
                    initialVelocity = scaledInitialVel,
                ) {
                    activeScrollOffsetPx = value
                }
                activeScrollOffsetPx = 0f
            }
    }
}

@Composable
internal fun rememberOnePlusQsOverScrollState(
    shadeOverScrollPx: () -> Float,
    isShadeActive: () -> Boolean,
    isScrollActive: () -> Boolean,
): OnePlusQsOverScrollState {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val currentShadeOverScroll by rememberUpdatedState(shadeOverScrollPx)
    val currentShadeActive by rememberUpdatedState(isShadeActive)
    val currentScrollActive by rememberUpdatedState(isScrollActive)
    val state =
        remember(scope, density) {
            OnePlusQsOverScrollState(
                scope = scope,
                maxScrollDragPx = with(density) { MAX_SCROLL_OVERSCROLL_DRAG_DP.dp.toPx() },
                maxScrollVisualPx = with(density) { MAX_SCROLL_OVERSCROLL_VISUAL_DP.dp.toPx() },
                maxShadeDragPx = with(density) { MAX_SHADE_OVERSCROLL_DRAG_DP.dp.toPx() },
                maxShadeVisualPx = with(density) { MAX_SHADE_OVERSCROLL_VISUAL_DP.dp.toPx() },
                shadeOverScrollPx = { currentShadeOverScroll() },
                isShadeActive = { currentShadeActive() },
                isScrollActive = { currentScrollActive() },
            )
        }
    LaunchedEffect(state) {
        snapshotFlow { currentScrollActive() }.collect { active ->
            if (!active) state.resetImmediate()
        }
    }
    return state
}

@Composable
internal fun Modifier.onePlusQsScrollOverscroll(
    overScrollState: OnePlusQsOverScrollState?,
    scrollState: ScrollState,
): Modifier {
    if (overScrollState == null) return this
    val pagerEdges = LocalOnePlusQsVerticalPagerEdges.current
    val connection =
        remember(overScrollState, scrollState, pagerEdges) {
            overScrollState.createScrollConnection(scrollState, pagerEdges)
        }
    return nestedScroll(connection)
}

internal fun Modifier.onePlusQsRowOverScroll(
    motion: LunarisQsElementMotion?,
    row: Int,
): Modifier {
    val overScroll = motion?.onePlusOverScroll ?: return this
    val totalRows = (motion.controlRows + motion.tileRows).coerceAtLeast(1)
    return graphicsLayer {
        translationY = overScroll.rowOverScrollY(row, totalRows)
    }
}

internal fun Modifier.onePlusQsHeaderOverScroll(
    motion: LunarisQsElementMotion?,
): Modifier {
    val overScroll = motion?.onePlusOverScroll ?: return this
    return graphicsLayer {
        translationY = overScroll.headerOverScrollY()
    }
}

/** Alai first-element spring motion for QS header icons/clock/weather. */
internal fun Modifier.alaiQsFirstElementMotion(
    motion: OnePlusQsPanelMotion,
): Modifier = graphicsLayer {
    if (motion.swiping) {
        alpha = 1f
        scaleX = 1f
        scaleY = 1f
    } else {
        alpha = motion.firstAlphaValue()
        val s = motion.firstScaleValue()
        scaleX = s
        scaleY = s
    }
    transformOrigin = TransformOrigin.Center
}

/** Alai second-element spring motion for standalone QS sections. */
internal fun Modifier.alaiQsSectionEntrance(
    motion: OnePlusQsPanelMotion?,
    row: Int,
): Modifier {
    if (motion == null) return this
    return graphicsLayer {
        if (motion.swiping) {
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
            translationY = 0f
        } else {
            alpha = motion.rowAlphaValue(row)
            val s = motion.rowScaleValue(row)
            scaleX = s
            scaleY = s
            translationY =
                (1f - motion.rowOffsetProgress(row)) * AlaiQsMotion.secondNegOffsetPx(row, density)
        }
        transformOrigin = TransformOrigin.Center
    }
}

internal fun Modifier.onePlusQsElementEntrance(
    motion: LunarisQsElementMotion,
    onePlus: OnePlusQsPanelMotion,
    row: Int,
): Modifier {
    val totalRows = (motion.controlRows + motion.tileRows).coerceAtLeast(1)
    val depth = ((row + 1f) / (totalRows + 1f)).coerceIn(0f, 1f)
    val overScroll = motion.onePlusOverScroll
    return graphicsLayer {
        motion.swipeFrameTick()
        val swipe = motion.swipeProgress()
        val swiping = swipe >= 0f || onePlus.swiping
        if (swiping) {
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
            translationY = overScroll?.rowOverScrollY(row, totalRows) ?: 0f
        } else {
            alpha = onePlus.rowAlphaValue(row)
            val scale = onePlus.rowScaleValue(row)
            scaleX = scale
            scaleY = scale
            val entranceY =
                (1f - onePlus.rowOffsetProgress(row)) *
                    AlaiQsMotion.secondNegOffsetPx(row, density)
            val overScrollY = overScroll?.rowOverScrollY(row, totalRows) ?: 0f
            translationY = entranceY + overScrollY
        }
        transformOrigin = TransformOrigin.Center
        translationX =
            if (swipe >= 0f) {
                LunarisQsMotion.panelSwipeRowOffset(
                    swipe,
                    motion.swipeFromQs(),
                    depth,
                    motion.panelWidth(),
                )
            } else 0f
    }
}

@Composable
internal fun Modifier.onePlusVerticalPagerEdgeOverscroll(
    pagerState: PagerState,
): Modifier {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxDragPx = remember(density) { with(density) { MAX_PAGER_OVERSCROLL_DRAG_DP.dp.toPx() } }
    val maxVisualPx = remember(density) { with(density) { MAX_PAGER_OVERSCROLL_VISUAL_DP.dp.toPx() } }
    var activeOffsetPx by remember { mutableFloatStateOf(0f) }
    val reboundAnim = remember { Animatable(0f) }
    val connection =
        remember(pagerState, scope, maxDragPx, maxVisualPx) {
            object : NestedScrollConnection {
                private var rawDrag = 0f
                private var reboundJob: Job? = null

                private fun catchIfRebounding() {
                    if (reboundJob?.isActive == true) {
                        reboundJob?.cancel()
                        reboundJob = null
                        rawDrag =
                            OnePlusQsPhysics.rawDragFromDamped(
                                activeOffsetPx,
                                maxDragPx,
                                maxVisualPx,
                            )
                    }
                }

                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput) return Offset.Zero
                    val cur = activeOffsetPx
                    if (abs(cur) < 0.5f) return Offset.Zero
                    val dy = available.y
                    if ((cur > 0f && dy < 0f) || (cur < 0f && dy > 0f)) {
                        catchIfRebounding()
                        val prev = rawDrag
                        val next = prev + dy
                        if ((prev > 0f && next <= 0f) || (prev < 0f && next >= 0f)) {
                            rawDrag = 0f
                            activeOffsetPx = 0f
                            return Offset(0f, -prev)
                        }
                        rawDrag = next
                        activeOffsetPx =
                            OnePlusQsPhysics.dampedOverscroll(rawDrag, maxDragPx, maxVisualPx)
                        return Offset(0f, dy)
                    }
                    return Offset.Zero
                }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (source != NestedScrollSource.UserInput) return Offset.Zero
                    val dy = available.y
                    if (dy == 0f) return Offset.Zero
                    val atFirstEdge =
                        dy > 0f && pagerState.currentPage == 0 && !pagerState.canScrollBackward
                    val atLastEdge =
                        dy < 0f &&
                            pagerState.currentPage >= pagerState.pageCount - 1 &&
                            !pagerState.canScrollForward
                    if (!atFirstEdge && !atLastEdge) return Offset.Zero
                    catchIfRebounding()
                    rawDrag = (rawDrag + dy).coerceIn(-maxDragPx, maxDragPx)
                    activeOffsetPx =
                        OnePlusQsPhysics.dampedOverscroll(rawDrag, maxDragPx, maxVisualPx)
                    return Offset(0f, dy)
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (abs(activeOffsetPx) > 0.5f) {
                        rebound(available.y)
                        return Velocity(0f, available.y)
                    }
                    return Velocity.Zero
                }

                override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                    if (reboundJob?.isActive != true && abs(activeOffsetPx) > 0.5f) {
                        rebound(available.y)
                        return Velocity(0f, available.y)
                    }
                    return Velocity.Zero
                }

                private fun rebound(velocityY: Float) {
                    reboundJob?.cancel()
                    val startOffset = activeOffsetPx
                    rawDrag = 0f
                    val clampedVel =
                        velocityY.coerceIn(-MAX_VELOCITY_PX_PER_SEC, MAX_VELOCITY_PX_PER_SEC)
                    val scaledVel = (clampedVel / VELOCITY_UNIT_PX_PER_SEC) * maxVisualPx * 3.0f
                    reboundJob =
                        scope.launch {
                            reboundAnim.snapTo(startOffset)
                            reboundAnim.animateTo(
                                targetValue = 0f,
                                animationSpec =
                                    spring(
                                        dampingRatio = OVERSCROLL_REBOUND_DAMPING,
                                        stiffness = OVERSCROLL_REBOUND_STIFFNESS,
                                        visibilityThreshold = 0.25f,
                                    ),
                                initialVelocity = scaledVel,
                            ) {
                                activeOffsetPx = value
                            }
                            activeOffsetPx = 0f
                        }
                }
            }
        }
    return nestedScroll(connection).graphicsLayer { translationY = activeOffsetPx }
}
