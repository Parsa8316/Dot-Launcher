package com.dotlauncher.benchmark

import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/**
 * Deterministic, locale-independent UiAutomator helpers for Dot Launcher benchmarks and
 * Baseline Profile generation.
 *
 * Design rules:
 * - Selectors strictly target Compose `testTag`s exposed via `testTagsAsResourceId = true`
 *   in `LauncherRoot` and `StartupRecoveryOverlay` (no English-only content descriptions).
 * - Every lookup is fail-fast: missing elements or unmet screen transition postconditions
 *   throw [AssertionError] immediately instead of silently skipping via nullable calls.
 */
internal object BenchmarkUiHelpers {

    const val TARGET_PACKAGE = "com.dotlauncher.app"

    const val RES_HOME_SCREEN = "home_screen"
    const val RES_HOME_GESTURE_SURFACE = "home_gesture_surface"
    const val RES_OPEN_DRAWER_BUTTON = "open_drawer_button"
    const val RES_HOME_SETTINGS_BUTTON = "home_settings_button"

    const val RES_APP_DRAWER_SCREEN = "app_drawer_screen"
    const val RES_DRAWER_SEARCH_INPUT = "drawer_search_input"
    const val RES_DRAWER_APPS_GRID = "drawer_apps_grid"
    const val RES_DRAWER_APPS_LIST = "drawer_apps_list"

    const val RES_SETTINGS_SCREEN = "settings_screen"
    const val RES_SETTINGS_LIST = "settings_list"

    const val RES_RECOVERY_BLOCKED_SCREEN = "startup_recovery_blocked_screen"

    private const val DEFAULT_TIMEOUT_MS = 5_000L
    private const val POLL_INTERVAL_MS = 100L

    fun findByResourceId(device: UiDevice, resId: String): UiObject2? {
        return device.findObject(By.res(resId))
            ?: device.findObject(By.res(TARGET_PACKAGE, resId))
    }

    fun requireResource(
        device: UiDevice,
        resId: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        description: String = resId
    ): UiObject2 {
        val found = device.wait(Until.findObject(By.res(resId)), timeoutMs)
            ?: device.findObject(By.res(TARGET_PACKAGE, resId))
        if (found != null) return found

        val blocked = findByResourceId(device, RES_RECOVERY_BLOCKED_SCREEN) != null
        val recoveryHint = if (blocked) {
            " Startup recovery blocked overlay ('$RES_RECOVERY_BLOCKED_SCREEN') is currently displayed."
        } else {
            ""
        }
        throw AssertionError(
            "Required UI element '$description' (resId='$resId') was not found within ${timeoutMs}ms " +
                "(foregroundPackage='${device.currentPackageName}').$recoveryHint"
        )
    }

    fun requireAnyResource(
        device: UiDevice,
        resIds: List<String>,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        description: String
    ): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            for (resId in resIds) {
                val found = findByResourceId(device, resId)
                if (found != null) return found
            }
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        throw AssertionError(
            "None of the expected UI elements for '$description' (${resIds.joinToString()}) " +
                "appeared within ${timeoutMs}ms (foregroundPackage='${device.currentPackageName}')."
        )
    }

    /**
     * Verifies that Dot Launcher's Home screen rendered completely and is interactive.
     */
    fun requireHomeScreenReady(
        device: UiDevice,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ) {
        requireResource(device, RES_HOME_SCREEN, timeoutMs, "Home screen root")
        requireResource(device, RES_OPEN_DRAWER_BUTTON, timeoutMs, "Open App Drawer button")
        device.waitForIdle()
    }

    /**
     * Opens App Drawer via the bottom drawer trigger, asserts Drawer postconditions,
     * and returns the active scrollable apps container (Grid or List).
     */
    fun openDrawerViaButtonAndVerify(
        device: UiDevice,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): UiObject2 {
        val drawerButton = requireResource(
            device = device,
            resId = RES_OPEN_DRAWER_BUTTON,
            timeoutMs = timeoutMs,
            description = "Open App Drawer button"
        )
        drawerButton.click()
        device.waitForIdle()
        return verifyAppDrawerVisible(device, timeoutMs)
    }

    /**
     * Opens App Drawer by performing a real vertical swipe-up gesture on `home_gesture_surface`
     * and asserts that App Drawer becomes visible.
     */
    fun openDrawerViaSwipeUpAndVerify(
        device: UiDevice,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): UiObject2 {
        val gestureSurface = requireResource(
            device = device,
            resId = RES_HOME_GESTURE_SURFACE,
            timeoutMs = timeoutMs,
            description = "Home gesture surface"
        )
        val bounds = gestureSurface.visibleBounds
        if (bounds.height() < 120 || bounds.width() < 80) {
            throw AssertionError(
                "Home gesture surface bounds too small to perform swipe-up gesture: $bounds"
            )
        }
        val centerX = bounds.centerX()
        val startY = bounds.top + (bounds.height() * 0.78f).toInt()
        val endY = bounds.top + (bounds.height() * 0.22f).toInt()
        val swiped = device.swipe(centerX, startY, centerX, endY, 16)
        if (!swiped) {
            throw AssertionError("Failed to inject vertical swipe-up gesture on Home gesture surface.")
        }
        device.waitForIdle()
        return verifyAppDrawerVisible(device, timeoutMs)
    }

    fun verifyAppDrawerVisible(
        device: UiDevice,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): UiObject2 {
        requireResource(device, RES_APP_DRAWER_SCREEN, timeoutMs, "App Drawer screen root")
        requireResource(device, RES_DRAWER_SEARCH_INPUT, timeoutMs, "App Drawer search field")
        return requireAnyResource(
            device = device,
            resIds = listOf(RES_DRAWER_APPS_GRID, RES_DRAWER_APPS_LIST),
            timeoutMs = timeoutMs,
            description = "App Drawer scrollable app container (grid or list)"
        )
    }

    /**
     * Opens Settings from Home top bar, asserts Settings screen & list postconditions,
     * and returns the scrollable `settings_list` container.
     */
    fun openSettingsAndVerify(
        device: UiDevice,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): UiObject2 {
        val settingsButton = requireResource(
            device = device,
            resId = RES_HOME_SETTINGS_BUTTON,
            timeoutMs = timeoutMs,
            description = "Home Settings button"
        )
        settingsButton.click()
        device.waitForIdle()

        requireResource(device, RES_SETTINGS_SCREEN, timeoutMs, "Settings screen root")
        return requireResource(device, RES_SETTINGS_LIST, timeoutMs, "Settings LazyColumn")
    }

    /**
     * Scrolls a verified container down and back up using safe gesture margins to avoid
     * Android 15 system edge-back gesture zones.
     */
    fun flingDownAndUp(device: UiDevice, scrollable: UiObject2) {
        scrollable.setGestureMargin(device.displayWidth / 5)
        scrollable.fling(Direction.DOWN)
        device.waitForIdle()
        scrollable.fling(Direction.UP)
        device.waitForIdle()
    }

    /**
     * Navigates back via system Back and verifies that Home screen is restored.
     */
    fun pressBackAndVerifyHome(
        device: UiDevice,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ) {
        device.pressBack()
        device.waitForIdle()
        requireHomeScreenReady(device, timeoutMs)
    }
}
