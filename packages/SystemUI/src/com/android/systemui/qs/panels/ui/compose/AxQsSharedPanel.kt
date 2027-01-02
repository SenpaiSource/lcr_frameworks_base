/*
 * Copyright 2025-2026 AxionOS
 * Copyright 2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.panels.ui.compose

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clipScrollableContainer
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.ContentScope
import com.android.compose.gesture.gesturesDisabled
import com.android.compose.modifiers.padding as dynamicPadding
import com.android.systemui.qs.AlaiQsMotion
import com.android.systemui.qs.composefragment.ui.axQsEntrance as axQsPanelEntrance
import com.android.systemui.qs.panels.shared.model.AxQsGridItem
import com.android.systemui.qs.panels.ui.viewmodel.toolbar.ToolbarViewModel
import com.android.systemui.res.R
import com.android.systemui.shade.ui.viewmodel.ShadeHeaderViewModel
import kotlin.math.abs

@Composable
internal fun <T> ContentScope.AxQsSharedPanel(
    toolbarViewModel: ToolbarViewModel,
    shadeHeaderViewModel: ShadeHeaderViewModel,
    controlItems: List<AxQsGridItem<T>>,
    tileItems: List<AxQsGridItem<T>>,
    controlColumns: Int,
    controlRows: Int,
    tileColumns: Int,
    tileRows: Int,
    collapsedControlRows: Int,
    collapsedTileRows: Int,
    rowHeight: Dp,
    spacing: Dp,
    circleCells: Boolean,
    showTileLabels: Boolean,
    showWeather: Boolean,
    compactStyle: Boolean,
    autoHideTilePageIndicator: Boolean,
    collapsedHeaderOffset: Int,
    scrollState: ScrollState,
    expansionProgress: () -> Float,
    isFullyVisible: () -> Boolean,
    onCollapsedHeightChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
    controlContent: @Composable (AxQsGridItem<T>) -> Unit,
    tileContent: @Composable (AxQsGridItem<T>) -> Unit,
    tileLabel: @Composable (AxQsGridItem<T>) -> Unit,
    keepItemComposed: (AxQsGridItem<T>) -> Boolean,
) {
    val qsPageCount = axQsTileGridPageCount(tileItems.size, tileColumns, tileRows)
    val pagerState = rememberPagerState { qsPageCount }
    val currentExpansionProgress by rememberUpdatedState(expansionProgress)
    var expandedInteraction by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        snapshotFlow { currentExpansionProgress() }
            .collect { expansion ->
                if (expansion >= SharedQsExpandThreshold) expandedInteraction = true
                else if (expansion <= SharedQsCollapseThreshold) expandedInteraction = false
            }
    }
    val fullyExpanded by remember { derivedStateOf { currentExpansionProgress() >= 1f } }
    val hasScroll by remember(scrollState) { derivedStateOf { scrollState.value > 0 } }
    val sharedEditButtonProgress =
        remember { { sharedQsRevealAlpha(currentExpansionProgress()) } }
    var headerHeight by remember(compactStyle) { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val bottomPadding = dimensionResource(R.dimen.qqs_layout_padding_bottom)
    val minNotificationHeight = dimensionResource(R.dimen.notification_min_height_before_s)
    val shelfHeight = dimensionResource(R.dimen.notification_shelf_height)
    val navBarBottomPx = if (compactStyle) 0 else WindowInsets.navigationBars.getBottom(density)
    val entranceOverflowState = rememberQsMiuiEntranceOverflowState()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val tileHeight =
            if (circleCells) axQsGridCellWidth(maxWidth, tileColumns, spacing) else rowHeight
        val tileRowHeight = tileHeight + if (showTileLabels) AX_TILE_LABEL_HEIGHT else 0.dp
        val (effectiveCollapsedTileRows, collapsedHeight) =
            with(density) {
                val spacingPx = spacing.roundToPx()
                val controlRowHeightPx =
                    if (circleCells) {
                        (maxWidth.roundToPx() - spacingPx * (controlColumns - 1)).coerceAtLeast(0) /
                            controlColumns
                    } else {
                        rowHeight.roundToPx()
                    }
                val tileRowHeightPx = tileRowHeight.roundToPx()
                val controlsHeight =
                    sharedQsRowsHeight(collapsedControlRows, controlRowHeightPx, spacingPx)
                val minNotificationSpacePx =
                    minNotificationHeight.roundToPx() + shelfHeight.roundToPx() + navBarBottomPx
                val maxCollapsedHeight =
                    (maxHeight.roundToPx() + collapsedHeaderOffset + 8.dp.roundToPx() -
                        bottomPadding.roundToPx() - minNotificationSpacePx)
                        .coerceAtLeast(0)
                val fittedTileRows =
                    sharedQsMaxCollapsedTileRows(
                        requestedRows = collapsedTileRows,
                        rowHeight = tileRowHeightPx,
                        spacing = spacingPx,
                        controlsHeight = controlsHeight,
                        headerHeight = headerHeight,
                        maxCollapsedHeight = maxCollapsedHeight,
                    )
                val tilesHeight = sharedQsRowsHeight(fittedTileRows, tileRowHeightPx, spacingPx)
                val sectionGap =
                    if (collapsedControlRows > 0 && fittedTileRows > 0) spacingPx else 0
                val totalHeight =
                    (headerHeight + controlsHeight + tilesHeight + sectionGap).coerceAtMost(
                        maxCollapsedHeight
                    )
                fittedTileRows to totalHeight
            }
        val useSplitQqsPager = effectiveCollapsedTileRows in 1 until tileRows
        val qsPageSize = tileColumns * tileRows.coerceAtLeast(1)
        val qqsPageSize = tileColumns * effectiveCollapsedTileRows.coerceAtLeast(1)
        val qqsPageCount =
            if (useSplitQqsPager) {
                axQsTileGridPageCount(tileItems.size, tileColumns, effectiveCollapsedTileRows)
            } else {
                1
            }
        val qqsPagerState = rememberPagerState { qqsPageCount }
        var pinnedExpansion by remember { mutableStateOf(true) }
        LaunchedEffect(useSplitQqsPager, qqsPageSize, qsPageSize, qsPageCount, qqsPageCount) {
            if (!useSplitQqsPager) {
                pinnedExpansion = true
                return@LaunchedEffect
            }
            snapshotFlow {
                Triple(
                    currentExpansionProgress(),
                    qqsPagerState.currentPage,
                    pagerState.currentPage,
                )
            }
                .collect { (exp, qqsPage, qsPage) ->
                    if (exp <= 0.001f) {
                        val settledOnFirst =
                            qqsPage == 0 &&
                                !qqsPagerState.isScrollInProgress &&
                                abs(qqsPagerState.currentPageOffsetFraction) <= 0.01f
                        pinnedExpansion = settledOnFirst
                        val targetQs =
                            ((qqsPage * qqsPageSize) / qsPageSize).coerceIn(0, qsPageCount - 1)
                        if (pagerState.currentPage != targetQs && !pagerState.isScrollInProgress) {
                            pagerState.scrollToPage(targetQs)
                        }
                    } else if (exp >= 0.999f) {
                        pinnedExpansion = qsPage == 0
                        val targetQqs =
                            ((qsPage * qsPageSize) / qqsPageSize).coerceIn(0, qqsPageCount - 1)
                        if (qqsPagerState.currentPage != targetQqs &&
                            !qqsPagerState.isScrollInProgress
                        ) {
                            qqsPagerState.scrollToPage(targetQqs)
                        }
                    }
                }
        }
        val tileCollapseTranslation =
            remember(effectiveCollapsedTileRows, scrollState) {
                {
                    if (effectiveCollapsedTileRows > 0) {
                        scrollState.value * (1f - currentExpansionProgress().coerceIn(0f, 1f))
                    } else {
                        0f
                    }
                }
            }
        LaunchedEffect(collapsedHeight, onCollapsedHeightChanged) {
            onCollapsedHeightChanged(collapsedHeight)
        }
        val elementMotion = LocalLunarisQsElementMotion.current
        val alaiPanelMotion = elementMotion?.onePlusAnimation
        val sharedExpandMotion =
            if (elementMotion?.miuiAnimation == null && alaiPanelMotion != null) {
                rememberOnePlusQsPanelMotion(
                    expansion = { minOf(currentExpansionProgress(), alaiPanelMotion.expansion) },
                    visible = {
                        currentExpansionProgress() > 0.001f &&
                            alaiPanelMotion.visible &&
                            alaiPanelMotion.expansion > 0.001f
                    },
                    swiping = { elementMotion.swipeProgress() >= 0f },
                    resetSequence = { alaiPanelMotion.resetSequence },
                )
            } else null
        val overScrollOverflowState = rememberQsOverScrollOverflowState()
        val edgeOverflow =
            rememberQsScrollEdgeOverflow(
                scrollState,
                top = { maxOf(entranceOverflowState.value, overScrollOverflowState.value) },
                bottom = { overScrollOverflowState.value },
            )
        Column(Modifier.fillMaxSize()) {
            if (!compactStyle) {
                AxQsDateHeader(
                    toolbarViewModel = toolbarViewModel,
                    shadeHeaderViewModel = shadeHeaderViewModel,
                    showEdit = true,
                    showWeather = showWeather,
                    isFullyVisible = isFullyVisible,
                    editButtonProgress = sharedEditButtonProgress,
                    modifier =
                        Modifier.onSizeChanged { headerHeight = it.height }
                            .onePlusQsHeaderOverScroll(elementMotion),
                    bottomSpacing =
                        if (controlItems.isNotEmpty() || tileItems.isNotEmpty()) spacing else 0.dp,
                )
            }
            Column(
                Modifier.weight(1f)
                    .fillMaxWidth()
                    .qsTouchBounds()
                    .dynamicPadding(
                        start = { -entranceOverflowState.value.roundToPx() },
                        end = { -entranceOverflowState.value.roundToPx() },
                        top = { -edgeOverflow.top.value.roundToPx() },
                        bottom = { -edgeOverflow.bottom.value.roundToPx() },
                    )
                    .clipScrollableContainer(Orientation.Vertical)
                    .onePlusQsScrollOverscroll(elementMotion?.onePlusOverScroll, scrollState)
                    .verticalScroll(
                        state = scrollState,
                        enabled = fullyExpanded || hasScroll,
                        overscrollEffect = null,
                    )
                    .dynamicPadding(
                        start = { entranceOverflowState.value.roundToPx() },
                        end = { entranceOverflowState.value.roundToPx() },
                        top = { edgeOverflow.top.value.roundToPx() },
                        bottom = { edgeOverflow.bottom.value.roundToPx() },
                    ),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                if (controlItems.isNotEmpty()) {
                    AxQsGrid(
                        items = controlItems,
                        columns = controlColumns,
                        rowHeight = rowHeight,
                        spacing = spacing,
                        maxRows = controlRows,
                        squareCells = circleCells,
                        modifier = Modifier.fillMaxWidth(),
                    ) { item ->
                        val row = item.position?.row ?: 0
                        AxQsSharedItem(
                            isCollapsedItem = row + item.span.rows <= collapsedControlRows,
                            keepComposed = keepItemComposed(item),
                            row = row,
                            expandedInteraction = expandedInteraction,
                            scrollState = scrollState,
                            progress = expansionProgress,
                            alaiPanelMotion = alaiPanelMotion,
                            alaiExpandMotion = sharedExpandMotion,
                        ) {
                            controlContent(item)
                        }
                    }
                }
                if (tileItems.isNotEmpty()) {
                    val sameRowPager =
                        !useSplitQqsPager && effectiveCollapsedTileRows >= tileRows &&
                            effectiveCollapsedTileRows > 0
                    Column {
                        Box(
                            modifier =
                                Modifier.fillMaxWidth()
                                    .graphicsLayer { translationY = tileCollapseTranslation() }
                                    .then(
                                        if (effectiveCollapsedTileRows == 0 && !expandedInteraction) {
                                            Modifier.focusProperties { canFocus = false }
                                                .clearAndSetSemantics { hideFromAccessibility() }
                                        } else {
                                            Modifier
                                        }
                                    )
                        ) {
                            val qsPagerInteractive = !useSplitQqsPager || fullyExpanded
                            AxQsTileGrid(
                                items = tileItems,
                                columns = tileColumns,
                                rows = tileRows,
                                spacing = spacing,
                                showLabels = showTileLabels,
                                circleCells = circleCells,
                                pagerState = pagerState,
                                userScrollEnabled =
                                    if (useSplitQqsPager) fullyExpanded
                                    else sameRowPager || fullyExpanded,
                                modifier =
                                    Modifier.fillMaxWidth().then(
                                        if (qsPagerInteractive) Modifier
                                        else {
                                            Modifier.gesturesDisabled()
                                                .focusProperties { canFocus = false }
                                                .clearAndSetSemantics { hideFromAccessibility() }
                                        }
                                    ),
                                itemWrapper = { page, index, content ->
                                    val row = index / tileColumns
                                    val item = tileItems[page * tileColumns * tileRows + index]
                                    val isCollapsedSlot =
                                        if (useSplitQqsPager) {
                                            pinnedExpansion && page == 0 &&
                                                row < effectiveCollapsedTileRows
                                        } else if (sameRowPager) {
                                            row < effectiveCollapsedTileRows
                                        } else {
                                            page == 0 && row < effectiveCollapsedTileRows
                                        }
                                    AxQsSharedItem(
                                        isCollapsedItem = isCollapsedSlot,
                                        hideWhileNotExpanded =
                                            useSplitQqsPager && pinnedExpansion &&
                                                page == 0 && row < effectiveCollapsedTileRows,
                                        keepComposed = keepItemComposed(item),
                                        row = controlRows + row,
                                        expandedInteraction = expandedInteraction,
                                        scrollState = scrollState,
                                        progress = expansionProgress,
                                        parentCollapseTranslationY = tileCollapseTranslation,
                                        alaiPanelMotion = alaiPanelMotion,
                                        alaiExpandMotion = sharedExpandMotion,
                                        content = content,
                                    )
                                },
                                content = tileContent,
                                label = tileLabel,
                            )
                            if (useSplitQqsPager) {
                                val qqsInteractive =
                                    !fullyExpanded && (pinnedExpansion || !expandedInteraction)
                                val qqsModifier =
                                    Modifier.fillMaxWidth()
                                        .align(Alignment.TopStart)
                                        .then(
                                            if (qqsInteractive) Modifier
                                            else {
                                                Modifier.gesturesDisabled()
                                                    .focusProperties { canFocus = false }
                                                    .clearAndSetSemantics {
                                                        hideFromAccessibility()
                                                    }
                                            }
                                        )
                                        .graphicsLayer {
                                            compositingStrategy =
                                                CompositingStrategy.ModulateAlpha
                                            val expansion =
                                                currentExpansionProgress().coerceIn(0f, 1f)
                                            if (pinnedExpansion) {
                                                alpha = if (expansion >= 1f) 0f else 1f
                                                scaleX = 1f
                                                scaleY = 1f
                                                translationY =
                                                    scrollState.value * (1f - expansion) -
                                                        tileCollapseTranslation()
                                            } else {
                                                val fadeOut =
                                                    (1f - expansion / SharedQsCollapseThreshold)
                                                        .coerceIn(0f, 1f)
                                                alpha = fadeOut
                                                val scale = 0.94f + 0.06f * fadeOut
                                                scaleX = scale
                                                scaleY = scale
                                                translationY =
                                                    scrollState.value * (1f - expansion) -
                                                        (1f - fadeOut) * 18f -
                                                        tileCollapseTranslation()
                                            }
                                        }
                                Column(modifier = qqsModifier) {
                                    AxQsTileGrid(
                                        items = tileItems,
                                        columns = tileColumns,
                                        rows = effectiveCollapsedTileRows,
                                        spacing = spacing,
                                        showLabels = showTileLabels,
                                        circleCells = circleCells,
                                        pagerState = qqsPagerState,
                                        userScrollEnabled = !fullyExpanded && !expandedInteraction,
                                        modifier = Modifier.fillMaxWidth(),
                                        itemWrapper = { page, index, content ->
                                            val item = tileItems[page * qqsPageSize + index]
                                            if (keepItemComposed(item) || !fullyExpanded) {
                                                content()
                                            }
                                        },
                                        content = tileContent,
                                        label = tileLabel,
                                    )
                                    if (qqsPageCount > 1) {
                                        AxQsPagerIndicator(
                                            pagerState = qqsPagerState,
                                            autoHide = autoHideTilePageIndicator,
                                            isVisible = {
                                                !expandedInteraction &&
                                                    currentExpansionProgress() <=
                                                        SharedQsCollapseThreshold
                                            },
                                            modifier =
                                                Modifier.fillMaxWidth()
                                                    .padding(top = 8.dp)
                                                    .graphicsLayer {
                                                        val expansion =
                                                            currentExpansionProgress()
                                                                .coerceIn(0f, 1f)
                                                        alpha =
                                                            (1f -
                                                                    expansion /
                                                                        SharedQsCollapseThreshold)
                                                                .coerceIn(0f, 1f)
                                                    },
                                        )
                                    }
                                }
                            }
                        }
                        AxQsSharedItem(
                            isCollapsedItem = sameRowPager && qsPageCount > 1,
                            row = controlRows + tileRows,
                            expandedInteraction = expandedInteraction,
                            scrollState = scrollState,
                            progress = expansionProgress,
                            alaiPanelMotion = alaiPanelMotion,
                            alaiExpandMotion = sharedExpandMotion,
                            modifier =
                                Modifier.fillMaxWidth()
                                    .onePlusQsRowOverScroll(elementMotion, controlRows + tileRows),
                        ) {
                            AxQsPagerIndicator(
                                pagerState = pagerState,
                                autoHide = autoHideTilePageIndicator,
                                isVisible =
                                    if (sameRowPager) {
                                        {
                                            isFullyVisible() ||
                                                currentExpansionProgress() <=
                                                    SharedQsCollapseThreshold
                                        }
                                    } else isFullyVisible,
                                modifier = Modifier.fillMaxWidth().padding(top = spacing),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AxQsSharedItem(
    isCollapsedItem: Boolean,
    row: Int,
    expandedInteraction: Boolean,
    scrollState: ScrollState,
    progress: () -> Float,
    modifier: Modifier = Modifier.fillMaxSize(),
    parentCollapseTranslationY: () -> Float = { 0f },
    keepComposed: Boolean = false,
    hideWhileNotExpanded: Boolean = false,
    alaiPanelMotion: OnePlusQsPanelMotion? = null,
    alaiExpandMotion: OnePlusQsPanelMotion? = null,
    content: @Composable () -> Unit,
) {
    val currentProgress by rememberUpdatedState(progress)
    val visible by
        remember(isCollapsedItem, alaiExpandMotion, alaiPanelMotion) {
            derivedStateOf {
                isCollapsedItem ||
                    ((sharedQsRevealAlpha(currentProgress()) > 0f ||
                        (alaiExpandMotion != null && alaiExpandMotion.rowAlphaValue(row) > 0.002f)) &&
                        (alaiPanelMotion == null || alaiPanelMotion.swiping ||
                            alaiPanelMotion.rowAlphaValue(row) > 0.002f))
            }
        }
    val interactionModifier =
        if (isCollapsedItem || expandedInteraction) Modifier
        else {
            Modifier.gesturesDisabled()
                .focusProperties { canFocus = false }
                .clearAndSetSemantics { hideFromAccessibility() }
        }
    Box(
        modifier.then(interactionModifier).graphicsLayer {
            val expansion = progress().coerceIn(0f, 1f)
            if (isCollapsedItem) {
                if (alaiPanelMotion != null && !alaiPanelMotion.swiping) {
                    alpha =
                        if (hideWhileNotExpanded && expansion < 1f) 0f
                        else alaiPanelMotion.rowAlphaValue(row)
                    val s = alaiPanelMotion.rowScaleValue(row)
                    scaleX = s
                    scaleY = s
                    transformOrigin = TransformOrigin.Center
                    val entranceY =
                        (1f - alaiPanelMotion.rowOffsetProgress(row)) *
                            AlaiQsMotion.secondNegOffsetPx(row, density)
                    translationY = entranceY + scrollState.value * (1f - expansion)
                } else {
                    alpha = if (hideWhileNotExpanded && expansion < 1f) 0f else 1f
                    translationY = scrollState.value * (1f - expansion)
                }
            } else {
                val collapseFade =
                    if (scrollState.value > 0) ((expansion - 0.7f) / 0.3f).coerceIn(0f, 1f) else 1f
                val panelActive = alaiPanelMotion != null && !alaiPanelMotion.swiping
                val panelAlpha = if (panelActive) alaiPanelMotion.rowAlphaValue(row) else 1f
                val panelScale = if (panelActive) alaiPanelMotion.rowScaleValue(row) else 1f
                val panelY =
                    if (panelActive) {
                        (1f - alaiPanelMotion.rowOffsetProgress(row)) *
                            AlaiQsMotion.secondNegOffsetPx(row, density)
                    } else 0f
                if (alaiExpandMotion != null && !alaiExpandMotion.swiping) {
                    alpha = alaiExpandMotion.rowAlphaValue(row) * panelAlpha * collapseFade
                    val s = alaiExpandMotion.rowScaleValue(row) * panelScale
                    scaleX = s
                    scaleY = s
                    transformOrigin = TransformOrigin.Center
                    translationY =
                        (1f - alaiExpandMotion.rowOffsetProgress(row)) *
                            AlaiQsMotion.secondNegOffsetPx(row, density) + panelY
                } else {
                    alpha = sharedQsRevealAlpha(expansion) * panelAlpha * collapseFade
                    val scale = (0.85f + 0.15f * expansion) * panelScale
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin.Center
                    translationY =
                        -(1f - expansion) * 24f * ((row - 1) * 0.5f).coerceAtLeast(1f) + panelY
                }
            }
            translationY -= parentCollapseTranslationY()
        }
    ) {
        if (keepComposed || visible) content()
    }
}

internal fun Modifier.axSharedQsEntrance(progress: () -> Float): Modifier = axQsPanelEntrance(progress)

private fun sharedQsRowsHeight(rows: Int, rowHeight: Int, spacing: Int): Int =
    if (rows == 0) 0 else rowHeight * rows + spacing * (rows - 1)

private fun sharedQsMaxCollapsedTileRows(
    requestedRows: Int,
    rowHeight: Int,
    spacing: Int,
    controlsHeight: Int,
    headerHeight: Int,
    maxCollapsedHeight: Int,
): Int {
    if (requestedRows <= 0 || rowHeight <= 0) return 0
    val sectionGap = if (controlsHeight > 0) spacing else 0
    val availableForTiles = maxCollapsedHeight - headerHeight - controlsHeight - sectionGap
    if (availableForTiles < rowHeight) return 0
    return ((availableForTiles + spacing) / (rowHeight + spacing)).coerceIn(0, requestedRows)
}

internal fun sharedQsRevealAlpha(progress: Float): Float =
    ((progress - SharedQsCollapseThreshold) / (1f - SharedQsCollapseThreshold)).coerceIn(0f, 1f)

private const val SharedQsExpandThreshold = 0.6f
private const val SharedQsCollapseThreshold = 0.4f
