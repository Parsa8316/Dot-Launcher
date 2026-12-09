package com.example

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.model.AppInfo
import com.example.model.HomeGestureAction
import com.example.model.LauncherPreferences
import com.example.model.LauncherUiState
import com.example.ui.components.DockOverflowDialog
import com.example.ui.components.GestureActionPickerContent
import com.example.ui.screens.HomeScreen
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
class DockOverflowComposeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sixApps = listOf(
        AppInfo("com.one", ".Main", "One", "one", 'O'),
        AppInfo("com.two", ".Main", "Two", "two", 'T'),
        AppInfo("com.three", ".Main", "Three", "three", 'T'),
        AppInfo("com.four", ".Main", "Four", "four", 'F'),
        AppInfo("com.five", ".Main", "Five", "five", 'F'),
        AppInfo("com.six", ".Main", "Six", "six", 'S')
    )

    @Test
    fun gestureActionPicker_rendersHonestNotificationSettingsLabelAndNote() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val enLabel = context.getString(R.string.gesture_action_open_notifications)
        val enNote = context.getString(R.string.gesture_action_open_notifications_note)

        composeRule.setContent {
            DotHomeTheme {
                GestureActionPickerContent(
                    title = "Swipe down",
                    selectedAction = HomeGestureAction.OPEN_NOTIFICATIONS,
                    onSelect = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText(enLabel).assertIsDisplayed()
        composeRule.onNodeWithText(enNote).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "fa-rIR-ldrtl-w360dp-h740dp")
    fun dockOverflowButtonAndDialog_workInPersianRtlAndLargeFontScale() {
        var openedOverflow = false
        var promotedKey: String? = null
        var movedHomeApp: AppInfo? = null
        var removedApp: AppInfo? = null

        composeRule.setContent {
            var showDialog by remember { mutableStateOf(false) }
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalDensity provides Density(density = 2f, fontScale = 1.5f)
            ) {
                DotHomeTheme {
                    HomeScreen(
                        uiState = LauncherUiState(
                            allApps = sixApps,
                            isLoadingApps = false,
                            isDefaultLauncher = true,
                            preferences = LauncherPreferences(
                                dockSlotCount = 3,
                                dockComponents = sixApps.map { it.componentKey }
                            )
                        ),
                        homeApps = emptyList(),
                        dockApps = sixApps,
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
                        onOpenDockOverflow = {
                            openedOverflow = true
                            showDialog = true
                        }
                    )
                    if (showDialog) {
                        DockOverflowDialog(
                            dockApps = sixApps,
                            visibleSlotCount = 3,
                            getCachedIcon = { null },
                            loadIcon = { null },
                            monochromeIcons = false,
                            iconPackKey = null,
                            onLaunchApp = {},
                            onMoveByDelta = { key, _ -> promotedKey = key },
                            onMoveToHome = { movedHomeApp = it },
                            onRemoveFromDock = { removedApp = it },
                            onDismiss = { showDialog = false }
                        )
                    }
                }
            }
        }

        // Visible Dock shows first 3, exposes overflow count button
        composeRule.onNodeWithTag("dock_app_com.one").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_app_com.three").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_overflow_button").assertIsDisplayed().performClick()
        assertTrue(openedOverflow)

        // Dialog opens with RTL + 1.5x font scale and all actions remain interactive
        composeRule.onNodeWithTag("dock_overflow_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("dock_overflow_move_earlier_com.two").performClick()
        assertEquals(sixApps[1].componentKey, promotedKey)
        composeRule.onNodeWithTag("dock_overflow_move_home_com.one").performClick()
        assertEquals(sixApps[0], movedHomeApp)
        composeRule.onNodeWithTag("dock_overflow_remove_com.one").performClick()
        assertEquals(sixApps[0], removedApp)
    }
}
