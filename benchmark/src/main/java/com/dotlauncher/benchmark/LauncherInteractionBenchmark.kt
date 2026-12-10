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
 * 1. Opening App Drawer via trigger button, flinging down/up, and returning Home
 * 2. Opening App Drawer via vertical swipe-up gesture on `home_gesture_surface` and returning Home
 * 3. Opening Settings from Home, flinging through preference cards, and returning Home
 *
 * All interactions use locale-independent Compose `testTagsAsResourceId` selectors and fail fast
 * if any target element or screen transition postcondition is not satisfied.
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
            val drawerContainer = BenchmarkUiHelpers.openDrawerViaButtonAndVerify(device)
            BenchmarkUiHelpers.flingDownAndUp(device, drawerContainer)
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
            val settingsList = BenchmarkUiHelpers.openSettingsAndVerify(device)
            BenchmarkUiHelpers.flingDownAndUp(device, settingsList)
            BenchmarkUiHelpers.pressBackAndVerifyHome(device)
        }
    }
}
