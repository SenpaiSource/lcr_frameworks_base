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

package com.android.systemui.statusbar.featurepods.popups.ui.binder

import android.graphics.Rect
import android.view.View
import android.widget.RelativeLayout
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.android.compose.theme.PlatformTheme
import com.android.systemui.alaicapsule.AlaiCapsuleHost
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.keyguard.domain.interactor.KeyguardTransitionInteractor
import com.android.systemui.keyguard.shared.model.KeyguardState
import com.android.systemui.media.controls.ui.controller.MediaHierarchyManager
import com.android.systemui.res.R
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.statusbar.featurepods.popups.shared.DynamicIslandFeatureSettings.observeDynamicIslandEnabled
import com.android.systemui.statusbar.featurepods.popups.ui.view.DynamicIslandIconFader
import com.android.systemui.statusbar.featurepods.popups.ui.compose.StatusBarDynamicIslandContainer
import com.android.systemui.statusbar.featurepods.popups.ui.viewmodel.StatusBarPopupChipsViewModelStore
import com.android.systemui.statusbar.phone.KeyguardStatusBarView
import javax.inject.Inject
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class KeyguardDynamicIslandViewBinder
@Inject
constructor(
    private val viewModelStore: StatusBarPopupChipsViewModelStore,
    private val keyguardTransitionInteractor: KeyguardTransitionInteractor,
    private val keyguardInteractor: KeyguardInteractor,
    private val mediaHierarchyManager: MediaHierarchyManager,
) {
    fun bind(view: KeyguardStatusBarView) {
        val iconFader = DynamicIslandIconFader(view)
        val displayId = view.context.displayId
        val keyguardBounds = Rect()
        val topBounds = Rect()
        val mergedBounds = Rect()
        var keyguardActive = false
        var hostView: ComposeView? = null

        fun syncCoverage() {
            mergedBounds.setEmpty()
            if (!keyguardBounds.isEmpty) mergedBounds.union(keyguardBounds)
            if (!topBounds.isEmpty) mergedBounds.union(topBounds)
            // Keep the 0x0 anchor visible whenever either the bottom lockscreen capsule or the
            // top capsule covers status bar icons so DynamicIslandIconFader runs smoothly.
            hostView?.visibility =
                if (keyguardActive || !mergedBounds.isEmpty) View.VISIBLE else View.GONE
            iconFader.update(mergedBounds)
        }

        val composeView = ComposeView(view.context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams =
                RelativeLayout.LayoutParams(
                    RelativeLayout.LayoutParams.MATCH_PARENT,
                    RelativeLayout.LayoutParams.MATCH_PARENT,
                ).apply { addRule(RelativeLayout.CENTER_IN_PARENT) }
            setPadding(0, resources.getDimensionPixelSize(R.dimen.status_bar_padding_top), 0, 0)
            setViewCompositionStrategy(ViewCompositionStrategy.Default)
            setContent {
                val onLockscreen by remember {
                    keyguardTransitionInteractor.isFinishedIn(KeyguardState.LOCKSCREEN)
                }.collectAsStateWithLifecycle(initialValue = false)
                val isDozing by keyguardInteractor.isDozing.collectAsStateWithLifecycle(
                    initialValue = false
                )

                if (onLockscreen && !isDozing) {
                    val viewModel = remember {
                        viewModelStore.forDisplay(view.context.displayId)
                    }
                    DisposableEffect(viewModel) {
                        onDispose {
                            viewModel.lockscreenPopupChips
                                .firstOrNull { it.isPopupShown }?.hidePopup?.invoke()
                            mediaHierarchyManager.isMediaControlPopupShowing = false
                        }
                    }
                    PlatformTheme {
                        StatusBarDynamicIslandContainer(
                            chips = viewModel.lockscreenPopupChips,
                            collapseForShade = viewModel.isShadeVisible,
                            onIslandBoundsChanged = {
                                keyguardBounds.set(it)
                                syncCoverage()
                            },
                            onIslandActiveChanged = { active ->
                                keyguardActive = active
                                syncCoverage()
                            },
                            onIslandMotionChanged = iconFader::setMotionSettings,
                            onMediaControlPopupVisibilityChanged = {
                                mediaHierarchyManager.isMediaControlPopupShowing = it
                            },
                            isKeyguard = true,
                        )
                    }
                }
            }
        }
        val layoutListener =
            View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val params = composeView.layoutParams as RelativeLayout.LayoutParams
                if (
                    params.leftMargin != -view.paddingLeft ||
                        params.rightMargin != -view.paddingRight
                ) {
                    params.leftMargin = -view.paddingLeft
                    params.rightMargin = -view.paddingRight
                    composeView.layoutParams = params
                }
            }
        composeView.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(attachedView: View) {
                    view.addOnLayoutChangeListener(layoutListener)
                }

                override fun onViewDetachedFromWindow(detachedView: View) {
                    view.removeOnLayoutChangeListener(layoutListener)
                }
            }
        )
        hostView = composeView
        view.addView(composeView)
        iconFader.attach(composeView)
        view.repeatWhenAttached {
            coroutineScope {
                launch {
                    observeDynamicIslandEnabled(view.context).collect { iconFader.setEnabled(it) }
                }
                launch {
                    AlaiCapsuleHost.topCapsuleBounds(displayId).collect {
                        topBounds.set(it)
                        syncCoverage()
                    }
                }
            }
        }
    }
}
