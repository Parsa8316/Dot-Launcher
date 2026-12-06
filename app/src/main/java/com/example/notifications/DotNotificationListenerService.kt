package com.example.notifications

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat

/**
 * Optional, privacy-preserving Android [NotificationListenerService] for Dot Launcher.
 *
 * Privacy & battery guarantees:
 * - Fast-path ignores all incoming callbacks whenever [NotificationDotStore.shared] is disabled,
 *   retaining zero notification metadata in memory.
 * - Registers an [ActiveNotificationSnapshotProvider] while connected so enabling Notification Dots
 *   at runtime immediately synchronizes active unread alerts without restarting the service or polling.
 * - Strictly observes ONLY `StatusBarNotification.packageName` and `StatusBarNotification.key`
 *   (plus ongoing / group-summary flags for filtering). Never reads, stores, or logs notification
 *   titles, text, extras, actions, images, or contacts.
 */
class DotNotificationListenerService : NotificationListenerService() {

    private val snapshotProvider = ActiveNotificationSnapshotProvider {
        captureActiveNotificationKeys()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationDotStore.shared.attachActiveSnapshotProvider(snapshotProvider)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (!NotificationDotStore.shared.isEnabled()) return
        if (sbn == null || !shouldTrackForDot(sbn)) return
        NotificationDotStore.shared.onNotificationPosted(
            packageName = sbn.packageName,
            notificationKey = sbn.key
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (!NotificationDotStore.shared.isEnabled()) return
        if (sbn == null) return
        NotificationDotStore.shared.onNotificationRemoved(
            packageName = sbn.packageName,
            notificationKey = sbn.key
        )
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationDotStore.shared.detachActiveSnapshotProvider(snapshotProvider)
    }

    override fun onDestroy() {
        NotificationDotStore.shared.detachActiveSnapshotProvider(snapshotProvider)
        super.onDestroy()
    }

    private fun captureActiveNotificationKeys(): List<Pair<String, String>> {
        if (!NotificationDotStore.shared.isEnabled()) return emptyList()
        return runCatching {
            activeNotifications.orEmpty()
                .filter(::shouldTrackForDot)
                .map { sbn -> sbn.packageName to sbn.key }
        }.getOrDefault(emptyList())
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
