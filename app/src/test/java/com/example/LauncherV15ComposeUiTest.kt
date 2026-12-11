package com.example

import android.appwidget.AppWidgetManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.data.iconpack.IconPackInfo
import com.example.data.workspace.HomePageModel
import com.example.data.workspace.WorkspaceItemModel
import com.example.data.workspace.WorkspaceSnapshot
import com.example.model.AppInfo
import com.example.model.ClockState
import com.example.model.LauncherPreferences
import com.example.model.LauncherTelemetry
import com.example.model.LauncherUiState
import com.example.ui.components.FolderOverlayDialog
import com.example.ui.components.IconPackPickerDialog
import com.example.ui.components.PageManagerSheet
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.WidgetPickerScreen
import com.example.ui.theme.DotHomeTheme
import com.example.widgets.WidgetProviderOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherV15ComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleApps = listOf(
        AppInfo("com.clock", "com.clock.Main", "Clock", "clock", 'C'),
        AppInfo("com.mail", "com.mail.Main", "Mail", "mail", 'M'),
        AppInfo("com.music", "com.music.Main", "Music", "music", 'M'),
        AppInfo("com.phone", "com.phone.Main", "Phone", "phone", 'P')
    )

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun homeScreen_multiPageWorkspace_rendersPagerIndicatorFolderWidgetPlaceholderAndNotifDot() {
        val workspace = WorkspaceSnapshot(
            isLoaded = true,
            pages = listOf(
                HomePageModel(
                    id = 1L,
                    title = "Home",
                    sortOrder = 0,
                    items = listOf(
                        WorkspaceItemModel.AppItem(10L, 1L, 0, "com.clock/com.clock.Main"),
                        WorkspaceItemModel.FolderItem(
                            id = 11L,
                            pageId = 1L,
                            sortOrder = 1,
                            name = "Work",
                            appComponentKeys = listOf("com.mail/com.mail.Main")
                        ),
                        WorkspaceItemModel.WidgetItem(
                            id = 12L,
                            pageId = 1L,
                            sortOrder = 2,
                            appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID,
                            providerComponent = "com.weather/ClockWidget",
                            label = "Weather",
                            colSpan = 4,
                            rowSpan = 2,
                            needsRebind = true
                        )
                    )
                ),
                HomePageModel(id = 2L, title = "Media", sortOrder = 1, items = emptyList())
            )
        )

        var openedFolderId: Long? = null
        var openedPageManager = false

        composeRule.setContent {
            DotHomeTheme {
                HomeScreen(
                    uiState = LauncherUiState(
                        allApps = sampleApps,
                        isLoadingApps = false,
                        clock = ClockState("10", "10", "30", "AM", "TUE // 12 MAY"),
                        preferences = LauncherPreferences(activeHomePageId = 1L)
                    ),
                    homeApps = emptyList(),
                    dockApps = listOf(sampleApps[3]),
                    workspace = workspace,
                    notificationDotCounts = mapOf("com.clock" to 1, "com.mail" to 2),
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onAppTap = {},
                    onAppLongPress = {},
                    onClockTap = {},
                    onSwipeUp = {},
                    onSwipeDown = {},
                    onOpenDrawer = {},
                    onOpenSettings = {},
                    onOpenCustomize = {},
                    onDismissCustomize = {},
                    onSetEditMode = {},
                    onReorderHomeApps = { _, _ -> },
                    onRemoveFromHome = {},
                    onRequestDefaultLauncher = {},
                    onDismissDefaultBanner = {},
                    onSetHomeColumns = {},
                    onSetShowClock = {},
                    onSetShowDate = {},
                    onSetShowWallpaper = {},
                    onSetMonochromeIcons = {},
                    onOpenWallpaperPicker = {},
                    onOpenPageManager = { openedPageManager = true },
                    onFolderTap = { openedFolderId = it }
                )
            }
        }

        composeRule.onNodeWithTag("home_workspace_pager").assertIsDisplayed()
        composeRule.onNodeWithTag("home_page_indicator").assertIsDisplayed()
        composeRule.onNodeWithTag("home_app_com.clock").assertIsDisplayed()
        composeRule.onNodeWithTag("notif_dot_com.clock", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("folder_tile_11").assertIsDisplayed()
        composeRule.onNodeWithTag("folder_notif_dot_11", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("widget_placeholder_12").assertIsDisplayed()

        composeRule.onNodeWithTag("folder_tile_11").performClick()
        assertEquals(11L, openedFolderId)

        composeRule.onNodeWithTag("home_page_manager_chip").performClick()
        assertTrue(openedPageManager)
    }

    @Test
    fun folderDialog_displaysMembersAndActions() {
        var deleted = false
        val folder = WorkspaceItemModel.FolderItem(
            id = 5L,
            pageId = 1L,
            sortOrder = 0,
            name = "Essentials",
            appComponentKeys = listOf("com.clock/com.clock.Main", "com.mail/com.mail.Main")
        )
        composeRule.setContent {
            DotHomeTheme {
                FolderOverlayDialog(
                    folder = folder,
                    memberApps = listOf(sampleApps[0], sampleApps[1]),
                    addableApps = listOf(sampleApps[2]),
                    pages = listOf(HomePageModel(1L, "Home", 0)),
                    iconSizeDp = 56.dp,
                    monochromeIcons = false,
                    showLabels = true,
                    iconPackKey = null,
                    notificationDotCounts = emptyMap(),
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onDismiss = {},
                    onAppTap = {},
                    onRenameFolder = {},
                    onAddAppToFolder = {},
                    onRemoveAppFromFolder = {},
                    onMoveAppToPage = { _, _ -> },
                    onReorderFolderApp = { _, _ -> },
                    onDeleteFolder = { deleted = true }
                )
            }
        }

        composeRule.onNodeWithTag("folder_dialog_5").assertIsDisplayed()
        composeRule.onNodeWithTag("folder_app_com.clock").assertIsDisplayed()
        composeRule.onNodeWithTag("folder_delete_button").performClick()
        assertTrue(deleted)
    }

    @Test
    fun folderDialog_displaysInlineErrorBannerAndRemainsOpenWhenErrorPresent() {
        val folder = WorkspaceItemModel.FolderItem(
            id = 9L,
            pageId = 1L,
            sortOrder = 0,
            name = "FullFolder",
            appComponentKeys = listOf("com.clock/com.clock.Main", "com.mail/com.mail.Main")
        )
        composeRule.setContent {
            DotHomeTheme {
                FolderOverlayDialog(
                    folder = folder,
                    memberApps = listOf(sampleApps[0], sampleApps[1]),
                    addableApps = emptyList(),
                    pages = listOf(HomePageModel(1L, "Home", 0)),
                    iconSizeDp = 56.dp,
                    monochromeIcons = false,
                    showLabels = true,
                    iconPackKey = null,
                    notificationDotCounts = emptyMap(),
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onDismiss = {},
                    onAppTap = {},
                    onRenameFolder = {},
                    onAddAppToFolder = {},
                    onRemoveAppFromFolder = {},
                    onMoveAppToPage = { _, _ -> },
                    onReorderFolderApp = { _, _ -> },
                    onDeleteFolder = {},
                    errorMessage = "Not enough space on this Home page for all apps in this folder."
                )
            }
        }

        composeRule.onNodeWithTag("folder_dialog_9").assertIsDisplayed()
        composeRule.onNodeWithTag("folder_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("folder_app_com.clock").assertIsDisplayed()
    }

    @Test
    fun pageManagerSheet_disablesDeleteOnSinglePage_andAllowsAddingPage() {
        var createdTitle: String? = null
        composeRule.setContent {
            DotHomeTheme {
                PageManagerSheet(
                    pages = listOf(HomePageModel(1L, "Home", 0)),
                    activePageId = 1L,
                    onDismiss = {},
                    onSelectPage = {},
                    onCreatePage = { createdTitle = it },
                    onRenamePage = { _, _ -> },
                    onDeletePage = {},
                    onMovePageByDelta = { _, _ -> }
                )
            }
        }

        composeRule.onNodeWithTag("page_manager_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("page_delete_btn_1").assertIsNotEnabled()
        composeRule.onNodeWithTag("page_create_button").performClick()
        assertEquals("Page 2", createdTitle)
    }

    @Test
    fun widgetPickerScreen_rendersProvidersAndSelectsProvider() {
        var selected: WidgetProviderOption? = null
        val providers = listOf(
            WidgetProviderOption(
                providerComponent = "com.weather/ForecastWidget",
                packageName = "com.weather",
                appLabel = "Weather",
                widgetLabel = "Forecast",
                defaultColSpan = 4,
                defaultRowSpan = 2,
                minResizeColSpan = 2,
                minResizeRowSpan = 1,
                canResizeHorizontal = true,
                canResizeVertical = true,
                hasConfigureActivity = false
            )
        )
        composeRule.setContent {
            DotHomeTheme {
                WidgetPickerScreen(
                    providers = providers,
                    onSelectProvider = { selected = it },
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithTag("widget_picker_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("widget_option_com.weather").performClick()
        assertEquals("com.weather/ForecastWidget", selected?.providerComponent)
    }

    @Test
    fun iconPackPickerDialog_rendersDefaultAndInstalledPacks() {
        var chosen: String? = "unset"
        composeRule.setContent {
            DotHomeTheme {
                IconPackPickerDialog(
                    installedPacks = listOf(IconPackInfo("com.pack.dot", "Dot Icons")),
                    selectedPackage = null,
                    onSelect = { chosen = it },
                    onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithTag("icon_pack_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("icon_pack_option_com.pack.dot").performClick()
        assertEquals("com.pack.dot", chosen)
    }

    @Test
    @Config(qualifiers = "fa-ldrtl")
    fun settingsScreen_persianRtlAndLargeFontScale_displaysV15ControlsCleanly() {
        var exportClicked = false
        var importClicked = false

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.5f)) {
                DotHomeTheme {
                    SettingsScreen(
                        uiState = LauncherUiState(
                            allApps = sampleApps,
                            isLoadingApps = false,
                            preferences = LauncherPreferences(notificationDotsEnabled = false)
                        ),
                        telemetry = LauncherTelemetry(installedAppCount = 4, cachedIconCount = 2),
                        activeIconPackLabel = null,
                        notificationAccessGranted = false,
                        onBack = {},
                        onRequestDefaultLauncher = {},
                        onOpenHomeSettings = {},
                        onSetThemeMode = {},
                        onSetAccentPalette = {},
                        onSetUseDynamicColor = {},
                        onSetShowWallpaper = {},
                        onOpenWallpaperPicker = {},
                        onSetMonochromeIcons = {},
                        onSetShowIconLabels = {},
                        onSetHomeColumns = {},
                        onSetDrawerLayout = {},
                        onSetDrawerColumns = {},
                        onSetIconSize = {},
                        onSetShowClock = {},
                        onSetUse24HourClock = {},
                        onSetShowDate = {},
                        onSetAutoFocusSearch = {},
                        onSetSwipeDownAction = {},
                        onSetAnimationLevel = {},
                        onOpenHiddenApps = {},
                        onResetSettings = {},
                        onExportBackup = { exportClicked = true },
                        onImportBackup = { importClicked = true }
                    )
                }
            }
        }

        val listNode = composeRule.onNodeWithTag("settings_list")
        listNode.performScrollToNode(hasTestTag("settings_icon_pack_button"))
        composeRule.onNodeWithTag("settings_icon_pack_button").assertIsDisplayed()

        // Default sideloadable build must hide unavailable Notification Dots settings
        composeRule.onNodeWithTag("settings_notif_dots_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("settings_notif_access_button").assertDoesNotExist()

        listNode.performScrollToNode(hasTestTag("settings_backup_import_button"))
        composeRule.onNodeWithTag("settings_backup_export_button").performClick()
        composeRule.onNodeWithTag("settings_backup_import_button").performClick()
        assertTrue(exportClicked)
        assertTrue(importClicked)
    }

    @Test
    @Config(qualifiers = "fa-ldrtl")
    fun settingsScreen_whenOptionalNotificationDotsSupported_displaysControlsCleanly() {
        var notifAccessClicked = false

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.5f)) {
                DotHomeTheme {
                    SettingsScreen(
                        uiState = LauncherUiState(
                            allApps = sampleApps,
                            isLoadingApps = false,
                            preferences = LauncherPreferences(notificationDotsEnabled = false)
                        ),
                        telemetry = LauncherTelemetry(installedAppCount = 4, cachedIconCount = 2),
                        activeIconPackLabel = null,
                        notificationAccessGranted = false,
                        notificationDotsSupported = true,
                        onBack = {},
                        onRequestDefaultLauncher = {},
                        onOpenHomeSettings = {},
                        onSetThemeMode = {},
                        onSetAccentPalette = {},
                        onSetUseDynamicColor = {},
                        onSetShowWallpaper = {},
                        onOpenWallpaperPicker = {},
                        onSetMonochromeIcons = {},
                        onSetShowIconLabels = {},
                        onSetHomeColumns = {},
                        onSetDrawerLayout = {},
                        onSetDrawerColumns = {},
                        onSetIconSize = {},
                        onSetShowClock = {},
                        onSetUse24HourClock = {},
                        onSetShowDate = {},
                        onSetAutoFocusSearch = {},
                        onSetSwipeDownAction = {},
                        onSetAnimationLevel = {},
                        onOpenHiddenApps = {},
                        onResetSettings = {},
                        onOpenNotificationAccessSettings = { notifAccessClicked = true }
                    )
                }
            }
        }

        val listNode = composeRule.onNodeWithTag("settings_list")
        listNode.performScrollToNode(hasTestTag("settings_notif_access_button"))
        composeRule.onNodeWithTag("settings_notif_dots_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_notif_access_button").performClick()
        assertTrue(notifAccessClicked)
    }

    @Test
    fun startupRecoveryOverlay_displaysBlockedErrorAndTriggersRetry() {
        var retryClicks = 0
        composeRule.setContent {
            DotHomeTheme {
                com.example.ui.components.StartupRecoveryOverlay(
                    recoveryState = com.example.data.backup.StartupRecoveryState.Failed(
                        reason = com.example.data.backup.RecoveryFailureReason.DATASTORE_ROLLBACK_FAILED,
                        isRetrying = false
                    ),
                    onRetryRecovery = { retryClicks++ }
                )
            }
        }

        composeRule.onNodeWithTag("startup_recovery_blocked_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("startup_recovery_error_message").assertIsDisplayed()
        composeRule.onNodeWithTag("startup_recovery_retry_button").assertIsDisplayed()
        composeRule.onNodeWithTag("startup_recovery_retry_button").performClick()
        assertEquals(1, retryClicks)
    }

    @Test
    @Config(qualifiers = "fa-ldrtl")
    fun startupRecoveryOverlay_persianRtlCorruptedJournal_rendersCleanlyWithLargeFontScale() {
        var retryClicks = 0
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.5f)) {
                DotHomeTheme {
                    com.example.ui.components.StartupRecoveryOverlay(
                        recoveryState = com.example.data.backup.StartupRecoveryState.Failed(
                            reason = com.example.data.backup.RecoveryFailureReason.CORRUPTED_JOURNAL,
                            isRetrying = false
                        ),
                        onRetryRecovery = { retryClicks++ }
                    )
                }
            }
        }

        composeRule.onNodeWithTag("startup_recovery_blocked_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("startup_recovery_error_message").assertIsDisplayed()
        composeRule.onNodeWithTag("startup_recovery_retry_button").performScrollTo().performClick()
        assertEquals(1, retryClicks)
    }
}
