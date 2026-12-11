package com.example.notifications

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Optional, privacy-preserving Android [NotificationListenerService] for Dot Launcher.
 *
 * Preserved in the separated `app/src/notificationDots/` source set for a future official store
 * distribution. Intentionally excluded from default sideloadable Debug and Release builds so their
 * merged manifests and DEX do not declare `BIND_NOTIFICATION_LISTENER_SERVICE`.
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
