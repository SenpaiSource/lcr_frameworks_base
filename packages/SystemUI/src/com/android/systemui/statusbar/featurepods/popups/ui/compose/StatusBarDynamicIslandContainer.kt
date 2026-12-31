/*
 * Copyright (C) 2026 Alai CLO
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

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.systemui.alaicapsule.AlaiCapsuleHost
import com.android.systemui.statusbar.featurepods.popups.data.repository.LunarisBarTransitionState
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipModel

/** Hosts Alai Capsule's five-style native renderer driven by existing popup chip flows. */
@Composable
fun StatusBarDynamicIslandContainer(
    chips: List<PopupChipModel.Shown>,
    onMediaControlPopupVisibilityChanged: (Boolean) -> Unit,
    onIslandBoundsChanged: (android.graphics.Rect) -> Unit = {},
    modifier: Modifier = Modifier,
    onIslandActiveChanged: (Boolean) -> Unit = {},
    onIslandMotionChanged: (Boolean, Float) -> Unit = { _, _ -> },
    mediaTransitionChip: PopupChipModel.Shown? = null,
    collapseForShade: Boolean = false,
    onIslandSwipeBoundsChanged: ((Rect?, Boolean) -> Unit)? = null,
    eventTransitionChip: PopupChipModel.Shown? = null,
    isStatusBarVisible: Boolean = true,
    isKeyguard: Boolean = false,
) {
    val view = LocalView.current
    val currentBoundsChanged by rememberUpdatedState(onIslandBoundsChanged)
    val currentActiveChanged by rememberUpdatedState(onIslandActiveChanged)
    val currentSwipeBoundsChanged by rememberUpdatedState(onIslandSwipeBoundsChanged)
    val currentMediaVisibilityChanged by rememberUpdatedState(onMediaControlPopupVisibilityChanged)

    val host =
        remember(view, isKeyguard) {
            AlaiCapsuleHost(
                anchorView = view,
                isKeyguard = isKeyguard,
                onIslandBoundsChanged = { currentBoundsChanged(it) },
                onIslandActiveChanged = { currentActiveChanged(it) },
                onIslandSwipeBoundsChanged = { bounds, handlesDown ->
                    currentSwipeBoundsChanged?.invoke(bounds, handlesDown)
                },
                onMediaControlPopupVisibilityChanged = { currentMediaVisibilityChanged(it) },
            )
        }

    val targetRequestVersion by
        LunarisBarTransitionState.targetRequestVersion.collectAsStateWithLifecycle()

    LaunchedEffect(host, targetRequestVersion) {
        if (targetRequestVersion > 0L) host.onTargetRequested()
    }

    DisposableEffect(host) {
        host.attach()
        onIslandMotionChanged(false, 1f)
        onDispose { host.detach() }
    }

    LaunchedEffect(
        host,
        chips,
        collapseForShade,
        isStatusBarVisible,
        mediaTransitionChip,
        eventTransitionChip,
    ) {
        host.update(
            chips = chips,
            collapseForShade = collapseForShade,
            isStatusBarVisible = isStatusBarVisible,
            mediaTransitionChip = mediaTransitionChip,
            eventTransitionChip = eventTransitionChip,
        )
    }

    Spacer(modifier = modifier.size(0.dp))
}
