package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.workspace.HomePageModel
import com.example.data.workspace.WorkspaceItemModel
import com.example.data.workspace.WorkspaceSnapshot
import com.example.model.AppInfo
import com.example.model.BatteryState
import com.example.model.ClockState
import com.example.model.HomeGestureAction
import com.example.model.LauncherPreferences
import com.example.model.LauncherUiState
import com.example.ui.components.ActionSheetRow
import com.example.ui.components.DotIconButton
import com.example.ui.components.DotPatternDivider
import com.example.ui.components.DotSegmentedSelector
import com.example.ui.components.DotToggleRow
import com.example.ui.components.LauncherAppTile
import com.example.ui.components.LocalHomeGestureCoordinator
import com.example.ui.components.MultiPageHomeWorkspace
import com.example.ui.components.ProvideHomeGestureCoordinator
import com.example.ui.components.launcherHomeGestures
import com.example.ui.components.markHomeInteractiveChild
import com.example.ui.components.toBadgeDp
import com.example.widgets.WidgetHostBridge
import kotlin.math.roundToInt

@Composable
fun HomeScreen(
    uiState: LauncherUiState,
    homeApps: List<AppInfo>,
    dockApps: List<AppInfo>,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    onAppTap: (AppInfo) -> Unit,
    onAppLongPress: (AppInfo) -> Unit,
    onClockTap: () -> Unit,
    onSwipeUp: () -> Unit,
    onSwipeDown: () -> Unit,
    onOpenDrawer: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCustomize: () -> Unit,
    onDismissCustomize: () -> Unit,
    onSetEditMode: (Boolean) -> Unit,
    onReorderHomeApps: (Int, Int) -> Unit,
    onRemoveFromHome: (AppInfo) -> Unit,
    onRequestDefaultLauncher: () -> Unit,
    onDismissDefaultBanner: () -> Unit,
    onSetHomeColumns: (Int) -> Unit,
    onSetShowClock: (Boolean) -> Unit,
    onSetShowDate: (Boolean) -> Unit,
    onSetShowWallpaper: (Boolean) -> Unit,
    onSetMonochromeIcons: (Boolean) -> Unit,
    onOpenWallpaperPicker: () -> Unit,
    modifier: Modifier = Modifier,
    workspace: WorkspaceSnapshot = WorkspaceSnapshot(),
    notificationDotCounts: Map<String, Int> = emptyMap(),
    widgetHostBridge: WidgetHostBridge? = null,
    onActivePageChanged: (Long) -> Unit = {},
    onOpenPageManager: () -> Unit = {},
    onOpenWidgetPicker: () -> Unit = {},
    onCreateEmptyFolder: (Long) -> Unit = {},
    onFolderTap: (Long) -> Unit = {},
    onReorderWorkspacePageItems: (Long, Int, Int) -> Unit = { _, from, to -> onReorderHomeApps(from, to) },
    onMoveWorkspaceItemByDelta: (Long, Long, Int) -> Unit = { _, _, _ -> },
    onMergeIntoFolder: (Long, Long, Long) -> Unit = { _, _, _ -> },
    onRemoveWorkspaceItem: (Long) -> Unit = {},
    onResizeWidget: (Long, Int, Int) -> Unit = { _, _, _ -> },
    onRebindWidget: (WorkspaceItemModel.WidgetItem) -> Unit = {},
    onDoubleTapHome: (() -> Unit)? = null,
    onSetDockSlotCount: (Int) -> Unit = {},
    onMoveDockAppByDelta: (String, Int) -> Unit = { _, _ -> },
    onRemoveFromDock: (AppInfo) -> Unit = {},
    onOpenDockOverflow: () -> Unit = {},
    suppressedHomeComponentKeys: Set<String> = emptySet(),
    showDockReconciliationBanner: Boolean = false,
    onRetryDockReconciliation: () -> Unit = {}
) {
    val prefs = uiState.preferences
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 64.dp.toPx() }
    val gridState = rememberLazyGridState()
    val iconSizeDp = prefs.iconSize.toBadgeDp()
    val allAppsByComponent = remember(uiState.allApps) {
        uiState.allApps.associateBy { it.componentKey }
    }
    val useMultiPageWorkspace = workspace.isLoaded && workspace.pages.isNotEmpty()
    val filteredLegacyHomeApps = remember(homeApps, suppressedHomeComponentKeys) {
        if (suppressedHomeComponentKeys.isEmpty()) {
            homeApps
        } else {
            homeApps.filterNot { it.componentKey in suppressedHomeComponentKeys }
        }
    }
    val dockOverflowCount = (dockApps.size - prefs.dockSlotCount).coerceAtLeast(0)

    val rootBackground = if (prefs.showSystemWallpaper) {
        MaterialTheme.colorScheme.background.copy(alpha = 0.28f)
    } else {
        MaterialTheme.colorScheme.background
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(rootBackground)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("home_screen")
    ) {
        val isWideLayout = maxWidth > 620.dp && maxWidth > maxHeight
        val isCompactClockSpace = maxWidth < 360.dp || maxHeight < 600.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = if (isWideLayout) 960.dp else 600.dp)
                .align(Alignment.Center)
                .padding(horizontal = 20.dp, vertical = 10.dp)
        ) {
            // Top Telemetry & Action Strip
            HomeTopBar(
                clock = uiState.clock,
                battery = uiState.battery,
                showDate = prefs.showDate,
                isEditMode = uiState.isHomeEditMode,
                onExitEditMode = { onSetEditMode(false) },
                onCustomizeClick = onOpenCustomize,
                onSettingsClick = onOpenSettings
            )

            // Unobtrusive Default Launcher Pill
            if (!uiState.isDefaultLauncher && !uiState.defaultBannerDismissed && !uiState.isHomeEditMode) {
                Spacer(modifier = Modifier.height(6.dp))
                DefaultLauncherPill(
                    onSetDefault = onRequestDefaultLauncher,
                    onDismiss = onDismissDefaultBanner
                )
            }

            // Edit Mode Status Strip
            if (uiState.isHomeEditMode) {
                Spacer(modifier = Modifier.height(8.dp))
                EditModeBanner(onDone = { onSetEditMode(false) })
            }

            // Non-blocking Dock Transfer Reconciliation Retry Banner
            if (showDockReconciliationBanner) {
                Spacer(modifier = Modifier.height(8.dp))
                DockReconciliationBanner(onRetry = onRetryDockReconciliation)
            }

            // Isolated Home Gesture Surface: wraps ONLY the central Home workspace area,
            // keeping TopBar, banners, and FavoritesDock physically outside gesture capture
            // and disabling Home gestures completely while Edit Mode is active.
            ProvideHomeGestureCoordinator { gestureCoordinator ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .launcherHomeGestures(
                            swipeThresholdPx = swipeThresholdPx,
                            onSwipeUp = onSwipeUp,
                            onSwipeDown = onSwipeDown,
                            onLongPressHome = onOpenCustomize,
                            onDoubleTapHome = if (prefs.doubleTapAction != HomeGestureAction.NONE) {
                                onDoubleTapHome
                            } else {
                                null
                            },
                            enabled = !uiState.isHomeEditMode,
                            coordinator = gestureCoordinator
                        )
                        .testTag("home_gesture_surface")
                ) {
                    if (isWideLayout) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(28.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (prefs.showClock) {
                                Box(
                                    modifier = Modifier
                                        .weight(0.42f)
                                        .fillMaxHeight(),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    DotClockWidget(
                                        clock = uiState.clock,
                                        use24Hour = prefs.use24HourClock,
                                        compact = isCompactClockSpace,
                                        onClick = onClockTap
                                    )
                                }
                            }

                            if (useMultiPageWorkspace) {
                                MultiPageHomeWorkspace(
                                    pages = workspace.pages,
                                    activePageId = prefs.activeHomePageId,
                                    allAppsByComponent = allAppsByComponent,
                                    columns = prefs.homeColumns,
                                    iconSizeDp = iconSizeDp,
                                    showLabels = prefs.showIconLabels,
                                    monochromeIcons = prefs.monochromeIcons,
                                    iconPackKey = prefs.selectedIconPackPackage,
                                    notificationDotCounts = notificationDotCounts,
                                    isEditMode = uiState.isHomeEditMode,
                                    widgetHostBridge = widgetHostBridge,
                                    getCachedIcon = getCachedIcon,
                                    loadIcon = loadIcon,
                                    onActivePageChanged = onActivePageChanged,
                                    onOpenPageManager = onOpenPageManager,
                                    onAppTap = onAppTap,
                                    onAppLongPress = onAppLongPress,
                                    onFolderTap = onFolderTap,
                                    onReorderPageItems = onReorderWorkspacePageItems,
                                    onMoveItemByDelta = onMoveWorkspaceItemByDelta,
                                    onMergeIntoFolder = onMergeIntoFolder,
                                    onRemoveWorkspaceItem = onRemoveWorkspaceItem,
                                    onResizeWidget = onResizeWidget,
                                    onRebindWidget = onRebindWidget,
                                    onAddAppClick = onOpenDrawer,
                                    onCreateEmptyFolder = onCreateEmptyFolder,
                                    onAddWidgetClick = onOpenWidgetPicker,
                                    suppressedComponentKeys = suppressedHomeComponentKeys,
                                    modifier = Modifier
                                        .weight(if (prefs.showClock) 0.58f else 1f)
                                        .fillMaxHeight()
                                )
                            } else {
                                HomePinnedGrid(
                                    homeApps = filteredLegacyHomeApps,
                                    columns = prefs.homeColumns,
                                    iconSizeDp = iconSizeDp,
                                    showLabels = prefs.showIconLabels,
                                    monochromeIcons = prefs.monochromeIcons,
                                    iconPackKey = prefs.selectedIconPackPackage,
                                    notificationDotCounts = notificationDotCounts,
                                    isEditMode = uiState.isHomeEditMode,
                                    gridState = gridState,
                                    getCachedIcon = getCachedIcon,
                                    loadIcon = loadIcon,
                                    onAppTap = onAppTap,
                                    onAppLongPress = onAppLongPress,
                                    onReorder = onReorderHomeApps,
                                    onRemoveFromHome = onRemoveFromHome,
                                    onAddAppClick = onOpenDrawer,
                                    modifier = Modifier
                                        .weight(if (prefs.showClock) 0.58f else 1f)
                                        .fillMaxHeight()
                                )
                            }
                        }
                    } else {
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (prefs.showClock) {
                                Spacer(modifier = Modifier.height(18.dp))
                                DotClockWidget(
                                    clock = uiState.clock,
                                    use24Hour = prefs.use24HourClock,
                                    compact = isCompactClockSpace,
                                    onClick = onClockTap
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                DotPatternDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            if (useMultiPageWorkspace) {
                                MultiPageHomeWorkspace(
                                    pages = workspace.pages,
                                    activePageId = prefs.activeHomePageId,
                                    allAppsByComponent = allAppsByComponent,
                                    columns = prefs.homeColumns,
                                    iconSizeDp = iconSizeDp,
                                    showLabels = prefs.showIconLabels,
                                    monochromeIcons = prefs.monochromeIcons,
                                    iconPackKey = prefs.selectedIconPackPackage,
                                    notificationDotCounts = notificationDotCounts,
                                    isEditMode = uiState.isHomeEditMode,
                                    widgetHostBridge = widgetHostBridge,
                                    getCachedIcon = getCachedIcon,
                                    loadIcon = loadIcon,
                                    onActivePageChanged = onActivePageChanged,
                                    onOpenPageManager = onOpenPageManager,
                                    onAppTap = onAppTap,
                                    onAppLongPress = onAppLongPress,
                                    onFolderTap = onFolderTap,
                                    onReorderPageItems = onReorderWorkspacePageItems,
                                    onMoveItemByDelta = onMoveWorkspaceItemByDelta,
                                    onMergeIntoFolder = onMergeIntoFolder,
                                    onRemoveWorkspaceItem = onRemoveWorkspaceItem,
                                    onResizeWidget = onResizeWidget,
                                    onRebindWidget = onRebindWidget,
                                    onAddAppClick = onOpenDrawer,
                                    onCreateEmptyFolder = onCreateEmptyFolder,
                                    onAddWidgetClick = onOpenWidgetPicker,
                                    suppressedComponentKeys = suppressedHomeComponentKeys,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                )
                            } else {
                                HomePinnedGrid(
                                    homeApps = filteredLegacyHomeApps,
                                    columns = prefs.homeColumns,
                                    iconSizeDp = iconSizeDp,
                                    showLabels = prefs.showIconLabels,
                                    monochromeIcons = prefs.monochromeIcons,
                                    iconPackKey = prefs.selectedIconPackPackage,
                                    notificationDotCounts = notificationDotCounts,
                                    isEditMode = uiState.isHomeEditMode,
                                    gridState = gridState,
                                    getCachedIcon = getCachedIcon,
                                    loadIcon = loadIcon,
                                    onAppTap = onAppTap,
                                    onAppLongPress = onAppLongPress,
                                    onReorder = onReorderHomeApps,
                                    onRemoveFromHome = onRemoveFromHome,
                                    onAddAppClick = onOpenDrawer,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Favorites Dock + Accessible Overflow Trigger + 3x3 Dot-Matrix App Drawer Trigger
            FavoritesDock(
                allDockApps = dockApps,
                maxDockSlots = prefs.dockSlotCount,
                isEditMode = uiState.isHomeEditMode,
                monochromeIcons = prefs.monochromeIcons,
                iconPackKey = prefs.selectedIconPackPackage,
                notificationDotCounts = notificationDotCounts,
                getCachedIcon = getCachedIcon,
                loadIcon = loadIcon,
                onAppTap = onAppTap,
                onAppLongPress = onAppLongPress,
                onMoveDockAppByDelta = onMoveDockAppByDelta,
                onRemoveFromDock = onRemoveFromDock,
                onOpenDockOverflow = onOpenDockOverflow,
                onOpenDrawer = onOpenDrawer
            )
        }
    }

    if (uiState.showHomeCustomizeSheet) {
        HomeCustomizeSheet(
            prefs = prefs,
            dockOverflowCount = dockOverflowCount,
            onDismiss = onDismissCustomize,
            onRearrangeClick = { onSetEditMode(true) },
            onManagePagesClick = onOpenPageManager,
            onAddWidgetClick = onOpenWidgetPicker,
            onCreateFolderClick = {
                val pageId = workspace.pages.firstOrNull { it.id == prefs.activeHomePageId }?.id
                    ?: workspace.pages.firstOrNull()?.id
                    ?: -1L
                onDismissCustomize()
                if (pageId > 0L) onCreateEmptyFolder(pageId)
            },
            onSelectColumns = onSetHomeColumns,
            onSelectDockSlots = onSetDockSlotCount,
            onManageDockOverflowClick = onOpenDockOverflow,
            onToggleClock = onSetShowClock,
            onToggleDate = onSetShowDate,
            onToggleWallpaper = onSetShowWallpaper,
            onChangeWallpaper = onOpenWallpaperPicker,
            onToggleMonochrome = onSetMonochromeIcons,
            onOpenAllSettings = onOpenSettings
        )
    }
}

@Composable
private fun HomeTopBar(
    clock: ClockState,
    battery: BatteryState,
    showDate: Boolean,
    isEditMode: Boolean,
    onExitEditMode: () -> Unit,
    onCustomizeClick: () -> Unit,
    onSettingsClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (showDate) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = clock.dateLine,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("home_date_label")
                )
                if (battery.percentage in 0..100) {
                    BatteryStatusPill(battery = battery)
                }
            }
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (isEditMode) {
                Surface(
                    onClick = onExitEditMode,
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("home_edit_done_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Done,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = stringResource(R.string.home_edit_done),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondary
                        )
                    }
                }
            } else {
                DotIconButton(
                    icon = Icons.Outlined.Tune,
                    contentDescription = stringResource(R.string.home_customize_cd),
                    onClick = onCustomizeClick,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    testTag = "home_customize_button"
                )
                DotIconButton(
                    icon = Icons.Outlined.Settings,
                    contentDescription = stringResource(R.string.home_open_settings_cd),
                    onClick = onSettingsClick,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    testTag = "home_settings_button"
                )
            }
        }
    }
}

@Composable
private fun BatteryStatusPill(battery: BatteryState) {
    val accentColor = when {
        battery.isCharging || battery.percentage <= 15 -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val cd = if (battery.isCharging) {
        stringResource(R.string.home_battery_charging_cd, battery.percentage)
    } else {
        stringResource(R.string.home_battery_cd, battery.percentage)
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.85f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp)
            .semantics { contentDescription = cd },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(accentColor)
        )
        val suffix = when {
            battery.isFull -> " ${stringResource(R.string.home_battery_full_suffix)}"
            battery.isCharging -> " ${stringResource(R.string.home_battery_charging_suffix)}"
            else -> ""
        }
        Text(
            text = "${battery.percentage}%$suffix",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun DefaultLauncherPill(
    onSetDefault: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        onClick = onSetDefault,
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.testTag("set_default_launcher_banner")
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondary)
            )
            Icon(
                imageVector = Icons.Outlined.Home,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = stringResource(R.string.home_set_default_banner),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("dismiss_default_launcher_banner")
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.home_dismiss_banner_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun EditModeBanner(onDone: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_edit_mode_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.home_edit_mode_banner),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onDone)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .semantics { role = Role.Button }
                    .testTag("edit_mode_banner_done"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.home_edit_done),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

@Composable
private fun DockReconciliationBanner(onRetry: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("dock_reconciliation_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.dock_reconciliation_banner),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
                onClick = onRetry,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("dock_reconciliation_retry_button")
            ) {
                Text(
                    text = stringResource(R.string.dock_reconciliation_retry),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

@Composable
private fun DotClockWidget(
    clock: ClockState,
    use24Hour: Boolean,
    compact: Boolean,
    onClick: () -> Unit
) {
    val hourText = if (use24Hour) clock.hour24 else clock.hour12
    val timeDescription = stringResource(
        R.string.home_clock_cd,
        if (use24Hour) "${clock.hour24}:${clock.minute}" else "${clock.hour12}:${clock.minute} ${clock.amPm}"
    )
    val clockTextStyle = if (compact) {
        MaterialTheme.typography.displayMedium
    } else {
        MaterialTheme.typography.displayLarge
    }

    // Digital time digits (HH:MM) always read left-to-right even in RTL locales
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier
                .markHomeInteractiveChild(blockSwipes = false)
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onClick)
                .padding(vertical = 4.dp, horizontal = 4.dp)
                .testTag("home_clock_widget")
                .semantics { contentDescription = timeDescription },
            verticalAlignment = Alignment.Bottom
        ) {
            Text(
                text = hourText,
                style = clockTextStyle,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = ":",
                style = clockTextStyle,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 3.dp)
            )
            Text(
                text = clock.minute,
                style = clockTextStyle,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                softWrap = false
            )
            if (!use24Hour) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = clock.amPm,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(bottom = if (compact) 10.dp else 13.dp)
                )
            }
        }
    }
}

@Composable
private fun HomePinnedGrid(
    homeApps: List<AppInfo>,
    columns: Int,
    iconSizeDp: Dp,
    showLabels: Boolean,
    monochromeIcons: Boolean,
    iconPackKey: String?,
    notificationDotCounts: Map<String, Int>,
    isEditMode: Boolean,
    gridState: LazyGridState,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    onAppTap: (AppInfo) -> Unit,
    onAppLongPress: (AppInfo) -> Unit,
    onReorder: (Int, Int) -> Unit,
    onRemoveFromHome: (AppInfo) -> Unit,
    onAddAppClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val gestureCoordinator = LocalHomeGestureCoordinator.current
    val nestedScrollMod = gestureCoordinator?.nestedScrollConnection?.let {
        Modifier.nestedScroll(it)
    } ?: Modifier
    val canScrollVertically by remember(gridState) {
        derivedStateOf { gridState.canScrollForward || gridState.canScrollBackward }
    }
    var draggedIndex by remember { mutableIntStateOf(-1) }
    var dragAccumulator by remember { mutableStateOf(Offset.Zero) }
    var selectedForSwapIndex by remember { mutableIntStateOf(-1) }

    if (homeApps.isEmpty() && !isEditMode) {
        Box(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.widthIn(max = 320.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 22.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.secondary)
                    )
                    Text(
                        text = stringResource(R.string.home_empty_grid_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.home_empty_grid_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    OutlinedButton(
                        onClick = onAddAppClick,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.testTag("home_empty_browse_button")
                    ) {
                        Text(
                            text = stringResource(R.string.home_open_drawer_action),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
        return
    }

    val dragModifier = if (isEditMode && homeApps.size > 1) {
        Modifier.pointerInput(homeApps, columns) {
            detectDragGesturesAfterLongPress(
                onDragStart = { offset ->
                    val hit = gridState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                        val left = item.offset.x.toFloat()
                        val top = item.offset.y.toFloat()
                        offset.x in left..(left + item.size.width) &&
                            offset.y in top..(top + item.size.height)
                    }
                    if (hit != null && hit.index in homeApps.indices) {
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
                    if (current !in homeApps.indices) return@detectDragGesturesAfterLongPress
                    dragAccumulator += dragAmount
                    val itemInfo = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == current }
                        ?: return@detectDragGesturesAfterLongPress
                    val cellW = itemInfo.size.width.coerceAtLeast(1).toFloat()
                    val cellH = itemInfo.size.height.coerceAtLeast(1).toFloat()
                    val colShift = (dragAccumulator.x / (cellW * 0.75f)).roundToInt()
                    val rowShift = (dragAccumulator.y / (cellH * 0.75f)).roundToInt()
                    if (colShift != 0 || rowShift != 0) {
                        val target = (current + colShift + rowShift * columns)
                            .coerceIn(0, homeApps.lastIndex)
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

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = gridState,
        userScrollEnabled = canScrollVertically,
        modifier = modifier
            .then(nestedScrollMod)
            .then(dragModifier)
            .testTag("home_app_grid"),
        contentPadding = PaddingValues(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(
            items = homeApps,
            key = { _, app -> app.componentKey }
        ) { index, app ->
            val isSelected = isEditMode && (draggedIndex == index || selectedForSwapIndex == index)
            LauncherAppTile(
                app = app,
                getCachedIcon = getCachedIcon,
                loadIcon = loadIcon,
                monochromeIcons = monochromeIcons,
                iconSize = iconSizeDp,
                showLabel = showLabels,
                isEditMode = isEditMode,
                isDragging = isSelected,
                onRemoveClick = { onRemoveFromHome(app) },
                onTap = {
                    if (isEditMode) {
                        if (selectedForSwapIndex == -1) {
                            selectedForSwapIndex = index
                        } else if (selectedForSwapIndex == index) {
                            selectedForSwapIndex = -1
                        } else {
                            onReorder(selectedForSwapIndex, index)
                            selectedForSwapIndex = -1
                        }
                    } else {
                        onAppTap(app)
                    }
                },
                onLongPress = { onAppLongPress(app) },
                testTagPrefix = "home_app",
                iconPackKey = iconPackKey,
                hasNotificationDot = (notificationDotCounts[app.packageName] ?: 0) > 0
            )
        }

        if (isEditMode && homeApps.size < LauncherUiState.MAX_HOME_PINNED_APPS) {
            item(key = "home_add_slot") {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                        .clickable(onClick = onAddAppClick)
                        .minimumInteractiveComponentSize()
                        .padding(vertical = 10.dp)
                        .testTag("home_add_app_tile"),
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
                                imageVector = Icons.Filled.Add,
                                contentDescription = stringResource(R.string.home_add_app_cd),
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        if (showLabels) {
                            Text(
                                text = stringResource(R.string.home_apps_drawer_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FavoritesDock(
    allDockApps: List<AppInfo>,
    maxDockSlots: Int,
    isEditMode: Boolean,
    monochromeIcons: Boolean,
    iconPackKey: String?,
    notificationDotCounts: Map<String, Int>,
    getCachedIcon: (String) -> ImageBitmap?,
    loadIcon: suspend (AppInfo) -> ImageBitmap?,
    onAppTap: (AppInfo) -> Unit,
    onAppLongPress: (AppInfo) -> Unit,
    onMoveDockAppByDelta: (String, Int) -> Unit,
    onRemoveFromDock: (AppInfo) -> Unit,
    onOpenDockOverflow: () -> Unit,
    onOpenDrawer: () -> Unit
) {
    val visibleDockApps = remember(allDockApps, maxDockSlots) {
        allDockApps.take(maxDockSlots)
    }
    val overflowCount = (allDockApps.size - maxDockSlots).coerceAtLeast(0)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (overflowCount > 0) {
            val overflowCd = stringResource(R.string.dock_overflow_button_cd, overflowCount)
            Surface(
                onClick = onOpenDockOverflow,
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .semantics { contentDescription = overflowCd }
                    .testTag("dock_overflow_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.secondary)
                    )
                    Text(
                        text = stringResource(R.string.dock_overflow_button_label, overflowCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        } else {
            Text(
                text = stringResource(R.string.home_swipe_up_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.90f),
            border = BorderStroke(
                width = if (isEditMode) 1.5.dp else 1.dp,
                color = if (isEditMode) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("favorites_dock")
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    // Responsive dock icon sizing for 3..6 configured slots + drawer trigger
                    val totalVisualSlots = (visibleDockApps.size.coerceAtLeast(1) + 1)
                        .coerceAtMost(maxDockSlots + 1)
                    val perSlotDp = (maxWidth - 16.dp) / totalVisualSlots
                    val dockIconSize = (perSlotDp - 12.dp).coerceIn(36.dp, 48.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        visibleDockApps.forEach { app ->
                            LauncherAppTile(
                                app = app,
                                getCachedIcon = getCachedIcon,
                                loadIcon = loadIcon,
                                monochromeIcons = monochromeIcons,
                                iconSize = dockIconSize,
                                showLabel = false,
                                isEditMode = isEditMode,
                                onRemoveClick = if (isEditMode) {
                                    { onRemoveFromDock(app) }
                                } else {
                                    null
                                },
                                onTap = {
                                    if (isEditMode) {
                                        onAppLongPress(app)
                                    } else {
                                        onAppTap(app)
                                    }
                                },
                                onLongPress = { onAppLongPress(app) },
                                testTagPrefix = "dock_app",
                                iconPackKey = iconPackKey,
                                hasNotificationDot = (notificationDotCounts[app.packageName] ?: 0) > 0
                            )
                        }

                        DotDrawerTriggerButton(onClick = onOpenDrawer)
                    }
                }

                // Edit-mode Dock reorder & remove controls for ALL pinned apps (visible + overflow)
                if (isEditMode && allDockApps.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp)
                            .padding(bottom = 8.dp)
                            .testTag("dock_edit_controls"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        allDockApps.forEachIndexed { index, app ->
                            val isOverflowItem = index >= maxDockSlots
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainer)
                                    .padding(horizontal = 10.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (isOverflowItem) {
                                        Text(
                                            text = stringResource(R.string.dock_overflow_badge),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.secondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (index > 0) {
                                    IconButton(
                                        onClick = { onMoveDockAppByDelta(app.componentKey, -1) },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("dock_move_earlier_${app.packageName}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                            contentDescription = stringResource(R.string.dock_move_earlier_cd, app.label),
                                            tint = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                if (index < allDockApps.lastIndex) {
                                    IconButton(
                                        onClick = { onMoveDockAppByDelta(app.componentKey, 1) },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("dock_move_later_${app.packageName}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                            contentDescription = stringResource(R.string.dock_move_later_cd, app.label),
                                            tint = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { onRemoveFromDock(app) },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("dock_remove_${app.packageName}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.dock_remove_cd, app.label),
                                        tint = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DotDrawerTriggerButton(onClick: () -> Unit) {
    val cd = stringResource(R.string.home_open_drawer_cd)
    val dotColor = MaterialTheme.colorScheme.onPrimary
    val accentDotColor = MaterialTheme.colorScheme.secondary

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(MaterialTheme.colorScheme.primary)
            .clickable(onClick = onClick)
            .testTag("open_drawer_button")
            .semantics { contentDescription = cd },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(22.dp)) {
            val step = size.width / 3f
            val r = 2.dp.toPx()
            for (row in 0 until 3) {
                for (col in 0 until 3) {
                    val isCenter = row == 1 && col == 1
                    drawCircle(
                        color = if (isCenter) accentDotColor else dotColor,
                        radius = r,
                        center = Offset(
                            x = step * col + step / 2f,
                            y = step * row + step / 2f
                        )
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun HomeCustomizeSheet(
    prefs: LauncherPreferences,
    dockOverflowCount: Int,
    onDismiss: () -> Unit,
    onRearrangeClick: () -> Unit,
    onManagePagesClick: () -> Unit,
    onAddWidgetClick: () -> Unit,
    onCreateFolderClick: () -> Unit,
    onSelectColumns: (Int) -> Unit,
    onSelectDockSlots: (Int) -> Unit,
    onManageDockOverflowClick: () -> Unit,
    onToggleClock: (Boolean) -> Unit,
    onToggleDate: (Boolean) -> Unit,
    onToggleWallpaper: (Boolean) -> Unit,
    onChangeWallpaper: () -> Unit,
    onToggleMonochrome: (Boolean) -> Unit,
    onOpenAllSettings: () -> Unit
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
                .semantics { testTagsAsResourceId = true }
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.customize_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                DotIconButton(
                    icon = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.customize_close_cd),
                    onClick = onDismiss
                )
            }

            ActionSheetRow(
                label = stringResource(R.string.customize_rearrange),
                icon = Icons.Outlined.Tune,
                accent = true,
                testTag = "customize_rearrange_button",
                onClick = onRearrangeClick
            )

            ActionSheetRow(
                label = stringResource(R.string.customize_manage_pages),
                icon = Icons.Outlined.Layers,
                testTag = "customize_manage_pages_button",
                onClick = onManagePagesClick
            )

            ActionSheetRow(
                label = stringResource(R.string.customize_add_widget),
                icon = Icons.Outlined.Widgets,
                testTag = "customize_add_widget_button",
                onClick = onAddWidgetClick
            )

            ActionSheetRow(
                label = stringResource(R.string.customize_create_folder),
                icon = Icons.Outlined.CreateNewFolder,
                testTag = "customize_create_folder_button",
                onClick = onCreateFolderClick
            )

            DotSegmentedSelector(
                title = stringResource(R.string.settings_home_columns_title),
                options = LauncherUiState.SUPPORTED_COLUMNS.map {
                    it to stringResource(R.string.customize_columns_format, it)
                },
                selected = prefs.homeColumns,
                onSelect = onSelectColumns,
                testTagPrefix = "customize_home_cols"
            )

            DotSegmentedSelector(
                title = stringResource(R.string.settings_dock_slots_title),
                options = LauncherUiState.SUPPORTED_DOCK_SLOTS.map {
                    it to stringResource(R.string.customize_dock_slots_format, it)
                },
                selected = prefs.dockSlotCount,
                onSelect = onSelectDockSlots,
                testTagPrefix = "customize_dock_slots"
            )

            if (dockOverflowCount > 0) {
                ActionSheetRow(
                    label = stringResource(R.string.dock_overflow_settings_manage, dockOverflowCount),
                    icon = Icons.Outlined.Layers,
                    accent = true,
                    testTag = "customize_manage_dock_overflow_button",
                    onClick = onManageDockOverflowClick
                )
            }

            DotToggleRow(
                title = stringResource(R.string.settings_clock_visible_title),
                subtitle = null,
                checked = prefs.showClock,
                onCheckedChange = onToggleClock,
                testTag = "customize_toggle_clock"
            )

            DotToggleRow(
                title = stringResource(R.string.settings_date_visible_title),
                subtitle = null,
                checked = prefs.showDate,
                onCheckedChange = onToggleDate,
                testTag = "customize_toggle_date"
            )

            DotToggleRow(
                title = stringResource(R.string.customize_wallpaper),
                subtitle = stringResource(R.string.settings_wallpaper_subtitle),
                checked = prefs.showSystemWallpaper,
                onCheckedChange = onToggleWallpaper,
                testTag = "customize_toggle_wallpaper"
            )

            ActionSheetRow(
                label = stringResource(R.string.customize_wallpaper_change),
                icon = Icons.Filled.Wallpaper,
                testTag = "customize_change_wallpaper_button",
                onClick = onChangeWallpaper
            )

            DotToggleRow(
                title = stringResource(R.string.settings_mono_icons_title),
                subtitle = stringResource(R.string.settings_mono_icons_subtitle),
                checked = prefs.monochromeIcons,
                onCheckedChange = onToggleMonochrome,
                testTag = "customize_toggle_mono"
            )

            ActionSheetRow(
                label = stringResource(R.string.customize_open_settings),
                icon = Icons.Outlined.Settings,
                testTag = "customize_open_settings_button",
                onClick = onOpenAllSettings
            )
        }
    }
}
