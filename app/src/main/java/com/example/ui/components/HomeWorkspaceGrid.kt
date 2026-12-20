package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.workspace.HomePageModel
import com.example.data.workspace.WorkspaceItemModel
import com.example.model.AppInfo
import com.example.widgets.WidgetHostBridge
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Multi-page Home workspace pager with lazy rendering (`beyondViewportPageCount = 0`),
 * Nothing-inspired dot indicator, folders, and native Android App Widgets.
 */
@Composable
fun MultiPageHomeWorkspace(
    pages: List<HomePageModel>,
    activePageId: Long,
    allAppsByComponent: Map<String, AppInfo>,
    columns: Int,
    iconSizeDp: Dp,
    showLabels: Boolean,
    monochromeIcons: Boolean,
    iconPackKey: String?,
    notificationDotCounts: Map<String, Int>,
    isEditMode: Boolean,
    widgetHostBridge: WidgetHostBridge?,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    onActivePageChanged: (Long) -> Unit,
    onOpenPageManager: () -> Unit,
    onAppTap: (AppInfo) -> Unit,
    onAppLongPress: (AppInfo) -> Unit,
    onFolderTap: (Long) -> Unit,
    onReorderPageItems: (Long, Int, Int) -> Unit,
    onMoveItemByDelta: (Long, Long, Int) -> Unit,
    onMergeIntoFolder: (Long, Long, Long) -> Unit,
    onRemoveWorkspaceItem: (Long) -> Unit,
    onResizeWidget: (Long, Int, Int) -> Unit,
    onRebindWidget: (WorkspaceItemModel.WidgetItem) -> Unit,
    onAddAppClick: () -> Unit,
    onCreateEmptyFolder: (Long) -> Unit,
    onAddWidgetClick: () -> Unit,
    modifier: Modifier = Modifier,
    suppressedComponentKeys: Set<String> = emptySet()
) {
    val gestureCoordinator = LocalHomeGestureCoordinator.current
    val nestedScrollMod = gestureCoordinator?.nestedScrollConnection?.let {
        Modifier.nestedScroll(it)
    } ?: Modifier
    val safePages = pages.ifEmpty {
        listOf(HomePageModel(id = -1L, title = stringResource(R.string.home_default_page_title), sortOrder = 0))
    }
    val initialIndex = remember(safePages, activePageId) {
        safePages.indexOfFirst { it.id == activePageId }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, safePages.lastIndex),
        pageCount = { safePages.size }
    )
    val scope = rememberCoroutineScope()

    // Sync programmatic activePageId changes (e.g. Page Manager selection or backup restore)
    LaunchedEffect(activePageId, safePages.size) {
        val targetIdx = safePages.indexOfFirst { it.id == activePageId }
        if (targetIdx in safePages.indices && targetIdx != pagerState.currentPage) {
            pagerState.animateScrollToPage(targetIdx)
        }
    }

    // Persist user horizontal page swipes
    LaunchedEffect(pagerState.currentPage, safePages) {
        val page = safePages.getOrNull(pagerState.currentPage)
        if (page != null && page.id > 0L && page.id != activePageId) {
            onActivePageChanged(page.id)
        }
    }

    Column(modifier = modifier) {
        if (safePages.size > 1 || isEditMode) {
            HomePageIndicator(
                pages = safePages,
                currentPageIndex = pagerState.currentPage,
                onSelectPageIndex = { idx ->
                    scope.launch { pagerState.animateScrollToPage(idx) }
                },
                onOpenPageManager = onOpenPageManager
            )
            Spacer(modifier = Modifier.height(6.dp))
        }

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 0,
            userScrollEnabled = safePages.size > 1,
            key = { index -> safePages.getOrNull(index)?.id ?: index.toLong() },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(nestedScrollMod)
                .testTag("home_workspace_pager")
        ) { pageIndex ->
            val page = safePages[pageIndex]
            HomePageGrid(
                page = page,
                allAppsByComponent = allAppsByComponent,
                columns = columns,
                iconSizeDp = iconSizeDp,
                showLabels = showLabels,
                monochromeIcons = monochromeIcons,
                iconPackKey = iconPackKey,
                notificationDotCounts = notificationDotCounts,
                isEditMode = isEditMode,
                widgetHostBridge = widgetHostBridge,
                getCachedIcon = getCachedIcon,
                loadIcon = loadIcon,
                onAppTap = onAppTap,
                onAppLongPress = onAppLongPress,
                onFolderTap = onFolderTap,
                onReorder = { from, to -> onReorderPageItems(page.id, from, to) },
                onMoveItemByDelta = { itemId, delta -> onMoveItemByDelta(page.id, itemId, delta) },
                onMergeIntoFolder = { draggedId, targetId ->
                    onMergeIntoFolder(page.id, draggedId, targetId)
                },
                onRemoveItem = onRemoveWorkspaceItem,
                onResizeWidget = onResizeWidget,
                onRebindWidget = onRebindWidget,
                onAddAppClick = onAddAppClick,
                onCreateFolderClick = { onCreateEmptyFolder(page.id) },
                onAddWidgetClick = onAddWidgetClick,
                suppressedComponentKeys = suppressedComponentKeys,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun HomePageGrid(
    page: HomePageModel,
    allAppsByComponent: Map<String, AppInfo>,
    columns: Int,
    iconSizeDp: Dp,
    showLabels: Boolean,
    monochromeIcons: Boolean,
    iconPackKey: String?,
    notificationDotCounts: Map<String, Int>,
    isEditMode: Boolean,
    widgetHostBridge: WidgetHostBridge?,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    onAppTap: (AppInfo) -> Unit,
    onAppLongPress: (AppInfo) -> Unit,
    onFolderTap: (Long) -> Unit,
    onReorder: (Int, Int) -> Unit,
    onMoveItemByDelta: (Long, Int) -> Unit,
    onMergeIntoFolder: (Long, Long) -> Unit,
    onRemoveItem: (Long) -> Unit,
    onResizeWidget: (Long, Int, Int) -> Unit,
    onRebindWidget: (WorkspaceItemModel.WidgetItem) -> Unit,
    onAddAppClick: () -> Unit,
    onCreateFolderClick: () -> Unit,
    onAddWidgetClick: () -> Unit,
    suppressedComponentKeys: Set<String> = emptySet(),
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val gestureCoordinator = LocalHomeGestureCoordinator.current
    val nestedScrollMod = gestureCoordinator?.nestedScrollConnection?.let {
        Modifier.nestedScroll(it)
    } ?: Modifier
    val gridState = rememberLazyGridState()
    val canScrollVertically by remember(gridState) {
        derivedStateOf { gridState.canScrollForward || gridState.canScrollBackward }
    }
    var draggedIndex by remember(isEditMode, page.id) { mutableIntStateOf(-1) }
    var dragAccumulator by remember(isEditMode, page.id) { mutableStateOf(Offset.Zero) }
    var selectedForActionIndex by remember(isEditMode, page.id) { mutableIntStateOf(-1) }
    var groupModeActive by remember(isEditMode, page.id) { mutableStateOf(false) }

    // Filter out uninstalled apps and apps awaiting pending Dock-transfer Room cleanup
    val visibleItems = remember(page.items, allAppsByComponent, suppressedComponentKeys) {
        page.items.filter { item ->
            when (item) {
                is WorkspaceItemModel.AppItem ->
                    allAppsByComponent.containsKey(item.componentKey) &&
                        item.componentKey !in suppressedComponentKeys
                is WorkspaceItemModel.FolderItem -> true
                is WorkspaceItemModel.WidgetItem -> true
            }
        }
    }

    if (visibleItems.isEmpty() && !isEditMode) {
        Box(
            modifier = modifier.testTag("home_empty_state"),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.home_empty_grid_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.home_empty_grid_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onAddAppClick,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .markHomeInteractiveChild(blockSwipes = true)
                                .testTag("home_empty_browse_button")
                        ) {
                            Text(
                                text = stringResource(R.string.home_open_drawer_action),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        OutlinedButton(
                            onClick = onAddWidgetClick,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .markHomeInteractiveChild(blockSwipes = true)
                                .testTag("home_empty_add_widget_button")
                        ) {
                            Text(
                                text = stringResource(R.string.customize_add_widget),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }
        }
        return
    }

    val dragModifier = if (isEditMode && visibleItems.size > 1) {
        Modifier.pointerInput(visibleItems, columns) {
            detectDragGesturesAfterLongPress(
                onDragStart = { offset ->
                    val hit = gridState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                        val left = item.offset.x.toFloat()
                        val top = item.offset.y.toFloat()
                        offset.x in left..(left + item.size.width) &&
                            offset.y in top..(top + item.size.height)
                    }
                    if (hit != null && hit.index in visibleItems.indices) {
                        draggedIndex = hit.index
                        dragAccumulator = Offset.Zero
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                },
                onDragEnd = {
                    draggedIndex = -1
                    dragAccumulator = Offset.Zero
                },
                onDragCancel = {
                    draggedIndex = -1
                    dragAccumulator = Offset.Zero
                },
                onDrag = { change, dragAmount ->
                    change.consume()
                    val current = draggedIndex
                    if (current !in visibleItems.indices) return@detectDragGesturesAfterLongPress
                    dragAccumulator += dragAmount
                    val itemInfo = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == current }
                        ?: return@detectDragGesturesAfterLongPress
                    val cellW = itemInfo.size.width.coerceAtLeast(1).toFloat()
                    val cellH = itemInfo.size.height.coerceAtLeast(1).toFloat()
                    val colShift = (dragAccumulator.x / (cellW * 0.75f)).roundToInt()
                    val rowShift = (dragAccumulator.y / (cellH * 0.75f)).roundToInt()
                    if (colShift != 0 || rowShift != 0) {
                        val target = (current + colShift + rowShift * columns)
                            .coerceIn(0, visibleItems.lastIndex)
                        if (target != current) {
                            onReorder(current, target)
                            draggedIndex = target
                            dragAccumulator = Offset.Zero
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                }
            )
        }
    } else {
        Modifier
    }

    Column(modifier = modifier) {
        if (isEditMode && selectedForActionIndex in visibleItems.indices) {
            val selectedItem = visibleItems[selectedForActionIndex]
            if (selectedItem is WorkspaceItemModel.AppItem) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(
                                if (groupModeActive) {
                                    R.string.edit_mode_tap_app_to_group
                                } else {
                                    R.string.edit_mode_tap_to_swap_or_group
                                }
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = { groupModeActive = !groupModeActive },
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(
                                1.dp,
                                if (groupModeActive) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.outline
                                }
                            ),
                            modifier = Modifier.testTag("home_edit_group_mode_toggle")
                        ) {
                            Text(
                                text = stringResource(R.string.edit_mode_group_button),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (groupModeActive) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }
                    }
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            userScrollEnabled = canScrollVertically,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(nestedScrollMod)
                .then(dragModifier)
                .testTag("home_app_grid"),
            contentPadding = PaddingValues(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            itemsIndexed(
                items = visibleItems,
                key = { _, item -> "ws_${item.id}" },
                span = { _, item ->
                    when (item) {
                        is WorkspaceItemModel.WidgetItem -> GridItemSpan(item.colSpan.coerceIn(1, columns))
                        is WorkspaceItemModel.AppItem -> GridItemSpan(1)
                        is WorkspaceItemModel.FolderItem -> GridItemSpan(1)
                    }
                }
            ) { index, item ->
                val isSelected = isEditMode && (draggedIndex == index || selectedForActionIndex == index)
                when (item) {
                    is WorkspaceItemModel.AppItem -> {
                        val app = allAppsByComponent[item.componentKey]
                        if (app != null) {
                            LauncherAppTile(
                                app = app,
                                getCachedIcon = getCachedIcon,
                                loadIcon = loadIcon,
                                monochromeIcons = monochromeIcons,
                                iconSize = iconSizeDp,
                                showLabel = showLabels,
                                isEditMode = isEditMode,
                                isDragging = isSelected,
                                iconPackKey = iconPackKey,
                                hasNotificationDot = (notificationDotCounts[app.packageName] ?: 0) > 0,
                                onRemoveClick = { onRemoveItem(item.id) },
                                onTap = {
                                    if (isEditMode) {
                                        if (selectedForActionIndex == -1) {
                                            selectedForActionIndex = index
                                            groupModeActive = false
                                        } else if (selectedForActionIndex == index) {
                                            selectedForActionIndex = -1
                                            groupModeActive = false
                                        } else {
                                            val sourceItem = visibleItems.getOrNull(selectedForActionIndex)
                                            if (groupModeActive && sourceItem is WorkspaceItemModel.AppItem) {
                                                onMergeIntoFolder(sourceItem.id, item.id)
                                            } else {
                                                onReorder(selectedForActionIndex, index)
                                            }
                                            selectedForActionIndex = -1
                                            groupModeActive = false
                                        }
                                    } else {
                                        onAppTap(app)
                                    }
                                },
                                onLongPress = { onAppLongPress(app) },
                                testTagPrefix = "home_app"
                            )
                        }
                    }

                    is WorkspaceItemModel.FolderItem -> {
                        val memberApps = remember(item.appComponentKeys, allAppsByComponent) {
                            item.appComponentKeys.mapNotNull { key -> allAppsByComponent[key] }
                        }
                        val folderHasDot = remember(memberApps, notificationDotCounts) {
                            memberApps.any { app -> (notificationDotCounts[app.packageName] ?: 0) > 0 }
                        }
                        WorkspaceFolderTile(
                            folder = item,
                            memberApps = memberApps,
                            getCachedIcon = getCachedIcon,
                            loadIcon = loadIcon,
                            monochromeIcons = monochromeIcons,
                            iconSize = iconSizeDp,
                            showLabel = showLabels,
                            iconPackKey = iconPackKey,
                            hasNotificationDot = folderHasDot,
                            isEditMode = isEditMode,
                            isDragging = isSelected,
                            onTap = {
                                if (isEditMode && selectedForActionIndex in visibleItems.indices &&
                                    selectedForActionIndex != index
                                ) {
                                    val sourceItem = visibleItems[selectedForActionIndex]
                                    if (groupModeActive && sourceItem is WorkspaceItemModel.AppItem) {
                                        onMergeIntoFolder(sourceItem.id, item.id)
                                    } else {
                                        onReorder(selectedForActionIndex, index)
                                    }
                                    selectedForActionIndex = -1
                                    groupModeActive = false
                                } else {
                                    onFolderTap(item.id)
                                }
                            },
                            onLongPress = { onFolderTap(item.id) },
                            onRemoveClick = { onRemoveItem(item.id) }
                        )
                    }

                    is WorkspaceItemModel.WidgetItem -> {
                        WidgetHostCard(
                            widget = item,
                            maxColumns = columns,
                            widgetHostBridge = widgetHostBridge,
                            isEditMode = isEditMode,
                            canMoveEarlier = index > 0,
                            canMoveLater = index < visibleItems.lastIndex,
                            onResize = { newCols, newRows -> onResizeWidget(item.id, newCols, newRows) },
                            onMoveEarlier = { onMoveItemByDelta(item.id, -1) },
                            onMoveLater = { onMoveItemByDelta(item.id, 1) },
                            onRebindWidget = { onRebindWidget(item) },
                            onRemoveWidget = { onRemoveItem(item.id) }
                        )
                    }
                }
            }

            if (isEditMode) {
                item(key = "edit_add_app") {
                    HomeEditAddSlot(
                        icon = Icons.Filled.Add,
                        label = stringResource(R.string.home_apps_drawer_label),
                        contentDescription = stringResource(R.string.home_add_app_cd),
                        iconSizeDp = iconSizeDp,
                        showLabel = showLabels,
                        testTag = "home_add_app_tile",
                        onClick = onAddAppClick
                    )
                }
                item(key = "edit_add_folder") {
                    HomeEditAddSlot(
                        icon = Icons.Outlined.CreateNewFolder,
                        label = stringResource(R.string.customize_create_folder),
                        contentDescription = stringResource(R.string.customize_create_folder),
                        iconSizeDp = iconSizeDp,
                        showLabel = showLabels,
                        testTag = "home_add_folder_tile",
                        onClick = onCreateFolderClick
                    )
                }
                item(key = "edit_add_widget") {
                    HomeEditAddSlot(
                        icon = Icons.Outlined.Widgets,
                        label = stringResource(R.string.customize_add_widget),
                        contentDescription = stringResource(R.string.customize_add_widget),
                        iconSizeDp = iconSizeDp,
                        showLabel = showLabels,
                        testTag = "home_add_widget_tile",
                        onClick = onAddWidgetClick
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeEditAddSlot(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    iconSizeDp: Dp,
    showLabel: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .padding(vertical = 10.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(iconSizeDp * 0.84f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(22.dp)
                )
            }
            if (showLabel) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
