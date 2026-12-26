/*
 * Copyright (C) 2026 Lunaris CLO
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

package com.android.wm.shell.splitscreen

import android.annotation.SuppressLint
import android.app.WallpaperColors
import android.app.WallpaperInfo
import android.app.WallpaperManager
import android.app.WallpaperManager.FLAG_SYSTEM
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.IWindow
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.SurfaceControlViewHost
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
import android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
import android.view.WindowManager.LayoutParams.INPUT_FEATURE_NO_INPUT_CHANNEL
import android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
import android.view.WindowManager.LayoutParams.PRIVATE_FLAG_NO_MOVE_ANIMATION
import android.view.WindowManager.LayoutParams.PRIVATE_FLAG_TRUSTED_OVERLAY
import android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
import android.view.WindowlessWindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.android.wm.shell.RootTaskDisplayAreaOrganizer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object WorkbenchUi {
    fun dp(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.density

    fun dpPx(context: Context, value: Float): Int = dp(context, value).roundToInt()

    fun isDarkTheme(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    fun surfaceColor(context: Context): Int =
        if (isDarkTheme(context)) Color.argb(242, 34, 36, 40) else Color.argb(246, 248, 249, 252)

    fun textColor(context: Context): Int =
        if (isDarkTheme(context)) Color.rgb(238, 240, 245) else Color.rgb(28, 30, 34)

    fun mutedTextColor(context: Context): Int =
        if (isDarkTheme(context)) Color.argb(170, 238, 240, 245) else Color.argb(150, 28, 30, 34)

    fun dividerColor(context: Context): Int =
        if (isDarkTheme(context)) Color.argb(30, 255, 255, 255) else Color.argb(22, 0, 0, 0)

    fun accentColor(context: Context): Int {
        return try {
            context.getColor(android.R.color.system_accent1_500)
        } catch (_: Throwable) {
            Color.rgb(66, 133, 244)
        }
    }

    fun cardBg(context: Context, radiusDp: Float = 20f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp)
            setColor(surfaceColor(context))
        }
}

/** Three-dot pill handle shown at top center of split panes and Workbench active window. */
internal class ThreeDotHandleView(context: Context) : View(context) {
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    var active: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val dotRadius = WorkbenchUi.dp(context, 2.3f)
        val gap = WorkbenchUi.dp(context, 8.5f)
        val cx = width / 2f
        val cy = height / 2f
        dotPaint.color =
            if (active) WorkbenchUi.accentColor(context)
            else ColorUtils.setAlphaComponent(WorkbenchUi.textColor(context), 125)
        canvas.drawCircle(cx - gap, cy, dotRadius, dotPaint)
        canvas.drawCircle(cx, cy, dotRadius, dotPaint)
        canvas.drawCircle(cx + gap, cy, dotRadius, dotPaint)
    }
}

/** Crisp programmatic icon view for split/workbench menu actions (zero missing drawables). */
internal class WorkbenchActionIconView(
    context: Context,
    private val kind: Kind,
) : View(context) {
    enum class Kind {
        FULLSCREEN,
        SMALL_WINDOW,
        WORKBENCH,
        SWITCH_LAYOUT,
        REPLACE_APP,
        CLOSE_APP,
    }

    private val strokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    private val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val tint = WorkbenchUi.textColor(context)
        val sw = WorkbenchUi.dp(context, 1.7f)
        strokePaint.color = tint
        strokePaint.strokeWidth = sw
        fillPaint.color = tint

        val pad = WorkbenchUi.dp(context, 3f)
        val l = pad
        val t = pad
        val r = width - pad
        val b = height - pad
        val cr = WorkbenchUi.dp(context, 3.2f)

        when (kind) {
            Kind.FULLSCREEN -> {
                rect.set(l, t, r, b)
                canvas.drawRoundRect(rect, cr, cr, strokePaint)
                val innerPad = WorkbenchUi.dp(context, 3.4f)
                rect.set(l + innerPad, t + innerPad, r - innerPad, b - innerPad)
                canvas.drawRoundRect(rect, cr * 0.45f, cr * 0.45f, fillPaint)
            }
            Kind.SMALL_WINDOW -> {
                rect.set(l, t, r, b)
                canvas.drawRoundRect(rect, cr, cr, strokePaint)
                val dotSize = WorkbenchUi.dp(context, 4.2f)
                val inset = WorkbenchUi.dp(context, 2.8f)
                rect.set(r - inset - dotSize, t + inset, r - inset, t + inset + dotSize)
                canvas.drawRoundRect(rect, cr * 0.35f, cr * 0.35f, fillPaint)
            }
            Kind.WORKBENCH -> {
                rect.set(l, t, r, b)
                canvas.drawRoundRect(rect, cr, cr, strokePaint)
                val splitX = l + (r - l) * 0.34f
                canvas.drawLine(splitX, t, splitX, b, strokePaint)
                val barX = l + (splitX - l) * 0.5f
                val step = (b - t) / 4f
                for (i in 1..3) {
                    canvas.drawCircle(barX, t + step * i, WorkbenchUi.dp(context, 1.0f), fillPaint)
                }
            }
            Kind.SWITCH_LAYOUT -> {
                rect.set(l, t, r, b)
                canvas.drawRoundRect(rect, cr, cr, strokePaint)
                val splitY = t + (b - t) * 0.34f
                canvas.drawLine(l, splitY, r, splitY, strokePaint)
                val barY = t + (splitY - t) * 0.5f
                val step = (r - l) / 4f
                for (i in 1..3) {
                    canvas.drawCircle(l + step * i, barY, WorkbenchUi.dp(context, 1.0f), fillPaint)
                }
            }
            Kind.REPLACE_APP -> {
                val cellGap = WorkbenchUi.dp(context, 2.4f)
                val cellSize = ((r - l) - cellGap) / 2f
                val cellR = WorkbenchUi.dp(context, 1.8f)
                for (row in 0..1) {
                    for (col in 0..1) {
                        val cl = l + col * (cellSize + cellGap)
                        val ct = t + row * (cellSize + cellGap)
                        rect.set(cl, ct, cl + cellSize, ct + cellSize)
                        canvas.drawRoundRect(rect, cellR, cellR, strokePaint)
                    }
                }
            }
            Kind.CLOSE_APP -> {
                val inset = WorkbenchUi.dp(context, 1.6f)
                canvas.drawLine(l + inset, t + inset, r - inset, b - inset, strokePaint)
                canvas.drawLine(r - inset, t + inset, l + inset, b - inset, strokePaint)
            }
        }
    }
}

/**
 * Curved corner resize indicator drawn at the bottom-right corner of the Workbench active window
 * (matching the curved drag affordance in the reference screenshots).
 */
internal class WorkbenchCornerHandleView(
    context: Context,
    private val onDragStart: (rawX: Float, rawY: Float) -> Unit,
    private val onDragMove: (rawX: Float, rawY: Float) -> Unit,
    private val onDragEnd: (rawX: Float, rawY: Float) -> Unit,
) : View(context) {
    private val arcPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
    private val arcRect = RectF()
    private var dragging = false

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val sw = WorkbenchUi.dp(context, if (dragging) 4.2f else 3.2f)
        arcPaint.strokeWidth = sw
        arcPaint.color =
            if (dragging) WorkbenchUi.accentColor(context)
            else Color.argb(195, 255, 255, 255)
        val radius = WorkbenchUi.dp(context, 22f)
        val inset = WorkbenchUi.dp(context, 6f)
        arcRect.set(
            width - inset - radius * 2f,
            height - inset - radius * 2f,
            width - inset,
            height - inset,
        )
        canvas.drawArc(arcRect, 12f, 66f, false, arcPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                invalidate()
                onDragStart(event.rawX, event.rawY)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    onDragMove(event.rawX, event.rawY)
                    return true
                }
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    invalidate()
                    onDragEnd(event.rawX, event.rawY)
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }
}

/**
 * Snapshot + app-icon badge card used in both the Workbench top shelf (horizontal row)
 * and left shelf (3D-angled vertical stack).
 */
internal class WorkbenchShelfCardView(context: Context) : FrameLayout(context) {
    private val snapshotView = ImageView(context)
    private val fallbackIconView = ImageView(context)
    private val badgeContainer = FrameLayout(context)
    private val badgeIconView = ImageView(context)
    private val removeButton = FrameLayout(context)
    private val cornerRadiusPx = WorkbenchUi.dp(context, 16f)

    init {
        clipToOutline = true
        outlineProvider =
            object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
                }
            }
        setBackgroundColor(
            if (WorkbenchUi.isDarkTheme(context)) Color.rgb(36, 39, 46)
            else Color.rgb(245, 246, 250)
        )
        elevation = WorkbenchUi.dp(context, 8f)

        snapshotView.scaleType = ImageView.ScaleType.CENTER_CROP
        addView(
            snapshotView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )

        val fallbackSize = WorkbenchUi.dpPx(context, 36f)
        addView(
            fallbackIconView,
            LayoutParams(fallbackSize, fallbackSize, Gravity.CENTER),
        )

        val badgeSize = WorkbenchUi.dpPx(context, 24f)
        val badgePad = WorkbenchUi.dpPx(context, 2f)
        badgeContainer.background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = WorkbenchUi.dp(context, 7f)
                setColor(Color.argb(235, 255, 255, 255))
            }
        badgeContainer.elevation = WorkbenchUi.dp(context, 4f)
        badgeContainer.setPadding(badgePad, badgePad, badgePad, badgePad)
        badgeContainer.addView(
            badgeIconView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        val badgeLp =
            LayoutParams(badgeSize, badgeSize, Gravity.TOP or Gravity.START).apply {
                val m = WorkbenchUi.dpPx(context, 6f)
                setMargins(m, m, m, m)
            }
        addView(badgeContainer, badgeLp)

        // Compact top-right '×' remove button for removing an app from the Workbench shelf.
        val removeSize = WorkbenchUi.dpPx(context, 20f)
        val removePad = WorkbenchUi.dpPx(context, 3f)
        removeButton.background =
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(175, 24, 26, 32))
            }
        removeButton.elevation = WorkbenchUi.dp(context, 5f)
        removeButton.setPadding(removePad, removePad, removePad, removePad)
        val crossView =
            object : View(context) {
                private val p =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.ROUND
                        strokeWidth = WorkbenchUi.dp(context, 1.6f)
                    }

                override fun onDraw(canvas: Canvas) {
                    val m = WorkbenchUi.dp(context, 2.2f)
                    canvas.drawLine(m, m, width - m, height - m, p)
                    canvas.drawLine(width - m, m, m, height - m, p)
                }
            }
        removeButton.addView(
            crossView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
        removeButton.visibility = GONE
        val removeLp =
            LayoutParams(removeSize, removeSize, Gravity.TOP or Gravity.END).apply {
                val m = WorkbenchUi.dpPx(context, 5f)
                setMargins(m, m, m, m)
            }
        addView(removeButton, removeLp)
    }

    fun bind(
        icon: Drawable?,
        snapshot: Bitmap?,
        badgeAtBottom: Boolean,
        onRemove: (() -> Unit)? = null,
    ) {
        if (snapshot != null && !snapshot.isRecycled) {
            snapshotView.setImageBitmap(snapshot)
            snapshotView.visibility = VISIBLE
            fallbackIconView.visibility = GONE
        } else {
            snapshotView.setImageDrawable(null)
            snapshotView.visibility = GONE
            fallbackIconView.setImageDrawable(icon)
            fallbackIconView.visibility = VISIBLE
        }
        badgeIconView.setImageDrawable(icon)
        badgeContainer.visibility = if (icon != null) VISIBLE else GONE
        val lp = badgeContainer.layoutParams as LayoutParams
        lp.gravity =
            if (badgeAtBottom) (Gravity.BOTTOM or Gravity.START)
            else (Gravity.TOP or Gravity.START)
        badgeContainer.layoutParams = lp
        if (onRemove != null) {
            removeButton.visibility = VISIBLE
            removeButton.setOnClickListener { onRemove() }
        } else {
            removeButton.visibility = GONE
            removeButton.setOnClickListener(null)
        }
    }
}

/** Translucent '+' card shown in the Workbench shelf when fewer than 5 apps are pinned. */
internal class WorkbenchAddCardView(context: Context) : FrameLayout(context) {
    private val cornerRadiusPx = WorkbenchUi.dp(context, 16f)

    init {
        clipToOutline = true
        outlineProvider =
            object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
                }
            }
        background =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cornerRadiusPx
                setColor(Color.argb(90, 255, 255, 255))
                setStroke(WorkbenchUi.dpPx(context, 1.2f), Color.argb(130, 255, 255, 255))
            }
        elevation = WorkbenchUi.dp(context, 4f)

        val plusSize = WorkbenchUi.dpPx(context, 28f)
        val plusView =
            object : View(context) {
                private val p =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.WHITE
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.ROUND
                        strokeWidth = WorkbenchUi.dp(context, 2.4f)
                    }

                override fun onDraw(canvas: Canvas) {
                    val cx = width / 2f
                    val cy = height / 2f
                    val arm = min(width, height) * 0.34f
                    canvas.drawLine(cx - arm, cy, cx + arm, cy, p)
                    canvas.drawLine(cx, cy - arm, cx, cy + arm, p)
                }
            }
        addView(plusView, LayoutParams(plusSize, plusSize, Gravity.CENTER))
    }
}

/** Builds the ColorOS-style 2-card floating action menu for split screen and Workbench mode. */
internal object SplitActionMenuBuilder {
    data class RowAction(
        val icon: WorkbenchActionIconView.Kind,
        val label: CharSequence,
        val onClick: () -> Unit,
    )

    fun buildSplitMenu(
        context: Context,
        onFullscreen: () -> Unit,
        onSmallWindow: () -> Unit,
        onWorkbench: () -> Unit,
        onReplaceApp: () -> Unit,
        onCloseApp: () -> Unit,
        fullscreenLabel: CharSequence,
        smallWindowLabel: CharSequence,
        workbenchLabel: CharSequence,
        replaceLabel: CharSequence,
        closeLabel: CharSequence,
    ): LinearLayout {
        val root =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }

        // Top 3-column card: Full screen | Small window | Workbench
        val topCard =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                background = WorkbenchUi.cardBg(context, 22f)
                elevation = WorkbenchUi.dp(context, 10f)
                val hPad = WorkbenchUi.dpPx(context, 10f)
                val vPad = WorkbenchUi.dpPx(context, 12f)
                setPadding(hPad, vPad, hPad, vPad)
            }
        topCard.addView(buildTileButton(context, WorkbenchActionIconView.Kind.FULLSCREEN, fullscreenLabel, onFullscreen))
        topCard.addView(buildTileButton(context, WorkbenchActionIconView.Kind.SMALL_WINDOW, smallWindowLabel, onSmallWindow))
        topCard.addView(buildTileButton(context, WorkbenchActionIconView.Kind.WORKBENCH, workbenchLabel, onWorkbench))
        root.addView(topCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Bottom vertical card: Replace app / Close app
        val bottomCard =
            buildVerticalCard(
                context,
                listOf(
                    RowAction(WorkbenchActionIconView.Kind.REPLACE_APP, replaceLabel, onReplaceApp),
                    RowAction(WorkbenchActionIconView.Kind.CLOSE_APP, closeLabel, onCloseApp),
                ),
                minWidthDp = 248f,
            )
        val bottomLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = WorkbenchUi.dpPx(context, 10f)
            }
        root.addView(bottomCard, bottomLp)
        return root
    }

    fun buildWorkbenchMenu(
        context: Context,
        onFullscreen: () -> Unit,
        onSwitchLayout: () -> Unit,
        onReplaceApp: () -> Unit,
        onCloseApp: () -> Unit,
        fullscreenLabel: CharSequence,
        switchLayoutLabel: CharSequence,
        replaceLabel: CharSequence,
        closeLabel: CharSequence,
    ): LinearLayout {
        val root =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }

        val topCard =
            buildVerticalCard(
                context,
                listOf(RowAction(WorkbenchActionIconView.Kind.FULLSCREEN, fullscreenLabel, onFullscreen)),
                minWidthDp = 216f,
            )
        root.addView(topCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val bottomCard =
            buildVerticalCard(
                context,
                listOf(
                    RowAction(WorkbenchActionIconView.Kind.SWITCH_LAYOUT, switchLayoutLabel, onSwitchLayout),
                    RowAction(WorkbenchActionIconView.Kind.REPLACE_APP, replaceLabel, onReplaceApp),
                    RowAction(WorkbenchActionIconView.Kind.CLOSE_APP, closeLabel, onCloseApp),
                ),
                minWidthDp = 216f,
            )
        val bottomLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = WorkbenchUi.dpPx(context, 10f)
            }
        root.addView(bottomCard, bottomLp)
        return root
    }

    private fun buildTileButton(
        context: Context,
        kind: WorkbenchActionIconView.Kind,
        label: CharSequence,
        onClick: () -> Unit,
    ): LinearLayout {
        val btn =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                val padH = WorkbenchUi.dpPx(context, 12f)
                val padV = WorkbenchUi.dpPx(context, 4f)
                setPadding(padH, padV, padH, padV)
                minimumWidth = WorkbenchUi.dpPx(context, 84f)
                setOnClickListener { onClick() }
            }
        val iconSize = WorkbenchUi.dpPx(context, 22f)
        btn.addView(WorkbenchActionIconView(context, kind), LinearLayout.LayoutParams(iconSize, iconSize))
        val tv =
            TextView(context).apply {
                text = label
                setTextColor(WorkbenchUi.textColor(context))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
            }
        val tvLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = WorkbenchUi.dpPx(context, 6f)
            }
        btn.addView(tv, tvLp)
        return btn
    }

    private fun buildVerticalCard(
        context: Context,
        rows: List<RowAction>,
        minWidthDp: Float,
    ): LinearLayout {
        val card =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = WorkbenchUi.cardBg(context, 22f)
                elevation = WorkbenchUi.dp(context, 10f)
                minimumWidth = WorkbenchUi.dpPx(context, minWidthDp)
            }
        val iconSize = WorkbenchUi.dpPx(context, 20f)
        val hPad = WorkbenchUi.dpPx(context, 18f)
        val vPad = WorkbenchUi.dpPx(context, 14f)
        rows.forEachIndexed { index, action ->
            if (index > 0) {
                val divider =
                    View(context).apply {
                        setBackgroundColor(WorkbenchUi.dividerColor(context))
                    }
                val divLp =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        max(1, WorkbenchUi.dpPx(context, 0.7f)),
                    ).apply {
                        marginStart = hPad
                        marginEnd = hPad
                    }
                card.addView(divider, divLp)
            }
            val row =
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(hPad, vPad, hPad, vPad)
                    setOnClickListener { action.onClick() }
                }
            row.addView(
                WorkbenchActionIconView(context, action.icon),
                LinearLayout.LayoutParams(iconSize, iconSize),
            )
            val tv =
                TextView(context).apply {
                    text = action.label
                    setTextColor(WorkbenchUi.textColor(context))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
            val tvLp =
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginStart = WorkbenchUi.dpPx(context, 14f)
                }
            row.addView(tv, tvLp)
            card.addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        return card
    }
}

/** Compact grid picker overlay used by "Replace app" in both split screen and Workbench mode. */
internal object WorkbenchAppPickerBuilder {
    data class AppEntry(
        val label: CharSequence,
        val icon: Drawable?,
        val packageName: String,
        val taskId: Int,
        val userId: Int,
    )

    fun buildPickerCard(
        context: Context,
        title: CharSequence,
        entries: List<AppEntry>,
        onSelect: (AppEntry) -> Unit,
    ): LinearLayout {
        val card =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = WorkbenchUi.cardBg(context, 24f)
                elevation = WorkbenchUi.dp(context, 12f)
                val pad = WorkbenchUi.dpPx(context, 16f)
                setPadding(pad, pad, pad, pad)
            }
        val titleView =
            TextView(context).apply {
                text = title
                setTextColor(WorkbenchUi.textColor(context))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
        card.addView(
            titleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = WorkbenchUi.dpPx(context, 12f)
            },
        )

        val grid =
            GridLayout(context).apply {
                columnCount = 4
            }
        val iconSize = WorkbenchUi.dpPx(context, 44f)
        val cellPad = WorkbenchUi.dpPx(context, 8f)
        for (entry in entries) {
            val cell =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(cellPad, cellPad, cellPad, cellPad)
                    setOnClickListener { onSelect(entry) }
                }
            val iv =
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageDrawable(entry.icon)
                }
            cell.addView(iv, LinearLayout.LayoutParams(iconSize, iconSize))
            val tv =
                TextView(context).apply {
                    text = entry.label
                    setTextColor(WorkbenchUi.textColor(context))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER
                }
            cell.addView(
                tv,
                LinearLayout.LayoutParams(
                    WorkbenchUi.dpPx(context, 68f),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = WorkbenchUi.dpPx(context, 5f)
                },
            )
            val glp =
                GridLayout.LayoutParams().apply {
                    width = 0
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                }
            grid.addView(cell, glp)
        }

        val scroll =
            ScrollView(context).apply {
                isVerticalScrollBarEnabled = false
                addView(
                    grid,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ),
                )
            }
        card.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                WorkbenchUi.dpPx(context, 280f),
            ),
        )
        return card
    }
}

/**
 * Windowless blurred active-wallpaper surface anchored in the TaskDisplayArea behind the
 * Workbench active task so the blurred wallpaper fills the margins and shelf cleanly.
 */
internal class WorkbenchWallpaperBackdrop(
    private val context: Context,
    private val display: Display,
    private val rootTdaOrganizer: RootTaskDisplayAreaOrganizer,
) : WindowlessWindowManager(
    context.resources.configuration,
    null /* rootSurface */,
    null /* hostInputToken */,
) {
    private var leash: SurfaceControl? = null
    private var viewHost: SurfaceControlViewHost? = null
    private var imageView: ImageView? = null

    override fun getParentSurface(window: IWindow, attrs: WindowManager.LayoutParams): SurfaceControl {
        val builder =
            SurfaceControl.Builder()
                .setContainerLayer()
                .setName("WorkbenchWallpaperBackdrop")
                .setHidden(true)
                .setCallsite("SplitWorkbenchController#WallpaperBackdrop")
        rootTdaOrganizer.attachToDisplayArea(Display.DEFAULT_DISPLAY, builder)
        val built = builder.build()
        leash = built
        return built
    }

    @SuppressLint("MissingPermission")
    fun init(width: Int, height: Int, userId: Int): Boolean {
        return try {
            val wm = WallpaperManager.getInstance(context)
            var placeholder: Drawable = ColorDrawable(Color.rgb(20, 24, 34))
            var dimAmount = 0.22f
            try {
                val colors: WallpaperColors? = wm.getWallpaperColors(FLAG_SYSTEM, userId)
                if (colors != null) {
                    val primary =
                        Color.argb(
                            255,
                            Color.red(colors.primaryColor.toArgb()),
                            Color.green(colors.primaryColor.toArgb()),
                            Color.blue(colors.primaryColor.toArgb()),
                        )
                    val secondary =
                        colors.secondaryColor?.let {
                            Color.argb(
                                255,
                                Color.red(it.toArgb()),
                                Color.green(it.toArgb()),
                                Color.blue(it.toArgb()),
                            )
                        } ?: primary
                    placeholder =
                        GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                            intArrayOf(primary, secondary),
                        )
                }
                dimAmount = max(0.18f, min(0.45f, wm.wallpaperDimAmount))
            } catch (_: Throwable) {
            }

            val root = FrameLayout(context)
            root.foreground = ColorDrawable(Color.argb((dimAmount * 255f).roundToInt(), 0, 0, 0))

            val blurPx = WorkbenchUi.dp(context, 28f)
            val iv =
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageDrawable(placeholder)
                    setRenderEffect(
                        RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
                    )
                }
            root.addView(
                iv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )

            val lp =
                WindowManager.LayoutParams(
                    width,
                    height,
                    TYPE_APPLICATION_OVERLAY,
                    FLAG_NOT_FOCUSABLE or
                        FLAG_NOT_TOUCHABLE or
                        FLAG_LAYOUT_IN_SCREEN or
                        FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.OPAQUE,
                ).apply {
                    token = Binder()
                    title = "WorkbenchWallpaperBackdrop"
                    layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    privateFlags =
                        privateFlags or PRIVATE_FLAG_NO_MOVE_ANIMATION or PRIVATE_FLAG_TRUSTED_OVERLAY
                    inputFeatures = inputFeatures or INPUT_FEATURE_NO_INPUT_CHANNEL
                }

            imageView = iv
            val host = SurfaceControlViewHost(context, display, this, "WorkbenchWallpaperBackdrop")
            host.setView(root, lp)
            viewHost = host
            leash?.isValid == true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize workbench wallpaper backdrop", t)
            false
        }
    }

    fun setWallpaperDrawable(drawable: Drawable) {
        imageView?.setImageDrawable(drawable)
    }

    fun getLeash(): SurfaceControl? = leash

    fun release(t: SurfaceControl.Transaction): Boolean {
        var applied = false
        viewHost?.let {
            it.release()
            viewHost = null
        }
        imageView = null
        leash?.let {
            if (it.isValid) {
                t.remove(it)
                applied = true
            }
            leash = null
        }
        return applied
    }

    companion object {
        private const val TAG = "WorkbenchBackdrop"
        private const val MAX_DIM = 1440

        @SuppressLint("MissingPermission")
        fun loadWallpaperDrawable(context: Context, userId: Int, reqW: Int, reqH: Int): Drawable? {
            return try {
                val wm = WallpaperManager.getInstance(context)
                val info: WallpaperInfo? = wm.getWallpaperInfo(FLAG_SYSTEM, userId)
                if (info != null) {
                    val thumb = info.loadThumbnail(context.packageManager)
                    if (thumb != null) return thumb
                }
                var sampleSize = 1
                wm.getWallpaperFile(FLAG_SYSTEM, userId)?.use { pfd ->
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, bounds)
                    sampleSize = calcSampleSize(bounds.outWidth, bounds.outHeight, reqW, reqH)
                }
                wm.getWallpaperFile(FLAG_SYSTEM, userId)?.use { pfd: ParcelFileDescriptor ->
                    val opts =
                        BitmapFactory.Options().apply {
                            inSampleSize = sampleSize
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                    val bmp = BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, opts)
                    if (bmp != null) return BitmapDrawable(context.resources, bmp)
                }
                val fallback = wm.getBitmapAsUser(userId, false, FLAG_SYSTEM)
                fallback?.let { BitmapDrawable(context.resources, it) }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to load wallpaper", t)
                null
            }
        }

        private fun calcSampleSize(width: Int, height: Int, reqW: Int, reqH: Int): Int {
            if (width <= 0 || height <= 0) return 1
            var sample = 1
            val maxReq = max(1, max(reqW, reqH))
            while (width / sample > MAX_DIM || height / sample > MAX_DIM ||
                (width / (sample * 2) >= maxReq && height / (sample * 2) >= maxReq)
            ) {
                sample *= 2
            }
            return sample
        }
    }
}
