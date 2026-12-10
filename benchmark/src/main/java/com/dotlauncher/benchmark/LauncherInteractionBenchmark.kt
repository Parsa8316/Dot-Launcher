package com.dotlauncher.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Macrobenchmarks measuring frame timing and jank across core Dot Launcher interactions:
 * 1. Opening App Drawer via trigger button, verifying real down/up scrolling, and returning Home
 * 2. Opening App Drawer via vertical swipe-up gesture on `home_gesture_surface` and returning Home
 * 3. Horizontal Home workspace paging across >= 2 pages with verified forward & reverse transitions
 * 4. Opening Settings from Home, verifying real down/up scrolling, and returning Home
 *
 * All interactions use locale-independent Compose `testTagsAsResourceId` selectors and fail fast
 * if any target element, page transition, or scroll postcondition is not satisfied.
 *
 * Run on a connected physical device:
 * `./gradlew :benchmark:connectedBenchmarkAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.dotlauncher.benchmark.LauncherInteractionBenchmark`
 */
@RunWith(AndroidJUnit4::class)
class LauncherInteractionBenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun openAndScrollAppDrawer() {
        benchmarkRule.measureRepeated(
            packageName = BenchmarkUiHelpers.TARGET_PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            iterations = 5,
            startupMode = StartupMode.WARM,
            compilationMode = CompilationMode.Partial(),
            setupBlock = {
                startActivityAndWait()
                BenchmarkUiHelpers.requireHomeScreenReady(device)
            }
        ) {
            BenchmarkUiHelpers.openDrawerViaButtonAndVerify(device)
            BenchmarkUiHelpers.flingDownAndUpAndVerifyScroll(
                device = device,
                containerResIds = BenchmarkUiHelpers.DRAWER_SCROLLABLE_RES_IDS,
                description = "App Drawer scrollable apps container"
            )
            BenchmarkUiHelpers.pressBackAndVerifyHome(device)
        }
    }

    @Test
    fun swipeUpGestureToAppDrawer() {
        benchmarkRule.measureRepeated(
            packageName = BenchmarkUiHelpers.TARGET_PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            iterations = 5,
            startupMode = StartupMode.WARM,
            compilationMode = CompilationMode.Partial(),
            setupBlock = {
                startActivityAndWait()
                BenchmarkUiHelpers.requireHomeScreenReady(device)
            }
        ) {
            BenchmarkUiHelpers.openDrawerViaSwipeUpAndVerify(device)
            BenchmarkUiHelpers.pressBackAndVerifyHome(device)
        }
    }

    @Test
    fun horizontalHomePageSwipe() {
        benchmarkRule.measureRepeated(
            packageName = BenchmarkUiHelpers.TARGET_PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            iterations = 5,
            startupMode = StartupMode.WARM,
            compilationMode = CompilationMode.Partial(),
            setupBlock = {
                startActivityAndWait()
                // Deterministically ensure >= 2 Home pages and reset to Page 0 outside measurement
                BenchmarkUiHelpers.ensureAtLeastTwoHomePagesAndResetToFirstPage(device)
            }
        ) {
            BenchmarkUiHelpers.swipeHorizontalHomePagesAndVerify(device)
        }
    }

    @Test
    fun navigateAndScrollSettings() {
        benchmarkRule.measureRepeated(
            packageName = BenchmarkUiHelpers.TARGET_PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            iterations = 5,
            startupMode = StartupMode.WARM,
            compilationMode = CompilationMode.Partial(),
            setupBlock = {
                startActivityAndWait()
                BenchmarkUiHelpers.requireHomeScreenReady(device)
            }
        ) {
            BenchmarkUiHelpers.openSettingsAndVerify(device)
            BenchmarkUiHelpers.flingDownAndUpAndVerifyScroll(
                device = device,
                containerResIds = BenchmarkUiHelpers.SETTINGS_SCROLLABLE_RES_IDS,
                description = "Settings LazyColumn"
            )
            BenchmarkUiHelpers.pressBackAndVerifyHome(device)
        }
    }
}
