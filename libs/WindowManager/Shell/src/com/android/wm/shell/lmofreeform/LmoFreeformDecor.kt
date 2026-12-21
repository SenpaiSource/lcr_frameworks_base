/*
 * SPDX-FileCopyrightText: Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.wm.shell.lmofreeform

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.graphics.drawable.Drawable
import android.provider.Settings
import android.util.Slog
import android.util.TypedValue
import android.view.Choreographer
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MenuInflater
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.SurfaceControlViewHost
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.ViewTreeObserver.InternalInsetsInfo
import android.view.WindowManager
import android.view.WindowlessWindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupMenu
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

@SuppressLint("ClickableViewAccessibility")
class LmoFreeformDecor(
    private val window: LmoFreeformWindow,
    private val controller: LmoFreeformController,
) {

    enum class WindowAction(val icon: String) {
        Close("ic_close"),
        Fullscreen("ic_maximize"),
        Minimize("ic_minimize"),
    }

    private class Host(
        val surface: SurfaceControl,
        val viewHost: SurfaceControlViewHost,
        val root: FrameLayout,
        val content: View,
        private val touchTargets: List<View>,
        private val params: (Int, Int) -> WindowManager.LayoutParams,
    ) {
        var windowWidth = 0
        var windowHeight = 0
        private val rect = Rect()

        val insetsListener = ViewTreeObserver.OnComputeInternalInsetsListener { info ->
            info.setTouchableInsets(InternalInsetsInfo.TOUCHABLE_INSETS_REGION)
            info.touchableRegion.setEmpty()
            for (view in touchTargets) {
                if (!view.isShown) continue
                rect.set(0, 0, view.width, view.height)
                root.offsetDescendantRectToMyCoords(view, rect)
                info.touchableRegion.op(rect, Region.Op.UNION)
            }
        }

        fun setWindowSize(width: Int, height: Int) {
            if (width == windowWidth && height == windowHeight) return
            windowWidth = width
            windowHeight = height
            viewHost.relayout(params(width, height))
        }

        fun setContentWidth(width: Int) {
            val params = content.layoutParams ?: return
            if (params.width == width) return
            params.width = width
            content.layoutParams = params
        }

        fun release(t: SurfaceControl.Transaction) {
            root.viewTreeObserver.removeOnComputeInternalInsetsListener(insetsListener)
            viewHost.release()
            t.remove(surface)
        }
    }

    private val context: Context = controller.context
    private val res = controller.resources
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val transaction = SurfaceControl.Transaction()
    private var topHost: Host? = null
    private var bottomHost: Host? = null
    private var iconHost: Host? = null
    private var veil: SurfaceControl? = null
    private var moveHandleIcon: ImageView? = null
    private var iconSize = 0
    private var width = 0
    private var height = 0
    private var resizing = false
    private var veilVisible = false
    private var veilAnimator: ValueAnimator? = null
    private var menu: PopupMenu? = null
    private var menuAnchor: View? = null
    private val anchorRect = Rect()

    var topInset = 0
        private set
    var bottomInset = 0
        private set

    fun attach(leash: SurfaceControl, width: Int, height: Int): Boolean {
        val display = controller.displayController.getDisplay(Display.DEFAULT_DISPLAY)
            ?: return false
        val content = res.inflate(FREEFORM_LAYOUT) ?: return false
        val topBar = res.child<ViewGroup>(content, "topBarView") ?: return false
        val bottomBar = res.child<ViewGroup>(content, "bottomBarView") ?: return false
        val handle = res.child<View>(content, "moveHandle") ?: return false
        val handleIcon = res.child<ImageView>(content, "moveHandleIcon") ?: return false
        val veilIcon = res.child<ImageView>(content, "veilAppIcon") ?: return false
        val leftScale = res.child<View>(content, "leftScaleView") ?: return false
        val rightScale = res.child<View>(content, "rightScaleView") ?: return false
        val pillTouch = res.child<View>(content, "gesturePillTouchView") ?: return false
        val pill = res.child<View>(content, "gesturePill") ?: return false
        val arrowBack = res.child<View>(content, "arrowBack") ?: return false

        topInset = topBar.layoutParams.height.coerceAtLeast(0)
        bottomInset = bottomBar.layoutParams.height.coerceAtLeast(0)
        iconSize = veilIcon.layoutParams.width.coerceAtLeast(1)
        detach(topBar)
        detach(bottomBar)
        detach(veilIcon)
        veilIcon.setImageDrawable(appIcon())

        handle.setOnClickListener { showActions(it) }
        handle.setOnTouchListener(MoveTouchListener())
        leftScale.setOnTouchListener(ResizeTouchListener(anchorRight = true))
        rightScale.setOnTouchListener(ResizeTouchListener(anchorRight = false))
        val bottomTarget = if (isGestureMode()) {
            pillTouch.setOnClickListener { window.goBack() }
            pillTouch.setOnTouchListener(PillGestureController(pill))
            pillTouch
        } else {
            pillTouch.visibility = View.GONE
            arrowBack.visibility = View.VISIBLE
            arrowBack.setOnClickListener { window.goBack() }
            arrowBack
        }

        val t = SurfaceControl.Transaction()
        val top = createHost(
            "LmoFreeformTopBar", leash, display, topBar, width, topInset,
            TOP_BAR_LAYER, listOf(handle, leftScale, rightScale), t
        )
        val bottom = createHost(
            "LmoFreeformBottomBar", leash, display, bottomBar, width, bottomInset,
            BOTTOM_BAR_LAYER, listOf(bottomTarget), t
        )
        val icon = createHost(
            "LmoFreeformVeilIcon", leash, display, veilIcon, iconSize, iconSize,
            VEIL_ICON_LAYER, emptyList(), t
        )
        if (top == null || bottom == null || icon == null) {
            top?.release(t)
            bottom?.release(t)
            icon?.release(t)
            t.apply()
            return false
        }
        val veilSurface = SurfaceControl.Builder()
            .setName("LmoFreeformVeil")
            .setColorLayer()
            .setParent(leash)
            .setCallsite("LmoFreeformDecor.attach")
            .build()
        val color = Color.valueOf(res.color("color_surface") ?: Color.BLACK)
        t.setColor(veilSurface, floatArrayOf(color.red(), color.green(), color.blue()))
            .setLayer(veilSurface, VEIL_LAYER)
            .hide(veilSurface)
            .hide(icon.surface)
            .setPosition(bottom.surface, 0f, (height - bottomInset).toFloat())
            .apply()

        topHost = top
        bottomHost = bottom
        iconHost = icon
        veil = veilSurface
        moveHandleIcon = handleIcon
        this.width = width
        this.height = height
        return true
    }

    private fun detach(view: View) {
        (view.parent as? ViewGroup)?.removeView(view)
    }

    private fun createHost(
        name: String,
        leash: SurfaceControl,
        display: Display,
        content: View,
        width: Int,
        height: Int,
        layer: Int,
        touchTargets: List<View>,
        t: SurfaceControl.Transaction,
    ): Host? {
        val surface = SurfaceControl.Builder()
            .setName(name)
            .setContainerLayer()
            .setParent(leash)
            .setCallsite("LmoFreeformDecor.createHost")
            .build()
        val root = object : FrameLayout(context) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    this@LmoFreeformDecor.window.onDecorTouched()
                }
                return super.dispatchTouchEvent(ev)
            }
        }
        root.addView(content, FrameLayout.LayoutParams(width, height))
        val wwm = WindowlessWindowManager(context.resources.configuration, surface, null)
        val viewHost = SurfaceControlViewHost(context, display, wwm, name)
        val host = Host(surface, viewHost, root, content, touchTargets) { w, h ->
            layoutParams(name, w, h)
        }
        root.viewTreeObserver.addOnComputeInternalInsetsListener(host.insetsListener)
        try {
            viewHost.setView(root, layoutParams(name, width, height))
        } catch (e: RuntimeException) {
            Slog.e(TAG, "Could not add $name", e)
            host.release(t)
            return null
        }
        host.windowWidth = width
        host.windowHeight = height
        t.setLayer(surface, layer).setTrustedOverlay(surface, true).show(surface)
        return host
    }

    private fun layoutParams(name: String, width: Int, height: Int) =
        WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_APPLICATION,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_SPLIT_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            title = name
        }

    fun setSize(width: Int, height: Int, t: SurfaceControl.Transaction? = null) {
        if (resizing || (width == this.width && height == this.height)) return
        this.width = width
        this.height = height
        topHost?.let {
            it.setContentWidth(width)
            it.setWindowSize(width, topInset)
        }
        val bottom = bottomHost ?: return
        bottom.setContentWidth(width)
        bottom.setWindowSize(width, bottomInset)
        val target = t ?: transaction
        target.setPosition(bottom.surface, 0f, (height - bottomInset).toFloat())
        if (t == null) transaction.apply()
    }

    fun beginResize(maxWidth: Int) {
        resizing = true
        val windowWidth = max(maxWidth, width)
        topHost?.setWindowSize(windowWidth, topInset)
        bottomHost?.setWindowSize(windowWidth, bottomInset)
        showVeil()
    }

    fun resizeTo(t: SurfaceControl.Transaction, width: Int, height: Int) {
        this.width = width
        this.height = height
        topHost?.setContentWidth(width)
        bottomHost?.let {
            it.setContentWidth(width)
            t.setPosition(it.surface, 0f, (height - bottomInset).toFloat())
        }
        updateVeil(t)
    }

    fun endResize(width: Int, height: Int) {
        resizing = false
        this.width = -1
        setSize(width, height)
    }

    private fun showVeil() {
        val surface = veil ?: return
        val icon = iconHost ?: return
        veilAnimator?.cancel()
        veilVisible = true
        updateVeil(transaction)
        transaction.setAlpha(surface, 1f)
            .setAlpha(icon.surface, 1f)
            .show(surface)
            .show(icon.surface)
            .apply()
    }

    private fun updateVeil(t: SurfaceControl.Transaction) {
        if (!veilVisible) return
        val surface = veil ?: return
        val icon = iconHost ?: return
        t.setWindowCrop(surface, width, height)
            .setPosition(
                icon.surface,
                ((width - iconSize) / 2).toFloat(),
                ((height - iconSize) / 2).toFloat()
            )
    }

    fun hideVeil(animate: Boolean) {
        if (!veilVisible) return
        val surface = veil ?: return
        val icon = iconHost ?: return
        veilAnimator?.cancel()
        if (!animate) {
            veilVisible = false
            transaction.hide(surface).hide(icon.surface).apply()
            return
        }
        val anim = ValueAnimator.ofFloat(1f, 0f)
        anim.duration = VEIL_FADE_MS
        anim.addUpdateListener {
            val alpha = it.animatedValue as Float
            transaction.setAlpha(surface, alpha)
                .setAlpha(icon.surface, alpha)
                .setFrameTimelineVsync(Choreographer.getInstance().vsyncId)
                .apply()
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false

            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (veilAnimator === animation) veilAnimator = null
                if (cancelled || veil == null) return
                veilVisible = false
                transaction.hide(surface).hide(icon.surface).apply()
            }
        })
        veilAnimator = anim
        anim.start()
    }

    fun showActionIcon(action: WindowAction?) {
        moveHandleIcon?.setImageDrawable(res.drawable(action?.icon ?: "ic_move_handle"))
    }

    private fun showActions(anchor: View) {
        val root = topHost?.root ?: return
        anchorRect.set(0, 0, anchor.width, anchor.height)
        root.offsetDescendantRectToMyCoords(anchor, anchorRect)
        window.showActions(
            anchorRect.left, anchorRect.top, anchorRect.width(), anchorRect.height()
        )
    }

    fun showMenu(x: Int, y: Int, width: Int, height: Int) {
        if (menu != null || menuAnchor != null) return
        val packageContext = res.packageContext ?: return
        val menuId = res.menu(ACTIONS_MENU)
        if (menuId == 0) {
            Slog.w(TAG, "Missing window actions menu")
            return
        }
        val anchor = View(context)
        val params = WindowManager.LayoutParams(
            width.coerceAtLeast(1), height.coerceAtLeast(1),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSPARENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            this.x = x
            this.y = y
            title = "LmoFreeformMenuAnchor"
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
        try {
            windowManager.addView(anchor, params)
        } catch (e: RuntimeException) {
            Slog.w(TAG, "Could not show window actions", e)
            return
        }
        menuAnchor = anchor
        anchor.post {
            if (menuAnchor !== anchor) return@post
            val popup = PopupMenu(
                ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault_DayNight),
                anchor, Gravity.END
            )
            MenuInflater(packageContext).inflate(menuId, popup.menu)
            val resources = packageContext.resources
            for (index in 0 until popup.menu.size()) {
                val item = popup.menu.getItem(index)
                when (resources.getResourceEntryName(item.itemId)) {
                    "freeform_fullscreen" -> item.isVisible = window.canEnterFullscreen
                    "freeform_minimize" -> item.isVisible = window.canMinimize
                }
            }
            popup.setOnMenuItemClickListener {
                when (resources.getResourceEntryName(it.itemId)) {
                    "freeform_minimize" -> window.minimize()
                    "freeform_fullscreen" -> window.enterFullscreen()
                    "freeform_close" -> window.close()
                    else -> return@setOnMenuItemClickListener false
                }
                true
            }
            popup.setOnDismissListener {
                if (menu === popup) menu = null
                removeMenuAnchor(anchor)
            }
            try {
                popup.show()
                menu = popup
            } catch (e: RuntimeException) {
                Slog.w(TAG, "Could not show window actions", e)
                removeMenuAnchor(anchor)
            }
        }
    }

    fun dismissMenu() {
        menu?.let {
            menu = null
            it.dismiss()
        }
        menuAnchor?.let { removeMenuAnchor(it) }
    }

    private fun removeMenuAnchor(anchor: View) {
        if (menuAnchor === anchor) menuAnchor = null
        if (anchor.parent != null) {
            try {
                windowManager.removeViewImmediate(anchor)
            } catch (e: RuntimeException) {
                Slog.w(TAG, "Could not remove the menu anchor", e)
            }
        }
    }

    fun release() {
        dismissMenu()
        veilAnimator?.cancel()
        veilAnimator = null
        val t = SurfaceControl.Transaction()
        topHost?.release(t)
        bottomHost?.release(t)
        iconHost?.release(t)
        veil?.let { t.remove(it) }
        t.apply()
        topHost = null
        bottomHost = null
        iconHost = null
        veil = null
        moveHandleIcon = null
        veilVisible = false
    }

    private fun appIcon(): Drawable? = runCatching {
        context.packageManager.getApplicationIcon(window.request.packageName)
    }.getOrNull()

    private fun isGestureMode(): Boolean {
        val mode = Settings.System.getString(context.contentResolver, CONTROL_MODE_SETTING)
        return !(mode.equals(CONTROL_MODE_BUTTON, ignoreCase = true) ||
                mode == LEGACY_BUTTON_MODE)
    }

    private fun isSwipeMinimizeEnabled(): Boolean =
        Settings.System.getInt(context.contentResolver, SWIPE_MINIMIZE_SETTING, 1) != 0

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics
    ).roundToInt()

    private inner class MoveTouchListener : View.OnTouchListener {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var startX = 0f
        private var startY = 0f
        private var dragging = false

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (!window.canInteract) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) {
                        if (hypot(event.rawX - startX, event.rawY - startY) <= touchSlop) {
                            return true
                        }
                        dragging = true
                        startX = event.rawX
                        startY = event.rawY
                        window.beginMove()
                    }
                    window.moveBy(
                        (event.rawX - startX).roundToInt(),
                        (event.rawY - startY).roundToInt()
                    )
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        window.endMove()
                    } else if (hypot(event.rawX - startX, event.rawY - startY) <= touchSlop) {
                        v.performClick()
                    }
                    dragging = false
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) window.endMove()
                    dragging = false
                }
            }
            return true
        }
    }

    private inner class ResizeTouchListener(
        private val anchorRight: Boolean,
    ) : View.OnTouchListener {
        private var startX = 0f
        private var startY = 0f
        private var width = 0
        private var height = 0
        private var minimizeTriggered = false
        private var active = false

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (!window.canInteract) {
                if (event.actionMasked != MotionEvent.ACTION_MOVE) active = false
                return true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    width = window.width
                    height = window.height
                    minimizeTriggered = false
                    active = true
                    window.beginResize()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!active) return true
                    val xDelta = if (anchorRight) startX - event.rawX else event.rawX - startX
                    val yDelta = startY - event.rawY
                    val maxWidth = window.maxResizeWidth()
                    val maxHeight = window.maxResizeHeight()
                    val thresholdWidth = max(window.minimizeThreshold(), MIN_THRESHOLD_WIDTH_PX)
                    val thresholdHeight = max(window.minimizeThreshold(), MIN_THRESHOLD_HEIGHT_PX)
                    val minWidth =
                        max(window.minResizeSize(), (thresholdWidth * 0.75f).roundToInt())
                    val minHeight =
                        max(window.minResizeSize(), (thresholdHeight * 0.75f).roundToInt())

                    val effectiveX =
                        if (width <= thresholdWidth && xDelta < 0) xDelta * 0.3f else xDelta
                    val effectiveY =
                        if (height <= thresholdHeight && yDelta < 0) yDelta * 0.3f else yDelta
                    var targetWidth = (width + effectiveX).roundToInt()
                    var targetHeight = (height + effectiveY).roundToInt()
                    if (targetWidth > targetHeight) {
                        if (xDelta < 0) targetWidth = targetHeight else targetHeight = targetWidth
                    }
                    targetWidth = targetWidth.coerceIn(minWidth.coerceAtMost(maxWidth), maxWidth)
                    targetHeight =
                        targetHeight.coerceIn(minHeight.coerceAtMost(maxHeight), maxHeight)
                    width = targetWidth
                    height = targetHeight
                    window.resizeTo(targetWidth, targetHeight, anchorRight)

                    val shouldMinimize = window.canMinimize &&
                            (targetWidth <= thresholdWidth || targetHeight <= thresholdHeight)
                    if (shouldMinimize != minimizeTriggered) {
                        minimizeTriggered = shouldMinimize
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        showActionIcon(if (shouldMinimize) WindowAction.Minimize else null)
                    }
                    startX = event.rawX
                    startY = event.rawY
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!active) return true
                    active = false
                    showActionIcon(null)
                    window.endResize(
                        minimizeTriggered && event.actionMasked == MotionEvent.ACTION_UP
                    )
                    minimizeTriggered = false
                }
            }
            return true
        }
    }

    private inner class PillGestureController(private val pill: View) : View.OnTouchListener {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private val swipeThreshold = max(dp(MIN_SWIPE_DP), touchSlop)
        private var startX = 0f
        private var startY = 0f
        private var activeAction: WindowAction? = null
        private var swipeUpAction = WindowAction.Close

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (!window.canInteract) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipeUpAction = if (window.canMinimize && isSwipeMinimizeEnabled()) {
                        WindowAction.Minimize
                    } else {
                        WindowAction.Close
                    }
                    startX = event.rawX
                    startY = event.rawY
                    updateAction(null)
                    animatePressed(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    window.updatePillDrag(event.rawY - startY)
                    updateAction(swipeAction(event.rawX - startX, event.rawY - startY))
                }
                MotionEvent.ACTION_UP -> {
                    val deltaX = event.rawX - startX
                    val deltaY = event.rawY - startY
                    animatePressed(false)
                    when (swipeAction(deltaX, deltaY)) {
                        WindowAction.Close -> window.close(fromSwipe = true)
                        WindowAction.Minimize -> window.minimizeToRecents()
                        WindowAction.Fullscreen -> if (!window.enterFullscreen()) {
                            updateAction(null)
                            window.resetPillDrag()
                        }
                        else -> {
                            updateAction(null)
                            window.resetPillDrag()
                            if (abs(deltaX) < touchSlop && abs(deltaY) < touchSlop) {
                                v.performClick()
                            }
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    animatePressed(false)
                    updateAction(null)
                    window.resetPillDrag()
                }
            }
            return true
        }

        private fun swipeAction(deltaX: Float, deltaY: Float): WindowAction? = when {
            abs(deltaY) <= abs(deltaX) -> null
            deltaY < -swipeThreshold -> swipeUpAction
            deltaY > swipeThreshold && window.canEnterFullscreen -> WindowAction.Fullscreen
            else -> null
        }

        private fun updateAction(action: WindowAction?) {
            if (action == activeAction) return
            activeAction = action
            if (action != null) pill.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            showActionIcon(action)
        }

        private fun animatePressed(pressed: Boolean) {
            pill.animate()
                .alpha(if (pressed) 1f else 0.8f)
                .scaleX(if (pressed) 1.15f else 1f)
                .setDuration(PILL_PRESS_MS)
                .start()
        }
    }

    private companion object {
        const val TAG = LmoFreeformController.TAG
        const val FREEFORM_LAYOUT = "view_freeform"
        const val ACTIONS_MENU = "freeform_window_actions"
        const val VEIL_LAYER = 100000
        const val VEIL_ICON_LAYER = 100001
        const val TOP_BAR_LAYER = 100002
        const val BOTTOM_BAR_LAYER = 100003
        const val VEIL_FADE_MS = 150L
        const val PILL_PRESS_MS = 120L
        const val MIN_SWIPE_DP = 40
        const val MIN_THRESHOLD_WIDTH_PX = 300
        const val MIN_THRESHOLD_HEIGHT_PX = 400
        const val CONTROL_MODE_SETTING = "freeform_control_mode"
        const val SWIPE_MINIMIZE_SETTING = "freeform_swipe_minimize_to_recents"
        const val CONTROL_MODE_BUTTON = "Button"
        const val LEGACY_BUTTON_MODE = "0"
    }
}
