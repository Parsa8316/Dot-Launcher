package com.example

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.example.model.AppInfo
import com.example.model.LauncherPreferences
import com.example.model.LauncherTelemetry
import com.example.model.LauncherUiState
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
@Config(sdk = [35])
class LauncherComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleApps = listOf(
        AppInfo("com.example.alpha", ".Main", "Alpha", "alpha", 'A'),
        AppInfo("com.example.beta", ".Main", "Beta", "beta", 'B'),
        AppInfo("com.example.gamma", ".Main", "Gamma", "gamma", 'G')
    )

    @Test
    fun `home screen renders colorful bitmap and fallback icons without crashing and launches app on tap`() {
        val alphaIcon = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888).asImageBitmap()
        var launchedApp: AppInfo? = null
        var drawerOpened = false

        val uiState = LauncherUiState(
            allApps = sampleApps,
            isLoadingApps = false,
            preferences = LauncherPreferences(monochromeIcons = false)
        )

        composeRule.setContent {
            DotHomeTheme {
                HomeScreen(
                    uiState = uiState,
                    homeApps = listOf(sampleApps[0], sampleApps[1]),
                    dockApps = listOf(sampleApps[2]),
                    getCachedIcon = { key -> if (key == sampleApps[0].componentKey) alphaIcon else null },
                    loadIcon = { app -> if (app.packageName == sampleApps[0].packageName) alphaIcon else null },
                    onAppTap = { launchedApp = it },
                    onAppLongPress = {},
                    onClockTap = {},
                    onSwipeUp = {},
                    onSwipeDown = {},
                    onOpenDrawer = { drawerOpened = true },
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
        composeRule.waitForIdle()

        // Loaded icon renders bitmap; missing icon renders deterministic fallback safely
        composeRule.onNodeWithTag("icon_bitmap_com.example.alpha", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("icon_fallback_com.example.beta", useUnmergedTree = true).assertIsDisplayed()

        // Tapping pinned app launches it
        composeRule.onNodeWithTag("home_app_com.example.alpha").performClick()
        assertEquals("com.example.alpha", launchedApp?.packageName)

        // Tapping dot-matrix drawer button opens App Drawer
        composeRule.onNodeWithTag("open_drawer_button").performClick()
        assertTrue(drawerOpened)
    }

    @Test
    fun `app drawer shows error state with working retry button instead of empty state`() {
        var retried = false
        val errorState = LauncherUiState(
            allApps = emptyList(),
            isLoadingApps = false,
            appDiscoveryError = "PackageManager unavailable"
        )

        composeRule.setContent {
            DotHomeTheme {
                AppDrawerScreen(
                    uiState = errorState,
                    filteredApps = emptyList(),
                    autoFocusNow = false,
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onSearchQueryChange = {},
                    onSelectSectionLetter = {},
                    onToggleDrawerLayout = {},
                    onRetryDiscovery = { retried = true },
                    onAppTap = {},
                    onAppLongPress = {},
                    onOpenSettings = {},
                    onBack = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("drawer_error_state").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_retry_button").performClick()
        assertTrue("Retry button must invoke onRetryDiscovery", retried)
    }

    @Test
    fun `app drawer search input updates query and launches tapped app`() {
        var latestQuery = ""
        var launched: AppInfo? = null
        val uiState = LauncherUiState(
            allApps = sampleApps,
            isLoadingApps = false,
            preferences = LauncherPreferences(monochromeIcons = false)
        )

        composeRule.setContent {
            DotHomeTheme {
                AppDrawerScreen(
                    uiState = uiState,
                    filteredApps = sampleApps,
                    autoFocusNow = false,
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onSearchQueryChange = { latestQuery = it },
                    onSelectSectionLetter = {},
                    onToggleDrawerLayout = {},
                    onRetryDiscovery = {},
                    onAppTap = { launched = it },
                    onAppLongPress = {},
                    onOpenSettings = {},
                    onBack = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("drawer_search_input").performTextInput("beta")
        assertEquals("beta", latestQuery)

        composeRule.onNodeWithTag("drawer_app_com.example.beta").performClick()
        assertEquals("com.example.beta", launched?.packageName)
    }

    @Test
    fun `settings screen renders telemetry and toggles monochrome preference`() {
        var toggledMono: Boolean? = null
        val uiState = LauncherUiState(
            allApps = sampleApps,
            isLoadingApps = false,
            preferences = LauncherPreferences(monochromeIcons = false)
        )
        val telemetry = LauncherTelemetry(
            installedAppCount = 3,
            cachedIconCount = 2,
            iconCacheBytes = 64L * 1024L,
            iconCacheBudgetBytes = 8L * 1024L * 1024L
        )

        composeRule.setContent {
            DotHomeTheme {
                SettingsScreen(
                    uiState = uiState,
                    telemetry = telemetry,
                    onBack = {},
                    onRequestDefaultLauncher = {},
                    onOpenHomeSettings = {},
                    onSetThemeMode = {},
                    onSetAccentPalette = {},
                    onSetUseDynamicColor = {},
                    onSetShowWallpaper = {},
                    onOpenWallpaperPicker = {},
                    onSetMonochromeIcons = { toggledMono = it },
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
                    onResetSettings = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_mono_icons_toggle"))
        composeRule.onNodeWithTag("settings_mono_icons_toggle").performClick()
        assertEquals(true, toggledMono)

        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_telemetry_card"))
        composeRule.onNodeWithTag("settings_telemetry_card").assertIsDisplayed()
    }
}
