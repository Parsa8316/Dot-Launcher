package com.example.data

import androidx.compose.ui.graphics.ImageBitmap
import com.example.model.LauncherTelemetry

data class CachedIconEntry(
    val bitmap: ImageBitmap,
    val sizeBytes: Int
)

/**
 * Thread-safe, memory-budgeted LRU cache for decoded application icons with atomic
 * per-package revision validation.
 *
 * A single internal lock protects BOTH the access-ordered LRU bitmap map and the
 * per-package revision map, eliminating check-then-act races between background icon
 * decoding and package update/removal invalidation events.
 */
class AppIconCache(
    maxBytes: Long = LauncherTelemetry.DEFAULT_ICON_CACHE_BUDGET_BYTES
) {
    val maxBudgetBytes: Long = maxBytes.coerceAtLeast(MIN_BUDGET_BYTES)

    private val lock = Any()
    private val map = LinkedHashMap<String, CachedIconEntry>(64, 0.75f, true)
    private val packageRevisions = HashMap<String, Int>()
    private var currentBytes: Long = 0L

    fun get(componentKey: String): ImageBitmap? = synchronized(lock) {
        map[componentKey]?.bitmap
    }

    /**
     * Returns the cached bitmap only if [packageName]'s current revision still equals
     * [expectedRevision], preventing stale cached entries from being returned.
     */
    fun getIfRevisionMatches(
        packageName: String,
        expectedRevision: Int,
        componentKey: String
    ): ImageBitmap? = synchronized(lock) {
        val currentRevision = packageRevisions[packageName] ?: 0
        if (currentRevision != expectedRevision) return@synchronized null
        map[componentKey]?.bitmap
    }

    fun getRevision(packageName: String): Int = synchronized(lock) {
        packageRevisions[packageName] ?: 0
    }

    /**
     * Atomically validates [expectedRevision] against [packageName]'s current revision
     * and inserts [entry] into the LRU cache under [componentKey].
     *
     * Rejects stale decodes when the package was invalidated while decoding was in flight,
     * and enforces [maxBudgetBytes] via LRU eviction.
     */
    fun putIfRevisionMatches(
        packageName: String,
        expectedRevision: Int,
        componentKey: String,
        entry: CachedIconEntry
    ): Boolean {
        val entryBytes = entry.sizeBytes.coerceAtLeast(1).toLong()
        if (entryBytes > maxBudgetBytes) return false

        synchronized(lock) {
            val currentRevision = packageRevisions[packageName] ?: 0
            if (currentRevision != expectedRevision) {
                return false
            }

            val previous = map.put(componentKey, entry)
            if (previous != null) {
                currentBytes -= previous.sizeBytes.coerceAtLeast(1).toLong()
            }
            currentBytes += entryBytes
            trimLocked(maxBudgetBytes)
            return true
        }
    }

    /**
     * Atomically evicts all cached icons belonging strictly to [packageName], updates
     * byte accounting, and increments [packageName]'s revision under the same lock.
     */
    fun invalidatePackage(packageName: String): Int = synchronized(lock) {
        val iterator = map.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (belongsToPackage(entry.key, packageName)) {
                currentBytes -= entry.value.sizeBytes.coerceAtLeast(1).toLong()
                iterator.remove()
            }
        }
        if (currentBytes < 0L) currentBytes = 0L

        val nextRevision = (packageRevisions[packageName] ?: 0) + 1
        packageRevisions[packageName] = nextRevision
        nextRevision
    }

    fun trimToFraction(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        synchronized(lock) {
            if (clamped <= 0f) {
                map.clear()
                currentBytes = 0L
            } else {
                val targetBytes = (maxBudgetBytes * clamped).toLong().coerceAtLeast(0L)
                trimLocked(targetBytes)
            }
        }
    }

    fun clear() = synchronized(lock) {
        map.clear()
        currentBytes = 0L
    }

    fun entryCount(): Int = synchronized(lock) { map.size }

    fun sizeBytes(): Long = synchronized(lock) { currentBytes }

    private fun trimLocked(targetBytes: Long) {
        val iterator = map.entries.iterator()
        while (currentBytes > targetBytes && iterator.hasNext()) {
            val eldest = iterator.next()
            currentBytes -= eldest.value.sizeBytes.coerceAtLeast(1).toLong()
            iterator.remove()
        }
        if (currentBytes < 0L) currentBytes = 0L
    }

    private fun belongsToPackage(componentKey: String, packageName: String): Boolean {
        val slashIndex = componentKey.indexOf('/')
        if (slashIndex != packageName.length) return false
        return componentKey.regionMatches(0, packageName, 0, slashIndex)
    }

    companion object {
        private const val MIN_BUDGET_BYTES = 64L * 1024L
    }
}
