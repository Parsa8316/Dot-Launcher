package com.dotlauncher.benchmark

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates an ART Baseline Profile covering Dot Launcher's critical startup, App Drawer,
 * and Settings hot paths.
 *
 * Requires an API 33+ physical device (or API 28+ rooted/userdebug device or emulator).
 * Uses fail-fast resource-ID selectors and verified screen transition & scroll postconditions
 * so an incomplete run cannot silently emit a sparse profile.
 *
 * Run on an eligible device:
 * `./gradlew :benchmark:connectedBenchmarkAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.dotlauncher.benchmark.BaselineProfileGenerator`
 *
 * Then copy the generated `baseline-prof.txt` into `app/src/main/baseline-prof.txt`
 * so `androidx.profileinstaller` compiles and bundles it into Release APKs.
 */
@RequiresApi(Build.VERSION_CODES.P)
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun generateLauncherBaselineProfile() {
        baselineProfileRule.collect(
            packageName = BenchmarkUiHelpers.TARGET_PACKAGE,
            includeInStartupProfile = true
        ) {
            pressHome()
            startActivityAndWait()
            BenchmarkUiHelpers.requireHomeScreenReady(device)

            // Critical User Journey 1: Open App Drawer, verify down/up scroll, return Home
            BenchmarkUiHelpers.openDrawerViaButtonAndVerify(device)
            BenchmarkUiHelpers.flingDownAndUpAndVerifyScroll(
                device = device,
                containerResIds = BenchmarkUiHelpers.DRAWER_SCROLLABLE_RES_IDS,
                description = "App Drawer scrollable apps container"
            )
            BenchmarkUiHelpers.pressBackAndVerifyHome(device)

            // Critical User Journey 2: Open Settings, verify down/up scroll, return Home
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
