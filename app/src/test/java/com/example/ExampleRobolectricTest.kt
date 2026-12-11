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

        // Verify default sideloadable builds declare zero custom background/listener services
        // (only Room's unused non-exported library service may be present).
        val declaredServices = packageInfo.services?.toList().orEmpty()
        val allowedServiceNames = setOf(
            "androidx.room.MultiInstanceInvalidationService"
        )
        assertTrue(
            "Unexpected background or listener services declared: ${declaredServices.map { it.name }}",
            declaredServices.all { it.name in allowedServiceNames }
        )
        assertFalse(
            "DotNotificationListenerService must NOT be declared in default sideloadable builds",
            declaredServices.any { it.name.contains("DotNotificationListenerService") }
        )
        assertFalse(
            "No service may require BIND_NOTIFICATION_LISTENER_SERVICE or BIND_ACCESSIBILITY_SERVICE",
            declaredServices.any {
                it.permission == "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" ||
                    it.permission == "android.permission.BIND_ACCESSIBILITY_SERVICE"
            }
        )

        // Verify required launcher permissions & zero sensitive/network/storage permissions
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
        assertFalse(
            "ACCESS_NETWORK_STATE permission must remain stripped",
            "android.permission.ACCESS_NETWORK_STATE" in requestedPermissions
        )
        assertFalse(
            "Sensitive NotificationListener, SMS, and Accessibility permissions must not be requested",
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" in requestedPermissions ||
                "android.permission.READ_SMS" in requestedPermissions ||
                "android.permission.RECEIVE_SMS" in requestedPermissions ||
                "android.permission.SEND_SMS" in requestedPermissions ||
                "android.permission.BIND_ACCESSIBILITY_SERVICE" in requestedPermissions
        )
        assertFalse(
            "POST_NOTIFICATIONS is not requested by default builds",
            "android.permission.POST_NOTIFICATIONS" in requestedPermissions
        )
        assertFalse(
            "Storage permissions must not be requested (SAF is used for Backup/Restore)",
            "android.permission.READ_EXTERNAL_STORAGE" in requestedPermissions ||
                "android.permission.WRITE_EXTERNAL_STORAGE" in requestedPermissions ||
                "android.permission.READ_MEDIA_IMAGES" in requestedPermissions
        )
    }
}
