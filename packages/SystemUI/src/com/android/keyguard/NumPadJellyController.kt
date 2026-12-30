/*
 * SPDX-FileCopyrightText: Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.keyguard

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.app.animation.Interpolators
import com.android.internal.graphics.ColorUtils
import com.android.internal.graphics.drawable.AxBlurCustomization
import com.android.systemui.common.ui.elasticity.AlaiElasticity
import com.android.systemui.common.ui.touchlight.isSystemBlurActive
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tanh

class NumPadJellyController @JvmOverloads constructor(
    private val view: View,
    private val pressVisualListener: PressVisualListener? = null,
) {
    fun interface PressVisualListener {
        fun onPressVisualChanged(pressed: Boolean)
    }

    private val density = view.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    private val maxDragPullPx = MAX_DRAG_PULL_DP * density
    private val maxHoverPullPx = MAX_HOVER_PULL_DP * density
    private val clickPopVelocityPx = CLICK_RELEASE_TRANSLATION_DP_PER_SEC * density
    private val rimStrokePx = RIM_STROKE_DP * density

    private val scaleXHolder = FloatValueHolder(1f)
    private val scaleYHolder = FloatValueHolder(1f)
    private val translationXHolder = FloatValueHolder(0f)
    private val translationYHolder = FloatValueHolder(0f)
    private val rotationHolder = FloatValueHolder(0f)

    private var scaleXSpring: SpringAnimation? = null
    private var scaleYSpring: SpringAnimation? = null
    private var translationXSpring: SpringAnimation? = null
    private var translationYSpring: SpringAnimation? = null
    private var rotationSpring: SpringAnimation? = null

    private var glowAlpha = 0f
    private var glowTarget = 0f
    private val blurCustomization = AxBlurCustomization.getInstance(view.context)
    private var blurActive = isSystemBlurActive(view.context)
    private var blurAttached = false
    private val blurListener = Runnable {
        blurActive = isSystemBlurActive(view.context)
        if (!blurActive) {
            clearGlow()
        }
    }
    private val glowAnimator =
        ValueAnimator().apply {
            addUpdateListener { anim ->
                glowAlpha = anim.animatedValue as Float
                view.invalidate()
            }
        }

    private var enabled = true
    private var isPressed = false
    private var isHovered = false
    private var pointerInside = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    private var downRawX = 0f
    private var downRawY = 0f
    private var lastDragProgress = 0f
    private var lastAxisBias = 0f
    private var fullDragActive = false
    private var dragElevationActive = false
    private var pressVisualActive = false

    private var spotX = 0f
    private var spotY = 0f
    private var spotInitialized = false

    private var fillColor = Color.WHITE
    private var rimColor = Color.WHITE
    private var maxFillAlpha = DARK_SURFACE_FILL_ALPHA
    private var maxRimAlpha = DARK_SURFACE_RIM_ALPHA
    private var shadersDirty = true

    private var fillShader: RadialGradient? = null
    private var rimShader: RadialGradient? = null
    private val shaderMatrix = Matrix()
    private val pillRect = RectF()
    private val rimRect = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = rimStrokePx
    }

    private val isAnySpringRunning: Boolean
        get() =
            scaleXSpring?.isRunning == true ||
                scaleYSpring?.isRunning == true ||
                translationXSpring?.isRunning == true ||
                translationYSpring?.isRunning == true ||
                rotationSpring?.isRunning == true

    private val updateListener = DynamicAnimation.OnAnimationUpdateListener { _, _, _ ->
        applyTransform()
    }

    private val endListener = DynamicAnimation.OnAnimationEndListener { _, canceled, _, _ ->
        if (!canceled && !isAnySpringRunning && !isPressed && !isHovered) {
            if (scaleXSpring?.spring?.finalPosition == 1f) scaleXHolder.value = 1f
            if (scaleYSpring?.spring?.finalPosition == 1f) scaleYHolder.value = 1f
            if (translationXSpring?.spring?.finalPosition == 0f) translationXHolder.value = 0f
            if (translationYSpring?.spring?.finalPosition == 0f) translationYHolder.value = 0f
            if (rotationSpring?.spring?.finalPosition == 0f) rotationHolder.value = 0f
            applyTransform()
        }
    }

    fun onAttachedToWindow() {
        if (blurAttached) return
        blurAttached = true
        blurActive = isSystemBlurActive(view.context)
        blurCustomization.addListener(blurListener)
    }

    fun onDetachedFromWindow() {
        if (blurAttached) {
            blurCustomization.removeListener(blurListener)
            blurAttached = false
        }
        reset()
    }

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        if (!enabled) {
            reset()
        }
    }

    fun updateColors(normalBgColor: Int, pressedBgColor: Int, textColor: Int) {
        val isDarkBackdrop =
            if (Color.alpha(normalBgColor) < 160) {
                ColorUtils.calculateLuminance(textColor) > 0.45
            } else {
                ColorUtils.calculateLuminance(normalBgColor) < 0.5
            }

        val newFillColor: Int
        val newRimColor: Int
        val newMaxFillAlpha: Float
        val newMaxRimAlpha: Float
        if (isDarkBackdrop) {
            newFillColor = ColorUtils.blendARGB(Color.WHITE, pressedBgColor, 0.22f)
            newRimColor = ColorUtils.blendARGB(Color.WHITE, pressedBgColor, 0.14f)
            newMaxFillAlpha = DARK_SURFACE_FILL_ALPHA
            newMaxRimAlpha = DARK_SURFACE_RIM_ALPHA
        } else {
            newFillColor = ColorUtils.blendARGB(Color.WHITE, pressedBgColor, 0.36f)
            newRimColor = ColorUtils.blendARGB(Color.WHITE, pressedBgColor, 0.24f)
            newMaxFillAlpha = LIGHT_SURFACE_FILL_ALPHA
            newMaxRimAlpha = LIGHT_SURFACE_RIM_ALPHA
        }

        if (
            fillColor == newFillColor &&
                rimColor == newRimColor &&
                maxFillAlpha == newMaxFillAlpha &&
                maxRimAlpha == newMaxRimAlpha
        ) {
            return
        }

        fillColor = newFillColor
        rimColor = newRimColor
        maxFillAlpha = newMaxFillAlpha
        maxRimAlpha = newMaxRimAlpha
        shadersDirty = true
        if (glowAlpha > 0.001f) {
            view.invalidate()
        }
    }

    fun onTouchEvent(event: MotionEvent) {
        if (!enabled || !AlaiElasticity.isEnabled(view.context)) {
            if (isPressed || isAnySpringRunning || dragElevationActive) {
                reset()
            }
            return
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onActionDown(event)
            MotionEvent.ACTION_MOVE -> onActionMove(event)
            MotionEvent.ACTION_POINTER_UP -> {
                if (!isPressed) return
                val liftedIndex = event.actionIndex
                if (event.getPointerId(liftedIndex) == activePointerId) {
                    onActionUp(event, liftedIndex)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!isPressed) return
                val index = event.findPointerIndex(activePointerId).coerceAtLeast(0)
                onActionUp(event, index)
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!isPressed) return
                onActionCancel()
            }
        }
    }

    fun onHoverEvent(event: MotionEvent) {
        if (!enabled || !AlaiElasticity.isEnabled(view.context)) return
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER,
            MotionEvent.ACTION_HOVER_MOVE -> onHoverMove(event.x, event.y)
            MotionEvent.ACTION_HOVER_EXIT -> onHoverExit()
        }
    }

    fun drawOverlay(canvas: Canvas) {
        if (!enabled || !blurActive || glowAlpha <= 0.001f) return
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return

        resolvePillGeometry(w, h)
        if (pillRect.width() <= 0f || pillRect.height() <= 0f) return

        ensureShaders()
        val fShader = fillShader ?: return
        val rShader = rimShader ?: return

        val cornerRadius = resolveCornerRadius()
        val cx =
            if (spotInitialized) {
                spotX.coerceIn(pillRect.left, pillRect.right)
            } else {
                pillRect.centerX()
            }
        val cy =
            if (spotInitialized) {
                spotY.coerceIn(pillRect.top, pillRect.bottom)
            } else {
                pillRect.centerY()
            }

        val maxDim = max(pillRect.width(), pillRect.height())
        val spotRadius = max(maxDim * SPOTLIGHT_RADIUS_RATIO, 1f)
        shaderMatrix.setScale(spotRadius, spotRadius)
        shaderMatrix.postTranslate(cx, cy)
        fShader.setLocalMatrix(shaderMatrix)

        val scaleComp = 1f / max(1f, max(scaleXHolder.value, scaleYHolder.value))
        fillPaint.shader = fShader
        fillPaint.alpha =
            (glowAlpha * maxFillAlpha * scaleComp * 255f).roundToInt().coerceIn(0, 255)
        canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, fillPaint)

        val halfStroke = rimStrokePx * 0.5f
        rimRect.set(
            pillRect.left + halfStroke,
            pillRect.top + halfStroke,
            pillRect.right - halfStroke,
            pillRect.bottom - halfStroke,
        )
        if (rimRect.width() > 0f && rimRect.height() > 0f) {
            val rimRadius = max(maxDim * RIM_RADIUS_RATIO, 1f)
            shaderMatrix.setScale(rimRadius, rimRadius)
            shaderMatrix.postTranslate(cx, cy)
            rShader.setLocalMatrix(shaderMatrix)

            rimPaint.shader = rShader
            rimPaint.alpha =
                (glowAlpha * maxRimAlpha * scaleComp * 255f).roundToInt().coerceIn(0, 255)
            val rimCornerRadius = (cornerRadius - halfStroke).coerceAtLeast(0f)
            canvas.drawRoundRect(rimRect, rimCornerRadius, rimCornerRadius, rimPaint)
        }
    }

    fun reset() {
        val hadState =
            isPressed ||
                isHovered ||
                isAnySpringRunning ||
                glowAnimator.isRunning ||
                scaleXHolder.value != 1f ||
                scaleYHolder.value != 1f ||
                translationXHolder.value != 0f ||
                translationYHolder.value != 0f ||
                rotationHolder.value != 0f ||
                glowAlpha != 0f

        isPressed = false
        isHovered = false
        pointerInside = false
        fullDragActive = false
        pressVisualActive = false
        clearDragElevation()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        lastDragProgress = 0f
        lastAxisBias = 0f
        glowTarget = 0f

        scaleXSpring?.cancel()
        scaleYSpring?.cancel()
        translationXSpring?.cancel()
        translationYSpring?.cancel()
        rotationSpring?.cancel()
        glowAnimator.cancel()

        scaleXHolder.value = 1f
        scaleYHolder.value = 1f
        translationXHolder.value = 0f
        translationYHolder.value = 0f
        rotationHolder.value = 0f
        glowAlpha = 0f

        if (hadState) {
            applyTransform()
            view.invalidate()
        }
    }

    private fun onActionDown(event: MotionEvent) {
        activePointerId = event.getPointerId(0)
        isPressed = true
        pointerInside = true
        downRawX = event.getRawX(0)
        downRawY = event.getRawY(0)
        spotX = event.x
        spotY = event.y
        spotInitialized = true
        lastDragProgress = 0f
        lastAxisBias = 0f
        fullDragActive = false
        pressVisualActive = true
        clearDragElevation()

        var parent = view.parent
        while (parent != null) {
            parent.requestDisallowInterceptTouchEvent(true)
            parent = parent.parent
        }

        if (!canAnimate()) return
        ensureParentAllowsOverflow()
        ensureSprings()

        val sx = scaleXSpring ?: return
        val sy = scaleYSpring ?: return
        val tx = translationXSpring ?: return
        val ty = translationYSpring ?: return
        val rot = rotationSpring ?: return

        // COS 17 PasswordDial enlarge-on-press spring (bounce = 0f, response = 0.20s).
        sx.spring.apply {
            stiffness = AlaiElasticity.ENLARGE_PRESS_STIFFNESS
            dampingRatio = AlaiElasticity.ENLARGE_PRESS_DAMPING_RATIO
        }
        sy.spring.apply {
            stiffness = AlaiElasticity.ENLARGE_PRESS_STIFFNESS
            dampingRatio = AlaiElasticity.ENLARGE_PRESS_DAMPING_RATIO
        }
        tx.spring.apply {
            stiffness = PRESS_TRANSLATION_STIFFNESS
            dampingRatio = PRESS_TRANSLATION_DAMPING
        }
        ty.spring.apply {
            stiffness = PRESS_TRANSLATION_STIFFNESS
            dampingRatio = PRESS_TRANSLATION_DAMPING
        }
        rot.spring.apply {
            stiffness = PRESS_ROTATION_STIFFNESS
            dampingRatio = PRESS_ROTATION_DAMPING
        }

        sx.animateToFinalPosition(AlaiElasticity.PIN_ENLARGE_SCALE)
        sy.animateToFinalPosition(AlaiElasticity.PIN_ENLARGE_SCALE)
        if (translationXHolder.value != 0f || tx.isRunning) tx.animateToFinalPosition(0f)
        if (translationYHolder.value != 0f || ty.isRunning) ty.animateToFinalPosition(0f)
        if (rotationHolder.value != 0f || rot.isRunning) rot.animateToFinalPosition(0f)

        animateGlowTo(1f, PRESS_GLOW_IN_MS, startDelay = 0L)
        view.invalidate()
    }

    private fun onActionMove(event: MotionEvent) {
        if (!isPressed) return
        val pointerIndex = event.findPointerIndex(activePointerId)
        if (pointerIndex < 0) return

        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)
        val inside = isPointInView(x, y, touchSlop)
        val wasInside = pointerInside
        pointerInside = inside

        val dx = event.getRawX(pointerIndex) - downRawX
        val dy = event.getRawY(pointerIndex) - downRawY
        val dist = hypot(dx, dy)

        if (!fullDragActive && dist > touchSlop) {
            fullDragActive = true
            if (!dragElevationActive) {
                view.translationZ = 8f * density
                dragElevationActive = true
            }
            var parent = view.parent
            while (parent != null) {
                parent.requestDisallowInterceptTouchEvent(true)
                parent = parent.parent
            }
        }

        // Keep press highlight/visual active for the entire DOWN..UP/CANCEL gesture
        // matching COS 17 PasswordDialKeyMaterialHelper.dispatchTouchEvent.
        if (view.width > 0 && view.height > 0) {
            spotX = x.coerceIn(0f, view.width.toFloat())
            spotY = y.coerceIn(0f, view.height.toFloat())
            spotInitialized = true
        }
        pressVisualActive = true

        if (!canAnimate()) return
        ensureSprings()

        val sx = scaleXSpring ?: return
        val sy = scaleYSpring ?: return
        val tx = translationXSpring ?: return
        val ty = translationYSpring ?: return
        val rot = rotationSpring ?: return

        if (glowTarget < 1f) {
            animateGlowTo(1f, PRESS_GLOW_IN_MS, startDelay = 0L)
        }

        tx.spring.apply {
            stiffness = AlaiElasticity.DRAG_STIFFNESS
            dampingRatio = AlaiElasticity.DRAG_DAMPING_RATIO
        }
        ty.spring.apply {
            stiffness = AlaiElasticity.DRAG_STIFFNESS
            dampingRatio = AlaiElasticity.DRAG_DAMPING_RATIO
        }
        sx.spring.apply {
            stiffness = AlaiElasticity.DRAG_STIFFNESS
            dampingRatio = AlaiElasticity.DRAG_DAMPING_RATIO
        }
        sy.spring.apply {
            stiffness = AlaiElasticity.DRAG_STIFFNESS
            dampingRatio = AlaiElasticity.DRAG_DAMPING_RATIO
        }
        rot.spring.apply {
            stiffness = DRAG_ROTATION_STIFFNESS
            dampingRatio = DRAG_ROTATION_DAMPING
        }

        val maxStretchPx = AlaiElasticity.MAX_STRETCH_DISTANCE_DP * density
        if (dist > AlaiElasticity.DEAD_ZONE_DP * density && maxStretchPx > 0f) {
            val targetTx =
                AlaiElasticity.rubberBand(dx, AlaiElasticity.PIN_RUBBER_CURVE_RATIO, maxStretchPx)
            val targetTy =
                AlaiElasticity.rubberBand(dy, AlaiElasticity.PIN_RUBBER_CURVE_RATIO, maxStretchPx)
            val (deformX, deformY) =
                AlaiElasticity.computeDeformScale(
                    dx,
                    dy,
                    view.width.toFloat(),
                    view.height.toFloat(),
                    density,
                )
            val progress = (hypot(targetTx, targetTy) / maxStretchPx).coerceIn(0f, 1f)
            val normDx = dx / dist
            val normDy = dy / dist
            lastDragProgress = progress
            lastAxisBias = (normDx * normDx) - (normDy * normDy)

            // COS 17 TouchMotionCollector combines press enlarge and deform scale additively.
            val targetScaleX = (AlaiElasticity.PIN_ENLARGE_SCALE + (deformX - 1f)).coerceIn(0.84f, 1.34f)
            val targetScaleY = (AlaiElasticity.PIN_ENLARGE_SCALE + (deformY - 1f)).coerceIn(0.84f, 1.34f)

            tx.animateToFinalPosition(targetTx)
            ty.animateToFinalPosition(targetTy)
            sx.animateToFinalPosition(targetScaleX)
            sy.animateToFinalPosition(targetScaleY)
            if (rotationHolder.value != 0f || rot.isRunning) rot.animateToFinalPosition(0f)
        } else if (!wasInside) {
            if (translationXHolder.value != 0f || tx.isRunning) tx.animateToFinalPosition(0f)
            if (translationYHolder.value != 0f || ty.isRunning) ty.animateToFinalPosition(0f)
            sx.animateToFinalPosition(AlaiElasticity.PIN_ENLARGE_SCALE)
            sy.animateToFinalPosition(AlaiElasticity.PIN_ENLARGE_SCALE)
            if (rotationHolder.value != 0f || rot.isRunning) rot.animateToFinalPosition(0f)
        }
        view.invalidate()
    }

    private fun clearDragElevation() {
        if (dragElevationActive) {
            view.translationZ = 0f
            dragElevationActive = false
        }
    }

    private fun onActionUp(event: MotionEvent, pointerIndex: Int) {
        fullDragActive = false
        pressVisualActive = false
        clearDragElevation()
        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)
        val inside = isPointInView(x, y, touchSlop)

        activePointerId = MotionEvent.INVALID_POINTER_ID
        isPressed = false
        pointerInside = false

        release(clicked = inside)
    }

    private fun onActionCancel() {
        fullDragActive = false
        pressVisualActive = false
        clearDragElevation()
        activePointerId = MotionEvent.INVALID_POINTER_ID
        isPressed = false
        pointerInside = false
        release(clicked = false)
    }

    private fun onHoverMove(x: Float, y: Float) {
        isHovered = true
        spotX = x
        spotY = y
        spotInitialized = true

        if (isPressed) {
            if (glowAlpha > 0.001f || glowAnimator.isRunning) {
                view.invalidate()
            }
            return
        }
        if (!canAnimate()) return
        ensureParentAllowsOverflow()
        ensureSprings()

        val sx = scaleXSpring ?: return
        val sy = scaleYSpring ?: return
        val tx = translationXSpring ?: return
        val ty = translationYSpring ?: return
        val rot = rotationSpring ?: return

        val halfW = (view.width * 0.5f).coerceAtLeast(1f)
        val halfH = (view.height * 0.5f).coerceAtLeast(1f)
        val untransformedDx = (x - halfW) * scaleXHolder.value + translationXHolder.value
        val untransformedDy = (y - halfH) * scaleYHolder.value + translationYHolder.value
        val nx = (untransformedDx / halfW).coerceIn(-1f, 1f)
        val ny = (untransformedDy / halfH).coerceIn(-1f, 1f)

        sx.spring.apply {
            stiffness = HOVER_SCALE_STIFFNESS
            dampingRatio = HOVER_SCALE_DAMPING
        }
        sy.spring.apply {
            stiffness = HOVER_SCALE_STIFFNESS
            dampingRatio = HOVER_SCALE_DAMPING
        }
        tx.spring.apply {
            stiffness = HOVER_TRANSLATION_STIFFNESS
            dampingRatio = HOVER_TRANSLATION_DAMPING
        }
        ty.spring.apply {
            stiffness = HOVER_TRANSLATION_STIFFNESS
            dampingRatio = HOVER_TRANSLATION_DAMPING
        }
        rot.spring.apply {
            stiffness = HOVER_ROTATION_STIFFNESS
            dampingRatio = HOVER_ROTATION_DAMPING
        }

        sx.animateToFinalPosition(HOVER_SCALE)
        sy.animateToFinalPosition(HOVER_SCALE)
        tx.animateToFinalPosition(nx * maxHoverPullPx)
        ty.animateToFinalPosition(ny * maxHoverPullPx)
        rot.animateToFinalPosition(nx * MAX_HOVER_TILT_DEGREES)

        animateGlowTo(HOVER_GLOW_ALPHA, HOVER_GLOW_IN_MS, startDelay = 0L)
        view.invalidate()
    }

    private fun onHoverExit() {
        isHovered = false
        if (isPressed) return
        if (!canAnimate()) {
            reset()
            return
        }
        ensureSprings()

        val sx = scaleXSpring ?: return
        val sy = scaleYSpring ?: return
        val tx = translationXSpring ?: return
        val ty = translationYSpring ?: return
        val rot = rotationSpring ?: return

        sx.spring.apply {
            stiffness = HOVER_EXIT_STIFFNESS
            dampingRatio = HOVER_EXIT_DAMPING
        }
        sy.spring.apply {
            stiffness = HOVER_EXIT_STIFFNESS
            dampingRatio = HOVER_EXIT_DAMPING
        }
        tx.spring.apply {
            stiffness = HOVER_EXIT_STIFFNESS
            dampingRatio = HOVER_EXIT_DAMPING
        }
        ty.spring.apply {
            stiffness = HOVER_EXIT_STIFFNESS
            dampingRatio = HOVER_EXIT_DAMPING
        }
        rot.spring.apply {
            stiffness = HOVER_EXIT_STIFFNESS
            dampingRatio = HOVER_EXIT_DAMPING
        }

        sx.animateToFinalPosition(1f)
        sy.animateToFinalPosition(1f)
        if (translationXHolder.value != 0f || tx.isRunning) tx.animateToFinalPosition(0f)
        if (translationYHolder.value != 0f || ty.isRunning) ty.animateToFinalPosition(0f)
        if (rotationHolder.value != 0f || rot.isRunning) rot.animateToFinalPosition(0f)

        animateGlowTo(0f, HOVER_GLOW_OUT_MS, startDelay = 0L)
    }

    private fun release(clicked: Boolean) {
        if (!canAnimate()) {
            reset()
            return
        }
        ensureSprings()

        val sx = scaleXSpring ?: return
        val sy = scaleYSpring ?: return
        val tx = translationXSpring ?: return
        val ty = translationYSpring ?: return
        val rot = rotationSpring ?: return

        val restScale = if (isHovered) HOVER_SCALE else 1f
        val restGlow = if (isHovered) HOVER_GLOW_ALPHA else 0f

        sx.spring.apply {
            stiffness = AlaiElasticity.ENLARGE_RELEASE_STIFFNESS
            dampingRatio = AlaiElasticity.ENLARGE_RELEASE_DAMPING_RATIO
        }
        sy.spring.apply {
            stiffness = AlaiElasticity.ENLARGE_RELEASE_STIFFNESS
            dampingRatio = AlaiElasticity.ENLARGE_RELEASE_DAMPING_RATIO
        }
        tx.spring.apply {
            stiffness = AlaiElasticity.RELEASE_STIFFNESS
            dampingRatio = AlaiElasticity.RELEASE_DAMPING_RATIO
        }
        ty.spring.apply {
            stiffness = AlaiElasticity.RELEASE_STIFFNESS
            dampingRatio = AlaiElasticity.RELEASE_DAMPING_RATIO
        }
        rot.spring.apply {
            stiffness = CANCEL_ROTATION_STIFFNESS
            dampingRatio = CANCEL_ROTATION_DAMPING
        }

        lastDragProgress = 0f
        lastAxisBias = 0f

        animateGlowTo(restGlow, if (clicked) CLICK_GLOW_OUT_MS else CANCEL_GLOW_OUT_MS, startDelay = 0L)

        if (scaleXHolder.value != restScale || sx.isRunning) sx.animateToFinalPosition(restScale)
        if (scaleYHolder.value != restScale || sy.isRunning) sy.animateToFinalPosition(restScale)
        if (translationXHolder.value != 0f || tx.isRunning) tx.animateToFinalPosition(0f)
        if (translationYHolder.value != 0f || ty.isRunning) ty.animateToFinalPosition(0f)
        if (rotationHolder.value != 0f || rot.isRunning) rot.animateToFinalPosition(0f)
    }

    private fun clearGlow() {
        val hadGlow = glowAnimator.isRunning || glowAlpha != 0f || glowTarget != 0f
        glowAnimator.cancel()
        glowTarget = 0f
        glowAlpha = 0f
        if (hadGlow) {
            view.invalidate()
        }
    }

    private fun animateGlowTo(target: Float, durationMs: Long, startDelay: Long) {
        if (!blurAttached) {
            blurActive = isSystemBlurActive(view.context)
        }
        if (!blurActive) {
            clearGlow()
            return
        }
        if (!ValueAnimator.areAnimatorsEnabled()) {
            glowAnimator.cancel()
            glowTarget = target
            if (glowAlpha != target) {
                glowAlpha = target
                view.invalidate()
            }
            return
        }
        if (glowTarget == target && (glowAnimator.isRunning || glowAlpha == target)) {
            return
        }
        glowAnimator.cancel()
        glowTarget = target
        val start = glowAlpha
        if (start == target && startDelay == 0L) {
            return
        }
        glowAnimator.setFloatValues(start, target)
        glowAnimator.duration = durationMs
        glowAnimator.startDelay = startDelay
        glowAnimator.interpolator =
            if (target > start) {
                Interpolators.FAST_OUT_SLOW_IN
            } else {
                Interpolators.STANDARD_DECELERATE
            }
        glowAnimator.start()
    }

    private fun applyTransform() {
        if (view.width > 0 && view.height > 0) {
            val cx = view.width * 0.5f
            val cy = view.height * 0.5f
            if (view.pivotX != cx) view.pivotX = cx
            if (view.pivotY != cy) view.pivotY = cy
        }
        val sx = scaleXHolder.value
        val sy = scaleYHolder.value
        val tx = translationXHolder.value
        val ty = translationYHolder.value
        val rot = rotationHolder.value
        if (view.scaleX != sx) view.scaleX = sx
        if (view.scaleY != sy) view.scaleY = sy
        if (view.translationX != tx) view.translationX = tx
        if (view.translationY != ty) view.translationY = ty
        if (view.rotation != rot) view.rotation = rot
    }

    private fun resolvePillGeometry(width: Int, height: Int) {
        val bg = view.background
        if (bg is GradientDrawable && !bg.bounds.isEmpty) {
            pillRect.set(bg.bounds)
        } else {
            pillRect.set(0f, 0f, width.toFloat(), height.toFloat())
        }
    }

    private fun resolveCornerRadius(): Float {
        val bg = view.background
        if (bg is GradientDrawable) {
            val r = bg.cornerRadius
            if (r > 0f) return r
        }
        return min(pillRect.width(), pillRect.height()) * 0.5f
    }

    private fun ensureShaders() {
        if (!shadersDirty && fillShader != null && rimShader != null) return
        shadersDirty = false

        val fillCenter = ColorUtils.setAlphaComponent(fillColor, 255)
        val fillMid = ColorUtils.setAlphaComponent(fillColor, 110)
        val fillEdge = ColorUtils.setAlphaComponent(fillColor, 26)
        fillShader =
            RadialGradient(
                0f,
                0f,
                1f,
                intArrayOf(fillCenter, fillMid, fillEdge),
                FILL_GRADIENT_STOPS,
                Shader.TileMode.CLAMP,
            )

        val rimPeak = ColorUtils.setAlphaComponent(rimColor, 255)
        val rimMid = ColorUtils.setAlphaComponent(rimColor, 102)
        val rimAmbient = ColorUtils.setAlphaComponent(rimColor, 46)
        rimShader =
            RadialGradient(
                0f,
                0f,
                1f,
                intArrayOf(rimPeak, rimMid, rimAmbient),
                RIM_GRADIENT_STOPS,
                Shader.TileMode.CLAMP,
            )
    }

    private fun ensureParentAllowsOverflow() {
        (view.parent as? ViewGroup)?.let { parent ->
            if (parent.clipChildren) {
                parent.clipChildren = false
            }
        }
    }

    private fun isPointInView(localX: Float, localY: Float, slop: Float): Boolean {
        return localX >= -slop &&
            localY >= -slop &&
            localX < (view.width + slop) &&
            localY < (view.height + slop)
    }

    private fun canAnimate(): Boolean =
        ValueAnimator.areAnimatorsEnabled() &&
            view.isAttachedToWindow &&
            view.isShown &&
            view.windowVisibility == View.VISIBLE &&
            view.width > 0 &&
            view.height > 0

    private fun ensureSprings() {
        if (scaleXSpring != null) return
        scaleXSpring =
            SpringAnimation(scaleXHolder).apply {
                spring = SpringForce(1f)
                minimumVisibleChange = DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE
                addUpdateListener(updateListener)
                addEndListener(endListener)
            }
        scaleYSpring =
            SpringAnimation(scaleYHolder).apply {
                spring = SpringForce(1f)
                minimumVisibleChange = DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE
                addUpdateListener(updateListener)
                addEndListener(endListener)
            }
        translationXSpring =
            SpringAnimation(translationXHolder).apply {
                spring = SpringForce(0f)
                minimumVisibleChange = DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS
                addUpdateListener(updateListener)
                addEndListener(endListener)
            }
        translationYSpring =
            SpringAnimation(translationYHolder).apply {
                spring = SpringForce(0f)
                minimumVisibleChange = DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS
                addUpdateListener(updateListener)
                addEndListener(endListener)
            }
        rotationSpring =
            SpringAnimation(rotationHolder).apply {
                spring = SpringForce(0f)
                minimumVisibleChange = DynamicAnimation.MIN_VISIBLE_CHANGE_ROTATION_DEGREES
                addUpdateListener(updateListener)
                addEndListener(endListener)
            }
    }

    companion object {
        private val FILL_GRADIENT_STOPS = floatArrayOf(0f, 0.58f, 1f)
        private val RIM_GRADIENT_STOPS = floatArrayOf(0f, 0.62f, 1f)

        private const val ALAI_PIN_ENLARGE_SCALE = 1.12f
        private const val ALAI_PIN_RUBBER_CURVE_RATIO = 0.22f
        private const val PRESSED_SCALE = 0.90f
        private const val PRESS_SCALE_STIFFNESS = 780f
        private const val PRESS_SCALE_DAMPING = 0.68f
        private const val PRESS_TRANSLATION_STIFFNESS = 620f
        private const val PRESS_TRANSLATION_DAMPING = 0.72f
        private const val PRESS_ROTATION_STIFFNESS = 520f
        private const val PRESS_ROTATION_DAMPING = 0.72f

        private const val MAX_DRAG_PULL_DP = 5.5f
        private const val RUBBER_BAND_FACTOR = 1.55f
        private const val DRAG_PLUMP_GROWTH = 0.03f
        private const val MAX_DRAG_JELLY_STRETCH = 0.055f
        private const val MIN_DRAG_SCALE = 0.84f
        private const val MAX_DRAG_SCALE = 0.99f
        private const val MAX_DRAG_TILT_DEGREES = 2.5f
        private const val DRAG_TRANSLATION_STIFFNESS = 760f
        private const val DRAG_TRANSLATION_DAMPING = 0.72f
        private const val DRAG_SCALE_STIFFNESS = 560f
        private const val DRAG_SCALE_DAMPING = 0.60f
        private const val DRAG_ROTATION_STIFFNESS = 440f
        private const val DRAG_ROTATION_DAMPING = 0.62f

        private const val CLICK_RELEASE_SCALE_X_STIFFNESS = 440f
        private const val CLICK_RELEASE_SCALE_X_DAMPING = 0.40f
        private const val CLICK_RELEASE_SCALE_Y_STIFFNESS = 380f
        private const val CLICK_RELEASE_SCALE_Y_DAMPING = 0.39f
        private const val CLICK_RELEASE_TRANSLATION_STIFFNESS = 400f
        private const val CLICK_RELEASE_TRANSLATION_DAMPING = 0.44f
        private const val CLICK_RELEASE_ROTATION_STIFFNESS = 360f
        private const val CLICK_RELEASE_ROTATION_DAMPING = 0.44f
        private const val CLICK_RELEASE_SCALE_X_VELOCITY = 2.35f
        private const val CLICK_RELEASE_SCALE_Y_VELOCITY = 1.50f
        private const val CLICK_RELEASE_TRANSLATION_DP_PER_SEC = -16f
        private const val RELEASE_DIRECTIONAL_IMPULSE = 1.45f

        private const val CANCEL_SCALE_STIFFNESS = 440f
        private const val CANCEL_SCALE_DAMPING = 0.58f
        private const val CANCEL_TRANSLATION_STIFFNESS = 440f
        private const val CANCEL_TRANSLATION_DAMPING = 0.60f
        private const val CANCEL_ROTATION_STIFFNESS = 400f
        private const val CANCEL_ROTATION_DAMPING = 0.60f

        private const val HOVER_SCALE = 1.045f
        private const val MAX_HOVER_PULL_DP = 3.0f
        private const val MAX_HOVER_TILT_DEGREES = 1.8f
        private const val HOVER_SCALE_STIFFNESS = 460f
        private const val HOVER_SCALE_DAMPING = 0.58f
        private const val HOVER_TRANSLATION_STIFFNESS = 460f
        private const val HOVER_TRANSLATION_DAMPING = 0.62f
        private const val HOVER_ROTATION_STIFFNESS = 400f
        private const val HOVER_ROTATION_DAMPING = 0.60f
        private const val HOVER_EXIT_STIFFNESS = 400f
        private const val HOVER_EXIT_DAMPING = 0.54f

        private const val HOVER_GLOW_ALPHA = 0.72f
        private const val MIN_CLICK_FLASH_GLOW = 0.85f
        private const val DARK_SURFACE_FILL_ALPHA = 0.14f
        private const val DARK_SURFACE_RIM_ALPHA = 0.34f
        private const val LIGHT_SURFACE_FILL_ALPHA = 0.16f
        private const val LIGHT_SURFACE_RIM_ALPHA = 0.36f

        private const val RIM_STROKE_DP = 1.25f
        private const val SPOTLIGHT_RADIUS_RATIO = 0.88f
        private const val RIM_RADIUS_RATIO = 0.95f

        private const val PRESS_GLOW_IN_MS = 160L
        private const val CLICK_GLOW_HOLD_MS = 0L
        private const val CLICK_GLOW_OUT_MS = 240L
        private const val CANCEL_GLOW_OUT_MS = 200L
        private const val HOVER_GLOW_IN_MS = 120L
        private const val HOVER_GLOW_OUT_MS = 190L
    }
}
