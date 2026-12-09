package com.dotlauncher.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Macrobenchmarks measuring frame timing and jank across core Dot Launcher interactions:
 * 1. Opening and scrolling the App Drawer (grid/list + fast scroll)
 * 2. Navigating Settings and scrolling through preference cards
 * 3. Home workspace paging & customization sheet entry
 *
 * Run on a connected physical device:
 * `./gradlew :benchmark:connectedBenchmarkAndroidTest`
 */
@RunWith(AndroidJUnit4::class)
class LauncherInteractionBenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun openAndScrollAppDrawer() {
        benchmarkRule.measureRepeated(
            packageName = StartupBenchmark.TARGET_PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            iterations = 5,
            startupMode = StartupMode.WARM,
            compilationMode = CompilationMode.Partial()
        ) {
            startActivityAndWait()
            val drawerButton = device.wait(Until.findObject(By.res("open_drawer_button")), 3_000L)
                ?: device.findObject(By.descContains("drawer"))
            drawerButton?.click()
            device.waitForIdle()

            val drawerList = device.wait(Until.findObject(By.scrollable(true)), 3_000L)
            if (drawerList != null) {
                drawerList.setGestureMargin(device.displayWidth / 6)
                drawerList.fling(Direction.DOWN)
                device.waitForIdle()
                drawerList.fling(Direction.UP)
                device.waitForIdle()
            }
            device.pressBack()
            device.waitForIdle()
        }
    }

    @Test
    fun homePageAndSettingsNavigation() {
        benchmarkRule.measureRepeated(
            packageName = StartupBenchmark.TARGET_PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            iterations = 5,
            startupMode = StartupMode.WARM,
            compilationMode = CompilationMode.Partial()
        ) {
            startActivityAndWait()
            device.waitForIdle()

            // Exercise horizontal Home workspace swipe if multiple pages exist
            val width = device.displayWidth
            val height = device.displayHeight
            device.swipe((width * 0.85f).toInt(), height / 2, (width * 0.15f).toInt(), height / 2, 16)
            device.waitForIdle()
            device.swipe((width * 0.15f).toInt(), height / 2, (width * 0.85f).toInt(), height / 2, 16)
            device.waitForIdle()

            // Open Settings and scroll smoothly
            val settingsButton = device.wait(Until.findObject(By.res("home_settings_button")), 2_000L)
                ?: device.findObject(By.descContains("settings"))
            settingsButton?.click()
            device.waitForIdle()

            val settingsScroll = device.wait(Until.findObject(By.scrollable(true)), 2_000L)
            settingsScroll?.fling(Direction.DOWN)
            device.waitForIdle()
            device.pressBack()
            device.waitForIdle()
        }
    }
}
