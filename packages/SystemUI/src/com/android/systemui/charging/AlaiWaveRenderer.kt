/*
 * Copyright (C) 2026 Alai CLO
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.charging

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders the centered monochrome silver-white Alai Wave charging animation
 * matching the ALAI CLO boot animation aesthetic.
 */
internal class AlaiWaveRenderer(context: Context) {

    private class Mote(
        val u: Float,
        val yBiasDp: Float,
        val radiusDp: Float,
        val speed: Float,
        val phase: Float,
    )

    private val density = context.resources.displayMetrics.density
    // Use standard alpha blending (null xfermode) so strokes & ribbons stay vivid on transparent HWUI canvases.
    private val addMode: PorterDuffXfermode? = null

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
        typeface = Typeface.create(
            Typeface.create(
                context.getString(com.android.internal.R.string.config_headlineFontFamily),
                Typeface.NORMAL,
            ),
            500,
            false,
        )
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.28f
        typeface = Typeface.create(
            Typeface.create(
                context.getString(com.android.internal.R.string.config_bodyFontFamily),
                Typeface.NORMAL,
            ),
            400,
            false,
        )
    }

    private val steps = 96
    private val wavePaths = Array(5) { Path() }
    private val ribbonPath = Path()
    private val waveX = Array(5) { FloatArray(steps + 1) }
    private val waveY = Array(5) { FloatArray(steps + 1) }
    private val expands = FloatArray(5)
    private val delays = floatArrayOf(0.000f, 0.016f, 0.030f, 0.042f, 0.052f)
    private val waveAmps = FloatArray(5)
    private val waveFreqs = floatArrayOf(1.8f, 2.2f, 2.5f, 1.6f, 2.9f)
    private val wavePhases = FloatArray(5)
    private val waveHAmps = floatArrayOf(0.25f, 0.22f, 0.20f, 0.18f, 0.24f)
    private val waveHFreqs = floatArrayOf(2.8f, 3.3f, 3.6f, 2.6f, 4.1f)

    private val motes = Array(18) { i ->
        Mote(
            u = ((i * 0.37f + 0.13f) % 1f) * 1.6f - 0.8f,
            yBiasDp = sin(i * 4.7f) * 24f,
            radiusDp = 0.8f + (i % 3) * 0.45f,
            speed = 0.35f + (i % 5) * 0.11f,
            phase = i * 1.9f,
        )
    }

    // Exact ALAI CLO boot animation monochrome silver/cool-slate palette
    private val colCore = Color.rgb(255, 255, 255)
    private val colHi   = Color.rgb(228, 236, 248)
    private val colMid  = Color.rgb(158, 174, 200)
    private val colDeep = Color.rgb(74, 92, 124)
    private val colHalo = Color.rgb(180, 198, 224)

    fun draw(
        canvas: Canvas,
        progress: Float,
        elapsedSec: Float,
        batteryLevel: Int,
        glowIntensity: Float,
    ) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        if (w <= 0f || h <= 0f) return

        val t = progress.coerceIn(0f, 1f)
        val cx = w * 0.5f
        val cy = h * 0.50f
        val maxHalfW = w * 0.44f
        val speed = elapsedSec * 2.45f
        val glow = glowIntensity.coerceIn(0.25f, 1.25f)

        val envIn = smooth(0.11f, 0.20f, t)
        val envOut = 1f - smooth(0.84f, 0.98f, t)
        val env = envIn * envOut

        // Soft dark backdrop scrim so the silver-white wave and typography stay vivid over any wallpaper
        val scrimAlpha = (smooth(0.0f, 0.14f, t) * (1f - smooth(0.84f, 0.99f, t)) * 0.62f).coerceIn(0f, 1f)
        if (scrimAlpha > 0.005f) {
            fillPaint.xfermode = null
            fillPaint.shader = null
            fillPaint.color = withAlpha(Color.BLACK, scrimAlpha)
            canvas.drawRect(0f, 0f, w, h, fillPaint)
        }

        // 1. Start: Charge spark rises from bottom USB-C port -> snaps to center
        if (t <= 0.20f) {
            val riseT = (t / 0.13f).coerceIn(0f, 1f)
            val riseE = easeOutQuart(riseT)
            val startY = h + dp(8f)
            val dotY = startY - (startY - cy) * riseE
            val dotFade = if (t < 0.13f) smooth(0f, 0.025f, t) else 1f - smooth(0.13f, 0.20f, t)

            if (riseT < 1f) {
                val trailLen = dp(96f) * (1f - riseT * 0.45f)
                strokePaint.xfermode = addMode
                strokePaint.strokeWidth = dp(2.0f)
                strokePaint.shader = LinearGradient(
                    cx, dotY, cx, min(h, dotY + trailLen),
                    intArrayOf(
                        withAlpha(colCore, 0.85f * dotFade * glow),
                        withAlpha(colHi, 0.35f * dotFade * glow),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.35f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawLine(cx, dotY, cx, min(h, dotY + trailLen), strokePaint)
                strokePaint.shader = null
            }

            val dotR = dp(16f + 10f * max(0f, (t - 0.12f) / 0.08f))
            fillPaint.xfermode = addMode
            fillPaint.shader = RadialGradient(
                cx, dotY, dotR,
                intArrayOf(
                    withAlpha(colCore, 1.0f * dotFade * glow),
                    withAlpha(colHi, 0.65f * dotFade * glow),
                    withAlpha(colDeep, 0.22f * dotFade * glow),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.28f, 0.65f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(cx, dotY, dotR, fillPaint)
            fillPaint.shader = null
        }

        // 2. Start: Dual monochrome ripple ring + hairline horizontal flash
        if (t in 0.12f..0.34f) {
            val it = (t - 0.12f) / 0.22f
            val rippleR = dp(6f + easeOutQuart(it) * 92f)
            val rippleA = (1f - smooth(0.10f, 1f, it)) * 0.52f * glow
            strokePaint.xfermode = addMode
            strokePaint.shader = null
            strokePaint.color = withAlpha(colHi, rippleA)
            strokePaint.strokeWidth = dp(1.5f - 0.7f * it)
            canvas.drawCircle(cx, cy, rippleR, strokePaint)

            strokePaint.color = withAlpha(colCore, rippleA * 0.55f)
            strokePaint.strokeWidth = dp(1.0f)
            canvas.drawCircle(cx, cy, rippleR * 0.68f, strokePaint)

            val flashHW = easeOutQuart((it * 1.45f).coerceIn(0f, 1f)) * maxHalfW * 1.06f
            val flashA = smooth(0f, 0.12f, it) * (1f - smooth(0.28f, 0.85f, it)) * 0.72f * glow
            if (flashA > 0.005f && flashHW > 1f) {
                strokePaint.strokeWidth = dp(1.6f)
                strokePaint.shader = LinearGradient(
                    cx - flashHW, cy, cx + flashHW, cy,
                    intArrayOf(Color.TRANSPARENT, withAlpha(colCore, flashA), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawLine(cx - flashHW, cy, cx + flashHW, cy, strokePaint)
                strokePaint.shader = null
            }
        }

        // 3. Soft ambient lunar halo behind the center wave
        if (env > 0.004f) {
            val breath = 0.92f + 0.08f * sin(elapsedSec * 2.2f)
            val auraR = dp(150f) * breath * (0.55f + 0.45f * env)
            fillPaint.xfermode = addMode
            fillPaint.shader = RadialGradient(
                cx, cy - dp(4f), auraR,
                intArrayOf(
                    withAlpha(colHalo, 0.24f * env * glow),
                    withAlpha(colDeep, 0.16f * env * glow),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawCircle(cx, cy - dp(4f), auraR, fillPaint)
            fillPaint.shader = null
        }

        // 4. Staggered 5-layer silk wave unfold -> breathe -> flatten & converge
        val flatten = smooth(0.70f, 0.88f, t)
        val convergeIn = smooth(0.76f, 0.94f, t)
        val waveBreath = 0.88f + 0.12f * sin(elapsedSec * 1.9f)
        val layerAlpha = smooth(0.12f, 0.19f, t) * (1f - smooth(0.86f, 0.96f, t))

        for (i in 0 until 5) {
            val enter = easeOutQuart(((t - (0.125f + delays[i])) / 0.17f).coerceIn(0f, 1f))
            val exit = 1f - easeInOutQuart(
                ((convergeIn - delays[i] * 1.4f) / (1f - delays[i] * 1.4f)).coerceIn(0f, 1f)
            )
            expands[i] = enter * exit
        }

        val ampDecay = 1f - flatten * 0.92f
        val ampMain = dp(23f) * waveBreath * ampDecay
        val ampMid  = dp(17f) * waveBreath * ampDecay
        val ampFine = dp(11f) * waveBreath * ampDecay

        val shimmerX = cx + sin(elapsedSec * 1.75f) * maxHalfW * 0.68f
        val shimmerW = maxHalfW * 0.42f

        if (layerAlpha > 0.005f) {
            waveAmps[0] = ampMain * 1.12f
            waveAmps[1] = ampMain * 0.88f
            waveAmps[2] = ampMid * 1.05f
            waveAmps[3] = ampMid * 0.76f
            waveAmps[4] = ampFine
            wavePhases[0] = speed * 0.78f + 0.4f
            wavePhases[1] = -speed * 0.96f + 1.9f
            wavePhases[2] = speed * 1.18f + 3.1f
            wavePhases[3] = -speed * 1.28f + 0.9f
            wavePhases[4] = speed * 1.52f + 2.2f

            for (i in 0 until 5) {
                sampleWave(
                    i, cx, cy, maxHalfW * expands[i], waveAmps[i] * expands[i],
                    waveFreqs[i], wavePhases[i], waveHAmps[i], waveHFreqs[i],
                )
            }

            // Soft translucent mist fills between waves so it never looks like flat single lines
            val mistScale = (1f - flatten * 0.8f) * layerAlpha * glow
            fillRibbon(canvas, 0, 1, cx, maxHalfW, colDeep, 0.28f * mistScale)
            fillRibbon(canvas, 1, 2, cx, maxHalfW, colMid,  0.18f * mistScale)
            fillRibbon(canvas, 2, 3, cx, maxHalfW, colHi,   0.13f * mistScale)

            // Outer diffuse halo strokes
            strokeWave(canvas, 0, cx, maxHalfW * expands[0], colDeep, dp(13f), 0.36f * layerAlpha * glow, shimmerX, shimmerW, false)
            strokeWave(canvas, 1, cx, maxHalfW * expands[1], colMid,  dp(9f),  0.32f * layerAlpha * glow, shimmerX, shimmerW, false)

            // Crisp layered silk strokes
            strokeWave(canvas, 0, cx, maxHalfW * expands[0], colMid,  dp(1.15f), 0.48f * layerAlpha * glow, shimmerX, shimmerW, false)
            strokeWave(canvas, 1, cx, maxHalfW * expands[1], colHi,   dp(1.35f), 0.60f * layerAlpha * glow, shimmerX, shimmerW, false)
            strokeWave(canvas, 2, cx, maxHalfW * expands[2], colHi,   dp(1.65f), 0.78f * layerAlpha * glow, shimmerX, shimmerW, true)
            strokeWave(canvas, 3, cx, maxHalfW * expands[3], colMid,  dp(1.10f), 0.50f * layerAlpha * glow, shimmerX, shimmerW, false)
            strokeWave(canvas, 4, cx, maxHalfW * expands[4], colCore, dp(1.90f), 0.94f * layerAlpha * glow, shimmerX, shimmerW, true)
        }

        // 5. Delicate floating motes along the wave band
        val moteEnv = smooth(0.18f, 0.30f, t) * (1f - smooth(0.70f, 0.86f, t))
        if (moteEnv > 0.005f) {
            fillPaint.xfermode = addMode
            fillPaint.shader = null
            for (m in motes) {
                val mx = cx + m.u * maxHalfW * 0.95f
                val my = cy + dp(m.yBiasDp) * (1f - flatten * 0.6f) + sin(elapsedSec * m.speed * 3f + m.phase) * dp(9f)
                val tw = 0.25f + 0.75f * (0.5f + 0.5f * sin(elapsedSec * 2.6f + m.phase))
                val edgeFade = max(0f, 1f - abs(m.u) * 1.15f)
                fillPaint.color = withAlpha(colHi, 0.55f * tw * edgeFade * moteEnv * glow)
                canvas.drawCircle(mx, my, dp(m.radiusDp), fillPaint)
            }
        }

        // 6. End: Closing pearl spark dot + gentle release ripple
        if (t in 0.82f..0.99f) {
            val et = (t - 0.82f) / 0.17f
            val endDotA = smooth(0f, 0.28f, et) * (1f - easeInCubic(smooth(0.32f, 1f, et)))
            val endDotR = dp(16f) * (1f - 0.68f * smooth(0.30f, 1f, et))
            if (endDotA > 0.01f) {
                fillPaint.xfermode = addMode
                fillPaint.shader = RadialGradient(
                    cx, cy, max(1f, endDotR),
                    intArrayOf(
                        withAlpha(colCore, 0.95f * endDotA * glow),
                        withAlpha(colHi, 0.52f * endDotA * glow),
                        Color.TRANSPARENT,
                    ),
                    floatArrayOf(0f, 0.38f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(cx, cy, endDotR, fillPaint)
                fillPaint.shader = null
            }
            if (et > 0.22f) {
                val cr = (et - 0.22f) / 0.78f
                strokePaint.xfermode = addMode
                strokePaint.shader = null
                strokePaint.color = withAlpha(colHi, (1f - cr) * 0.26f * glow)
                strokePaint.strokeWidth = dp(1.0f)
                canvas.drawCircle(cx, cy, dp(6f + easeOutCubic(cr) * 38f), strokePaint)
            }
        }

        // 7. Minimal ALAI-style typography above and below the wave
        val textIn = smooth(0.16f, 0.30f, t)
        val textOut = 1f - smooth(0.72f, 0.86f, t)
        val textEnv = textIn * textOut
        val subIn = smooth(0.22f, 0.36f, t)
        val subOut = 1f - smooth(0.68f, 0.82f, t)
        val subEnv = subIn * subOut

        val fillProg = easeOutQuart(((t - 0.16f) / 0.28f).coerceIn(0f, 1f))
        val shownPct = (batteryLevel * fillProg).roundToInt()
        val pctOffsetY = (1f - easeOutCubic(textIn)) * dp(14f) - smooth(0.72f, 0.86f, t) * dp(10f)
        val subOffsetY = (1f - easeOutCubic(subIn)) * dp(8f) - smooth(0.68f, 0.82f, t) * dp(6f)

        if (textEnv > 0.005f) {
            textPaint.textSize = dp(42f)
            textPaint.color = withAlpha(colCore, 0.96f * textEnv)
            canvas.drawText("$shownPct%", cx, cy - dp(54f) + pctOffsetY, textPaint)
        }
        if (subEnv > 0.005f) {
            subPaint.textSize = dp(11f)
            subPaint.color = withAlpha(colHi, 0.58f * subEnv)
            val label = if (batteryLevel >= 100) "CHARGED" else "FAST CHARGING"
            canvas.drawText(label, cx, cy + dp(66f) + subOffsetY, subPaint)
        }

        fillPaint.xfermode = null
        strokePaint.xfermode = null
    }

    private fun sampleWave(
        index: Int,
        cx: Float,
        cy: Float,
        halfW: Float,
        amp: Float,
        freq: Float,
        phase: Float,
        harmAmp: Float,
        harmFreq: Float,
    ) {
        val path = wavePaths[index]
        val xs = waveX[index]
        val ys = waveY[index]
        path.reset()
        if (halfW <= 2f) return
        val piF = PI.toFloat()
        for (i in 0..steps) {
            val u = (i.toFloat() / steps) * 2f - 1f
            val win = cos(u * piF * 0.5f).coerceAtLeast(0f).pow(1.65f)
            val yOff = (sin(u * piF * freq + phase) * amp +
                sin(u * piF * harmFreq - phase * 1.3f) * (amp * harmAmp)) * win
            val px = cx + u * halfW
            val py = cy + yOff
            xs[i] = px
            ys[i] = py
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
    }

    private fun strokeWave(
        canvas: Canvas,
        index: Int,
        cx: Float,
        halfW: Float,
        color: Int,
        widthPx: Float,
        alpha: Float,
        shimmerX: Float,
        shimmerW: Float,
        highlightCrest: Boolean,
    ) {
        if (halfW <= 2f || alpha <= 0.005f) return
        val path = wavePaths[index]
        strokePaint.xfermode = addMode
        strokePaint.strokeWidth = widthPx
        strokePaint.shader = LinearGradient(
            cx - halfW, 0f, cx + halfW, 0f,
            intArrayOf(
                Color.TRANSPARENT,
                withAlpha(color, alpha * 0.45f),
                withAlpha(color, alpha),
                withAlpha(color, alpha * 0.45f),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.20f, 0.50f, 0.80f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, strokePaint)

        if (highlightCrest && shimmerW > 1f) {
            strokePaint.strokeWidth = max(dp(1f), widthPx * 0.72f)
            strokePaint.shader = LinearGradient(
                shimmerX - shimmerW, 0f, shimmerX + shimmerW, 0f,
                intArrayOf(Color.TRANSPARENT, withAlpha(colCore, min(1f, alpha * 1.15f)), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(path, strokePaint)
        }
        strokePaint.shader = null
    }

    private fun fillRibbon(
        canvas: Canvas,
        idxA: Int,
        idxB: Int,
        cx: Float,
        halfW: Float,
        color: Int,
        alpha: Float,
    ) {
        if (halfW <= 2f || alpha <= 0.004f) return
        val ax = waveX[idxA]
        val ay = waveY[idxA]
        val bx = waveX[idxB]
        val by = waveY[idxB]
        ribbonPath.reset()
        ribbonPath.moveTo(ax[0], ay[0])
        for (i in 1..steps) ribbonPath.lineTo(ax[i], ay[i])
        for (i in steps downTo 0) ribbonPath.lineTo(bx[i], by[i])
        ribbonPath.close()

        fillPaint.xfermode = addMode
        fillPaint.shader = LinearGradient(
            cx - halfW, 0f, cx + halfW, 0f,
            intArrayOf(
                Color.TRANSPARENT,
                withAlpha(color, alpha * 0.65f),
                withAlpha(color, alpha),
                withAlpha(color, alpha * 0.65f),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.26f, 0.50f, 0.74f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(ribbonPath, fillPaint)
        fillPaint.shader = null
    }

    private fun dp(value: Float): Float = value * density

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun easeOutCubic(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return 1f - (1f - c).pow(3)
    }

    private fun easeOutQuart(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return 1f - (1f - c).pow(4)
    }

    private fun easeInCubic(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * c
    }

    private fun easeInOutQuart(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return if (c < 0.5f) 8f * c * c * c * c else 1f - (-2f * c + 2f).pow(4) * 0.5f
    }
}
