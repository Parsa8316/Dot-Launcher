package com.example.data

import androidx.compose.ui.graphics.ImageBitmap
import com.example.model.LauncherTelemetry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class CachedIconEntry(
    val bitmap: ImageBitmap,
    val sizeBytes: Int
)

/**
 * Memory-budgeted, thread-safe LRU cache for decoded application icons.
 *
 * Tracks exact allocated bitmap bytes against [maxBudgetBytes] (default 8 MB) and
 * evicts least-recently-used entries whenever a new entry would exceed the budget.
 * Also tracks per-package revision numbers so Compose UI slots drop stale bitmap
 * state and reload icons whenever a package is updated, reinstalled, or removed.
 */
class AppIconCache(
    maxBytes: Long = LauncherTelemetry.DEFAULT_ICON_CACHE_BUDGET_BYTES
) {
    val maxBudgetBytes: Long = maxBytes.coerceAtLeast(MIN_BUDGET_BYTES)

    private val lock = Any()
    private val map = LinkedHashMap<String, CachedIconEntry>(64, 0.75f, true)
    private var currentBytes: Long = 0L

    private val packageRevisions = ConcurrentHashMap<String, AtomicInteger>()

    fun get(componentKey: String): ImageBitmap? = synchronized(lock) {
        map[componentKey]?.bitmap
    }

    fun put(componentKey: String, entry: CachedIconEntry) {
        val entryBytes = entry.sizeBytes.coerceAtLeast(1).toLong()
        if (entryBytes > maxBudgetBytes) return

        synchronized(lock) {
            val previous = map.put(componentKey, entry)
            if (previous != null) {
                currentBytes -= previous.sizeBytes.coerceAtLeast(1).toLong()
            }
            currentBytes += entryBytes
            trimLocked(maxBudgetBytes)
        }
    }

    fun getRevision(packageName: String): Int = packageRevisions[packageName]?.get() ?: 0

    /**
     * Evicts all cached icons belonging to [packageName] and increments its revision so
     * visible Compose items drop stale in-memory ImageBitmap references and reload cleanly.
     */
    fun invalidatePackage(packageName: String): Int {
        val prefix = "$packageName/"
        synchronized(lock) {
            val iterator = map.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.startsWith(prefix)) {
                    currentBytes -= entry.value.sizeBytes.coerceAtLeast(1).toLong()
                    iterator.remove()
                }
            }
            if (currentBytes < 0L) currentBytes = 0L
        }
        return packageRevisions.computeIfAbsent(packageName) { AtomicInteger(0) }.incrementAndGet()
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

    companion object {
        private const val MIN_BUDGET_BYTES = 64L * 1024L
    }
}
