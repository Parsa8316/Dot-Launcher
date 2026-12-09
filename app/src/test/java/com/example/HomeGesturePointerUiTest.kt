package com.example

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import com.example.data.workspace.HomePageModel
import com.example.data.workspace.WorkspaceItemModel
import com.example.data.workspace.WorkspaceSnapshot
import com.example.model.AppInfo
import com.example.model.ClockState
import com.example.model.HomeGestureAction
import com.example.model.LauncherPreferences
import com.example.model.LauncherUiState
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.DotHomeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Real Compose pointer-interaction tests verifying Issue 3:
 * Home gestures are isolated to empty background space, never conflict with app icons,
 * folders, widgets, scrollable grids, Dock, or Edit Mode, and fire at most once per gesture.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class HomeGesturePointerUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun buildApps(count: Int): List<AppInfo> = (1..count).map { i ->
        AppInfo(
            packageName = "com.app$i",
            activityName = ".Main",
            label = "App $i",
            normalizedLabel = "app $i",
            sectionLetter = 'A'
        )
    }

    @Test
    fun emptyHomeSpace_recognizesSwipeUpSwipeDownDoubleTapLongPressAtMostOnce() {
        var swipeUpCount = 0
        var swipeDownCount = 0
        var doubleTapCount = 0
        var customizeCount = 0
        val apps = buildApps(4)

        composeRule.setContent {
            DotHomeTheme {
                HomeScreen(
                    uiState = LauncherUiState(
                        allApps = apps,
                        isLoadingApps = false,
                        isDefaultLauncher = true,
                        clock = ClockState("10", "10", "30", "AM", "MON // 09"),
                        preferences = LauncherPreferences(
                            showClock = false,
                            doubleTapAction = HomeGestureAction.QUICK_SEARCH
                        )
                    ),
                    homeApps = emptyList(),
                    dockApps = apps.take(2),
                    workspace = WorkspaceSnapshot(
                        pages = listOf(HomePageModel(id = 1L, title = "Home", sortOrder = 0, items = emptyList())),
                        isLoaded = true
                    ),
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onAppTap = {},
                    onAppLongPress = {},
                    onClockTap = {},
                    onSwipeUp = { swipeUpCount++ },
                    onSwipeDown = { swipeDownCount++ },
                    onDoubleTapHome = { doubleTapCount++ },
                    onOpenDrawer = {},
                    onOpenSettings = {},
                    onOpenCustomize = { customizeCount++ },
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
                    onOpenWallpaperPicker = {}
                )
            }
        }

        // Swipe up on empty Home gesture surface (long continuous drag fires at most once)
        composeRule.onNodeWithTag("home_gesture_surface").performTouchInput {
            down(Offset(width * 0.5f, height * 0.85f))
            moveTo(Offset(width * 0.5f, height * 0.55f), delayMillis = 40L)
            moveTo(Offset(width * 0.5f, height * 0.15f), delayMillis = 40L)
            up()
        }
        assertEquals(1, swipeUpCount)
        assertEquals(0, swipeDownCount)

        // Swipe down on empty Home gesture surface (long continuous drag fires at most once)
        composeRule.onNodeWithTag("home_gesture_surface").performTouchInput {
            down(Offset(width * 0.5f, height * 0.15f))
            moveTo(Offset(width * 0.5f, height * 0.50f), delayMillis = 40L)
            moveTo(Offset(width * 0.5f, height * 0.85f), delayMillis = 40L)
            up()
        }
        assertEquals(1, swipeDownCount)

        // Double-tap on empty Home background (bottom empty corner away from empty-state buttons)
        composeRule.onNodeWithTag("home_gesture_surface").performTouchInput {
            val emptySpot = Offset(width * 0.12f, height * 0.90f)
            doubleClick(emptySpot)
        }
        assertEquals(1, doubleTapCount)

        // Triple tap should only fire once (pair resets after firing)
        composeRule.onNodeWithTag("home_gesture_surface").performTouchInput {
            val emptySpot = Offset(width * 0.12f, height * 0.90f)
            click(emptySpot)
            advanceEventTime(60L)
            click(emptySpot)
            advanceEventTime(60L)
            click(emptySpot)
        }
        assertEquals(2, doubleTapCount)

        // Long-press on empty Home space opens Home Customize
        composeRule.onNodeWithTag("home_gesture_surface").performTouchInput {
            val emptySpot = Offset(width * 0.12f, height * 0.90f)
            longClick(emptySpot)
        }
        assertEquals(1, customizeCount)
    }

    @Test
    fun doubleTapDisabled_doesNotFireDoubleTapCallback() {
        var doubleTapCount = 0
        val apps = buildApps(2)

        composeRule.setContent {
            DotHomeTheme {
                HomeScreen(
                    uiState = LauncherUiState(
                        allApps = apps,
                        isLoadingApps = false,
                        isDefaultLauncher = true,
                        preferences = LauncherPreferences(
                            showClock = false,
                            doubleTapAction = HomeGestureAction.NONE
                        )
                    ),
                    homeApps = emptyList(),
                    dockApps = emptyList(),
                    workspace = WorkspaceSnapshot(
                        pages = listOf(HomePageModel(id = 1L, title = "Home", sortOrder = 0, items = emptyList())),
                        isLoaded = true
                    ),
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onAppTap = {},
                    onAppLongPress = {},
                    onClockTap = {},
                    onSwipeUp = {},
                    onSwipeDown = {},
                    onDoubleTapHome = { doubleTapCount++ },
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
                    onOpenWallpaperPicker = {}
                )
            }
        }

        composeRule.onNodeWithTag("home_gesture_surface").performTouchInput {
            doubleClick(Offset(width * 0.12f, height * 0.90f))
        }
        assertEquals(0, doubleTapCount)
    }

    @Test
    fun appIconInteractions_tapDoubleTapLongPress_neverTriggerHomeGestures() {
        var tappedCount = 0
        var appLongPressCount = 0
        var doubleTapHomeCount = 0
        var customizeCount = 0
        val apps = buildApps(3)
        val firstApp = apps.first()

        composeRule.setContent {
            DotHomeTheme {
                HomeScreen(
                    uiState = LauncherUiState(
                        allApps = apps,
                        isLoadingApps = false,
                        isDefaultLauncher = true,
                        preferences = LauncherPreferences(
                            showClock = false,
                            doubleTapAction = HomeGestureAction.QUICK_SEARCH
                        )
                    ),
                    homeApps = listOf(firstApp),
                    dockApps = listOf(apps[1]),
                    workspace = WorkspaceSnapshot(
                        pages = listOf(
                            HomePageModel(
                                id = 1L,
                                title = "Home",
                                sortOrder = 0,
                                items = listOf(
                                    WorkspaceItemModel.AppItem(
                                        id = 10L,
                                        pageId = 1L,
                                        sortOrder = 0,
                                        componentKey = firstApp.componentKey
                                    )
                                )
                            )
                        ),
                        isLoaded = true
                    ),
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onAppTap = { tappedCount++ },
                    onAppLongPress = { appLongPressCount++ },
                    onClockTap = {},
                    onSwipeUp = {},
                    onSwipeDown = {},
                    onDoubleTapHome = { doubleTapHomeCount++ },
                    onOpenDrawer = {},
                    onOpenSettings = {},
                    onOpenCustomize = { customizeCount++ },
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
                    onOpenWallpaperPicker = {}
                )
            }
        }

        // Single tap on app icon launches app, zero Home gestures
        composeRule.onNodeWithTag("home_app_${firstApp.packageName}").performTouchInput { click() }
        assertEquals(1, tappedCount)
        assertEquals(0, doubleTapHomeCount)
        assertEquals(0, customizeCount)

        // Double tap on app icon must NEVER trigger Home double-tap
        composeRule.onNodeWithTag("home_app_${firstApp.packageName}").performTouchInput { doubleClick() }
        assertEquals(0, doubleTapHomeCount)
        assertEquals(0, customizeCount)

        // Long press on app icon opens App Context Menu, NEVER Home Customize
        composeRule.onNodeWithTag("home_app_${firstApp.packageName}").performTouchInput { longClick() }
        assertEquals(1, appLongPressCount)
        assertEquals(0, customizeCount)
    }

    @Test
    fun dockAndWidgetInteractions_neverTriggerHomeGestures() {
        var swipeUpCount = 0
        var swipeDownCount = 0
        var doubleTapHomeCount = 0
        var customizeCount = 0
        var dockTapCount = 0
        var dockLongPressCount = 0
        val apps = buildApps(3)
        val dockApp = apps[0]

        composeRule.setContent {
            DotHomeTheme {
                HomeScreen(
                    uiState = LauncherUiState(
                        allApps = apps,
                        isLoadingApps = false,
                        isDefaultLauncher = true,
                        preferences = LauncherPreferences(
                            showClock = false,
                            doubleTapAction = HomeGestureAction.QUICK_SEARCH
                        )
                    ),
                    homeApps = emptyList(),
                    dockApps = listOf(dockApp),
                    workspace = WorkspaceSnapshot(
                        pages = listOf(
                            HomePageModel(
                                id = 1L,
                                title = "Home",
                                sortOrder = 0,
                                items = listOf(
                                    WorkspaceItemModel.WidgetItem(
                                        id = 50L,
                                        pageId = 1L,
                                        sortOrder = 0,
                                        appWidgetId = -1,
                                        providerComponent = "com.weather/Widget",
                                        label = "Weather Widget",
                                        colSpan = 4,
                                        rowSpan = 2,
                                        needsRebind = true
                                    )
                                )
                            )
                        ),
                        isLoaded = true
                    ),
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onAppTap = { dockTapCount++ },
                    onAppLongPress = { dockLongPressCount++ },
                    onClockTap = {},
                    onSwipeUp = { swipeUpCount++ },
                    onSwipeDown = { swipeDownCount++ },
                    onDoubleTapHome = { doubleTapHomeCount++ },
                    onOpenDrawer = {},
                    onOpenSettings = {},
                    onOpenCustomize = { customizeCount++ },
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
                    onOpenWallpaperPicker = {}
                )
            }
        }

        // Dock tap, double-tap, long-press, swipe up/down must NEVER trigger Home gestures
        composeRule.onNodeWithTag("dock_app_${dockApp.packageName}").performTouchInput { click() }
        composeRule.onNodeWithTag("dock_app_${dockApp.packageName}").performTouchInput { longClick() }
        composeRule.onNodeWithTag("favorites_dock").performTouchInput { swipeUp() }
        composeRule.onNodeWithTag("favorites_dock").performTouchInput { swipeDown() }
        composeRule.onNodeWithTag("favorites_dock").performTouchInput { doubleClick() }

        assertEquals(1, dockTapCount)
        assertEquals(1, dockLongPressCount)
        assertEquals(0, swipeUpCount)
        assertEquals(0, swipeDownCount)
        assertEquals(0, doubleTapHomeCount)
        assertEquals(0, customizeCount)

        // Widget area tap, double-tap, long-press, swipe up/down must NEVER trigger Home gestures
        composeRule.onNodeWithTag("widget_card_50").performTouchInput { doubleClick() }
        composeRule.onNodeWithTag("widget_card_50").performTouchInput { longClick() }
        composeRule.onNodeWithTag("widget_card_50").performTouchInput { swipeUp() }
        composeRule.onNodeWithTag("widget_card_50").performTouchInput { swipeDown() }

        assertEquals(0, swipeUpCount)
        assertEquals(0, swipeDownCount)
        assertEquals(0, doubleTapHomeCount)
        assertEquals(0, customizeCount)
    }

    @Test
    fun scrollableHomeGrid_draggingToScrollDoesNotTriggerHomeSwipes() {
        var swipeUpCount = 0
        var swipeDownCount = 0
        val apps = buildApps(36)
        val items = apps.mapIndexed { idx, app ->
            WorkspaceItemModel.AppItem(
                id = (idx + 1).toLong(),
                pageId = 1L,
                sortOrder = idx,
                componentKey = app.componentKey
            )
        }

        composeRule.setContent {
            DotHomeTheme {
                HomeScreen(
                    uiState = LauncherUiState(
                        allApps = apps,
                        isLoadingApps = false,
                        isDefaultLauncher = true,
                        preferences = LauncherPreferences(
                            showClock = false,
                            homeColumns = 3
                        )
                    ),
                    homeApps = apps,
                    dockApps = emptyList(),
                    workspace = WorkspaceSnapshot(
                        pages = listOf(HomePageModel(id = 1L, title = "Home", sortOrder = 0, items = items)),
                        isLoaded = true
                    ),
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onAppTap = {},
                    onAppLongPress = {},
                    onClockTap = {},
                    onSwipeUp = { swipeUpCount++ },
                    onSwipeDown = { swipeDownCount++ },
                    onDoubleTapHome = {},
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
                    onOpenWallpaperPicker = {}
                )
            }
        }

        // Scroll downward through scrollable grid (finger moves upward)
        composeRule.onNodeWithTag("home_app_grid").performTouchInput {
            swipeUp(startY = height * 0.8f, endY = height * 0.2f, durationMillis = 250L)
        }
        // Scroll back upward through scrollable grid (finger moves downward)
        composeRule.onNodeWithTag("home_app_grid").performTouchInput {
            swipeDown(startY = height * 0.2f, endY = height * 0.8f, durationMillis = 250L)
        }

        assertEquals("Scrolling Home grid must not trigger Swipe Up gesture", 0, swipeUpCount)
        assertEquals("Scrolling Home grid must not trigger Swipe Down gesture", 0, swipeDownCount)
    }

    @Test
    fun editMode_disablesAllHomeBackgroundGestures() {
        var swipeUpCount = 0
        var swipeDownCount = 0
        var doubleTapCount = 0
        var customizeCount = 0
        val apps = buildApps(2)

        composeRule.setContent {
            DotHomeTheme {
                HomeScreen(
                    uiState = LauncherUiState(
                        allApps = apps,
                        isLoadingApps = false,
                        isDefaultLauncher = true,
                        isHomeEditMode = true,
                        preferences = LauncherPreferences(
                            showClock = false,
                            doubleTapAction = HomeGestureAction.QUICK_SEARCH
                        )
                    ),
                    homeApps = emptyList(),
                    dockApps = apps,
                    workspace = WorkspaceSnapshot(
                        pages = listOf(HomePageModel(id = 1L, title = "Home", sortOrder = 0, items = emptyList())),
                        isLoaded = true
                    ),
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onAppTap = {},
                    onAppLongPress = {},
                    onClockTap = {},
                    onSwipeUp = { swipeUpCount++ },
                    onSwipeDown = { swipeDownCount++ },
                    onDoubleTapHome = { doubleTapCount++ },
                    onOpenDrawer = {},
                    onOpenSettings = {},
                    onOpenCustomize = { customizeCount++ },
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
                    onOpenWallpaperPicker = {}
                )
            }
        }

        composeRule.onNodeWithTag("home_gesture_surface").performTouchInput {
            swipeUp()
            swipeDown()
            doubleClick(Offset(width * 0.15f, height * 0.85f))
            longClick(Offset(width * 0.15f, height * 0.85f))
        }

        assertEquals(0, swipeUpCount)
        assertEquals(0, swipeDownCount)
        assertEquals(0, doubleTapCount)
        assertEquals(0, customizeCount)
    }
}
