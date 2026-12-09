package com.dotlauncher.benchmark

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates an ART Baseline Profile covering Dot Launcher's critical startup and
 * App Drawer hot paths. Requires an API 28+ rooted emulator or userdebug/rooted device.
 *
 * Run on an eligible device:
 * `./gradlew :benchmark:connectedBenchmarkAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.dotlauncher.benchmark.BaselineProfileGenerator`
 *
 * Then copy the generated `baseline-prof.txt` into `app/src/main/baseline-prof.txt`
 * so `androidx.profileinstaller` bundles and installs it with Release APKs.
 */
@RequiresApi(Build.VERSION_CODES.P)
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun generateLauncherBaselineProfile() {
        baselineProfileRule.collect(
            packageName = StartupBenchmark.TARGET_PACKAGE,
            includeInStartupProfile = true
        ) {
            pressHome()
            startActivityAndWait()
            device.waitForIdle()

            val drawerTrigger = device.wait(Until.findObject(By.descContains("drawer")), 2_000L)
            drawerTrigger?.click()
            device.waitForIdle()

            val scrollable = device.wait(Until.findObject(By.scrollable(true)), 2_000L)
            scrollable?.fling(Direction.DOWN)
            device.waitForIdle()
            scrollable?.fling(Direction.UP)
            device.waitForIdle()

            device.pressBack()
            device.waitForIdle()
        }
    }
}
