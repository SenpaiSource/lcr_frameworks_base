/*
 * SPDX-FileCopyrightText: Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lunaris.clockmaker

import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Prevents custom lockscreen clock TextClocks from ellipsizing to "..." when a
 * layout's hardcoded textSize overflows the available width (for example on
 * higher-DPI screens, with wider font overlays, or on wider digits like 0/4/8).
 */
object ClockTextFit {
    private const val FIT_HEADROOM = 0.98f
    private const val MIN_SCALE_RATIO = 0.25f
    private const val SIZE_MATCH_TOLERANCE = 0.20f
    private const val PX_EPSILON = 0.5f

    private val originalSizes = WeakHashMap<TextView, Float>()

    private data class FittedRow(
        val anchor: View,
        val members: List<TextView>,
        val maxOrigSize: Float,
        val ratio: Float,
    )

    fun clearEllipsize(view: View) {
        if (view is TextClock && isTimeClock(view)) {
            if (view.ellipsize != null) {
                view.ellipsize = null
            }
            view.setHorizontallyScrolling(false)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                clearEllipsize(view.getChildAt(i))
            }
        }
    }

    fun fit(root: View, maxWidth: Int) {
        if (maxWidth <= 0) return
        val timeClocks = ArrayList<TextClock>(4)
        collectTimeClocks(root, timeClocks)
        if (timeClocks.isEmpty()) return

        // Group time TextClocks sharing a horizontal LinearLayout so hh + mm
        // (and any separator sibling) always scale down uniformly together.
        val visitedRows = HashSet<View>()
        val rows = ArrayList<FittedRow>(timeClocks.size)
        for (tc in timeClocks) {
            if (tc.ellipsize != null) tc.ellipsize = null
            tc.setHorizontallyScrolling(false)
            if (tc.visibility == View.GONE) continue

            val parent = tc.parent
            if (parent is LinearLayout && parent.orientation == LinearLayout.HORIZONTAL) {
                if (!visitedRows.add(parent)) continue
                val members = ArrayList<TextView>(parent.childCount)
                var totalWidth = 0f
                var maxOrig = 0f
                for (i in 0 until parent.childCount) {
                    val child = parent.getChildAt(i)
                    if (child.visibility == View.GONE) continue
                    val marginH = marginHorizontal(child.layoutParams as? ViewGroup.MarginLayoutParams)
                    if (child is TextView) {
                        val orig = originalSize(child)
                        members.add(child)
                        if (child is TextClock && isTimeClock(child)) {
                            maxOrig = maxOf(maxOrig, orig)
                        }
                        totalWidth += measureWorstWidth(child, orig) + marginH
                    } else if (child.measuredWidth > 0) {
                        totalWidth += child.measuredWidth + marginH
                    }
                }
                if (members.isEmpty() || totalWidth <= 0f) continue
                val avail = rowAvailableWidth(parent, root, maxWidth)
                val ratio = if (totalWidth > avail) {
                    (avail * FIT_HEADROOM / totalWidth).coerceIn(MIN_SCALE_RATIO, 1f)
                } else {
                    1f
                }
                rows.add(FittedRow(parent, members, maxOrig, ratio))
            } else {
                val orig = originalSize(tc)
                val totalWidth = measureWorstWidth(tc, orig)
                if (totalWidth <= 0f) continue
                val avail = rowAvailableWidth(tc, root, maxWidth)
                val ratio = if (totalWidth > avail) {
                    (avail * FIT_HEADROOM / totalWidth).coerceIn(MIN_SCALE_RATIO, 1f)
                } else {
                    1f
                }
                rows.add(FittedRow(tc, listOf(tc), orig, ratio))
            }
        }

        // Apply the tightest ratio uniformly across rows that share the same
        // base clock size (e.g. stacked hh above mm), without shrinking tiny
        // secondary labels like AM/PM.
        for (row in rows) {
            var appliedRatio = row.ratio
            if (row.maxOrigSize > 0f) {
                for (other in rows) {
                    if (other.ratio < appliedRatio && other.maxOrigSize > 0f) {
                        val larger = maxOf(row.maxOrigSize, other.maxOrigSize)
                        val smaller = minOf(row.maxOrigSize, other.maxOrigSize)
                        if ((larger - smaller) / larger <= SIZE_MATCH_TOLERANCE) {
                            appliedRatio = other.ratio
                        }
                    }
                }
            }
            for (member in row.members) {
                val target = originalSize(member) * appliedRatio
                if (abs(member.textSize - target) > PX_EPSILON) {
                    member.setTextSize(TypedValue.COMPLEX_UNIT_PX, target)
                }
            }
        }
    }

    private fun collectTimeClocks(view: View, out: MutableList<TextClock>) {
        if (view is TextClock && isTimeClock(view)) {
            out.add(view)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectTimeClocks(view.getChildAt(i), out)
            }
        }
    }

    private fun isTimeClock(tc: TextClock): Boolean {
        val fmt12 = tc.format12Hour?.toString().orEmpty()
        val fmt24 = tc.format24Hour?.toString().orEmpty()
        val combined = fmt12 + fmt24
        return combined.any { it == 'h' || it == 'H' || it == 'm' || it == 'k' || it == 'K' }
    }

    private fun originalSize(view: TextView): Float = synchronized(originalSizes) {
        originalSizes.getOrPut(view) { view.textSize }
    }

    private fun marginHorizontal(lp: ViewGroup.MarginLayoutParams?): Int {
        if (lp == null) return 0
        return if (lp.isMarginRelative) lp.marginStart + lp.marginEnd
        else lp.leftMargin + lp.rightMargin
    }

    private fun rowAvailableWidth(row: View, root: View, rootMaxWidth: Int): Float {
        var width = rootMaxWidth.toFloat() - root.paddingLeft - root.paddingRight
        if (row is ViewGroup) {
            width -= (row.paddingLeft + row.paddingRight)
        }
        var current: View? = row
        while (current != null && current !== root) {
            width -= marginHorizontal(current.layoutParams as? ViewGroup.MarginLayoutParams)
            val parent = current.parent as? View
            if (parent != null && parent !== root) {
                width -= (parent.paddingLeft + parent.paddingRight)
            }
            current = parent
        }
        return width.coerceAtLeast(1f)
    }

    private fun measureWorstWidth(view: TextView, origSize: Float): Float {
        val text = view.text ?: return 0f
        if (text.isEmpty()) return 0f
        val paint = TextPaint(view.paint).apply {
            textSize = origSize
        }
        val currentWidth = Layout.getDesiredWidth(text, paint)
        val worstText = replaceDigitsWithWidest(text, paint)
        val worstWidth = if (worstText !== text) {
            Layout.getDesiredWidth(worstText, paint)
        } else {
            currentWidth
        }
        return maxOf(currentWidth, worstWidth) +
            view.compoundPaddingLeft + view.compoundPaddingRight
    }

    private fun replaceDigitsWithWidest(text: CharSequence, paint: TextPaint): CharSequence {
        if (text is Spanned && text.getSpans(0, text.length, ReplacementSpan::class.java).isNotEmpty()) {
            return text
        }
        var hasDigit = false
        for (i in text.indices) {
            if (text[i] in '0'..'9') {
                hasDigit = true
                break
            }
        }
        if (!hasDigit) return text
        var widestChar = '8'
        var widestWidth = -1f
        for (c in '0'..'9') {
            val w = paint.measureText(c.toString())
            if (w > widestWidth) {
                widestWidth = w
                widestChar = c
            }
        }
        val sb = StringBuilder(text.length)
        for (i in text.indices) {
            val c = text[i]
            sb.append(if (c in '0'..'9') widestChar else c)
        }
        return sb.toString()
    }
}
