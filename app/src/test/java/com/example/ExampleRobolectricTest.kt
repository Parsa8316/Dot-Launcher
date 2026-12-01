package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

    @Test
    fun `app name matches Dot Launcher`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Dot Launcher", appName)
    }

    @Test
    fun `manifest registers MainActivity as exported Android Home launcher`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager

        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
            setPackage(context.packageName)
        }

        val resolved = pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        assertTrue(
            "MainActivity must resolve ACTION_MAIN + CATEGORY_HOME + CATEGORY_DEFAULT",
            resolved.any { it.activityInfo.name == MainActivity::class.java.name }
        )

        val packageInfo = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS
        )

        val mainActivityInfo = packageInfo.activities?.firstOrNull {
            it.name == MainActivity::class.java.name
        }
        assertNotNull("MainActivity must exist in manifest", mainActivityInfo)
        assertTrue("MainActivity must be exported for Android 12+", mainActivityInfo!!.exported)
        assertEquals(
            "MainActivity should use singleTask launchMode",
            ActivityInfo.LAUNCH_SINGLE_TASK,
            mainActivityInfo.launchMode
        )

        // Verify ultra-low-battery architecture: zero background services declared
        val declaredServices = packageInfo.services?.toList().orEmpty()
        assertTrue(
            "Dot Launcher must not declare unnecessary background services",
            declaredServices.isEmpty()
        )

        // Verify required launcher permissions & zero network permission
        val requestedPermissions = packageInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(
            "QUERY_ALL_PACKAGES is required for launcher app discovery on Android 11+",
            "android.permission.QUERY_ALL_PACKAGES" in requestedPermissions
        )
        assertTrue(
            "REQUEST_DELETE_PACKAGES is required for app uninstall shortcut",
            "android.permission.REQUEST_DELETE_PACKAGES" in requestedPermissions
        )
        assertFalse(
            "INTERNET permission must remain stripped",
            "android.permission.INTERNET" in requestedPermissions
        )
    }
}
