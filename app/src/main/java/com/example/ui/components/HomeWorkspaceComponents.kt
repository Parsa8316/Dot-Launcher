package com.example.ui.components

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.data.workspace.HomePageModel
import com.example.data.workspace.WorkspaceItemModel
import com.example.model.AppInfo
import com.example.widgets.AndroidWidgetHostBridge
import com.example.widgets.WidgetHostBridge

/**
 * Minimal Nothing-inspired page indicator strip for multi-page Home navigation.
 * Shows dot-matrix dots (elongated accent pill for active page) + tappable page chip.
 */
@Composable
fun HomePageIndicator(
    pages: List<HomePageModel>,
    currentPageIndex: Int,
    onSelectPageIndex: (Int) -> Unit,
    onOpenPageManager: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (pages.isEmpty()) return
    val safeIndex = currentPageIndex.coerceIn(0, pages.lastIndex)
    val currentTitle = pages[safeIndex].title

    Row(
        modifier = modifier
            .markHomeInteractiveChild(blockSwipes = true)
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("home_page_indicator"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            onClick = onOpenPageManager,
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("home_page_manager_chip")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondary)
                )
                Text(
                    text = currentTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            pages.forEachIndexed { index, page ->
                val isSelected = index == safeIndex
                val cd = stringResource(R.string.home_page_indicator_cd, page.title)
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .clickable { onSelectPageIndex(index) }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                        .testTag("home_page_dot_$index")
                        .semantics {
                            contentDescription = cd
                            selected = isSelected
                            role = Role.Tab
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(if (isSelected) 18.dp else 6.dp)
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(
                                if (isSelected) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.outline
                                }
                            )
                    )
                }
            }
        }
    }
}

/**
 * Home screen Folder tile with multi-icon 2x2 preview, optional notification dot,
 * and edit-mode remove/reorder affordances.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WorkspaceFolderTile(
    folder: WorkspaceItemModel.FolderItem,
    memberApps: List<AppInfo>,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    monochromeIcons: Boolean,
    iconSize: Dp,
    showLabel: Boolean,
    iconPackKey: String?,
    hasNotificationDot: Boolean,
    isEditMode: Boolean,
    isDragging: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onRemoveClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val borderColor = when {
        isDragging -> MaterialTheme.colorScheme.secondary
        isEditMode -> MaterialTheme.colorScheme.outline
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val previewApps = remember(memberApps) { memberApps.take(4) }
    val miniSize = (iconSize * 0.36f).coerceAtLeast(16.dp)
    val folderCd = stringResource(R.string.folder_tile_cd, folder.name, memberApps.size)

    Box(
        modifier = modifier
            .markHomeInteractiveChild(blockSwipes = false)
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                onClick = onTap,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                }
            )
            .minimumInteractiveComponentSize()
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .testTag("folder_tile_${folder.id}")
            .semantics { contentDescription = folderCd },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(iconSize)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .border(
                        width = if (isDragging) 1.5.dp else 1.dp,
                        color = borderColor,
                        shape = RoundedCornerShape(16.dp)
                    )
                    .padding(6.dp),
                contentAlignment = Alignment.Center
            ) {
                if (previewApps.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.outline)
                    )
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            previewApps.getOrNull(0)?.let { app ->
                                DotAppIconBadge(
                                    app = app,
                                    getCachedIcon = getCachedIcon,
                                    loadIcon = loadIcon,
                                    monochrome = monochromeIcons,
                                    size = miniSize,
                                    iconPackKey = iconPackKey
                                )
                            }
                            previewApps.getOrNull(1)?.let { app ->
                                DotAppIconBadge(
                                    app = app,
                                    getCachedIcon = getCachedIcon,
                                    loadIcon = loadIcon,
                                    monochrome = monochromeIcons,
                                    size = miniSize,
                                    iconPackKey = iconPackKey
                                )
                            }
                        }
                        if (previewApps.size > 2) {
                            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                previewApps.getOrNull(2)?.let { app ->
                                    DotAppIconBadge(
                                        app = app,
                                        getCachedIcon = getCachedIcon,
                                        loadIcon = loadIcon,
                                        monochrome = monochromeIcons,
                                        size = miniSize,
                                        iconPackKey = iconPackKey
                                    )
                                }
                                previewApps.getOrNull(3)?.let { app ->
                                    DotAppIconBadge(
                                        app = app,
                                        getCachedIcon = getCachedIcon,
                                        loadIcon = loadIcon,
                                        monochrome = monochromeIcons,
                                        size = miniSize,
                                        iconPackKey = iconPackKey
                                    )
                                }
                            }
                        }
                    }
                }

                if (hasNotificationDot) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.background)
                            .padding(1.5.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.secondary)
                            .testTag("folder_notif_dot_${folder.id}")
                    )
                }
            }

            if (showLabel) {
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (isEditMode && onRemoveClick != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondary)
                    .clickable(onClick = onRemoveClick)
                    .testTag("remove_folder_${folder.id}"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.folder_delete),
                    tint = MaterialTheme.colorScheme.onSecondary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

/**
 * Renders either a real native Android [android.appwidget.AppWidgetHostView] or an
 * accessible placeholder/rebind card when a widget was restored from backup or its
 * provider is unavailable.
 */
@Composable
fun WidgetHostCard(
    widget: WorkspaceItemModel.WidgetItem,
    maxColumns: Int,
    widgetHostBridge: WidgetHostBridge?,
    isEditMode: Boolean,
    canMoveEarlier: Boolean,
    canMoveLater: Boolean,
    onResize: (Int, Int) -> Unit,
    onMoveEarlier: () -> Unit,
    onMoveLater: () -> Unit,
    onRebindWidget: () -> Unit,
    onRemoveWidget: () -> Unit,
    modifier: Modifier = Modifier
) {
    val providerInfo: AppWidgetProviderInfo? = remember(
        widget.appWidgetId,
        widget.providerComponent,
        widget.needsRebind,
        widgetHostBridge
    ) {
        if (widgetHostBridge == null || widget.needsRebind ||
            widget.appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID
        ) {
            null
        } else {
            widgetHostBridge.getBoundProviderInfo(widget.appWidgetId)
                ?: widgetHostBridge.getProviderInfo(widget.providerComponent)
        }
    }
    val providerInstalled = remember(widget.providerComponent, widgetHostBridge) {
        widgetHostBridge?.getProviderInfo(widget.providerComponent) != null
    }
    val cellHeightDp = 76
    val widgetHeightDp = (widget.rowSpan.coerceIn(1, 4) * cellHeightDp).dp
    val effectiveColSpan = widget.colSpan.coerceIn(1, maxColumns)

    Surface(
        modifier = modifier
            .markHomeInteractiveChild(blockSwipes = true)
            .fillMaxWidth()
            .testTag("widget_card_${widget.id}"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (isEditMode) 1.5.dp else 1.dp,
            color = if (isEditMode) {
                MaterialTheme.colorScheme.secondary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (isEditMode) {
                val canResizeH = providerInfo == null ||
                    (providerInfo.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL) != 0 ||
                    providerInfo.resizeMode == AppWidgetProviderInfo.RESIZE_NONE
                val canResizeV = providerInfo == null ||
                    (providerInfo.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL) != 0 ||
                    providerInfo.resizeMode == AppWidgetProviderInfo.RESIZE_NONE

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = widget.label.ifBlank { stringResource(R.string.widget_generic_label) },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (canMoveEarlier) {
                            IconButton(
                                onClick = onMoveEarlier,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("widget_move_up_${widget.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                    contentDescription = stringResource(R.string.action_move_earlier),
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        if (canMoveLater) {
                            IconButton(
                                onClick = onMoveLater,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("widget_move_down_${widget.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = stringResource(R.string.action_move_later),
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        if (canResizeH && widget.colSpan > 1) {
                            IconButton(
                                onClick = { onResize(widget.colSpan - 1, widget.rowSpan) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("widget_shrink_w_${widget.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Remove,
                                    contentDescription = stringResource(R.string.widget_shrink_width_cd),
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        if (canResizeH && widget.colSpan < maxColumns) {
                            IconButton(
                                onClick = { onResize(widget.colSpan + 1, widget.rowSpan) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("widget_grow_w_${widget.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = stringResource(R.string.widget_grow_width_cd),
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        if (canResizeV) {
                            val heightCd = stringResource(
                                R.string.widget_cycle_height_cd,
                                effectiveColSpan,
                                widget.rowSpan
                            )
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        val nextRows = if (widget.rowSpan >= 4) 1 else widget.rowSpan + 1
                                        onResize(effectiveColSpan, nextRows)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                                    .semantics {
                                        contentDescription = heightCd
                                        role = Role.Button
                                    }
                                    .testTag("widget_cycle_height_${widget.id}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${effectiveColSpan}x${widget.rowSpan}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(
                            onClick = onRemoveWidget,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("widget_remove_${widget.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.widget_remove_cd),
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                }
            }

            if (providerInfo != null && widgetHostBridge != null && !widget.needsRebind) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(widgetHeightDp)
                        .padding(6.dp)
                        .testTag("widget_host_view_${widget.id}")
                ) {
                    val measuredWidthDp = maxWidth.value.toInt().coerceAtLeast(80)
                    val measuredHeightDp = maxHeight.value.toInt().coerceAtLeast(cellHeightDp)
                    key(widget.appWidgetId, widget.providerComponent) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                widgetHostBridge.createHostView(ctx, widget.appWidgetId, providerInfo)
                                    ?: android.widget.FrameLayout(ctx)
                            },
                            update = { view ->
                                if (view is android.appwidget.AppWidgetHostView) {
                                    AndroidWidgetHostBridge.updateHostViewSize(
                                        hostView = view,
                                        widthDp = measuredWidthDp,
                                        heightDp = measuredHeightDp
                                    )
                                }
                            }
                        )
                    }
                }
            } else {
                // Resilient placeholder when widget needs rebinding after backup restore
                // or when provider app was uninstalled/disabled.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp)
                        .testTag("widget_placeholder_${widget.id}"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Widgets,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = widget.label.ifBlank { stringResource(R.string.widget_generic_label) },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = stringResource(
                            if (providerInstalled) {
                                R.string.widget_needs_rebind_body
                            } else {
                                R.string.widget_provider_missing_body
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (providerInstalled) {
                            OutlinedButton(
                                onClick = onRebindWidget,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("widget_rebind_button_${widget.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.widget_rebind_button),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = onRemoveWidget,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("widget_placeholder_remove_${widget.id}")
                        ) {
                            Text(
                                text = stringResource(R.string.widget_remove_button),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }
    }
}
