package com.example.notifications

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Callback bridge allowing [NotificationDotStore] to synchronize currently active
 * notification metadata from an already-connected [DotNotificationListenerService]
 * when the user enables Notification Dots at runtime without restarting the service
 * or introducing polling loops.
 */
fun interface ActiveNotificationSnapshotProvider {
    /**
     * Returns currently active trackable `(packageName, notificationKey)` pairs,
     * or `null` if the listener is unavailable.
     */
    fun captureActiveNotifications(): Collection<Pair<String, String>>?
}

/**
 * Privacy-first, strictly in-memory notification badge aggregator.
 *
 * Security & privacy invariants:
 * - Tracks ONLY `(packageName, notificationKey)` pairs to know whether an app has active notifications.
 * - NEVER accepts, reads, stores, logs, or persists notification titles, text, extras, images, or contacts.
 * - Disabled by default.
 * - While disabled: immediately clears all internal tracking state (`keysByPackage`), emits an empty map,
 *   and strictly ignores all incoming posted/removed/snapshot callbacks without retaining any metadata.
 */
class NotificationDotStore(
    initialEnabled: Boolean = false
) {
    private val lock = Any()
    private val keysByPackage = LinkedHashMap<String, LinkedHashSet<String>>()
    private var snapshotProvider: ActiveNotificationSnapshotProvider? = null

    private val _enabled = MutableStateFlow(initialEnabled)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _activeCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val activeCounts: StateFlow<Map<String, Int>> = _activeCounts.asStateFlow()

    fun isEnabled(): Boolean = synchronized(lock) { _enabled.value }

    /**
     * Attaches the currently connected listener's snapshot provider.
     * If Notification Dots are already enabled, immediately synchronizes active notifications.
     * If disabled, stores only the provider reference and retains zero notification metadata.
     */
    fun attachActiveSnapshotProvider(provider: ActiveNotificationSnapshotProvider) {
        val shouldSyncNow = synchronized(lock) {
            snapshotProvider = provider
            _enabled.value
        }
        if (shouldSyncNow) {
            syncFromProvider(provider)
        }
    }

    /**
     * Detaches the listener provider when disconnected and clears all in-memory notification metadata.
     */
    fun detachActiveSnapshotProvider(provider: ActiveNotificationSnapshotProvider? = null) {
        synchronized(lock) {
            if (provider == null || snapshotProvider === provider) {
                snapshotProvider = null
            }
            keysByPackage.clear()
        }
        _activeCounts.value = emptyMap()
    }

    /**
     * Enables or disables notification dot tracking.
     *
     * - When [enabled] is `false`: immediately clears `keysByPackage` and publishes an empty map.
     * - When [enabled] is `true`: activates tracking and, if a listener service is already connected,
     *   synchronizes currently active notifications so existing unread alerts are reflected immediately.
     */
    fun setEnabled(enabled: Boolean) {
        if (!enabled) {
            synchronized(lock) {
                _enabled.value = false
                keysByPackage.clear()
            }
            _activeCounts.value = emptyMap()
            return
        }

        val providerToSync: ActiveNotificationSnapshotProvider? = synchronized(lock) {
            val wasEnabled = _enabled.value
            _enabled.value = true
            if (!wasEnabled) {
                // Guarantee clean slate before syncing so no stale data can ever linger
                keysByPackage.clear()
            }
            snapshotProvider
        }

        if (providerToSync != null) {
            syncFromProvider(providerToSync)
        } else {
            val currentCounts = synchronized(lock) {
                if (_enabled.value) buildCountsLocked() else emptyMap()
            }
            _activeCounts.value = currentCounts
        }
    }

    /**
     * Requests a one-shot synchronization from the connected listener if Notification Dots are enabled.
     * No-op when disabled or when no listener is connected.
     */
    fun synchronizeIfEnabled() {
        val provider = synchronized(lock) {
            if (_enabled.value) snapshotProvider else null
        } ?: return
        syncFromProvider(provider)
    }

    fun replaceActiveNotifications(entries: Collection<Pair<String, String>>) {
        val snapshot: Map<String, Int> = synchronized(lock) {
            keysByPackage.clear()
            if (!_enabled.value) {
                return@synchronized emptyMap()
            }
            entries.forEach { (pkg, key) ->
                if (pkg.isNotBlank() && key.isNotBlank()) {
                    keysByPackage.getOrPut(pkg) { LinkedHashSet() }.add(key)
                }
            }
            buildCountsLocked()
        }
        _activeCounts.value = snapshot
    }

    fun onNotificationPosted(packageName: String, notificationKey: String) {
        if (packageName.isBlank() || notificationKey.isBlank()) return
        val snapshot: Map<String, Int>? = synchronized(lock) {
            if (!_enabled.value) return@synchronized null
            val changed = keysByPackage.getOrPut(packageName) { LinkedHashSet() }
                .add(notificationKey)
            if (changed) buildCountsLocked() else null
        }
        if (snapshot != null) {
            _activeCounts.value = snapshot
        }
    }

    fun onNotificationRemoved(packageName: String, notificationKey: String) {
        if (packageName.isBlank() || notificationKey.isBlank()) return
        val snapshot: Map<String, Int>? = synchronized(lock) {
            if (!_enabled.value) return@synchronized null
            val set = keysByPackage[packageName] ?: return@synchronized null
            val removed = set.remove(notificationKey)
            if (set.isEmpty()) {
                keysByPackage.remove(packageName)
            }
            if (removed) buildCountsLocked() else null
        }
        if (snapshot != null) {
            _activeCounts.value = snapshot
        }
    }

    fun onListenerDisconnected() {
        detachActiveSnapshotProvider(provider = null)
    }

    fun onPermissionRevoked() {
        synchronized(lock) {
            _enabled.value = false
            snapshotProvider = null
            keysByPackage.clear()
        }
        _activeCounts.value = emptyMap()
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

    internal fun retainedEntryCount(): Int = synchronized(lock) {
        keysByPackage.values.sumOf { it.size }
    }

    internal fun retainedPackageCount(): Int = synchronized(lock) {
        keysByPackage.size
    }

    private fun syncFromProvider(provider: ActiveNotificationSnapshotProvider) {
        // Capture outside lock to prevent lock inversion / blocking Binder calls under synchronization
        val captured = runCatching { provider.captureActiveNotifications() }.getOrNull() ?: return
        replaceActiveNotifications(captured)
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
