package com.dotlauncher.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Macrobenchmarks measuring Cold and Warm startup latency for Dot Launcher
 * (`com.dotlauncher.app`) on physical devices.
 *
 * Each iteration asserts that the Home screen (`home_screen` and `open_drawer_button`)
 * actually rendered so startup failures or blocked recovery gates cannot pass silently.
 *
 * Run on a connected physical device:
 * `./gradlew :benchmark:connectedBenchmarkAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.dotlauncher.benchmark.StartupBenchmark`
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun startupColdCompilationNone() = measureStartup(
        startupMode = StartupMode.COLD,
        compilationMode = CompilationMode.None()
    )

    @Test
    fun startupColdCompilationPartial() = measureStartup(
        startupMode = StartupMode.COLD,
        compilationMode = CompilationMode.Partial()
    )

    @Test
    fun startupWarmCompilationPartial() = measureStartup(
        startupMode = StartupMode.WARM,
        compilationMode = CompilationMode.Partial()
    )

    private fun measureStartup(
        startupMode: StartupMode,
        compilationMode: CompilationMode
    ) {
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            iterations = 5,
            startupMode = startupMode,
            compilationMode = compilationMode
        ) {
            pressHome()
            startActivityAndWait()
            BenchmarkUiHelpers.requireHomeScreenReady(device)
        }
    }

    companion object {
        const val TARGET_PACKAGE = BenchmarkUiHelpers.TARGET_PACKAGE
    }
}
