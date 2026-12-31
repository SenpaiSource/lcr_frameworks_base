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

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Rect
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupChipId
import com.android.systemui.statusbar.featurepods.popups.ui.model.PopupContentModel

@Composable
internal fun LunarisBarPopupMotion(
    isVisible: Boolean,
    chipBoundsInScreen: Rect?,
    topInsetPx: Int,
    onDismissRequest: () -> Unit,
    onHidden: () -> Unit,
    fastEnter: Boolean = false,
    useRedesignedMediaBackground: Boolean = false,
    allowOutsideInteraction: Boolean = false,
    notificationChipId: PopupChipId? = null,
    chipId: PopupChipId? = notificationChipId,
    popupContent: PopupContentModel? = null,
    onNotificationSwipeDismiss: () -> Unit = {},
    onNotificationTouchChanged: (Boolean) -> Unit = {},
    secondaryContent: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val swipe =
        rememberNotificationPopupSwipe(
            notificationChipId,
            isVisible,
            onNotificationSwipeDismiss,
            onNotificationTouchChanged,
        )
    IslandPopupMorph(
        isVisible = isVisible,
        chipBoundsInScreen = chipBoundsInScreen,
        topInsetPx = topInsetPx,
        onDismissRequest = onDismissRequest,
        onHidden = onHidden,
        fastEnter = fastEnter,
        useRedesignedMediaBackground = useRedesignedMediaBackground,
        allowOutsideInteraction = allowOutsideInteraction,
        popupContent = popupContent,
        chipId = chipId,
        secondaryContent = secondaryContent,
        swipe = swipe,
        content = content,
    )
}
