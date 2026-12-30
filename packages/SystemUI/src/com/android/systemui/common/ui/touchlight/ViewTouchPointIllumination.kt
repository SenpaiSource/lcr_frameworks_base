/*
 * Copyright (C) 2026 Alai-CLO
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.common.ui.touchlight

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.android.internal.graphics.drawable.AxBlurCustomization
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Alai View-side SpotLight touch-point illumination for non-Compose
 * SystemUI surfaces (Lockscreen PIN keys, Notification cards, Liquid Island).
 *
 * Strictly gated on system blur being enabled via [AxBlurCustomization] / DISABLE_WINDOW_BLURS.
 */
class ViewTouchPointIllumination(
    private val hostView: View,
    private val preset: SpotLightPreset = SpotLightPreset.TRANSLUCENT_SMALL,
) {
    private val customization = AxBlurCustomization.getInstance(hostView.context)
    private val blurListener = Runnable {
        blurActive = isSystemBlurActive(hostView.context)
        if (!blurActive && (pointerDown || progress > 0f || isPressed)) {
            reset()
        }
    }

    private var blurActive: Boolean = false
    private var attached: Boolean = false
    private var pointerDown: Boolean = false
    private var isPressed: Boolean = false
    private var isExtinguishing: Boolean = false
    private var intensityScale: Float = 1f

    private var progress: Float = 0f
    private var progressVelocity: Float = 0f
    private var lightX: Float = 0f
    private var lightXVelocity: Float = 0f
    private var targetX: Float = 0f
    private var lightY: Float = 0f
    private var lightYVelocity: Float = 0f
    private var targetY: Float = 0f
    private var lastFrameMs: Long = 0L

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipPath = Path()
    private val boundsRect = RectF()

    fun setIntensityScale(scale: Float) {
        intensityScale = scale.coerceIn(0f, 2f)
    }

    fun isActive(): Boolean = blurActive && (pointerDown || isPressed || progress > 0.001f)

    fun onAttachedToWindow() {
        if (attached) return
        attached = true
        blurActive = isSystemBlurActive(hostView.context)
        customization.addListener(blurListener)
    }

    fun onDetachedFromWindow() {
        if (attached) {
            customization.removeListener(blurListener)
            attached = false
        }
        reset()
    }

    fun reset() {
        pointerDown = false
        isPressed = false
        isExtinguishing = false
        progress = 0f
        progressVelocity = 0f
        lightXVelocity = 0f
        lightYVelocity = 0f
        lastFrameMs = 0L
        hostView.invalidate()
    }

    fun cancel() {
        pointerDown = false
        if (isPressed) {
            isPressed = false
            isExtinguishing = true
            lastFrameMs = SystemClock.uptimeMillis()
            hostView.postInvalidateOnAnimation()
        }
    }

    fun onLocalTouchEvent(
        actionMasked: Int,
        x: Float,
        y: Float,
        boundsWidth: Float,
        boundsHeight: Float,
    ) {
        if (!attached) {
            blurActive = isSystemBlurActive(hostView.context)
        }
        if (!blurActive) return
        when (actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                pointerDown = true
                isPressed = true
                isExtinguishing = false
                lightX = x
                lightY = y
                targetX = x
                targetY = y
                lightXVelocity = 0f
                lightYVelocity = 0f
                lastFrameMs = SystemClock.uptimeMillis()
                hostView.postInvalidateOnAnimation()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pointerDown) return
                val inside = x >= 0f && y >= 0f && x <= boundsWidth && y <= boundsHeight
                if (!inside) {
                    if (isPressed) {
                        isPressed = false
                        isExtinguishing = true
                        lastFrameMs = SystemClock.uptimeMillis()
                        hostView.postInvalidateOnAnimation()
                    }
                    return
                }
                if (!isPressed) {
                    isPressed = true
                    isExtinguishing = false
                    lastFrameMs = SystemClock.uptimeMillis()
                }
                targetX = x
                targetY = y
                hostView.postInvalidateOnAnimation()
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_CANCEL -> {
                val wasDown = pointerDown
                pointerDown = false
                if (wasDown && x >= 0f && y >= 0f && x <= boundsWidth && y <= boundsHeight) {
                    targetX = x
                    targetY = y
                }
                if (isPressed) {
                    isPressed = false
                    isExtinguishing = true
                    lastFrameMs = SystemClock.uptimeMillis()
                    hostView.postInvalidateOnAnimation()
                }
            }
        }
    }

    fun onTouchEvent(event: MotionEvent) {
        onTouchEvent(event, 0f, 0f, hostView.width.toFloat(), hostView.height.toFloat())
    }

    /**
     * Tracks touch inside explicit bounds matching COS 17 rg1.java:175-187 — smoothly extinguishes
     * when the pointer slides out of bounds and re-ignites if it re-enters while still held.
     */
    fun onTouchEvent(
        event: MotionEvent,
        boundsLeft: Float,
        boundsTop: Float,
        boundsRight: Float,
        boundsBottom: Float,
    ) {
        if (!attached) {
            blurActive = isSystemBlurActive(hostView.context)
        }
        if (!blurActive) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointerDown = true
                isPressed = true
                isExtinguishing = false
                lightX = event.x
                lightY = event.y
                targetX = event.x
                targetY = event.y
                lightXVelocity = 0f
                lightYVelocity = 0f
                lastFrameMs = SystemClock.uptimeMillis()
                hostView.postInvalidateOnAnimation()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pointerDown) return
                val hasBounds = boundsRight > boundsLeft && boundsBottom > boundsTop
                val inside =
                    !hasBounds ||
                        (event.x >= boundsLeft && event.x <= boundsRight &&
                            event.y >= boundsTop && event.y <= boundsBottom)
                if (!inside) {
                    if (isPressed) {
                        isPressed = false
                        isExtinguishing = true
                        lastFrameMs = SystemClock.uptimeMillis()
                        hostView.postInvalidateOnAnimation()
                    }
                    return
                }
                if (!isPressed) {
                    isPressed = true
                    isExtinguishing = false
                    lastFrameMs = SystemClock.uptimeMillis()
                }
                val historySize = event.historySize
                for (i in 0 until historySize) {
                    targetX = event.getHistoricalX(i)
                    targetY = event.getHistoricalY(i)
                }
                targetX = event.x
                targetY = event.y
                hostView.postInvalidateOnAnimation()
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                pointerDown = false
                if (isPressed) {
                    isPressed = false
                    isExtinguishing = true
                    lastFrameMs = SystemClock.uptimeMillis()
                    hostView.postInvalidateOnAnimation()
                }
            }
        }
    }

    fun draw(canvas: Canvas, width: Float, height: Float, cornerRadius: Float) {
        if (!blurActive || !canvas.isHardwareAccelerated) return
        if (width <= 1f || height <= 1f) return
        if (!stepPhysics()) return

        boundsRect.set(0f, 0f, width, height)
        clipPath.reset()
        clipPath.addRoundRect(boundsRect, cornerRadius, cornerRadius, Path.Direction.CW)
        drawClipped(canvas, 0f, 0f, width, height)
    }

    fun draw(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        cornerRadii: FloatArray,
    ) {
        if (!blurActive || !canvas.isHardwareAccelerated) return
        val width = right - left
        val height = bottom - top
        if (width <= 1f || height <= 1f) return
        if (!stepPhysics()) return

        boundsRect.set(left, top, right, bottom)
        clipPath.reset()
        clipPath.addRoundRect(boundsRect, cornerRadii, Path.Direction.CW)
        drawClipped(canvas, left, top, width, height)
    }

    private fun stepPhysics(): Boolean {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs) / 1000f).coerceIn(0.001f, 0.05f)
        lastFrameMs = now

        val targetProgress = if (isPressed) 1f else 0f
        val glowOmega = if (isPressed) GLOW_APPEAR_OMEGA else GLOW_EXTINGUISH_OMEGA
        stepCriticallyDamped(progress, progressVelocity, targetProgress, glowOmega, dt) { v, vel ->
            progress = v.coerceIn(0f, 1f)
            progressVelocity = vel
        }

        // Underdamped follow-hand spring: bounce = 0.15f (zeta = 0.85f), response = 0.35f.
        stepUnderdamped(lightX, lightXVelocity, targetX, FOLLOW_OMEGA, FOLLOW_ZETA, dt) { v, vel ->
            lightX = v
            lightXVelocity = vel
        }
        stepUnderdamped(lightY, lightYVelocity, targetY, FOLLOW_OMEGA, FOLLOW_ZETA, dt) { v, vel ->
            lightY = v
            lightYVelocity = vel
        }

        val moving =
            abs(targetX - lightX) > 0.25f ||
                abs(targetY - lightY) > 0.25f ||
                abs(lightXVelocity) > 1f ||
                abs(lightYVelocity) > 1f
        val glowing = isPressed || progress > 0.001f
        if (glowing) {
            val settled =
                isPressed &&
                    progress > 0.997f &&
                    abs(progressVelocity) < 0.01f &&
                    !moving
            if (!settled) {
                hostView.postInvalidateOnAnimation()
            }
        } else {
            progress = 0f
            progressVelocity = 0f
            isExtinguishing = false
            lastFrameMs = 0L
        }
        return progress > 0.001f
    }

    private fun drawClipped(
        canvas: Canvas,
        offsetX: Float,
        offsetY: Float,
        width: Float,
        height: Float,
    ) {
        val params = preset.resolve(isDarkTheme(hostView.context))
        val intensity =
            (params.startIntensity + (params.endIntensity - params.startIntensity) * progress) *
                intensityScale
        var radius = params.startRadius + (params.endRadius - params.startRadius) * progress
        if (isExtinguishing) {
            radius += (1.0f - progress) * (params.endRadius * 2.0f)
        }

        val shader = sharedSpotLightShader()
        shader.setFloatUniform("resolution", width, height)
        shader.setFloatUniform("u_lightPosAndHeight", lightX - offsetX, lightY - offsetY, radius, intensity)
        shader.setFloatUniform("u_lightColorAndAmbient", 1.0f, 1.0f, 1.0f, params.ambientStrength)
        shader.setFloatUniform(
            "u_lightingParams",
            params.diffuseStrength,
            params.lightHeight,
            params.noise,
            params.ditherN,
        )
        paint.shader = shader
        paint.blendMode = params.blendMode

        val save = canvas.save()
        canvas.clipPath(clipPath)
        if (offsetX != 0f || offsetY != 0f) {
            canvas.translate(offsetX, offsetY)
        }
        canvas.drawPaint(paint)
        canvas.restoreToCount(save)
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
        val a = diff
        val b = (velocity + zeta * omega * diff) / omegaD
        val newDiff = (a * cosTerm + b * sinTerm) * decay
        val newVel =
            ((b * omegaD - a * zeta * omega) * cosTerm - (a * omegaD + b * zeta * omega) * sinTerm) * decay
        onResult(target + newDiff, newVel)
    }

    companion object {
        // COS 17 COUISpotLightEffect spring omegas aligned with Compose TouchPointIllumination
        private const val GLOW_APPEAR_OMEGA = (2.0 * PI / 0.15).toFloat()
        private const val GLOW_EXTINGUISH_OMEGA = (2.0 * PI / 0.40).toFloat()
        private const val FOLLOW_OMEGA = (2.0 * PI / 0.12).toFloat()
        private const val FOLLOW_ZETA = 0.88f
    }
}
