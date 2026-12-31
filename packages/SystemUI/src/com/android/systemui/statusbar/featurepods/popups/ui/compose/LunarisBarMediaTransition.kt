/*
 * Copyright (C) 2024-2026 Lunaris AOSP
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

package com.android.systemui.statusbar.featurepods.popups.ui.compose

import android.graphics.Rect as AndroidRect
import android.view.Display
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import com.android.systemui.islandevents.model.IslandEventOwner
import com.android.systemui.statusbar.featurepods.popups.data.repository.LunarisBarTransitionState

internal data class BarCloseTargetBounds(
    val displayId: Int,
    val rotation: Int,
    val rect: AndroidRect,
) {
    constructor(display: Display, rect: AndroidRect) : this(display.displayId, display.rotation, rect)
}

@Composable
internal fun PublishBarCloseTarget(
    bounds: BarCloseTargetBounds?,
    apps: Set<IslandEventOwner>,
    requestMediaArrival: Boolean = false,
    onViewAttachmentChanged: () -> Unit,
) {
    val view = LocalView.current
    val owner = remember { Any() }
    val clearBounds by rememberUpdatedState(onViewAttachmentChanged)
    DisposableEffect(view, owner) {
        val listener =
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    clearBounds()
                    view.requestLayout()
                }

                override fun onViewDetachedFromWindow(view: View) {
                    clearBounds()
                    LunarisBarTransitionState.clear(owner)
                }
            }
        view.addOnAttachStateChangeListener(listener)
        onDispose {
            view.removeOnAttachStateChangeListener(listener)
            LunarisBarTransitionState.clear(owner)
        }
    }
    SideEffect {
        val display = view.display
        if (view.isAttachedToWindow && display != null && bounds != null &&
            bounds.displayId == display.displayId && bounds.rotation == display.rotation
        ) {
            LunarisBarTransitionState.update(
                owner, apps, bounds.displayId, bounds.rotation, bounds.rect, requestMediaArrival,
            )
        } else {
            LunarisBarTransitionState.clear(owner)
        }
    }
}
