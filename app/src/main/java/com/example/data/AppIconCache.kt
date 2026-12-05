package com.example.data

import androidx.compose.ui.graphics.ImageBitmap
import com.example.model.LauncherTelemetry

data class CachedIconEntry(
    val bitmap: ImageBitmap,
    val sizeBytes: Int
)

/**
 * Immutable cache validity token capturing both a package's revision and the global
 * cache-clear generation at a single atomic point in time.
 */
data class IconCacheToken(
    val packageRevision: Int,
    val cacheGeneration: Long
)

/**
 * Thread-safe, memory-budgeted LRU cache for decoded application icons with atomic
 * per-package revision and global cache-generation validation.
 *
 * A single internal lock protects the access-ordered LRU bitmap map, the per-package
 * revision map, the monotonic global cache generation, and byte accounting. This
 * eliminates check-then-act races between background icon decoding, package
 * update/removal invalidations, and full cache clears.
 */
class AppIconCache(
    maxBytes: Long = LauncherTelemetry.DEFAULT_ICON_CACHE_BUDGET_BYTES
) {
    val maxBudgetBytes: Long = maxBytes.coerceAtLeast(MIN_BUDGET_BYTES)

    private val lock = Any()
    private val map = LinkedHashMap<String, CachedIconEntry>(64, 0.75f, true)
    private val packageRevisions = HashMap<String, Int>()
    private var cacheGeneration: Long = 0L
    private var currentBytes: Long = 0L

    fun get(componentKey: String): ImageBitmap? = synchronized(lock) {
        map[componentKey]?.bitmap
    }

    /**
     * Atomically captures [packageName]'s current revision together with the current
     * global cache generation under the cache lock.
     */
    fun getToken(packageName: String): IconCacheToken = synchronized(lock) {
        IconCacheToken(
            packageRevision = packageRevisions[packageName] ?: 0,
            cacheGeneration = cacheGeneration
        )
    }

    fun getRevision(packageName: String): Int = synchronized(lock) {
        packageRevisions[packageName] ?: 0
    }

    fun getGeneration(): Long = synchronized(lock) {
        cacheGeneration
    }

    /**
     * Atomically validates BOTH [expectedToken.packageRevision] and
     * [expectedToken.cacheGeneration] before returning the cached bitmap.
     */
    fun getIfTokenMatches(
        packageName: String,
        expectedToken: IconCacheToken,
        componentKey: String
    ): ImageBitmap? = synchronized(lock) {
        val currentRevision = packageRevisions[packageName] ?: 0
        if (currentRevision != expectedToken.packageRevision ||
            cacheGeneration != expectedToken.cacheGeneration
        ) {
            return@synchronized null
        }
        map[componentKey]?.bitmap
    }

    /**
     * Atomically validates BOTH [expectedToken.packageRevision] and
     * [expectedToken.cacheGeneration] against current cache state and inserts [entry]
     * under [componentKey] if still valid.
     *
     * Rejects stale decodes when either the package was invalidated or the cache was
     * cleared while decoding was in flight, and enforces [maxBudgetBytes] via LRU eviction.
     */
    fun putIfTokenMatches(
        packageName: String,
        expectedToken: IconCacheToken,
        componentKey: String,
        entry: CachedIconEntry
    ): Boolean {
        val entryBytes = entry.sizeBytes.coerceAtLeast(1).toLong()
        if (entryBytes > maxBudgetBytes) return false

        synchronized(lock) {
            val currentRevision = packageRevisions[packageName] ?: 0
            if (currentRevision != expectedToken.packageRevision ||
                cacheGeneration != expectedToken.cacheGeneration
            ) {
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
     * byte accounting, and increments ONLY [packageName]'s revision under the same lock.
     * Does not increment the global [cacheGeneration].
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

    /**
     * Trims least-recently-used entries down to [fraction] of [maxBudgetBytes].
     * Capacity trimming does not advance [cacheGeneration] or package revisions.
     */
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

    /**
     * Atomically clears all cached entries, resets byte accounting to 0, and advances
     * the monotonic global [cacheGeneration] without resetting per-package revisions.
     *
     * Returns the newly active global cache generation.
     */
    fun clear(): Long = synchronized(lock) {
        map.clear()
        currentBytes = 0L
        cacheGeneration += 1L
        cacheGeneration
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
