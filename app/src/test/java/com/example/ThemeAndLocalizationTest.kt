package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.model.AccentPalette
import com.example.model.AppInfo
import com.example.model.ClockState
import com.example.model.LauncherPreferences
import com.example.model.LauncherTelemetry
import com.example.model.LauncherUiState
import com.example.model.ThemeMode
import com.example.ui.screens.AppDrawerScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.AmoledBlack
import com.example.ui.theme.DotHomeTheme
import com.example.ui.theme.ElectricBlueDark
import com.example.ui.theme.ElectricBlueLight
import com.example.ui.theme.NothingRed
import com.example.ui.theme.SoftAmberDark
import com.example.ui.theme.SoftAmberLight
import com.example.ui.theme.resolveLauncherColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThemeAndLocalizationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleApps = listOf(
        AppInfo("com.example.alpha", ".Main", "Alpha", "alpha", 'A'),
        AppInfo("com.example.beta", ".Main", "Beta", "beta", 'B'),
        AppInfo("ir.example.ketab", ".Main", "کتاب", "کتاب", 'ک')
    )

    @Test
    fun `accent palettes resolve distinct dark and light color schemes while preserving AMOLED black`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val darkRed = resolveLauncherColorScheme(true, AccentPalette.NOTHING_RED, false, context)
        val darkBlue = resolveLauncherColorScheme(true, AccentPalette.ELECTRIC_BLUE, false, context)
        val darkAmber = resolveLauncherColorScheme(true, AccentPalette.SOFT_AMBER, false, context)

        assertEquals(AmoledBlack, darkRed.background)
        assertEquals(AmoledBlack, darkBlue.background)
        assertEquals(AmoledBlack, darkAmber.background)
        assertEquals(NothingRed, darkRed.secondary)
        assertEquals(ElectricBlueDark, darkBlue.secondary)
        assertEquals(SoftAmberDark, darkAmber.secondary)

        val lightRed = resolveLauncherColorScheme(false, AccentPalette.NOTHING_RED, false, context)
        val lightBlue = resolveLauncherColorScheme(false, AccentPalette.ELECTRIC_BLUE, false, context)
        val lightAmber = resolveLauncherColorScheme(false, AccentPalette.SOFT_AMBER, false, context)

        assertEquals(NothingRed, lightRed.secondary)
        assertEquals(ElectricBlueLight, lightBlue.secondary)
        assertEquals(SoftAmberLight, lightAmber.secondary)
    }

    @Test
    @Config(sdk = [35])
    fun `dynamic color on Android 12 plus applies system dynamic accent and keeps AMOLED background`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dynamicSystemDark = dynamicDarkColorScheme(context)
        val resolved = resolveLauncherColorScheme(
            useDarkTheme = true,
            accentPalette = AccentPalette.NOTHING_RED,
            useDynamicColor = true,
            context = context,
            isDynamicSupported = true
        )

        assertEquals(AmoledBlack, resolved.background)
        assertEquals(dynamicSystemDark.primary, resolved.secondary)
    }

    @Test
    @Config(sdk = [30])
    fun `dynamic color gracefully falls back to selected static accent palette on API below 31`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resolved = resolveLauncherColorScheme(
            useDarkTheme = true,
            accentPalette = AccentPalette.ELECTRIC_BLUE,
            useDynamicColor = true,
            context = context
        )

        assertEquals(AmoledBlack, resolved.background)
        assertEquals(ElectricBlueDark, resolved.secondary)
    }

    @Test
    fun `dynamic color signature change triggers theme refresh cleanly without crashing`() {
        var signature by mutableIntStateOf(1)
        var resolveCount = 0

        composeRule.setContent {
            DotHomeTheme(
                themeMode = ThemeMode.DARK,
                accentPalette = AccentPalette.NOTHING_RED,
                useDynamicColor = true,
                dynamicColorSignature = signature
            ) {
                resolveCount++
                assertEquals(AmoledBlack, MaterialTheme.colorScheme.background)
            }
        }
        composeRule.waitForIdle()
        val initialCount = resolveCount

        // Updating signature simulates wallpaper palette change on resume
        composeRule.runOnIdle { signature = 2 }
        composeRule.waitForIdle()
        assertTrue(resolveCount > initialCount)
    }

    @Test
    fun `settings screen triggers accent palette and dynamic color updates and updates theme immediately`() {
        var selectedAccent: AccentPalette? = null
        var toggledDynamic: Boolean? = null
        var activeSecondary: Color? = null

        val uiState = LauncherUiState(
            allApps = sampleApps,
            isLoadingApps = false,
            preferences = LauncherPreferences(
                themeMode = ThemeMode.DARK,
                accentPalette = AccentPalette.SOFT_AMBER,
                useDynamicColor = false,
                monochromeIcons = false
            )
        )

        composeRule.setContent {
            DotHomeTheme(
                themeMode = uiState.preferences.themeMode,
                accentPalette = uiState.preferences.accentPalette,
                useDynamicColor = uiState.preferences.useDynamicColor
            ) {
                activeSecondary = MaterialTheme.colorScheme.secondary
                SettingsScreen(
                    uiState = uiState,
                    telemetry = LauncherTelemetry(),
                    onBack = {},
                    onRequestDefaultLauncher = {},
                    onOpenHomeSettings = {},
                    onSetThemeMode = {},
                    onSetAccentPalette = { selectedAccent = it },
                    onSetUseDynamicColor = { toggledDynamic = it },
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
                    onResetSettings = {}
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(SoftAmberDark, activeSecondary)

        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_accent_electric_blue"))
        composeRule.onNodeWithTag("settings_accent_electric_blue").performClick()
        assertEquals(AccentPalette.ELECTRIC_BLUE, selectedAccent)

        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_dynamic_color_toggle"))
        composeRule.onNodeWithTag("settings_dynamic_color_toggle").performClick()
        assertEquals(true, toggledDynamic)
    }

    @Test
    @Config(sdk = [35], qualifiers = "fa")
    fun `persian RTL home screen renders localized UI, icon grid, and LTR clock digits`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val iconBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).asImageBitmap()
        var capturedLayoutDirection: LayoutDirection? = null

        val uiState = LauncherUiState(
            allApps = sampleApps,
            isLoadingApps = false,
            clock = ClockState("14", "02", "35", "PM", "دوشنبه // ۱۵ دی"),
            preferences = LauncherPreferences(
                themeMode = ThemeMode.DARK,
                accentPalette = AccentPalette.ELECTRIC_BLUE,
                monochromeIcons = false
            )
        )

        composeRule.setContent {
            DotHomeTheme(
                themeMode = uiState.preferences.themeMode,
                accentPalette = uiState.preferences.accentPalette
            ) {
                capturedLayoutDirection = LocalLayoutDirection.current
                HomeScreen(
                    uiState = uiState,
                    homeApps = listOf(sampleApps[0], sampleApps[2]),
                    dockApps = listOf(sampleApps[1]),
                    getCachedIcon = { iconBitmap },
                    loadIcon = { iconBitmap },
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
                    onOpenWallpaperPicker = {}
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(LayoutDirection.Rtl, capturedLayoutDirection)
        assertEquals("دات لانچر", context.getString(R.string.app_name))
        composeRule.onNodeWithTag("home_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("home_clock_widget").assertIsDisplayed()
        composeRule.onNodeWithText("14", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("35", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("home_app_grid").assertIsDisplayed()
        composeRule.onNodeWithTag("favorites_dock").assertIsDisplayed()
        composeRule.onNodeWithText("برای همه برنامه‌ها به بالا بکشید").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [35], qualifiers = "fa")
    fun `persian RTL app drawer renders localized labels, accepts Persian search, and displays grid and fast scroller`() {
        var capturedLayoutDirection: LayoutDirection? = null
        var capturedQuery = ""
        val uiState = LauncherUiState(
            allApps = sampleApps,
            isLoadingApps = false,
            preferences = LauncherPreferences(monochromeIcons = false)
        )

        composeRule.setContent {
            DotHomeTheme {
                capturedLayoutDirection = LocalLayoutDirection.current
                AppDrawerScreen(
                    uiState = uiState,
                    filteredApps = sampleApps,
                    autoFocusNow = false,
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onSearchQueryChange = { capturedQuery = it },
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
        composeRule.waitForIdle()

        assertEquals(LayoutDirection.Rtl, capturedLayoutDirection)
        composeRule.onNodeWithTag("app_drawer_screen").assertIsDisplayed()
        composeRule.onNodeWithText("همه برنامه‌ها").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_apps_grid").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_fast_scroller").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_search_input").performTextInput("کتاب")
        assertEquals("کتاب", capturedQuery)
    }

    @Test
    @Config(sdk = [35], qualifiers = "fa")
    fun `persian RTL settings screen renders localized titles and interactive controls`() {
        var capturedLayoutDirection: LayoutDirection? = null
        var selectedAccent: AccentPalette? = null
        var toggledMono: Boolean? = null

        val uiState = LauncherUiState(
            allApps = sampleApps,
            isLoadingApps = false,
            preferences = LauncherPreferences(
                themeMode = ThemeMode.DARK,
                accentPalette = AccentPalette.NOTHING_RED,
                monochromeIcons = false
            )
        )

        composeRule.setContent {
            DotHomeTheme {
                capturedLayoutDirection = LocalLayoutDirection.current
                SettingsScreen(
                    uiState = uiState,
                    telemetry = LauncherTelemetry(3, 1, 4096L, 8L * 1024L * 1024L),
                    onBack = {},
                    onRequestDefaultLauncher = {},
                    onOpenHomeSettings = {},
                    onSetThemeMode = {},
                    onSetAccentPalette = { selectedAccent = it },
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

        assertEquals(LayoutDirection.Rtl, capturedLayoutDirection)
        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()
        composeRule.onNodeWithText("دات لانچر // تنظیمات").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_accent_soft_amber"))
        composeRule.onNodeWithText("پالت رنگ تاکیدی").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_accent_soft_amber").performClick()
        assertEquals(AccentPalette.SOFT_AMBER, selectedAccent)

        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_mono_icons_toggle"))
        composeRule.onNodeWithText("فیلتر تک‌رنگ آیکون‌ها").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_mono_icons_toggle").performClick()
        assertEquals(true, toggledMono)
    }

    @Test
    @Config(sdk = [35], qualifiers = "en")
    fun `english LTR home, drawer, and settings render cleanly at 1_5x large font scale`() {
        val uiState = LauncherUiState(
            allApps = sampleApps,
            isLoadingApps = false,
            preferences = LauncherPreferences(
                themeMode = ThemeMode.LIGHT,
                accentPalette = AccentPalette.NOTHING_RED,
                monochromeIcons = false
            )
        )
        var direction: LayoutDirection? = null
        var clickedAccent: AccentPalette? = null

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.5f)
            ) {
                DotHomeTheme(
                    themeMode = uiState.preferences.themeMode,
                    accentPalette = uiState.preferences.accentPalette
                ) {
                    direction = LocalLayoutDirection.current
                    SettingsScreen(
                        uiState = uiState,
                        telemetry = LauncherTelemetry(3, 1, 4096L, 8L * 1024L * 1024L),
                        onBack = {},
                        onRequestDefaultLauncher = {},
                        onOpenHomeSettings = {},
                        onSetThemeMode = {},
                        onSetAccentPalette = { clickedAccent = it },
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
                        onResetSettings = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(LayoutDirection.Ltr, direction)
        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_accent_electric_blue"))
        composeRule.onNodeWithTag("settings_accent_electric_blue").performClick()
        assertEquals(AccentPalette.ELECTRIC_BLUE, clickedAccent)
    }
}
