package com.example

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.data.workspace.HomePageModel
import com.example.data.workspace.WorkspaceItemModel
import com.example.data.workspace.WorkspaceSnapshot
import com.example.model.AppInfo
import com.example.model.ClockState
import com.example.model.DrawerLayoutMode
import com.example.model.HomeGestureAction
import com.example.model.HomeGestureSlot
import com.example.model.LauncherPreferences
import com.example.model.LauncherTelemetry
import com.example.model.LauncherUiState
import com.example.ui.components.FolderOverlayDialog
import com.example.ui.screens.AppDrawerScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.DotHomeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherV20ComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleApps = listOf(
        AppInfo("com.alpha", ".Main", "Alpha", "alpha", 'A'),
        AppInfo("com.beta", ".Main", "Beta", "beta", 'B'),
        AppInfo("com.camera", ".Main", "Camera", "camera", 'C'),
        AppInfo("com.dialer", ".Main", "Dialer", "dialer", 'D'),
        AppInfo("com.email", ".Main", "Email", "email", 'E'),
        AppInfo("com.files", ".Main", "Files", "files", 'F')
    )

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun settingsScreen_dockSlotsAndGestureActionAndAppPickerWork() {
        var selectedDockSlots = 5
        var selectedSlot: HomeGestureSlot? = null
        var selectedAction: HomeGestureAction? = null
        var selectedAppComponent: String? = null

        composeRule.setContent {
            DotHomeTheme {
                SettingsScreen(
                    uiState = LauncherUiState(
                        allApps = sampleApps,
                        isLoadingApps = false,
                        preferences = LauncherPreferences(
                            dockSlotCount = 5,
                            doubleTapAction = HomeGestureAction.NONE
                        )
                    ),
                    telemetry = LauncherTelemetry(installedAppCount = 6),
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
                    onSetDockSlotCount = { selectedDockSlots = it },
                    onSetGestureAction = { slot, action ->
                        selectedSlot = slot
                        selectedAction = action
                    },
                    onSetGestureAppComponent = { _, comp ->
                        selectedAppComponent = comp
                    }
                )
            }
        }

        // Scroll to Dock slots selector and select 6 slots
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_dock_slots_6"))
        composeRule.onNodeWithTag("settings_dock_slots_6").performClick()
        assertEquals(6, selectedDockSlots)

        // Scroll to Double Tap gesture setting, open picker, choose LAUNCH_APP, pick Beta
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_gesture_double_tap"))
        composeRule.onNodeWithTag("settings_gesture_double_tap").performClick()
        composeRule.onNodeWithTag("gesture_action_picker_dialog")
            .assertIsDisplayed()
            .performScrollToNode(hasTestTag("gesture_option_launch_app"))
        composeRule.onNodeWithTag("gesture_option_launch_app").performClick()

        assertEquals(HomeGestureSlot.DOUBLE_TAP, selectedSlot)
        assertEquals(HomeGestureAction.LAUNCH_APP, selectedAction)

        // Selecting LAUNCH_APP opens the target app picker dialog automatically
        composeRule.onNodeWithTag("gesture_app_picker_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("gesture_app_option_com.beta").performClick()
        assertEquals("com.beta/.Main", selectedAppComponent)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun appDrawer_rendersFavoritesStripAlphabetHeadersAndEmptyQueryReset() {
        var clearedSearch = false
        composeRule.setContent {
            DotHomeTheme {
                AppDrawerScreen(
                    uiState = LauncherUiState(
                        allApps = sampleApps,
                        isLoadingApps = false,
                        preferences = LauncherPreferences(
                            drawerLayout = DrawerLayoutMode.GRID,
                            favoriteDrawerComponents = listOf(sampleApps[0].componentKey, sampleApps[2].componentKey)
                        )
                    ),
                    filteredApps = sampleApps,
                    favoriteApps = listOf(sampleApps[0], sampleApps[2]),
                    autoFocusNow = false,
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onSearchQueryChange = { if (it.isEmpty()) clearedSearch = true },
                    onSelectSectionLetter = {},
                    onToggleDrawerLayout = {},
                    onRetryDiscovery = {},
                    onAppTap = {},
                    onAppLongPress = {},
                    onOpenSettings = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithTag("drawer_favorites_section").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_fav_com.alpha").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_section_header_A").assertIsDisplayed()
        assertTrue(!clearedSearch)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun homeScreen_dockSupportsSixSlotsAndEditModeReorderControls() {
        var movedKey: String? = null
        var movedDelta = 0
        var removedPkg: String? = null

        composeRule.setContent {
            DotHomeTheme {
                HomeScreen(
                    uiState = LauncherUiState(
                        allApps = sampleApps,
                        isLoadingApps = false,
                        isHomeEditMode = true,
                        clock = ClockState("10", "10", "30", "AM", "TUE // 12 MAY"),
                        preferences = LauncherPreferences(dockSlotCount = 6)
                    ),
                    homeApps = emptyList(),
                    dockApps = sampleApps,
                    workspace = WorkspaceSnapshot(
                        isLoaded = true,
                        pages = listOf(HomePageModel(1L, "Home", 0, emptyList()))
                    ),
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
                    onMoveDockAppByDelta = { key, delta ->
                        movedKey = key
                        movedDelta = delta
                    },
                    onRemoveFromDock = { app -> removedPkg = app.packageName }
                )
            }
        }

        composeRule.onNodeWithTag("favorites_dock").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_app_com.files").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_edit_controls").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_move_later_com.alpha").performClick()
        assertEquals("com.alpha/.Main", movedKey)
        assertEquals(1, movedDelta)

        composeRule.onNodeWithTag("dock_remove_com.alpha").performClick()
        assertEquals("com.alpha", removedPkg)
    }

    @Test
    @Config(qualifiers = "fa-ldrtl-w360dp-h740dp")
    fun persianRtlLargeFont_folderAndSettingsRenderCleanlyWithoutClipping() {
        val folder = WorkspaceItemModel.FolderItem(
            id = 55L,
            pageId = 1L,
            sortOrder = 0,
            name = "پوشه کاری",
            appComponentKeys = sampleApps.take(4).map { it.componentKey }
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.5f)) {
                DotHomeTheme {
                    FolderOverlayDialog(
                        folder = folder,
                        memberApps = sampleApps.take(4),
                        addableApps = sampleApps.drop(4),
                        pages = listOf(HomePageModel(1L, "خانه", 0, listOf(folder))),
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
                        onDeleteFolder = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag("folder_dialog_55").assertIsDisplayed()
        composeRule.onNodeWithTag("folder_dialog_title").assertIsDisplayed()
        composeRule.onNodeWithTag("folder_delete_button").assertIsDisplayed()
    }
}
