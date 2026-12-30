/*
 * Copyright (C) 2026 Lunaris CLO
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.lunaris

import android.content.Context
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Region
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.statusbar.policy.ConfigurationController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArraySet
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lightweight Screen Shade / Anti-Peeping overlay controller.
 * Uses a single overlay window with a custom touchable region so the shades and
 * drag handles always move together in the same frame with zero IPC lag.
 * Attaches zero windows and consumes zero resources when disabled.
 */
@SysUISingleton
class AntiPeepController
@Inject
constructor(
    @Application private val context: Context,
    @Main private val mainHandler: Handler,
    private val configurationController: ConfigurationController,
) : CoreStartable, ConfigurationController.ConfigurationListener {

    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density

    private var attached = false
    private var enabled = false
    private var notifEnabled = false
    private var notifStrength = DEFAULT_NOTIF_STRENGTH
    private var opacity = DEFAULT_OPACITY
    private var topRatio = DEFAULT_TOP_RATIO
    private var bottomRatio = DEFAULT_BOTTOM_RATIO
    private var exitXRatio = DEFAULT_EXIT_X_RATIO
    private var exitYRatio = DEFAULT_EXIT_Y_RATIO

    private var container: FrameLayout? = null
    private var topShade: View? = null
    private var bottomShade: View? = null
    private var topHandle: View? = null
    private var bottomHandle: View? = null
    private var exitButton: View? = null

    private var lastWidth = 0
    private var lastHeight = 0

    private val handleWidthPx = dp(56)
    private val handleHeightPx = dp(28)
    private val handleRightMarginPx = dp(24)
    private val exitBtnSizePx = dp(44)

    private val touchRegionListener =
        ViewTreeObserver.OnComputeInternalInsetsListener { info ->
            info.setTouchableInsets(ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION)
            val region = info.touchableRegion
            region.setEmpty()
            addViewToRegion(topHandle, region)
            addViewToRegion(bottomHandle, region)
            addViewToRegion(exitButton, region)
        }

    private fun addViewToRegion(view: View?, region: Region) {
        if (view == null || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
            return
        }
        val left = view.x.roundToInt()
        val top = view.y.roundToInt()
        region.op(left, top, left + view.width, top + view.height, Region.Op.UNION)
    }

    private val observer =
        object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                val prevNotifEnabled = notifEnabled
                val prevNotifStrength = notifStrength
                readSettings()
                val enabledUri = Settings.System.getUriFor(KEY_ENABLED)
                val notifUri = Settings.System.getUriFor(KEY_NOTIF_ENABLED)
                if (enabled && notifEnabled) {
                    if (uri == notifUri) {
                        enabled = false
                        saveInt(KEY_ENABLED, 0)
                    } else {
                        // Turning on full Anti-Peeping (or unknown bulk change) disables notification mode.
                        notifEnabled = false
                        saveInt(KEY_NOTIF_ENABLED, 0)
                    }
                }
                if (enabled) {
                    if (!attached) show() else updateLayout()
                } else {
                    hide()
                }
                if (prevNotifEnabled != notifEnabled || prevNotifStrength != notifStrength
                        || uri == enabledUri || uri == notifUri || uri == null) {
                    updateNotifState()
                }
            }
        }

    override fun start() {
        val resolver = context.contentResolver
        listOf(
            KEY_ENABLED,
            KEY_NOTIF_ENABLED,
            KEY_NOTIF_STRENGTH,
            KEY_OPACITY,
            KEY_TOP_RATIO,
            KEY_BOTTOM_RATIO,
            KEY_EXIT_X_RATIO,
            KEY_EXIT_Y_RATIO,
        ).forEach { key ->
            resolver.registerContentObserver(
                Settings.System.getUriFor(key),
                false,
                observer,
                UserHandle.USER_ALL,
            )
        }
        configurationController.addCallback(this)
        readSettings()
        if (enabled && notifEnabled) {
            notifEnabled = false
            saveInt(KEY_NOTIF_ENABLED, 0)
        }
        updateNotifState()
        if (enabled) show()
    }

    override fun onConfigChanged(newConfig: Configuration) {
        if (attached) updateLayout()
    }

    private fun readSettings() {
        val cr = context.contentResolver
        enabled = Settings.System.getIntForUser(cr, KEY_ENABLED, 0, UserHandle.USER_CURRENT) == 1
        notifEnabled = Settings.System.getIntForUser(
            cr,
            KEY_NOTIF_ENABLED,
            0,
            UserHandle.USER_CURRENT,
        ) == 1
        notifStrength = Settings.System.getIntForUser(
            cr,
            KEY_NOTIF_STRENGTH,
            DEFAULT_NOTIF_STRENGTH,
            UserHandle.USER_CURRENT,
        ).coerceIn(10, 95)
        opacity = Settings.System.getIntForUser(
            cr,
            KEY_OPACITY,
            DEFAULT_OPACITY,
            UserHandle.USER_CURRENT,
        ).coerceIn(10, 95)
        topRatio = Settings.System.getFloatForUser(
            cr,
            KEY_TOP_RATIO,
            DEFAULT_TOP_RATIO,
            UserHandle.USER_CURRENT,
        ).coerceIn(0.05f, 0.80f)
        bottomRatio = Settings.System.getFloatForUser(
            cr,
            KEY_BOTTOM_RATIO,
            DEFAULT_BOTTOM_RATIO,
            UserHandle.USER_CURRENT,
        ).coerceIn(topRatio + MIN_GAP_RATIO, 0.95f)
        exitXRatio = Settings.System.getFloatForUser(
            cr,
            KEY_EXIT_X_RATIO,
            DEFAULT_EXIT_X_RATIO,
            UserHandle.USER_CURRENT,
        ).coerceIn(0.05f, 0.95f)
        exitYRatio = Settings.System.getFloatForUser(
            cr,
            KEY_EXIT_Y_RATIO,
            DEFAULT_EXIT_Y_RATIO,
            UserHandle.USER_CURRENT,
        ).coerceIn(0.06f, 0.92f)
    }

    private fun saveFloat(key: String, value: Float) {
        Settings.System.putFloatForUser(
            context.contentResolver,
            key,
            value,
            UserHandle.USER_CURRENT,
        )
    }

    private fun saveInt(key: String, value: Int) {
        Settings.System.putIntForUser(
            context.contentResolver,
            key,
            value,
            UserHandle.USER_CURRENT,
        )
    }

    private fun screenWidth(): Int = wm?.maximumWindowMetrics?.bounds?.width()
        ?: context.resources.displayMetrics.widthPixels

    private fun screenHeight(): Int = wm?.maximumWindowMetrics?.bounds?.height()
        ?: context.resources.displayMetrics.heightPixels

    private fun readInsets(): Insets {
        val metrics = wm?.maximumWindowMetrics ?: return Insets.NONE
        return metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
    }

    private fun shadeColor(): Int {
        val alpha = ((opacity / 100f) * 255f).roundToInt().coerceIn(25, 242)
        return Color.argb(alpha, 0, 0, 0)
    }

    private fun containerParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
            setFitInsetsSides(0)
            setFitInsetsIgnoringVisibility(true)
            privateFlags = privateFlags or WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY
            title = "AntiPeepOverlay"
        }

    private fun show() {
        val manager = wm ?: return
        if (attached) return

        val root = FrameLayout(context).apply {
            setOnApplyWindowInsetsListener { _, _ ->
                if (attached) applyGeometry(screenWidth(), screenHeight())
                WindowInsets.CONSUMED
            }
        }
        val topView = View(context).apply {
            setBackgroundColor(shadeColor())
            pivotY = 0f
        }
        val bottomView = View(context).apply {
            setBackgroundColor(shadeColor())
            pivotY = 0f
        }
        val tHandle = createHandleView(isTop = true)
        val bHandle = createHandleView(isTop = false)
        val exitBtn = createExitButton()

        val sw = screenWidth()
        val sh = screenHeight()
        lastWidth = sw
        lastHeight = sh

        // Full-height shade views moved purely with translationY so dragging needs zero layout/IPC.
        root.addView(
            topView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, sh),
        )
        root.addView(
            bottomView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, sh),
        )
        root.addView(
            tHandle,
            FrameLayout.LayoutParams(handleWidthPx, handleHeightPx),
        )
        root.addView(
            bHandle,
            FrameLayout.LayoutParams(handleWidthPx, handleHeightPx),
        )
        root.addView(
            exitBtn,
            FrameLayout.LayoutParams(exitBtnSizePx, exitBtnSizePx),
        )

        topShade = topView
        bottomShade = bottomView
        topHandle = tHandle
        bottomHandle = bHandle
        exitButton = exitBtn
        container = root

        applyGeometry(sw, sh)

        runCatching {
            manager.addView(root, containerParams())
            root.viewTreeObserver.addOnComputeInternalInsetsListener(touchRegionListener)
            attached = true
        }.onFailure {
            runCatching { manager.removeViewImmediate(root) }
            container = null
            topShade = null
            bottomShade = null
            topHandle = null
            bottomHandle = null
            exitButton = null
        }
    }

    private fun hide() {
        if (!attached) return
        val manager = wm ?: return
        container?.let { root ->
            if (root.viewTreeObserver.isAlive) {
                root.viewTreeObserver.removeOnComputeInternalInsetsListener(touchRegionListener)
            }
            runCatching { manager.removeViewImmediate(root) }
        }
        container = null
        topShade = null
        bottomShade = null
        topHandle = null
        bottomHandle = null
        exitButton = null
        lastWidth = 0
        lastHeight = 0
        attached = false
    }

    private fun updateLayout() {
        if (!attached) return
        val sw = screenWidth()
        val sh = screenHeight()
        if (sw != lastWidth || sh != lastHeight) {
            lastWidth = sw
            lastHeight = sh
            topShade?.layoutParams = (topShade?.layoutParams as? FrameLayout.LayoutParams)?.apply {
                height = sh
            }
            bottomShade?.layoutParams =
                (bottomShade?.layoutParams as? FrameLayout.LayoutParams)?.apply {
                    height = sh
                }
        }
        applyGeometry(sw, sh)
    }

    private fun applyGeometry(sw: Int, sh: Int) {
        val insets = readInsets()
        val topY = (topRatio * sh)
        val bottomY = (bottomRatio * sh)
        val color = shadeColor()

        // Shades stay edge-to-edge so status bar, cutout, and nav bar remain covered.
        topShade?.let {
            it.setBackgroundColor(color)
            it.translationY = topY - sh
        }
        bottomShade?.let {
            it.setBackgroundColor(color)
            it.translationY = bottomY
        }
        // Keep interactive controls inside system bar and display cutout safe bounds.
        val handleX = (sw - insets.right - handleWidthPx - handleRightMarginPx)
            .coerceAtLeast(insets.left)
            .toFloat()
        val minHandleY = insets.top.toFloat()
        val maxHandleY = (sh - insets.bottom - handleHeightPx)
            .toFloat()
            .coerceAtLeast(minHandleY)
        topHandle?.let {
            it.translationX = handleX
            it.translationY = (topY - handleHeightPx).coerceIn(minHandleY, maxHandleY)
        }
        bottomHandle?.let {
            it.translationX = handleX
            it.translationY = bottomY.coerceIn(minHandleY, maxHandleY)
        }
        exitButton?.let {
            val edgePad = dp(8)
            val minExitX = (insets.left + edgePad).toFloat()
            val maxExitX = (sw - insets.right - exitBtnSizePx - edgePad)
                .toFloat()
                .coerceAtLeast(minExitX)
            val minExitY = (insets.top + edgePad).toFloat()
            val maxExitY = (sh - insets.bottom - exitBtnSizePx - edgePad)
                .toFloat()
                .coerceAtLeast(minExitY)
            val ex = (exitXRatio * sw - exitBtnSizePx / 2f).coerceIn(minExitX, maxExitX)
            val ey = (exitYRatio * sh - exitBtnSizePx / 2f).coerceIn(minExitY, maxExitY)
            it.translationX = ex
            it.translationY = ey
        }
        container?.invalidate()
    }

    private fun createHandleView(isTop: Boolean): View {
        val view = HandleTabView(context, isTop)
        var startRawX = 0f
        var startRawY = 0f
        var startTop = 0f
        var startBottom = 0f
        var startOpacity = 0

        view.setOnTouchListener { _, event ->
            val sh = screenHeight().toFloat().coerceAtLeast(1f)
            val sw = screenWidth().toFloat().coerceAtLeast(1f)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startTop = topRatio
                    startBottom = bottomRatio
                    startOpacity = opacity
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dyRatio = (event.rawY - startRawY) / sh
                    val dxRatio = (event.rawX - startRawX) / sw
                    if (abs(event.rawX - startRawX) > abs(event.rawY - startRawY) * 1.4f) {
                        // Horizontal drag adjusts transparency smoothly
                        opacity = (startOpacity + (dxRatio * 90f).roundToInt()).coerceIn(10, 95)
                    } else if (isTop) {
                        topRatio = (startTop + dyRatio).coerceIn(0.05f, bottomRatio - MIN_GAP_RATIO)
                    } else {
                        bottomRatio = (startBottom + dyRatio).coerceIn(topRatio + MIN_GAP_RATIO, 0.95f)
                    }
                    applyGeometry(sw.roundToInt(), sh.roundToInt())
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    saveFloat(KEY_TOP_RATIO, topRatio)
                    saveFloat(KEY_BOTTOM_RATIO, bottomRatio)
                    saveInt(KEY_OPACITY, opacity)
                    true
                }
                else -> false
            }
        }
        return view
    }

    private fun createExitButton(): View {
        val view = ExitButtonView(context)
        var startRawX = 0f
        var startRawY = 0f
        var startX = 0f
        var startY = 0f
        var moved = false
        val touchSlop = dp(8)

        view.setOnTouchListener { _, event ->
            val sw = screenWidth().toFloat().coerceAtLeast(1f)
            val sh = screenHeight().toFloat().coerceAtLeast(1f)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startX = exitXRatio
                    startY = exitYRatio
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moved = true
                    }
                    if (moved) {
                        exitXRatio = (startX + dx / sw).coerceIn(0.06f, 0.94f)
                        exitYRatio = (startY + dy / sh).coerceIn(0.06f, 0.92f)
                        applyGeometry(sw.roundToInt(), sh.roundToInt())
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        saveFloat(KEY_EXIT_X_RATIO, exitXRatio)
                        saveFloat(KEY_EXIT_Y_RATIO, exitYRatio)
                    } else {
                        saveInt(KEY_ENABLED, 0)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        return view
    }

    private fun dp(v: Int): Int = (v * density).roundToInt()

    /** Compact rounded tab with a 4-way diamond drag icon matching the Screen Shade UI. */
    private class HandleTabView(context: Context, isTop: Boolean) : View(context) {
        private val d = context.resources.displayMetrics.density
        private val bg = GradientDrawable().apply {
            setColor(Color.argb(215, 28, 30, 36))
            val r = 14f * d
            cornerRadii = if (isTop) {
                floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            } else {
                floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
            }
        }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val path = Path()

        init {
            background = bg
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val o = 6.5f * d
            val w = 2.6f * d
            // 4-way tiny diamond arrows
            path.reset()
            // Up
            path.moveTo(cx, cy - o)
            path.lineTo(cx - w, cy - o + w)
            path.lineTo(cx + w, cy - o + w)
            path.close()
            // Down
            path.moveTo(cx, cy + o)
            path.lineTo(cx - w, cy + o - w)
            path.lineTo(cx + w, cy + o - w)
            path.close()
            // Left
            path.moveTo(cx - o, cy)
            path.lineTo(cx - o + w, cy - w)
            path.lineTo(cx - o + w, cy + w)
            path.close()
            // Right
            path.moveTo(cx + o, cy)
            path.lineTo(cx + o - w, cy - w)
            path.lineTo(cx + o - w, cy + w)
            path.close()
            canvas.drawPath(path, paint)
        }
    }

    /** Movable circular exit button matching the top-right exit icon. */
    private class ExitButtonView(context: Context) : View(context) {
        private val d = context.resources.displayMetrics.density
        private val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(220, 32, 35, 42))
            setStroke((1f * d).roundToInt(), Color.argb(90, 255, 255, 255))
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 1.9f * d
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        init {
            background = bg
            contentDescription = "Exit Anti-Peeping"
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val s = 7.5f * d
            // Door outline on left + right-pointing exit arrow
            canvas.drawLine(cx - s, cy - s, cx + s * 0.1f, cy - s, strokePaint)
            canvas.drawLine(cx - s, cy - s, cx - s, cy + s, strokePaint)
            canvas.drawLine(cx - s, cy + s, cx + s * 0.1f, cy + s, strokePaint)
            canvas.drawLine(cx - s * 0.35f, cy, cx + s, cy, strokePaint)
            canvas.drawLine(cx + s * 0.45f, cy - s * 0.55f, cx + s, cy, strokePaint)
            canvas.drawLine(cx + s * 0.45f, cy + s * 0.55f, cx + s, cy, strokePaint)
        }
    }

    private fun updateNotifState() {
        val active = notifEnabled && !enabled
        val scrim = if (active) {
            Color.argb(computeNotifScrimAlpha(notifStrength), 0, 0, 0)
        } else {
            0
        }
        notifEnabledState = active
        notifStrengthState = notifStrength
        notifScrimColorState = scrim
        _notifStateFlow.value = NotifAntiPeepState(active, notifStrength)
        for (listener in notifListeners) {
            listener.onNotifAntiPeepChanged(active, notifStrength, scrim)
        }
    }

    data class NotifAntiPeepState(
        val enabled: Boolean,
        val strength: Int,
    )

    interface NotifAntiPeepListener {
        fun onNotifAntiPeepChanged(
            enabled: Boolean,
            strength: Int,
            scrimColor: Int,
        )
    }

    companion object {
        const val KEY_ENABLED = "anti_peep_enabled"
        const val KEY_NOTIF_ENABLED = "anti_peep_notif_enabled"
        const val KEY_NOTIF_STRENGTH = "anti_peep_notif_strength"
        const val KEY_OPACITY = "anti_peep_opacity"
        const val KEY_TOP_RATIO = "anti_peep_top_ratio"
        const val KEY_BOTTOM_RATIO = "anti_peep_bottom_ratio"
        const val KEY_EXIT_X_RATIO = "anti_peep_exit_x_ratio"
        const val KEY_EXIT_Y_RATIO = "anti_peep_exit_y_ratio"

        const val DEFAULT_OPACITY = 75
        const val DEFAULT_NOTIF_STRENGTH = 75
        const val DEFAULT_TOP_RATIO = 0.62f
        const val DEFAULT_BOTTOM_RATIO = 0.80f
        const val DEFAULT_EXIT_X_RATIO = 0.84f
        const val DEFAULT_EXIT_Y_RATIO = 0.12f
        private const val MIN_GAP_RATIO = 0.10f

        @Volatile private var notifEnabledState = false
        @Volatile private var notifStrengthState = DEFAULT_NOTIF_STRENGTH
        @Volatile private var notifScrimColorState = 0
        private val notifListeners = CopyOnWriteArraySet<NotifAntiPeepListener>()
        private val _notifStateFlow =
            MutableStateFlow(NotifAntiPeepState(enabled = false, strength = DEFAULT_NOTIF_STRENGTH))

        @JvmStatic
        val notifStateFlow: StateFlow<NotifAntiPeepState> = _notifStateFlow.asStateFlow()

        @JvmStatic
        fun computeNotifScrimAlpha(strength: Int): Int =
            ((strength.coerceIn(10, 95) / 100f) * 220f).roundToInt().coerceIn(20, 210)

        @JvmStatic
        fun addNotifListener(listener: NotifAntiPeepListener) {
            notifListeners.add(listener)
            listener.onNotifAntiPeepChanged(
                notifEnabledState,
                notifStrengthState,
                notifScrimColorState,
            )
        }

        @JvmStatic
        fun removeNotifListener(listener: NotifAntiPeepListener) {
            notifListeners.remove(listener)
        }
    }
}
