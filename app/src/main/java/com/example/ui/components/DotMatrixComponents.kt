package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Dock
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.workspace.HomePageModel
import com.example.data.workspace.WorkspaceItemModel
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.IconSizeOption
import com.example.ui.theme.PureWhite
import com.example.ui.theme.fallbackColorForPackage

// Shared immutable monochrome filter (allocated once; only applied when user explicitly enables monochrome mode)
private val MonochromeColorFilter: ColorFilter = ColorFilter.colorMatrix(
    ColorMatrix().apply { setToSaturation(0f) }
)

private const val ICON_VISUAL_FILL_RATIO = 0.84f

fun IconSizeOption.toBadgeDp(): Dp = when (this) {
    IconSizeOption.SMALL -> 48.dp
    IconSizeOption.MEDIUM -> 56.dp
    IconSizeOption.LARGE -> 64.dp
}

@Composable
fun DotPatternDivider(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.outline
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
    ) {
        val spacing = 8.dp.toPx()
        val radius = 1.dp.toPx()
        val y = size.height / 2f
        var x = radius
        while (x < size.width) {
            drawCircle(color = color, radius = radius, center = Offset(x, y))
            x += spacing
        }
    }
}

@Composable
fun DotSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    accentDot: Boolean = true
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (accentDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondary)
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        DotPatternDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant
        )
    }
}

/**
 * Displays an application icon retaining its original adaptive icon artwork and colors
 * (approximately 84% of the slot size, ContentScale.Fit, no heavy container border).
 *
 * Keyed on both [AppInfo.componentKey] and [AppInfo.iconRevision] so package updates
 * immediately invalidate any stale Compose bitmap state and reload the latest icon.
 */
@Composable
fun DotAppIconBadge(
    app: AppInfo,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    monochrome: Boolean,
    size: Dp,
    modifier: Modifier = Modifier,
    iconPackKey: String? = null,
    hasNotificationDot: Boolean = false
) {
    val iconStateKey = "${app.componentKey}#${app.iconRevision}#${iconPackKey.orEmpty()}"
    var iconBitmap by remember(iconStateKey) {
        mutableStateOf(getCachedIcon(app.componentKey))
    }

    LaunchedEffect(iconStateKey) {
        if (iconBitmap == null) {
            iconBitmap = loadIcon(app)
        }
    }

    val renderedSize = size * ICON_VISUAL_FILL_RATIO

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        val bitmap = iconBitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier
                    .size(renderedSize)
                    .testTag("icon_bitmap_${app.packageName}"),
                contentScale = ContentScale.Fit,
                colorFilter = if (monochrome) MonochromeColorFilter else null
            )
        } else {
            val fallbackBg = remember(app.packageName, monochrome) {
                if (monochrome) {
                    Color(0xFF2B2B2B)
                } else {
                    fallbackColorForPackage(app.packageName)
                }
            }
            val initial = remember(app.label, app.sectionLetter) {
                app.label.trim().firstOrNull()?.uppercaseChar()?.toString()
                    ?: app.sectionLetter.toString()
            }
            Box(
                modifier = Modifier
                    .size(renderedSize)
                    .clip(RoundedCornerShape(14.dp))
                    .background(fallbackBg)
                    .testTag("icon_fallback_${app.packageName}"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = initial,
                    style = MaterialTheme.typography.titleLarge,
                    color = PureWhite
                )
            }
        }

        if (hasNotificationDot) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(2.dp)
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.background)
                    .padding(1.5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondary)
                    .testTag("notif_dot_${app.packageName}")
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LauncherAppTile(
    app: AppInfo,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    monochromeIcons: Boolean,
    iconSize: Dp,
    showLabel: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    isEditMode: Boolean = false,
    isDragging: Boolean = false,
    onRemoveClick: (() -> Unit)? = null,
    testTagPrefix: String = "app_tile",
    iconPackKey: String? = null,
    hasNotificationDot: Boolean = false
) {
    val haptics = LocalHapticFeedback.current
    val borderColor = when {
        isDragging -> MaterialTheme.colorScheme.secondary
        isEditMode -> MaterialTheme.colorScheme.outline
        else -> Color.Transparent
    }

    Box(
        modifier = modifier
            .markHomeInteractiveChild(blockSwipes = false)
            .clip(RoundedCornerShape(14.dp))
            .then(
                if (isEditMode || isDragging) {
                    Modifier.border(
                        width = if (isDragging) 1.5.dp else 1.dp,
                        color = borderColor,
                        shape = RoundedCornerShape(14.dp)
                    )
                } else {
                    Modifier
                }
            )
            .combinedClickable(
                onClick = onTap,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongPress()
                }
            )
            .minimumInteractiveComponentSize()
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .testTag("${testTagPrefix}_${app.packageName}")
            .semantics { contentDescription = app.label },
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            DotAppIconBadge(
                app = app,
                getCachedIcon = getCachedIcon,
                loadIcon = loadIcon,
                monochrome = monochromeIcons,
                size = iconSize,
                iconPackKey = iconPackKey,
                hasNotificationDot = hasNotificationDot
            )

            if (showLabel) {
                Text(
                    text = app.label,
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
                    .testTag("remove_home_${app.packageName}"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.action_unpin_from_home),
                    tint = MaterialTheme.colorScheme.onSecondary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppActionSheet(
    app: AppInfo,
    shortcuts: List<AppShortcutItem>,
    isPinnedToHome: Boolean,
    isInDock: Boolean,
    canMoveEarlier: Boolean,
    canMoveLater: Boolean,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    monochromeIcons: Boolean,
    onDismiss: () -> Unit,
    onShortcutClick: (AppShortcutItem) -> Unit,
    onToggleHomePin: () -> Unit,
    onToggleDockPin: () -> Unit,
    onMoveEarlier: (() -> Unit)?,
    onMoveLater: (() -> Unit)?,
    onHideApp: () -> Unit,
    onAppInfo: () -> Unit,
    onUninstall: () -> Unit,
    iconPackKey: String? = null,
    availableFolders: List<WorkspaceItemModel.FolderItem> = emptyList(),
    availablePages: List<HomePageModel> = emptyList(),
    currentPageId: Long? = null,
    onCreateFolderWithApp: (() -> Unit)? = null,
    onAddToFolder: ((Long) -> Unit)? = null,
    onMoveToPage: ((Long) -> Unit)? = null,
    isDrawerFavorite: Boolean = false,
    onToggleDrawerFavorite: (() -> Unit)? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outline)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // App Identity Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                DotAppIconBadge(
                    app = app,
                    getCachedIcon = getCachedIcon,
                    loadIcon = loadIcon,
                    monochrome = monochromeIcons,
                    size = 52.dp,
                    iconPackKey = iconPackKey
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = app.label,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = app.packageName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            DotPatternDivider(modifier = Modifier.padding(vertical = 4.dp))

            // Real Android App Shortcuts (available when Dot Launcher is default Home app)
            if (shortcuts.isNotEmpty()) {
                DotSectionHeader(title = stringResource(R.string.action_shortcuts_header))
                shortcuts.forEach { shortcut ->
                    ActionSheetRow(
                        label = shortcut.shortLabel,
                        icon = Icons.Filled.Bolt,
                        accent = true,
                        testTag = "shortcut_${shortcut.id}",
                        onClick = { onShortcutClick(shortcut) }
                    )
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }

            ActionSheetRow(
                label = stringResource(
                    if (isPinnedToHome) R.string.action_unpin_from_home else R.string.action_pin_to_home
                ),
                icon = if (isPinnedToHome) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                testTag = "action_toggle_home_pin",
                onClick = onToggleHomePin
            )

            ActionSheetRow(
                label = stringResource(
                    if (isInDock) R.string.action_remove_from_dock else R.string.action_add_to_dock
                ),
                icon = Icons.Outlined.Dock,
                testTag = "action_toggle_dock_pin",
                onClick = onToggleDockPin
            )

            if (onToggleDrawerFavorite != null) {
                ActionSheetRow(
                    label = stringResource(
                        if (isDrawerFavorite) {
                            R.string.action_remove_drawer_favorite
                        } else {
                            R.string.action_add_drawer_favorite
                        }
                    ),
                    icon = if (isDrawerFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                    accent = isDrawerFavorite,
                    testTag = "action_toggle_drawer_favorite",
                    onClick = onToggleDrawerFavorite
                )
            }

            if (canMoveEarlier && onMoveEarlier != null) {
                ActionSheetRow(
                    label = stringResource(R.string.action_move_earlier),
                    icon = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                    testTag = "action_move_earlier",
                    onClick = onMoveEarlier
                )
            }

            if (canMoveLater && onMoveLater != null) {
                ActionSheetRow(
                    label = stringResource(R.string.action_move_later),
                    icon = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    testTag = "action_move_later",
                    onClick = onMoveLater
                )
            }

            if (onCreateFolderWithApp != null && !isInDock) {
                ActionSheetRow(
                    label = stringResource(R.string.action_create_folder_with_app),
                    icon = Icons.Outlined.CreateNewFolder,
                    testTag = "action_create_folder_with_app",
                    onClick = onCreateFolderWithApp
                )
            }

            if (onAddToFolder != null && availableFolders.isNotEmpty() && !isInDock) {
                availableFolders.take(4).forEach { folder ->
                    if (app.componentKey !in folder.appComponentKeys) {
                        ActionSheetRow(
                            label = stringResource(R.string.action_add_to_folder, folder.name),
                            icon = Icons.Outlined.FolderOpen,
                            testTag = "action_add_to_folder_${folder.id}",
                            onClick = { onAddToFolder(folder.id) }
                        )
                    }
                }
            }

            if (onMoveToPage != null && availablePages.size > 1 && isPinnedToHome) {
                availablePages
                    .filter { it.id != currentPageId }
                    .take(4)
                    .forEach { targetPage ->
                        ActionSheetRow(
                            label = stringResource(R.string.action_move_to_page, targetPage.title),
                            icon = Icons.AutoMirrored.Outlined.DriveFileMove,
                            testTag = "action_move_to_page_${targetPage.id}",
                            onClick = { onMoveToPage(targetPage.id) }
                        )
                    }
            }

            ActionSheetRow(
                label = stringResource(R.string.action_hide_app),
                icon = Icons.Outlined.VisibilityOff,
                testTag = "action_hide_app",
                onClick = onHideApp
            )

            ActionSheetRow(
                label = stringResource(R.string.action_open_app_info),
                icon = Icons.Outlined.Info,
                testTag = "action_app_info",
                onClick = onAppInfo
            )

            if (!app.isSystemApp) {
                ActionSheetRow(
                    label = stringResource(R.string.action_uninstall_app),
                    icon = Icons.Outlined.DeleteOutline,
                    destructive = true,
                    testTag = "action_uninstall_app",
                    onClick = onUninstall
                )
            }
        }
    }
}

@Composable
fun ActionSheetRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    destructive: Boolean = false,
    testTag: String = "action_row"
) {
    val contentColor = if (destructive) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val iconTint = when {
        destructive || accent -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .testTag(testTag),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = if (destructive) {
                MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f)
            } else {
                MaterialTheme.colorScheme.outline
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun DotToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    testTag: String = "toggle_row"
) {
    val contentAlpha = if (enabled) 1f else 0.56f
    Surface(
        onClick = { if (enabled) onCheckedChange(!checked) },
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .semantics(mergeDescendants = true) {
                role = Role.Switch
                toggleableState = ToggleableState(checked)
            }
            .testTag(testTag),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha)
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha)
                    )
                }
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onSecondary,
                    checkedTrackColor = MaterialTheme.colorScheme.secondary,
                    checkedBorderColor = MaterialTheme.colorScheme.secondary,
                    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    uncheckedBorderColor = MaterialTheme.colorScheme.outline,
                    disabledUncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    disabledUncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainer,
                    disabledUncheckedBorderColor = MaterialTheme.colorScheme.outlineVariant
                )
            )
        }
    }
}

@Composable
fun <T> DotSegmentedSelector(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    testTagPrefix: String = "segment",
    leadingIndicator: (@Composable (T, Boolean) -> Unit)? = null
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                options.forEach { (value, label) ->
                    val isSelected = value == selected
                    Surface(
                        onClick = { onSelect(value) },
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .semantics { this.selected = isSelected }
                            .testTag("${testTagPrefix}_${value.toString().lowercase()}"),
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (leadingIndicator != null) {
                                leadingIndicator(value, isSelected)
                                Spacer(modifier = Modifier.width(6.dp))
                            } else if (isSelected) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.secondary)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DotIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    testTag: String? = null
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
    }
}
