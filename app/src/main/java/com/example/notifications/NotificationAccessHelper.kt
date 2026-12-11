package com.example.notifications

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.example.BuildConfig

/**
 * Helper for checking and opening Android Notification Access settings.
 *
 * In default sideloadable builds (`BuildConfig.NOTIFICATION_DOTS_SUPPORTED == false`),
 * `DotNotificationListenerService` is intentionally omitted from the manifest and DEX, so both
 * helpers fail closed (`false`) without prompting the user for an unavailable capability.
 */
object NotificationAccessHelper {

    fun isNotificationAccessGranted(context: Context): Boolean {
        if (!BuildConfig.NOTIFICATION_DOTS_SUPPORTED) return false
        return runCatching {
            NotificationManagerCompat.getEnabledListenerPackages(context.applicationContext)
                .contains(context.packageName)
        }.getOrDefault(false)
    }

    fun openNotificationListenerSettings(context: Context): Boolean {
        if (!BuildConfig.NOTIFICATION_DOTS_SUPPORTED) return false
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
