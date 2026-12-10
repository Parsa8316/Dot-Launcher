package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.backup.StartupRecoveryState
import com.example.data.workspace.WorkspaceItemModel
import com.example.model.DrawerLayoutMode
import com.example.model.HomeGestureSlot
import com.example.model.LauncherScreen
import com.example.model.LauncherUiState
import com.example.ui.components.AppActionSheet
import com.example.ui.components.DockOverflowDialog
import com.example.ui.components.FolderOverlayDialog
import com.example.ui.components.IconPackPickerDialog
import com.example.ui.components.PageManagerSheet
import com.example.ui.components.StartupRecoveryOverlay
import com.example.ui.components.resolveEffectiveAnimationMs
import com.example.ui.components.toBadgeDp
import com.example.ui.screens.AppDrawerScreen
import com.example.ui.screens.HiddenAppsScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.WidgetPickerScreen
import com.example.viewmodel.LauncherViewModel
import com.example.widgets.WidgetHostBridge
import com.example.widgets.WidgetProviderOption

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun LauncherRoot(
    viewModel: LauncherViewModel,
    onRequestDefaultLauncher: () -> Unit,
    widgetHostBridge: WidgetHostBridge? = null,
    onRequestAddWidget: (WidgetProviderOption) -> Unit = {},
    onRequestRebindWidget: (WorkspaceItemModel.WidgetItem) -> Unit = {},
    onRequestExportBackup: () -> Unit = {},
    onRequestImportBackup: () -> Unit = {},
    onOpenNotificationAccessSettings: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val startupRecoveryState by viewModel.startupRecoveryState.collectAsStateWithLifecycle()
    val workspace by viewModel.workspace.collectAsStateWithLifecycle()
    val notificationDotCounts by viewModel.notificationDotCounts.collectAsStateWithLifecycle()
    val openFolderId by viewModel.openFolderId.collectAsStateWithLifecycle()
    val folderActionError by viewModel.folderActionError.collectAsStateWithLifecycle()
    val showPageManager by viewModel.showPageManagerSheet.collectAsStateWithLifecycle()
    val showIconPackDialog by viewModel.showIconPackDialog.collectAsStateWithLifecycle()
    val showDockOverflowDialog by viewModel.showDockOverflowDialog.collectAsStateWithLifecycle()
    val pendingDockCleanupComponents by viewModel.pendingDockCleanupComponents.collectAsStateWithLifecycle()
    val dockReconciliationError by viewModel.dockReconciliationError.collectAsStateWithLifecycle()
    val installedIconPacks by viewModel.installedIconPacks.collectAsStateWithLifecycle()
    val context = LocalContext.current

    if (startupRecoveryState !is StartupRecoveryState.Ready) {
        StartupRecoveryOverlay(
            recoveryState = startupRecoveryState,
            onRetryRecovery = viewModel::retryStartupRecovery
        )
        return
    }
    val snackbarHostState = remember { SnackbarHostState() }
    var drawerAutoFocusOnce by remember { mutableStateOf(false) }

    // Pre-resolve strings used inside callbacks
    val homeFullMsg = stringResource(R.string.action_home_full, LauncherUiState.MAX_HOME_PINNED_APPS)
    val dockFullMsg = stringResource(R.string.action_dock_full, uiState.preferences.dockSlotCount)
    val drawerFavoritesFullMsg = stringResource(
        R.string.action_drawer_favorites_full,
        LauncherUiState.MAX_DRAWER_FAVORITES
    )
    val gestureAppMissingMsg = stringResource(R.string.error_gesture_app_missing)
    val alreadyPlacedMsg = stringResource(R.string.action_already_placed)
    val defaultFolderName = stringResource(R.string.folder_default_name)
    val folderDeleteInsufficientSpaceMsg = stringResource(R.string.folder_delete_insufficient_space)
    val cannotDeleteLastPageMsg = stringResource(R.string.pages_cannot_delete_last)
    val pagesLimitMsg = stringResource(R.string.pages_limit_reached)
    val iconPackAppliedMsg = stringResource(R.string.settings_icon_pack_applied)
    val shortcutFailedMsg = stringResource(R.string.error_shortcut_failed)
    val appInfoFailedMsg = stringResource(R.string.error_app_info_failed)
    val uninstallFailedMsg = stringResource(R.string.error_uninstall_failed)
    val homeSettingsFailedMsg = stringResource(R.string.error_home_settings_failed)
    val wallpaperFailedMsg = stringResource(R.string.error_wallpaper_failed)
    val notifFallbackNotice = stringResource(R.string.notice_notification_fallback)
    val notifErrorMsg = stringResource(R.string.error_notifications_failed)
    val dockTransferFailedMsg = stringResource(R.string.dock_transfer_failed_notice)
    val resetDoneMsg = stringResource(R.string.settings_reset_done)

    val homeApps = remember(uiState.allApps, uiState.preferences.homePinnedComponents) {
        LauncherViewModel.resolveOrderedApps(
            uiState.allApps,
            uiState.preferences.homePinnedComponents
        )
    }
    val dockApps = remember(uiState.allApps, uiState.preferences.dockComponents) {
        LauncherViewModel.resolveOrderedApps(
            uiState.allApps,
            uiState.preferences.dockComponents
        )
    }
    val drawerFavoriteApps = remember(
        uiState.allApps,
        uiState.preferences.favoriteDrawerComponents,
        uiState.preferences.hiddenPackages
    ) {
        LauncherViewModel.resolveOrderedApps(
            uiState.allApps,
            uiState.preferences.favoriteDrawerComponents
        ).filter { it.packageName !in uiState.preferences.hiddenPackages }
    }
    val filteredDrawerApps = remember(
        uiState.allApps,
        uiState.preferences.hiddenPackages,
        uiState.searchQuery,
        uiState.selectedSectionLetter
    ) {
        LauncherViewModel.filterDrawerApps(
            allApps = uiState.allApps,
            hiddenPackages = uiState.preferences.hiddenPackages,
            query = uiState.searchQuery,
            sectionLetter = uiState.selectedSectionLetter
        )
    }
    val appsByComponent = remember(uiState.allApps) {
        uiState.allApps.associateBy { it.componentKey }
    }

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = msg,
            duration = SnackbarDuration.Short
        )
        viewModel.consumeMessage()
    }

    // Consume Back on Home screen (standard behavior for a real Android Home launcher)
    BackHandler(enabled = uiState.currentScreen == LauncherScreen.HOME) {
        viewModel.handleBackNavigation()
    }

    val durationMs = remember(uiState.preferences.animationLevel) {
        resolveEffectiveAnimationMs(context, uiState.preferences.animationLevel, baseMs = 165)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true }
    ) {
        AnimatedContent(
            targetState = uiState.currentScreen,
            transitionSpec = {
                if (durationMs <= 0) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else if (targetState == LauncherScreen.DRAWER && initialState == LauncherScreen.HOME) {
                    (slideInVertically(tween(durationMs)) { it / 7 } + fadeIn(tween(durationMs))) togetherWith
                        fadeOut(tween(durationMs / 2))
                } else if (targetState == LauncherScreen.HOME && initialState == LauncherScreen.DRAWER) {
                    fadeIn(tween(durationMs)) togetherWith
                        (slideOutVertically(tween(durationMs)) { it / 7 } + fadeOut(tween(durationMs)))
                } else {
                    fadeIn(tween(durationMs)) togetherWith fadeOut(tween(durationMs))
                }
            },
            label = "launcher_screen_transition"
        ) { screen ->
            when (screen) {
                LauncherScreen.HOME -> {
                    HomeScreen(
                        uiState = uiState,
                        homeApps = homeApps,
                        dockApps = dockApps,
                        workspace = workspace,
                        notificationDotCounts = notificationDotCounts,
                        widgetHostBridge = widgetHostBridge,
                        getCachedIcon = viewModel::getCachedIcon,
                        loadIcon = viewModel::loadIcon,
                        onAppTap = { app ->
                            viewModel.launchApp(app) { label ->
                                context.getString(R.string.error_launch_failed, label)
                            }
                        },
                        onAppLongPress = viewModel::openAppContextMenu,
                        onClockTap = viewModel::openClockApp,
                        onSwipeUp = {
                            val openedSearch = viewModel.handleHomeGesture(
                                slot = HomeGestureSlot.SWIPE_UP,
                                fallbackNotice = notifFallbackNotice,
                                errorMessage = notifErrorMsg,
                                launchErrorTemplate = { label ->
                                    context.getString(R.string.error_launch_failed, label)
                                },
                                missingAppMessage = gestureAppMissingMsg
                            )
                            drawerAutoFocusOnce = openedSearch
                        },
                        onSwipeDown = {
                            val openedSearch = viewModel.handleHomeGesture(
                                slot = HomeGestureSlot.SWIPE_DOWN,
                                fallbackNotice = notifFallbackNotice,
                                errorMessage = notifErrorMsg,
                                launchErrorTemplate = { label ->
                                    context.getString(R.string.error_launch_failed, label)
                                },
                                missingAppMessage = gestureAppMissingMsg
                            )
                            if (openedSearch) {
                                drawerAutoFocusOnce = true
                            }
                        },
                        onDoubleTapHome = {
                            val openedSearch = viewModel.handleHomeGesture(
                                slot = HomeGestureSlot.DOUBLE_TAP,
                                fallbackNotice = notifFallbackNotice,
                                errorMessage = notifErrorMsg,
                                launchErrorTemplate = { label ->
                                    context.getString(R.string.error_launch_failed, label)
                                },
                                missingAppMessage = gestureAppMissingMsg
                            )
                            if (openedSearch) {
                                drawerAutoFocusOnce = true
                            }
                        },
                        onOpenDrawer = {
                            drawerAutoFocusOnce = false
                            viewModel.openDrawer(focusSearch = false)
                        },
                        onOpenSettings = viewModel::openSettings,
                        onOpenCustomize = viewModel::openHomeCustomizeSheet,
                        onDismissCustomize = viewModel::dismissHomeCustomizeSheet,
                        onSetEditMode = viewModel::setHomeEditMode,
                        onReorderHomeApps = viewModel::reorderHomePinned,
                        onRemoveFromHome = { app ->
                            viewModel.togglePinToHome(app, homeFullMsg)
                        },
                        onRequestDefaultLauncher = onRequestDefaultLauncher,
                        onDismissDefaultBanner = viewModel::dismissDefaultLauncherBanner,
                        onSetHomeColumns = viewModel::setHomeColumns,
                        onSetDockSlotCount = { count ->
                            viewModel.setDockSlotCount(count) { overflow, visible ->
                                context.getString(
                                    R.string.dock_overflow_capacity_reduced_notice,
                                    overflow,
                                    visible
                                )
                            }
                        },
                        onMoveDockAppByDelta = viewModel::moveDockByDelta,
                        onRemoveFromDock = { app ->
                            viewModel.togglePinToDock(app, dockFullMsg, dockTransferFailedMsg)
                        },
                        onOpenDockOverflow = viewModel::openDockOverflowDialog,
                        suppressedHomeComponentKeys = pendingDockCleanupComponents,
                        showDockReconciliationBanner = dockReconciliationError &&
                            pendingDockCleanupComponents.isNotEmpty(),
                        onRetryDockReconciliation = {
                            viewModel.retryPendingDockReconciliation(dockTransferFailedMsg)
                        },
                        onSetShowClock = viewModel::setShowClock,
                        onSetShowDate = viewModel::setShowDate,
                        onSetShowWallpaper = viewModel::setShowSystemWallpaper,
                        onSetMonochromeIcons = viewModel::setMonochromeIcons,
                        onOpenWallpaperPicker = {
                            viewModel.openWallpaperPicker(wallpaperFailedMsg)
                        },
                        onActivePageChanged = viewModel::selectActiveHomePage,
                        onOpenPageManager = viewModel::openPageManager,
                        onOpenWidgetPicker = viewModel::openWidgetPicker,
                        onCreateEmptyFolder = { pageId ->
                            viewModel.createFolderOnPage(
                                pageId = pageId,
                                name = defaultFolderName,
                                componentKeys = emptyList(),
                                fullMessage = homeFullMsg
                            )
                        },
                        onFolderTap = viewModel::openFolder,
                        onReorderWorkspacePageItems = viewModel::reorderWorkspacePageItems,
                        onMoveWorkspaceItemByDelta = viewModel::moveWorkspaceItemByDelta,
                        onMergeIntoFolder = { pageId, draggedId, targetId ->
                            viewModel.mergeAppsIntoFolder(
                                pageId = pageId,
                                draggedItemId = draggedId,
                                targetItemId = targetId,
                                defaultFolderName = defaultFolderName
                            )
                        },
                        onRemoveWorkspaceItem = viewModel::removeWorkspaceItem,
                        onResizeWidget = viewModel::updateWidgetSpan,
                        onRebindWidget = onRequestRebindWidget
                    )
                }

                LauncherScreen.DRAWER -> {
                    AppDrawerScreen(
                        uiState = uiState,
                        filteredApps = filteredDrawerApps,
                        favoriteApps = drawerFavoriteApps,
                        autoFocusNow = drawerAutoFocusOnce,
                        notificationDotCounts = notificationDotCounts,
                        getCachedIcon = viewModel::getCachedIcon,
                        loadIcon = viewModel::loadIcon,
                        onSearchQueryChange = viewModel::updateSearchQuery,
                        onSelectSectionLetter = viewModel::selectSectionLetter,
                        onToggleDrawerLayout = {
                            val next = if (uiState.preferences.drawerLayout == DrawerLayoutMode.GRID) {
                                DrawerLayoutMode.LIST
                            } else {
                                DrawerLayoutMode.GRID
                            }
                            viewModel.setDrawerLayout(next)
                        },
                        onRetryDiscovery = viewModel::retryAppDiscovery,
                        onAppTap = { app ->
                            viewModel.launchApp(app) { label ->
                                context.getString(R.string.error_launch_failed, label)
                            }
                        },
                        onAppLongPress = viewModel::openAppContextMenu,
                        onOpenSettings = viewModel::openSettings,
                        onBack = {
                            drawerAutoFocusOnce = false
                            viewModel.handleBackNavigation()
                        }
                    )
                }

                LauncherScreen.SETTINGS -> {
                    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
                    val notifAccessGranted by viewModel.notificationAccessGranted.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) {
                        viewModel.refreshTelemetry()
                        viewModel.refreshNotificationAccessStatus()
                    }
                    val activePackLabel = remember(
                        uiState.preferences.selectedIconPackPackage,
                        installedIconPacks
                    ) {
                        val pkg = uiState.preferences.selectedIconPackPackage ?: return@remember null
                        installedIconPacks.firstOrNull { it.packageName == pkg }?.label ?: pkg
                    }
                    SettingsScreen(
                        uiState = uiState,
                        telemetry = telemetry,
                        activeIconPackLabel = activePackLabel,
                        notificationAccessGranted = notifAccessGranted,
                        onBack = viewModel::navigateToHome,
                        onRequestDefaultLauncher = onRequestDefaultLauncher,
                        onOpenHomeSettings = {
                            viewModel.openHomeSettings(homeSettingsFailedMsg)
                        },
                        onSetThemeMode = viewModel::setThemeMode,
                        onSetAccentPalette = viewModel::setAccentPalette,
                        onSetUseDynamicColor = viewModel::setUseDynamicColor,
                        onSetShowWallpaper = viewModel::setShowSystemWallpaper,
                        onOpenWallpaperPicker = {
                            viewModel.openWallpaperPicker(wallpaperFailedMsg)
                        },
                        onOpenIconPackPicker = viewModel::openIconPackDialog,
                        onSetMonochromeIcons = viewModel::setMonochromeIcons,
                        onSetShowIconLabels = viewModel::setShowIconLabels,
                        onSetHomeColumns = viewModel::setHomeColumns,
                        onSetDockSlotCount = { count ->
                            viewModel.setDockSlotCount(count) { overflow, visible ->
                                context.getString(
                                    R.string.dock_overflow_capacity_reduced_notice,
                                    overflow,
                                    visible
                                )
                            }
                        },
                        dockOverflowCount = (dockApps.size - uiState.preferences.dockSlotCount)
                            .coerceAtLeast(0),
                        onOpenDockOverflow = viewModel::openDockOverflowDialog,
                        onSetDrawerLayout = viewModel::setDrawerLayout,
                        onSetDrawerColumns = viewModel::setDrawerColumns,
                        onSetIconSize = viewModel::setIconSize,
                        onSetShowClock = viewModel::setShowClock,
                        onSetUse24HourClock = viewModel::setUse24HourClock,
                        onSetShowDate = viewModel::setShowDate,
                        onSetAutoFocusSearch = viewModel::setAutoFocusSearch,
                        onSetSwipeDownAction = viewModel::setSwipeDownAction,
                        onSetGestureAction = viewModel::setGestureAction,
                        onSetGestureAppComponent = viewModel::setGestureAppComponent,
                        onSetAnimationLevel = viewModel::setAnimationLevel,
                        onSetNotificationDotsEnabled = viewModel::setNotificationDotsEnabled,
                        onOpenNotificationAccessSettings = onOpenNotificationAccessSettings,
                        onExportBackup = onRequestExportBackup,
                        onImportBackup = onRequestImportBackup,
                        onOpenHiddenApps = viewModel::openHiddenApps,
                        onResetSettings = {
                            viewModel.resetAllSettings(resetDoneMsg)
                        }
                    )
                }

                LauncherScreen.HIDDEN_APPS -> {
                    HiddenAppsScreen(
                        uiState = uiState,
                        getCachedIcon = viewModel::getCachedIcon,
                        loadIcon = viewModel::loadIcon,
                        onHideApp = { app ->
                            viewModel.hideApp(
                                app,
                                context.getString(R.string.action_app_hidden, app.label)
                            )
                        },
                        onUnhideApp = { app ->
                            viewModel.unhideApp(
                                app,
                                context.getString(R.string.action_app_unhidden, app.label)
                            )
                        },
                        onBack = viewModel::openSettings
                    )
                }

                LauncherScreen.WIDGET_PICKER -> {
                    val providers by viewModel.installedWidgetProviders.collectAsStateWithLifecycle()
                    WidgetPickerScreen(
                        providers = providers,
                        onSelectProvider = onRequestAddWidget,
                        onBack = viewModel::navigateToHome
                    )
                }
            }
        }

        // Open Folder Dialog
        val activeFolder = openFolderId?.let { workspace.findFolder(it) }
        if (activeFolder != null) {
            val memberApps = remember(activeFolder.appComponentKeys, appsByComponent) {
                activeFolder.appComponentKeys.mapNotNull { appsByComponent[it] }
            }
            val placedOrDock = remember(workspace, uiState.preferences.dockComponents) {
                workspace.allPlacedComponentKeys() + uiState.preferences.dockComponents
            }
            val addableApps = remember(uiState.allApps, placedOrDock, uiState.preferences.hiddenPackages) {
                uiState.allApps.filter { app ->
                    app.packageName !in uiState.preferences.hiddenPackages &&
                        app.componentKey !in placedOrDock
                }
            }
            FolderOverlayDialog(
                folder = activeFolder,
                memberApps = memberApps,
                addableApps = addableApps,
                pages = workspace.pages,
                iconSizeDp = uiState.preferences.iconSize.toBadgeDp(),
                monochromeIcons = uiState.preferences.monochromeIcons,
                showLabels = uiState.preferences.showIconLabels,
                iconPackKey = uiState.preferences.selectedIconPackPackage,
                notificationDotCounts = notificationDotCounts,
                getCachedIcon = viewModel::getCachedIcon,
                loadIcon = viewModel::loadIcon,
                onDismiss = viewModel::closeFolder,
                onAppTap = { app ->
                    viewModel.launchApp(app) { label ->
                        context.getString(R.string.error_launch_failed, label)
                    }
                },
                onRenameFolder = { newName -> viewModel.renameFolder(activeFolder.id, newName) },
                onAddAppToFolder = { app ->
                    viewModel.addAppToFolder(
                        folderId = activeFolder.id,
                        app = app,
                        alreadyPlacedMessage = alreadyPlacedMsg,
                        fullMessage = homeFullMsg
                    )
                },
                onRemoveAppFromFolder = { key ->
                    viewModel.removeAppFromFolder(activeFolder.id, key)
                },
                onMoveAppToPage = { key, pageId ->
                    viewModel.moveAppFromFolderToPage(activeFolder.id, key, pageId, homeFullMsg)
                },
                onReorderFolderApp = { from, to ->
                    viewModel.reorderFolderApps(activeFolder.id, from, to)
                },
                onDeleteFolder = { releaseApps ->
                    viewModel.deleteFolder(
                        folderId = activeFolder.id,
                        releaseAppsToPage = releaseApps,
                        insufficientSpaceMessage = folderDeleteInsufficientSpaceMsg
                    )
                },
                errorMessage = folderActionError
            )
        }

        // Home Page Manager Sheet
        if (showPageManager) {
            PageManagerSheet(
                pages = workspace.pages,
                activePageId = viewModel.activePageId(),
                onDismiss = viewModel::dismissPageManager,
                onSelectPage = viewModel::selectActiveHomePage,
                onCreatePage = { title -> viewModel.createHomePage(title, pagesLimitMsg) },
                onRenamePage = viewModel::renameHomePage,
                onDeletePage = { pageId -> viewModel.deleteHomePage(pageId, cannotDeleteLastPageMsg) },
                onMovePageByDelta = viewModel::moveHomePageByDelta
            )
        }

        // Icon Pack Picker Dialog
        if (showIconPackDialog) {
            IconPackPickerDialog(
                installedPacks = installedIconPacks,
                selectedPackage = uiState.preferences.selectedIconPackPackage,
                onSelect = { pkg -> viewModel.selectIconPack(pkg, iconPackAppliedMsg) },
                onDismiss = viewModel::dismissIconPackDialog
            )
        }

        // Dock Overflow Management Dialog
        if (showDockOverflowDialog) {
            DockOverflowDialog(
                dockApps = dockApps,
                visibleSlotCount = uiState.preferences.dockSlotCount,
                getCachedIcon = viewModel::getCachedIcon,
                loadIcon = viewModel::loadIcon,
                monochromeIcons = uiState.preferences.monochromeIcons,
                iconPackKey = uiState.preferences.selectedIconPackPackage,
                onLaunchApp = { app ->
                    viewModel.launchApp(app) { label ->
                        context.getString(R.string.error_launch_failed, label)
                    }
                },
                onMoveByDelta = viewModel::moveDockByDelta,
                onMoveToHome = { app ->
                    viewModel.moveDockAppToHome(
                        app = app,
                        homeFullMessage = homeFullMsg,
                        movedMessage = context.getString(
                            R.string.dock_overflow_moved_to_home,
                            app.label
                        )
                    )
                },
                onRemoveFromDock = { app ->
                    viewModel.togglePinToDock(app, dockFullMsg, dockTransferFailedMsg)
                },
                onDismiss = viewModel::dismissDockOverflowDialog
            )
        }

        // App Long-Press Context Action Sheet
        val contextApp = uiState.activeContextMenuApp
        if (contextApp != null) {
            val workspacePlacedKeys = remember(workspace) { workspace.allPlacedComponentKeys() }
            val workspaceAppPlacement = remember(workspace, contextApp.componentKey) {
                workspace.pages.firstNotNullOfOrNull { page ->
                    val idx = page.items.indexOfFirst {
                        it is WorkspaceItemModel.AppItem && it.componentKey == contextApp.componentKey
                    }
                    if (idx != -1) Triple(page, page.items[idx], idx) else null
                }
            }
            val legacyHomeIdx = homeApps.indexOfFirst { it.componentKey == contextApp.componentKey }
            val dockIdx = dockApps.indexOfFirst { it.componentKey == contextApp.componentKey }
            val isPinnedHome = if (workspace.isLoaded && workspace.pages.isNotEmpty()) {
                contextApp.componentKey in workspacePlacedKeys
            } else {
                legacyHomeIdx != -1
            }
            val isInDock = dockIdx != -1

            val canMoveEarlier = when {
                workspaceAppPlacement != null -> workspaceAppPlacement.third > 0
                !workspace.isLoaded && legacyHomeIdx > 0 -> true
                isInDock && dockIdx > 0 -> true
                else -> false
            }
            val canMoveLater = when {
                workspaceAppPlacement != null ->
                    workspaceAppPlacement.third < workspaceAppPlacement.first.items.lastIndex
                !workspace.isLoaded && legacyHomeIdx in 0 until homeApps.lastIndex -> true
                isInDock && dockIdx in 0 until dockApps.lastIndex -> true
                else -> false
            }

            val allFolders = remember(workspace) {
                workspace.pages.flatMap { page ->
                    page.items.filterIsInstance<WorkspaceItemModel.FolderItem>()
                }
            }

            AppActionSheet(
                app = contextApp,
                shortcuts = uiState.activeAppShortcuts,
                isPinnedToHome = isPinnedHome,
                isInDock = isInDock,
                canMoveEarlier = canMoveEarlier,
                canMoveLater = canMoveLater,
                getCachedIcon = viewModel::getCachedIcon,
                loadIcon = viewModel::loadIcon,
                monochromeIcons = uiState.preferences.monochromeIcons,
                iconPackKey = uiState.preferences.selectedIconPackPackage,
                availableFolders = allFolders,
                availablePages = workspace.pages,
                currentPageId = workspaceAppPlacement?.first?.id,
                onDismiss = viewModel::dismissAppContextMenu,
                onShortcutClick = { shortcut ->
                    viewModel.launchShortcut(shortcut, shortcutFailedMsg)
                },
                onToggleHomePin = {
                    viewModel.dismissAppContextMenu()
                    viewModel.togglePinToHome(contextApp, homeFullMsg)
                },
                onToggleDockPin = {
                    viewModel.dismissAppContextMenu()
                    viewModel.togglePinToDock(contextApp, dockFullMsg, dockTransferFailedMsg)
                },
                isDrawerFavorite = contextApp.componentKey in uiState.preferences.favoriteDrawerComponents,
                onToggleDrawerFavorite = {
                    viewModel.dismissAppContextMenu()
                    viewModel.toggleDrawerFavorite(contextApp, drawerFavoritesFullMsg)
                },
                onMoveEarlier = if (canMoveEarlier) {
                    {
                        viewModel.dismissAppContextMenu()
                        when {
                            workspaceAppPlacement != null -> viewModel.moveWorkspaceItemByDelta(
                                workspaceAppPlacement.first.id,
                                workspaceAppPlacement.second.id,
                                -1
                            )
                            !workspace.isLoaded && legacyHomeIdx > 0 ->
                                viewModel.moveHomePinnedByDelta(contextApp.componentKey, -1)
                            isInDock && dockIdx > 0 ->
                                viewModel.moveDockByDelta(contextApp.componentKey, -1)
                        }
                    }
                } else {
                    null
                },
                onMoveLater = if (canMoveLater) {
                    {
                        viewModel.dismissAppContextMenu()
                        when {
                            workspaceAppPlacement != null -> viewModel.moveWorkspaceItemByDelta(
                                workspaceAppPlacement.first.id,
                                workspaceAppPlacement.second.id,
                                1
                            )
                            !workspace.isLoaded && legacyHomeIdx in 0 until homeApps.lastIndex ->
                                viewModel.moveHomePinnedByDelta(contextApp.componentKey, 1)
                            isInDock && dockIdx in 0 until dockApps.lastIndex ->
                                viewModel.moveDockByDelta(contextApp.componentKey, 1)
                        }
                    }
                } else {
                    null
                },
                onCreateFolderWithApp = if (workspace.isLoaded && workspace.pages.isNotEmpty()) {
                    {
                        val targetPage = workspaceAppPlacement?.first?.id ?: viewModel.activePageId()
                        viewModel.dismissAppContextMenu()
                        if (targetPage > 0L) {
                            viewModel.createFolderOnPage(
                                pageId = targetPage,
                                name = defaultFolderName,
                                componentKeys = listOf(contextApp.componentKey),
                                fullMessage = homeFullMsg
                            )
                        }
                    }
                } else {
                    null
                },
                onAddToFolder = if (allFolders.isNotEmpty()) {
                    { folderId ->
                        viewModel.dismissAppContextMenu()
                        viewModel.addAppToFolder(
                            folderId = folderId,
                            app = contextApp,
                            alreadyPlacedMessage = alreadyPlacedMsg,
                            fullMessage = homeFullMsg
                        )
                    }
                } else {
                    null
                },
                onMoveToPage = if (workspaceAppPlacement != null && workspace.pages.size > 1) {
                    { targetPageId ->
                        viewModel.dismissAppContextMenu()
                        viewModel.moveWorkspaceItemToPage(
                            itemId = workspaceAppPlacement.second.id,
                            targetPageId = targetPageId,
                            fullMessage = homeFullMsg
                        )
                    }
                } else {
                    null
                },
                onHideApp = {
                    viewModel.hideApp(
                        contextApp,
                        context.getString(R.string.action_app_hidden, contextApp.label)
                    )
                },
                onAppInfo = {
                    viewModel.openAppInfo(contextApp.packageName, appInfoFailedMsg)
                },
                onUninstall = {
                    viewModel.requestUninstall(contextApp.packageName, uninstallFailedMsg)
                }
            )
        }

        // Minimalist Monochrome Snackbar Host
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 16.dp)
        ) { data ->
            Snackbar(
                snackbarData = data,
                shape = RoundedCornerShape(12.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
