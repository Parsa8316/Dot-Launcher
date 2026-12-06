package com.example

import com.example.notifications.ActiveNotificationSnapshotProvider
import com.example.notifications.NotificationDotStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDotStoreTest {

    @Test
    fun disabledByDefault_ignoresIncomingEventsAndRetainsZeroInternalMetadata() {
        val store = NotificationDotStore()
        assertFalse(store.enabled.value)
        assertFalse(store.isEnabled())
        assertTrue(store.activeCounts.value.isEmpty())
        assertEquals(0, store.retainedEntryCount())
        assertEquals(0, store.retainedPackageCount())

        // Events arriving while disabled must be ignored completely (zero memory retention)
        store.onNotificationPosted("com.chat", "key_1")
        store.onNotificationPosted("com.mail", "key_2")
        store.replaceActiveNotifications(listOf("com.sms" to "key_3"))
        store.onNotificationRemoved("com.chat", "key_1")

        assertTrue(store.activeCounts.value.isEmpty())
        assertFalse(store.hasActiveNotification("com.chat"))
        assertFalse(store.hasActiveNotification("com.sms"))
        assertEquals(0, store.retainedEntryCount())
        assertEquals(0, store.retainedPackageCount())

        // Re-enabling without a connected provider must NEVER resurrect events received while disabled
        store.setEnabled(true)
        assertTrue(store.enabled.value)
        assertTrue(store.activeCounts.value.isEmpty())
        assertEquals(0, store.retainedEntryCount())

        // Subsequent events while enabled are tracked normally
        store.onNotificationPosted("com.chat", "live_key")
        assertEquals(mapOf("com.chat" to 1), store.activeCounts.value)
        assertEquals(1, store.retainedEntryCount())
    }

    @Test
    fun disabling_clearsBothPublishedCountsAndInternalTrackingState() {
        val store = NotificationDotStore(initialEnabled = true)
        store.onNotificationPosted("com.chat", "k1")
        store.onNotificationPosted("com.mail", "k2")
        assertEquals(mapOf("com.chat" to 1, "com.mail" to 1), store.activeCounts.value)
        assertEquals(2, store.retainedEntryCount())
        assertEquals(2, store.retainedPackageCount())

        // Disabling must clear BOTH activeCounts and internal keysByPackage
        store.setEnabled(false)
        assertFalse(store.enabled.value)
        assertTrue(store.activeCounts.value.isEmpty())
        assertEquals(0, store.retainedEntryCount())
        assertEquals(0, store.retainedPackageCount())

        // Events while disabled are ignored
        store.onNotificationPosted("com.chat", "k_while_disabled")
        assertEquals(0, store.retainedEntryCount())

        // Re-enabling without a connected provider stays clean (no stale entries)
        store.setEnabled(true)
        assertTrue(store.activeCounts.value.isEmpty())
        assertEquals(0, store.retainedEntryCount())
    }

    @Test
    fun enablingWithAlreadyConnectedProvider_synchronizesExistingActiveNotificationsImmediately() {
        val store = NotificationDotStore(initialEnabled = false)
        var providerInvocations = 0
        val connectedServiceNotifications = mutableListOf(
            "com.chat" to "active_1",
            "com.chat" to "active_2",
            "com.mail" to "active_3"
        )
        val provider = ActiveNotificationSnapshotProvider {
            providerInvocations++
            connectedServiceNotifications.toList()
        }

        // Service connects while feature is disabled -> provider registered, zero data queried or retained
        store.attachActiveSnapshotProvider(provider)
        assertEquals(0, providerInvocations)
        assertTrue(store.activeCounts.value.isEmpty())
        assertEquals(0, store.retainedEntryCount())

        // Incoming event while still disabled is ignored
        store.onNotificationPosted("com.ignored", "ignored_key")
        assertEquals(0, store.retainedEntryCount())

        // Enabling immediately synchronizes active notifications from already-connected service
        store.setEnabled(true)
        assertEquals(1, providerInvocations)
        assertEquals(mapOf("com.chat" to 2, "com.mail" to 1), store.activeCounts.value)
        assertEquals(3, store.retainedEntryCount())
        assertFalse(store.hasActiveNotification("com.ignored"))

        // Disabling clears both visible and internal state again
        store.setEnabled(false)
        assertTrue(store.activeCounts.value.isEmpty())
        assertEquals(0, store.retainedEntryCount())

        // Updating active notifications on system and re-enabling pulls fresh state
        connectedServiceNotifications.removeAt(0)
        store.setEnabled(true)
        assertEquals(2, providerInvocations)
        assertEquals(mapOf("com.chat" to 1, "com.mail" to 1), store.activeCounts.value)
    }

    @Test
    fun attachingProviderWhenAlreadyEnabled_synchronizesImmediately() {
        val store = NotificationDotStore(initialEnabled = true)
        val provider = ActiveNotificationSnapshotProvider {
            listOf("com.notes" to "n1", "com.notes" to "n2")
        }

        store.attachActiveSnapshotProvider(provider)
        assertEquals(mapOf("com.notes" to 2), store.activeCounts.value)
        assertEquals(2, store.retainedEntryCount())
    }

    @Test
    fun multipleNotificationsPerPackage_duplicateKeysAndRemovalLifecycle() {
        val store = NotificationDotStore(initialEnabled = true)

        store.onNotificationPosted("com.mail", "m1")
        assertEquals(mapOf("com.mail" to 1), store.activeCounts.value)

        // Duplicate key for same notification update must not double-count
        store.onNotificationPosted("com.mail", "m1")
        assertEquals(mapOf("com.mail" to 1), store.activeCounts.value)
        assertEquals(1, store.retainedEntryCount())

        // Second distinct notification for same package increments count
        store.onNotificationPosted("com.mail", "m2")
        store.onNotificationPosted("com.chat", "c1")
        assertEquals(mapOf("com.mail" to 2, "com.chat" to 1), store.activeCounts.value)
        assertEquals(3, store.retainedEntryCount())

        // Removing one keeps the dot active for com.mail with decremented count
        store.onNotificationRemoved("com.mail", "m1")
        assertEquals(mapOf("com.mail" to 1, "com.chat" to 1), store.activeCounts.value)
        assertTrue(store.hasActiveNotification("com.mail"))
        assertEquals(2, store.retainedEntryCount())

        // Removing last clears com.mail completely without affecting com.chat
        store.onNotificationRemoved("com.mail", "m2")
        assertEquals(mapOf("com.chat" to 1), store.activeCounts.value)
        assertFalse(store.hasActiveNotification("com.mail"))
        assertTrue(store.hasActiveNotification("com.chat"))
        assertEquals(1, store.retainedPackageCount())
    }

    @Test
    fun listenerDisconnectAndPermissionRevocation_clearVisibleAndInternalState() {
        val store = NotificationDotStore(initialEnabled = true)
        val provider = ActiveNotificationSnapshotProvider {
            listOf("com.a" to "k1", "com.b" to "k2")
        }
        store.attachActiveSnapshotProvider(provider)
        assertEquals(2, store.retainedEntryCount())

        // Listener disconnect clears both visible counts & internal keys and detaches provider
        store.onListenerDisconnected()
        assertTrue(store.activeCounts.value.isEmpty())
        assertEquals(0, store.retainedEntryCount())
        assertEquals(0, store.retainedPackageCount())

        // Synchronize after disconnect is a no-op because provider was detached
        store.synchronizeIfEnabled()
        assertTrue(store.activeCounts.value.isEmpty())

        // Re-attach, populate, then revoke permission
        store.attachActiveSnapshotProvider(provider)
        assertEquals(2, store.retainedEntryCount())

        store.onPermissionRevoked()
        assertFalse(store.enabled.value)
        assertTrue(store.activeCounts.value.isEmpty())
        assertEquals(0, store.retainedEntryCount())
        assertEquals(0, store.retainedPackageCount())

        // Events after revocation are strictly ignored
        store.onNotificationPosted("com.a", "after_revoke")
        assertEquals(0, store.retainedEntryCount())
        assertTrue(store.activeCounts.value.isEmpty())
    }

    @Test
    fun replaceActiveNotifications_synchronizesWhenEnabled_andIgnoredWhenDisabled() {
        val store = NotificationDotStore(initialEnabled = true)
        store.onNotificationPosted("com.stale", "old_key")

        store.replaceActiveNotifications(
            listOf(
                "com.a" to "k1",
                "com.a" to "k2",
                "com.b" to "k3"
            )
        )
        assertEquals(mapOf("com.a" to 2, "com.b" to 1), store.activeCounts.value)
        assertFalse(store.hasActiveNotification("com.stale"))
        assertEquals(3, store.retainedEntryCount())

        store.setEnabled(false)
        store.replaceActiveNotifications(listOf("com.c" to "k4"))
        assertTrue(store.activeCounts.value.isEmpty())
        assertEquals(0, store.retainedEntryCount())
    }
}
