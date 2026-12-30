/*
 * Copyright (C) 2026 Alai-CLO
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.statusbar.notification.row

import android.graphics.Rect
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout
import java.lang.ref.WeakReference

/**
 * Coordinates touch-point SpotLight tracking across notification rows from
 * [NotificationStackScrollLayout.dispatchTouchEvent] so the SpotLight continues
 * to follow and extinguish cleanly even when swipe or scroll intercepts.
 *
 * Mirrors ColorOS 17 NotificationSpotLightGestureCoordinator and
 * NotificationSpotLightTouchBridge.
 */
class NotificationSpotLightCoordinator(
    private val stackScrollLayout: NotificationStackScrollLayout,
) {
    private val ownerByPointerId = SparseArray<WeakReference<ActivatableNotificationView>>()
    private val hostLoc = IntArray(2)
    private val tempRect = Rect()

    fun onDispatchTouchEvent(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> handlePointerDown(ev)
            MotionEvent.ACTION_MOVE -> handleMove(ev)
            MotionEvent.ACTION_POINTER_UP -> handlePointerUp(ev)
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> handleReleaseAll(ev)
        }
    }

    private fun handlePointerDown(ev: MotionEvent) {
        val actionIndex =
            if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) ev.actionIndex else 0
        if (actionIndex < 0 || actionIndex >= ev.pointerCount) {
            return
        }
        val pointerId = ev.getPointerId(actionIndex)
        val rawX = ev.getRawX(actionIndex)
        val rawY = ev.getRawY(actionIndex)
        val host = resolveHost(rawX, rawY) ?: return

        cancelOtherHosts(host)
        ownerByPointerId.put(pointerId, WeakReference(host))
        host.getLocationOnScreen(hostLoc)
        host.onSpotLightTouchEvent(
            MotionEvent.ACTION_DOWN,
            rawX - hostLoc[0],
            rawY - hostLoc[1],
        )
    }

    private fun handleMove(ev: MotionEvent) {
        val pointerCount = ev.pointerCount
        for (i in 0 until pointerCount) {
            val pointerId = ev.getPointerId(i)
            val host = ownerByPointerId.get(pointerId)?.get() ?: continue
            host.getLocationOnScreen(hostLoc)
            val offsetX = hostLoc[0].toFloat()
            val offsetY = hostLoc[1].toFloat()
            val historySize = ev.historySize
            for (h in 0 until historySize) {
                host.onSpotLightTouchEvent(
                    MotionEvent.ACTION_MOVE,
                    ev.getHistoricalX(i, h) - ev.getX(i) + ev.getRawX(i) - offsetX,
                    ev.getHistoricalY(i, h) - ev.getY(i) + ev.getRawY(i) - offsetY,
                )
            }
            host.onSpotLightTouchEvent(
                MotionEvent.ACTION_MOVE,
                ev.getRawX(i) - offsetX,
                ev.getRawY(i) - offsetY,
            )
            return
        }
    }

    private fun handlePointerUp(ev: MotionEvent) {
        val actionIndex = ev.actionIndex
        if (actionIndex < 0 || actionIndex >= ev.pointerCount) {
            return
        }
        val pointerId = ev.getPointerId(actionIndex)
        val host = ownerByPointerId.get(pointerId)?.get()
        ownerByPointerId.remove(pointerId)
        if (host != null) {
            host.getLocationOnScreen(hostLoc)
            host.onSpotLightTouchEvent(
                MotionEvent.ACTION_UP,
                ev.getRawX(actionIndex) - hostLoc[0],
                ev.getRawY(actionIndex) - hostLoc[1],
            )
        }
    }

    private fun handleReleaseAll(ev: MotionEvent) {
        if (ownerByPointerId.size() == 0) {
            return
        }
        val actionMasked = ev.actionMasked
        val pointerCount = ev.pointerCount
        val handledHosts = HashSet<ActivatableNotificationView>(ownerByPointerId.size())
        for (i in 0 until pointerCount) {
            val pointerId = ev.getPointerId(i)
            val host = ownerByPointerId.get(pointerId)?.get() ?: continue
            if (handledHosts.add(host)) {
                host.getLocationOnScreen(hostLoc)
                host.onSpotLightTouchEvent(
                    actionMasked,
                    ev.getRawX(i) - hostLoc[0],
                    ev.getRawY(i) - hostLoc[1],
                )
            }
        }
        for (idx in 0 until ownerByPointerId.size()) {
            val host = ownerByPointerId.valueAt(idx)?.get() ?: continue
            if (handledHosts.add(host)) {
                host.cancelSpotLight()
            }
        }
        ownerByPointerId.clear()
    }

    private fun resolveHost(rawX: Float, rawY: Float): ActivatableNotificationView? {
        val child = stackScrollLayout.getChildAtRawPosition(rawX, rawY) ?: return null
        var candidate: View = child
        if (candidate is ExpandableNotificationRow) {
            val parent = candidate.notificationParent
            if (candidate.isChildInGroup && parent != null && !parent.areChildrenExpanded()) {
                candidate = parent
            }
            if (candidate is ExpandableNotificationRow && isInExposedMenuRow(candidate, rawX, rawY)) {
                return null
            }
        }
        val host = candidate as? ActivatableNotificationView ?: return null
        if (host.visibility != View.VISIBLE || host.alpha <= 0f) {
            return null
        }
        return host
    }

    private fun isInExposedMenuRow(
        row: ExpandableNotificationRow,
        rawX: Float,
        rawY: Float,
    ): Boolean {
        val provider = row.provider ?: return false
        if (!provider.isMenuVisible || row.translation == 0f) {
            return false
        }
        val items = provider.getMenuItems(row.context) ?: return false
        for (i in 0 until items.size) {
            val menuView = items[i].menuView ?: continue
            if (menuView.visibility != View.VISIBLE || menuView.width <= 0 || menuView.height <= 0) {
                continue
            }
            menuView.getLocationOnScreen(hostLoc)
            tempRect.set(
                hostLoc[0],
                hostLoc[1],
                hostLoc[0] + menuView.width,
                hostLoc[1] + menuView.height,
            )
            if (tempRect.contains(rawX.toInt(), rawY.toInt())) {
                return true
            }
        }
        return false
    }

    private fun cancelOtherHosts(nextHost: ActivatableNotificationView) {
        var i = ownerByPointerId.size() - 1
        while (i >= 0) {
            val existing = ownerByPointerId.valueAt(i)?.get()
            if (existing == null || existing !== nextHost) {
                existing?.cancelSpotLight()
                ownerByPointerId.removeAt(i)
            }
            i--
        }
    }
}
