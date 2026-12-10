package com.dotlauncher.benchmark

import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/**
 * Deterministic, locale-independent UiAutomator helpers for Dot Launcher benchmarks and
 * Baseline Profile generation.
 *
 * Design rules:
 * - Selectors strictly target Compose `testTag`s exposed via `testTagsAsResourceId = true`
 *   in `LauncherRoot`, `StartupRecoveryOverlay`, `HomeCustomizeSheet`, and `PageManagerSheet`.
 * - Every lookup and state transition is fail-fast: missing elements, no-op page swipes,
 *   or no-op scrolls throw [AssertionError] immediately instead of silently passing.
 */
internal object BenchmarkUiHelpers {

    const val TARGET_PACKAGE = "com.dotlauncher.app"

    const val RES_HOME_SCREEN = "home_screen"
    const val RES_HOME_GESTURE_SURFACE = "home_gesture_surface"
    const val RES_HOME_WORKSPACE_PAGER = "home_workspace_pager"
    const val RES_HOME_PAGE_INDICATOR = "home_page_indicator"
    const val RES_HOME_PAGE_DOT_0 = "home_page_dot_0"
    const val RES_HOME_PAGE_DOT_1 = "home_page_dot_1"
    const val RES_HOME_CUSTOMIZE_BUTTON = "home_customize_button"
    const val RES_CUSTOMIZE_MANAGE_PAGES_BUTTON = "customize_manage_pages_button"
    const val RES_PAGE_MANAGER_SHEET = "page_manager_sheet"
    const val RES_PAGE_CREATE_BUTTON = "page_create_button"
    const val RES_OPEN_DRAWER_BUTTON = "open_drawer_button"
    const val RES_HOME_SETTINGS_BUTTON = "home_settings_button"

    const val RES_APP_DRAWER_SCREEN = "app_drawer_screen"
    const val RES_DRAWER_SEARCH_INPUT = "drawer_search_input"
    const val RES_DRAWER_APPS_GRID = "drawer_apps_grid"
    const val RES_DRAWER_APPS_LIST = "drawer_apps_list"

    const val RES_SETTINGS_SCREEN = "settings_screen"
    const val RES_SETTINGS_LIST = "settings_list"

    const val RES_RECOVERY_BLOCKED_SCREEN = "startup_recovery_blocked_screen"

    val DRAWER_SCROLLABLE_RES_IDS = listOf(RES_DRAWER_APPS_GRID, RES_DRAWER_APPS_LIST)
    val SETTINGS_SCROLLABLE_RES_IDS = listOf(RES_SETTINGS_LIST)

    private const val DEFAULT_TIMEOUT_MS = 5_000L
    private const val POLL_INTERVAL_MS = 100L
    private val NON_EMPTY_PATTERN: Pattern = Pattern.compile(".+")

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
     * Deterministic setup helper (intended for `setupBlock`, outside measured sections):
     * ensures the Home workspace has at least two pages (`home_page_dot_0` and `home_page_dot_1`)
     * and resets the active page to Page 0 so horizontal paging benchmarks never measure a no-op
     * single-page swipe.
     */
    fun ensureAtLeastTwoHomePagesAndResetToFirstPage(
        device: UiDevice,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ) {
        requireHomeScreenReady(device, timeoutMs)

        if (findByResourceId(device, RES_HOME_PAGE_DOT_1) == null) {
            val customizeButton = requireResource(
                device = device,
                resId = RES_HOME_CUSTOMIZE_BUTTON,
                timeoutMs = timeoutMs,
                description = "Home Customize button"
            )
            customizeButton.click()
            device.waitForIdle()

            val managePagesButton = requireResource(
                device = device,
                resId = RES_CUSTOMIZE_MANAGE_PAGES_BUTTON,
                timeoutMs = timeoutMs,
                description = "Customize -> Manage Pages button"
            )
            managePagesButton.click()
            device.waitForIdle()

            requireResource(
                device = device,
                resId = RES_PAGE_MANAGER_SHEET,
                timeoutMs = timeoutMs,
                description = "Page Manager sheet"
            )
            val createPageButton = requireResource(
                device = device,
                resId = RES_PAGE_CREATE_BUTTON,
                timeoutMs = timeoutMs,
                description = "Page Manager Add Page button"
            )
            createPageButton.click()
            device.waitForIdle()

            // Dismiss Page Manager sheet back to Home screen
            device.pressBack()
            device.waitForIdle()
            requireHomeScreenReady(device, timeoutMs)
        }

        // Verify at least 2 page indicators exist before proceeding
        requireResource(device, RES_HOME_PAGE_INDICATOR, timeoutMs, "Home page indicator strip")
        val dot0 = requireResource(device, RES_HOME_PAGE_DOT_0, timeoutMs, "Home page 0 indicator")
        requireResource(device, RES_HOME_PAGE_DOT_1, timeoutMs, "Home page 1 indicator")

        if (!dot0.isSelected) {
            dot0.click()
            device.waitForIdle()
            waitUntilPageSelected(device, expectedPageIndex = 0, timeoutMs = timeoutMs)
        }

        // Confirm starting invariant: Page 0 active, Page 1 inactive
        assertPageSelectionState(device, expectedActiveIndex = 0, expectedInactiveIndex = 1)
    }

    /**
     * Performs a real horizontal swipe on `home_workspace_pager` from Page 0 to Page 1, verifies
     * that the active page indicator actually changed to Page 1, then performs the reverse swipe
     * and verifies that Page 0 is restored. Handles both LTR and RTL layout directions.
     */
    fun swipeHorizontalHomePagesAndVerify(
        device: UiDevice,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ) {
        // Precondition: workspace must have >= 2 pages and start on Page 0
        val dot0 = requireResource(device, RES_HOME_PAGE_DOT_0, timeoutMs, "Home page 0 indicator")
        val dot1 = requireResource(device, RES_HOME_PAGE_DOT_1, timeoutMs, "Home page 1 indicator")
        assertPageSelectionState(device, expectedActiveIndex = 0, expectedInactiveIndex = 1)

        val pager = requireResource(
            device = device,
            resId = RES_HOME_WORKSPACE_PAGER,
            timeoutMs = timeoutMs,
            description = "Home workspace HorizontalPager"
        )
        val bounds = pager.visibleBounds
        if (bounds.width() < 160 || bounds.height() < 80) {
            throw AssertionError(
                "Home workspace pager bounds too small to perform horizontal swipe: $bounds"
            )
        }

        // Detect layout direction from indicator ordering so horizontal swipe works in LTR and RTL
        val isRtl = dot0.visibleBounds.centerX() > dot1.visibleBounds.centerX()
        val y = bounds.centerY()
        val rightX = bounds.left + (bounds.width() * 0.80f).toInt()
        val leftX = bounds.left + (bounds.width() * 0.20f).toInt()
        val forwardStartX = if (isRtl) leftX else rightX
        val forwardEndX = if (isRtl) rightX else leftX

        // Forward swipe: Page 0 -> Page 1
        val swipedForward = device.swipe(forwardStartX, y, forwardEndX, y, 16)
        if (!swipedForward) {
            throw AssertionError("Failed to inject forward horizontal swipe on Home workspace pager.")
        }
        device.waitForIdle()
        waitUntilPageSelected(device, expectedPageIndex = 1, timeoutMs = timeoutMs)
        assertPageSelectionState(device, expectedActiveIndex = 1, expectedInactiveIndex = 0)

        // Reverse swipe: Page 1 -> Page 0
        val swipedBack = device.swipe(forwardEndX, y, forwardStartX, y, 16)
        if (!swipedBack) {
            throw AssertionError("Failed to inject reverse horizontal swipe on Home workspace pager.")
        }
        device.waitForIdle()
        waitUntilPageSelected(device, expectedPageIndex = 0, timeoutMs = timeoutMs)
        assertPageSelectionState(device, expectedActiveIndex = 0, expectedInactiveIndex = 1)
    }

    private fun waitUntilPageSelected(
        device: UiDevice,
        expectedPageIndex: Int,
        timeoutMs: Long
    ) {
        val targetResId = if (expectedPageIndex == 0) RES_HOME_PAGE_DOT_0 else RES_HOME_PAGE_DOT_1
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val dot = findByResourceId(device, targetResId)
            if (dot != null && dot.isSelected) {
                return
            }
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        val dot0Selected = findByResourceId(device, RES_HOME_PAGE_DOT_0)?.isSelected
        val dot1Selected = findByResourceId(device, RES_HOME_PAGE_DOT_1)?.isSelected
        throw AssertionError(
            "Home workspace page transition failed: expected page index $expectedPageIndex to become " +
                "selected within ${timeoutMs}ms (dot0.isSelected=$dot0Selected, dot1.isSelected=$dot1Selected)."
        )
    }

    private fun assertPageSelectionState(
        device: UiDevice,
        expectedActiveIndex: Int,
        expectedInactiveIndex: Int
    ) {
        val activeRes = if (expectedActiveIndex == 0) RES_HOME_PAGE_DOT_0 else RES_HOME_PAGE_DOT_1
        val inactiveRes = if (expectedInactiveIndex == 0) RES_HOME_PAGE_DOT_0 else RES_HOME_PAGE_DOT_1
        val activeDot = requireResource(device, activeRes, description = "Active page $expectedActiveIndex dot")
        val inactiveDot = requireResource(device, inactiveRes, description = "Inactive page $expectedInactiveIndex dot")
        if (!activeDot.isSelected || inactiveDot.isSelected) {
            throw AssertionError(
                "Unexpected Home page selection state: expected page $expectedActiveIndex selected " +
                    "and page $expectedInactiveIndex unselected, but got " +
                    "page$expectedActiveIndex.isSelected=${activeDot.isSelected}, " +
                    "page$expectedInactiveIndex.isSelected=${inactiveDot.isSelected}."
            )
        }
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
            resIds = DRAWER_SCROLLABLE_RES_IDS,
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
     * Flings a scrollable container down and back up using safe horizontal gesture margins
     * (staying clear of Android 15 system edge-back zones) and verifies via visible descendant
     * content signatures that the viewport actually scrolled in both directions.
     *
     * Fails fast if no scroll occurs (e.g., container is non-scrollable or has too few items
     * to overflow a single viewport) instead of silently passing a no-op fling.
     */
    fun flingDownAndUpAndVerifyScroll(
        device: UiDevice,
        containerResIds: List<String>,
        description: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ) {
        val beforeContainer = requireAnyResource(device, containerResIds, timeoutMs, description)
        val beforeSignature = captureVisibleContentSignature(beforeContainer)
        if (beforeSignature.isEmpty()) {
            throw AssertionError(
                "Scroll verification failed for '$description': no visible content nodes found prior to scroll."
            )
        }

        beforeContainer.setGestureMargin(device.displayWidth / 5)
        beforeContainer.fling(Direction.DOWN)
        device.waitForIdle()

        val afterDownContainer = requireAnyResource(device, containerResIds, timeoutMs, description)
        val afterDownSignature = captureVisibleContentSignature(afterDownContainer)
        if (afterDownSignature.isEmpty() || afterDownSignature == beforeSignature) {
            throw AssertionError(
                "Scroll verification failed for '$description': visible viewport content did not change " +
                    "after fling(Direction.DOWN) (first='${beforeSignature.firstOrNull()}', " +
                    "last='${beforeSignature.lastOrNull()}', itemCount=${beforeSignature.size}). " +
                    "Verify the container has enough content to scroll."
            )
        }

        afterDownContainer.setGestureMargin(device.displayWidth / 5)
        afterDownContainer.fling(Direction.UP)
        device.waitForIdle()

        val afterUpContainer = requireAnyResource(device, containerResIds, timeoutMs, description)
        val afterUpSignature = captureVisibleContentSignature(afterUpContainer)
        if (afterUpSignature.isEmpty() || afterUpSignature == afterDownSignature) {
            throw AssertionError(
                "Scroll verification failed for '$description': visible viewport content did not change " +
                    "after reverse fling(Direction.UP) (afterDownFirst='${afterDownSignature.firstOrNull()}', " +
                    "afterDownLast='${afterDownSignature.lastOrNull()}')."
            )
        }
    }

    /**
     * Captures a coordinate-free ordered signature of currently visible descendant resource IDs
     * and text labels within a Compose scrollable container so viewport movement can be verified
     * reliably across screen sizes, densities, and locales.
     */
    private fun captureVisibleContentSignature(container: UiObject2): List<String> {
        val selfRes = container.resourceName
        val signature = LinkedHashSet<String>()

        container.findObjects(By.res(NON_EMPTY_PATTERN)).forEach { node ->
            val res = node.resourceName
            if (!res.isNullOrBlank() && res != selfRes) {
                signature.add("res:$res")
            }
        }
        container.findObjects(By.text(NON_EMPTY_PATTERN)).forEach { node ->
            val txt = node.text
            if (!txt.isNullOrBlank()) {
                signature.add("txt:$txt")
            }
        }
        return signature.toList()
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
