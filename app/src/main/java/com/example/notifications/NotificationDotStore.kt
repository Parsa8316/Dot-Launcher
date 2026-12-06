package com.example.notifications

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Privacy-first, strictly in-memory notification badge aggregator.
 *
 * Security & privacy invariants:
 * - Tracks ONLY `(packageName, notificationKey)` pairs to know whether an app has active notifications.
 * - NEVER accepts, reads, stores, logs, or persists notification titles, text, extras, images, or contacts.
 * - Disabled by default; emits an empty map whenever disabled.
 */
class NotificationDotStore(
    initialEnabled: Boolean = false
) {
    private val lock = Any()
    private val keysByPackage = LinkedHashMap<String, LinkedHashSet<String>>()

    private val _enabled = MutableStateFlow(initialEnabled)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _activeCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val activeCounts: StateFlow<Map<String, Int>> = _activeCounts.asStateFlow()

    fun setEnabled(enabled: Boolean) {
        val snapshot: Map<String, Int> = synchronized(lock) {
            _enabled.value = enabled
            if (enabled) buildCountsLocked() else emptyMap()
        }
        _activeCounts.value = snapshot
    }

    fun replaceActiveNotifications(entries: Collection<Pair<String, String>>) {
        val snapshot: Map<String, Int> = synchronized(lock) {
            keysByPackage.clear()
            entries.forEach { (pkg, key) ->
                if (pkg.isNotBlank() && key.isNotBlank()) {
                    keysByPackage.getOrPut(pkg) { LinkedHashSet() }.add(key)
                }
            }
            if (_enabled.value) buildCountsLocked() else emptyMap()
        }
        _activeCounts.value = snapshot
    }

    fun onNotificationPosted(packageName: String, notificationKey: String) {
        if (packageName.isBlank() || notificationKey.isBlank()) return
        val snapshot: Map<String, Int>? = synchronized(lock) {
            val changed = keysByPackage.getOrPut(packageName) { LinkedHashSet() }
                .add(notificationKey)
            if (changed && _enabled.value) buildCountsLocked() else null
        }
        if (snapshot != null) {
            _activeCounts.value = snapshot
        }
    }

    fun onNotificationRemoved(packageName: String, notificationKey: String) {
        if (packageName.isBlank() || notificationKey.isBlank()) return
        val snapshot: Map<String, Int>? = synchronized(lock) {
            val set = keysByPackage[packageName] ?: return@synchronized null
            val removed = set.remove(notificationKey)
            if (set.isEmpty()) {
                keysByPackage.remove(packageName)
            }
            if (removed && _enabled.value) buildCountsLocked() else null
        }
        if (snapshot != null) {
            _activeCounts.value = snapshot
        }
    }

    fun onListenerDisconnected() {
        clear()
    }

    fun clear() {
        synchronized(lock) {
            keysByPackage.clear()
        }
        _activeCounts.value = emptyMap()
    }

    fun hasActiveNotification(packageName: String): Boolean {
        return (_activeCounts.value[packageName] ?: 0) > 0
    }

    private fun buildCountsLocked(): Map<String, Int> {
        if (keysByPackage.isEmpty()) return emptyMap()
        val copy = LinkedHashMap<String, Int>(keysByPackage.size)
        keysByPackage.forEach { (pkg, keys) ->
            if (keys.isNotEmpty()) {
                copy[pkg] = keys.size
            }
        }
        return copy
    }

    companion object {
        val shared: NotificationDotStore = NotificationDotStore(initialEnabled = false)
    }
}
