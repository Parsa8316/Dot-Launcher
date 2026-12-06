package com.example

import com.example.notifications.NotificationDotStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDotStoreTest {

    @Test
    fun disabledByDefault_emitsEmptyCountsEvenWhenEventsArrive() {
        val store = NotificationDotStore()
        assertFalse(store.enabled.value)
        assertTrue(store.activeCounts.value.isEmpty())

        store.onNotificationPosted("com.chat", "key_1")
        assertTrue(store.activeCounts.value.isEmpty())
        assertFalse(store.hasActiveNotification("com.chat"))

        // Enabling reveals currently tracked active notifications without losing keys
        store.setEnabled(true)
        assertEquals(mapOf("com.chat" to 1), store.activeCounts.value)
        assertTrue(store.hasActiveNotification("com.chat"))

        // Disabling immediately hides dots cleanly
        store.setEnabled(false)
        assertTrue(store.activeCounts.value.isEmpty())
    }

    @Test
    fun multipleNotificationsPerPackage_andRemovalLifecycle() {
        val store = NotificationDotStore(initialEnabled = true)

        store.onNotificationPosted("com.mail", "m1")
        assertEquals(mapOf("com.mail" to 1), store.activeCounts.value)

        // Duplicate key for same notification update must not double-count
        store.onNotificationPosted("com.mail", "m1")
        assertEquals(mapOf("com.mail" to 1), store.activeCounts.value)

        // Second distinct notification for same package increments count
        store.onNotificationPosted("com.mail", "m2")
        store.onNotificationPosted("com.chat", "c1")
        assertEquals(mapOf("com.mail" to 2, "com.chat" to 1), store.activeCounts.value)

        // Removing one keeps the dot active for com.mail
        store.onNotificationRemoved("com.mail", "m1")
        assertEquals(mapOf("com.mail" to 1, "com.chat" to 1), store.activeCounts.value)
        assertTrue(store.hasActiveNotification("com.mail"))

        // Removing last clears com.mail completely without affecting com.chat
        store.onNotificationRemoved("com.mail", "m2")
        assertEquals(mapOf("com.chat" to 1), store.activeCounts.value)
        assertFalse(store.hasActiveNotification("com.mail"))
        assertTrue(store.hasActiveNotification("com.chat"))

        // Listener disconnect clears everything cleanly
        store.onListenerDisconnected()
        assertTrue(store.activeCounts.value.isEmpty())
    }

    @Test
    fun replaceActiveNotifications_synchronizesSnapshotAccurately() {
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
    }
}
