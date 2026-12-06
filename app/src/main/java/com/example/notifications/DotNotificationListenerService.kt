package com.example.notifications

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat

/**
 * Optional, privacy-preserving Android [NotificationListenerService] for Dot Launcher 1.5.
 *
 * Strictly observes ONLY `StatusBarNotification.packageName` and `StatusBarNotification.key`
 * to maintain an in-memory per-package dot presence map. Never inspects notification titles,
 * text, extras, actions, images, or contacts, and never persists notification data to disk.
 */
class DotNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        val entries = runCatching {
            activeNotifications.orEmpty()
                .filter(::shouldTrackForDot)
                .map { sbn -> sbn.packageName to sbn.key }
        }.getOrDefault(emptyList())
        NotificationDotStore.shared.replaceActiveNotifications(entries)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || !shouldTrackForDot(sbn)) return
        NotificationDotStore.shared.onNotificationPosted(
            packageName = sbn.packageName,
            notificationKey = sbn.key
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        NotificationDotStore.shared.onNotificationRemoved(
            packageName = sbn.packageName,
            notificationKey = sbn.key
        )
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationDotStore.shared.onListenerDisconnected()
    }

    private fun shouldTrackForDot(sbn: StatusBarNotification): Boolean {
        if (sbn.isOngoing) return false
        val flags = sbn.notification?.flags ?: 0
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return false
        return sbn.packageName != packageName
    }
}

object NotificationAccessHelper {

    fun isNotificationAccessGranted(context: Context): Boolean {
        return runCatching {
            NotificationManagerCompat.getEnabledListenerPackages(context.applicationContext)
                .contains(context.packageName)
        }.getOrDefault(false)
    }

    fun openNotificationListenerSettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
