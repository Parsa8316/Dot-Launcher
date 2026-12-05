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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.model.DrawerLayoutMode
import com.example.model.LauncherScreen
import com.example.model.LauncherUiState
import com.example.ui.components.AppActionSheet
import com.example.ui.components.resolveEffectiveAnimationMs
import com.example.ui.screens.AppDrawerScreen
import com.example.ui.screens.HiddenAppsScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.viewmodel.LauncherViewModel

@Composable
fun LauncherRoot(
    viewModel: LauncherViewModel,
    onRequestDefaultLauncher: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var drawerAutoFocusOnce by remember { mutableStateOf(false) }

    // Pre-resolve strings used inside callbacks
    val homeFullMsg = stringResource(R.string.action_home_full, LauncherUiState.MAX_HOME_PINNED_APPS)
    val dockFullMsg = stringResource(R.string.action_dock_full, LauncherUiState.MAX_DOCK_APPS)
    val shortcutFailedMsg = stringResource(R.string.error_shortcut_failed)
    val appInfoFailedMsg = stringResource(R.string.error_app_info_failed)
    val uninstallFailedMsg = stringResource(R.string.error_uninstall_failed)
    val homeSettingsFailedMsg = stringResource(R.string.error_home_settings_failed)
    val wallpaperFailedMsg = stringResource(R.string.error_wallpaper_failed)
    val notifFallbackNotice = stringResource(R.string.notice_notification_fallback)
    val notifErrorMsg = stringResource(R.string.error_notifications_failed)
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

    Box(modifier = Modifier.fillMaxSize()) {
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
                            drawerAutoFocusOnce = false
                            viewModel.openDrawer(focusSearch = false)
                        },
                        onSwipeDown = {
                            val openedSearch = viewModel.handleSwipeDown(
                                fallbackNotice = notifFallbackNotice,
                                errorMessage = notifErrorMsg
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
                        onSetShowClock = viewModel::setShowClock,
                        onSetShowDate = viewModel::setShowDate,
                        onSetShowWallpaper = viewModel::setShowSystemWallpaper,
                        onSetMonochromeIcons = viewModel::setMonochromeIcons,
                        onOpenWallpaperPicker = {
                            viewModel.openWallpaperPicker(wallpaperFailedMsg)
                        }
                    )
                }

                LauncherScreen.DRAWER -> {
                    AppDrawerScreen(
                        uiState = uiState,
                        filteredApps = filteredDrawerApps,
                        autoFocusNow = drawerAutoFocusOnce,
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
                            viewModel.navigateToHome()
                        }
                    )
                }

                LauncherScreen.SETTINGS -> {
                    // Collect telemetry strictly inside Settings so cache metrics never recompose Home/Drawer
                    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) {
                        viewModel.refreshTelemetry()
                    }
                    SettingsScreen(
                        uiState = uiState,
                        telemetry = telemetry,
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
                        onSetMonochromeIcons = viewModel::setMonochromeIcons,
                        onSetShowIconLabels = viewModel::setShowIconLabels,
                        onSetHomeColumns = viewModel::setHomeColumns,
                        onSetDrawerLayout = viewModel::setDrawerLayout,
                        onSetDrawerColumns = viewModel::setDrawerColumns,
                        onSetIconSize = viewModel::setIconSize,
                        onSetShowClock = viewModel::setShowClock,
                        onSetUse24HourClock = viewModel::setUse24HourClock,
                        onSetShowDate = viewModel::setShowDate,
                        onSetAutoFocusSearch = viewModel::setAutoFocusSearch,
                        onSetSwipeDownAction = viewModel::setSwipeDownAction,
                        onSetAnimationLevel = viewModel::setAnimationLevel,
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
            }
        }

        // App Long-Press Context Action Sheet
        val contextApp = uiState.activeContextMenuApp
        if (contextApp != null) {
            val homeIdx = homeApps.indexOfFirst { it.componentKey == contextApp.componentKey }
            val dockIdx = dockApps.indexOfFirst { it.componentKey == contextApp.componentKey }
            val isPinnedHome = homeIdx != -1
            val isInDock = dockIdx != -1

            val canMoveEarlier = (isPinnedHome && homeIdx > 0) || (isInDock && dockIdx > 0)
            val canMoveLater = (isPinnedHome && homeIdx in 0 until homeApps.lastIndex) ||
                (isInDock && dockIdx in 0 until dockApps.lastIndex)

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
                    viewModel.togglePinToDock(contextApp, dockFullMsg)
                },
                onMoveEarlier = if (canMoveEarlier) {
                    {
                        viewModel.dismissAppContextMenu()
                        if (isPinnedHome && homeIdx > 0) {
                            viewModel.moveHomePinnedByDelta(contextApp.componentKey, -1)
                        } else if (isInDock && dockIdx > 0) {
                            viewModel.moveDockByDelta(contextApp.componentKey, -1)
                        }
                    }
                } else {
                    null
                },
                onMoveLater = if (canMoveLater) {
                    {
                        viewModel.dismissAppContextMenu()
                        if (isPinnedHome && homeIdx < homeApps.lastIndex) {
                            viewModel.moveHomePinnedByDelta(contextApp.componentKey, 1)
                        } else if (isInDock && dockIdx < dockApps.lastIndex) {
                            viewModel.moveDockByDelta(contextApp.componentKey, 1)
                        }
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
