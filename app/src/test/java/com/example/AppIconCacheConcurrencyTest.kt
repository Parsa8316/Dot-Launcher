package com.example

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.example.data.AppIconCache
import com.example.data.CachedIconEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AppIconCacheConcurrencyTest {

    @Test
    fun `deterministic race between stale decode and package invalidation rejects stale bitmap`() {
        val cache = AppIconCache(maxBytes = 512L * 1024L)
        val pkg = "com.example.chat"
        val key = "$pkg/.MainActivity"
        val staleBitmap = TestBitmap(16, 16)
        val freshBitmap = TestBitmap(16, 16)

        val decodeStarted = CountDownLatch(1)
        val invalidationCompleted = CountDownLatch(1)
        val staleInsertResult = AtomicBoolean(true)

        val executor = Executors.newFixedThreadPool(2)
        try {
            val staleDecoderFuture = executor.submit(Callable {
                val capturedRevision = cache.getRevision(pkg)
                assertEquals(0, capturedRevision)
                decodeStarted.countDown()
                // Wait until invalidation bumps revision while "decoding" was in flight
                assertTrue(invalidationCompleted.await(5, TimeUnit.SECONDS))
                val inserted = cache.putIfRevisionMatches(
                    packageName = pkg,
                    expectedRevision = capturedRevision,
                    componentKey = key,
                    entry = CachedIconEntry(staleBitmap, 4096)
                )
                staleInsertResult.set(inserted)
                inserted
            })

            val invalidatorFuture = executor.submit(Callable {
                assertTrue(decodeStarted.await(5, TimeUnit.SECONDS))
                val newRev = cache.invalidatePackage(pkg)
                invalidationCompleted.countDown()
                newRev
            })

            assertEquals(1, invalidatorFuture.get(5, TimeUnit.SECONDS))
            assertFalse(
                "Stale decode with revision 0 must NOT insert after invalidation bumped revision to 1",
                staleDecoderFuture.get(5, TimeUnit.SECONDS)
            )
            assertFalse(staleInsertResult.get())
            assertNull(cache.get(key))
            assertNull(cache.getIfRevisionMatches(pkg, 1, key))
            assertEquals(0L, cache.sizeBytes())
            assertEquals(0, cache.entryCount())

            // Fresh decode at revision 1 must succeed
            val freshInserted = cache.putIfRevisionMatches(
                packageName = pkg,
                expectedRevision = 1,
                componentKey = key,
                entry = CachedIconEntry(freshBitmap, 4096)
            )
            assertTrue(freshInserted)
            assertSame(freshBitmap, cache.getIfRevisionMatches(pkg, 1, key))
            assertNull(cache.getIfRevisionMatches(pkg, 0, key))
            assertEquals(4096L, cache.sizeBytes())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `invalidatePackage uses exact package boundary and preserves sibling prefixes`() {
        val cache = AppIconCache(maxBytes = 512L * 1024L)
        val targetBitmap = TestBitmap(8, 8)
        val siblingBitmap = TestBitmap(8, 8)

        assertTrue(
            cache.putIfRevisionMatches("com.foo", 0, "com.foo/.Main", CachedIconEntry(targetBitmap, 2048))
        )
        assertTrue(
            cache.putIfRevisionMatches("com.foo.bar", 0, "com.foo.bar/.Main", CachedIconEntry(siblingBitmap, 4096))
        )
        assertEquals(6144L, cache.sizeBytes())

        val newRev = cache.invalidatePackage("com.foo")
        assertEquals(1, newRev)
        assertNull(cache.get("com.foo/.Main"))
        assertSame(siblingBitmap, cache.getIfRevisionMatches("com.foo.bar", 0, "com.foo.bar/.Main"))
        assertEquals(0, cache.getRevision("com.foo.bar"))
        assertEquals(4096L, cache.sizeBytes())
        assertEquals(1, cache.entryCount())
    }

    @Test
    fun `byte accounting stays exact across overwrites, LRU eviction, invalidation, and clear`() {
        val budget = 64L * 1024L
        val cache = AppIconCache(maxBytes = budget)

        // Overwrite existing entry updates byte count accurately
        assertTrue(cache.putIfRevisionMatches("pkg.a", 0, "pkg.a/.Main", CachedIconEntry(TestBitmap(4, 4), 10_000)))
        assertEquals(10_000L, cache.sizeBytes())
        assertTrue(cache.putIfRevisionMatches("pkg.a", 0, "pkg.a/.Main", CachedIconEntry(TestBitmap(4, 4), 24_000)))
        assertEquals(24_000L, cache.sizeBytes())
        assertEquals(1, cache.entryCount())

        // Insert more entries to trigger LRU eviction
        assertTrue(cache.putIfRevisionMatches("pkg.b", 0, "pkg.b/.Main", CachedIconEntry(TestBitmap(4, 4), 24_000)))
        assertTrue(cache.putIfRevisionMatches("pkg.c", 0, "pkg.c/.Main", CachedIconEntry(TestBitmap(4, 4), 24_000)))
        assertTrue(cache.sizeBytes() <= budget)
        assertNull("Oldest pkg.a should be evicted", cache.get("pkg.a/.Main"))
        assertEquals(48_000L, cache.sizeBytes())
        assertEquals(2, cache.entryCount())

        // Entry larger than budget is rejected cleanly
        assertFalse(
            cache.putIfRevisionMatches(
                "pkg.huge",
                0,
                "pkg.huge/.Main",
                CachedIconEntry(TestBitmap(4, 4), (budget + 1024).toInt())
            )
        )
        assertEquals(48_000L, cache.sizeBytes())

        // Invalidate remaining and clear
        cache.invalidatePackage("pkg.b")
        assertEquals(24_000L, cache.sizeBytes())
        cache.clear()
        assertEquals(0L, cache.sizeBytes())
        assertEquals(0, cache.entryCount())
    }

    @Test
    fun `multi-threaded stress test preserves budget invariants and revision consistency`() {
        val budget = 128L * 1024L
        val cache = AppIconCache(maxBytes = budget)
        val stablePkg = "com.stable.pinned"
        val stableKey = "$stablePkg/.Main"
        val stableBitmap = TestBitmap(8, 8)
        assertTrue(
            cache.putIfRevisionMatches(stablePkg, 0, stableKey, CachedIconEntry(stableBitmap, 2048))
        )

        val threadCount = 8
        val iterationsPerThread = 250
        val barrier = CyclicBarrier(threadCount)
        val executor = Executors.newFixedThreadPool(threadCount)
        val errors = AtomicInteger(0)

        try {
            val futures = (0 until threadCount).map { threadId ->
                executor.submit {
                    barrier.await(5, TimeUnit.SECONDS)
                    try {
                        for (i in 0 until iterationsPerThread) {
                            val pkgIndex = (threadId + i) % 5
                            val pkg = "com.stress.app$pkgIndex"
                            val key = "$pkg/.MainActivity"
                            when (i % 5) {
                                0, 1 -> {
                                    val rev = cache.getRevision(pkg)
                                    val entry = CachedIconEntry(TestBitmap(8, 8), 8192 + (i % 4) * 1024)
                                    cache.putIfRevisionMatches(pkg, rev, key, entry)
                                }
                                2 -> {
                                    val rev = cache.getRevision(pkg)
                                    cache.getIfRevisionMatches(pkg, rev, key)
                                    cache.get(key)
                                }
                                3 -> {
                                    cache.invalidatePackage(pkg)
                                }
                                4 -> {
                                    // Keep stable entry alive via periodic read and occasional half-trim
                                    cache.getIfRevisionMatches(stablePkg, 0, stableKey)
                                    if (i % 25 == 0) {
                                        cache.trimToFraction(0.75f)
                                    }
                                }
                            }

                            val currentBytes = cache.sizeBytes()
                            if (currentBytes < 0L || currentBytes > cache.maxBudgetBytes) {
                                errors.incrementAndGet()
                            }
                            if (cache.entryCount() < 0) {
                                errors.incrementAndGet()
                            }
                        }
                    } catch (_: Throwable) {
                        errors.incrementAndGet()
                    }
                }
            }

            futures.forEach { it.get(15, TimeUnit.SECONDS) }
            assertEquals("Zero invariant violations expected under multi-threaded stress", 0, errors.get())
            assertTrue(cache.sizeBytes() in 0L..cache.maxBudgetBytes)
            assertEquals(0, cache.getRevision(stablePkg))
            assertNotNull("Unrelated stable package revision must remain 0", cache.getRevision(stablePkg))
        } finally {
            executor.shutdownNow()
        }
    }

    private class TestBitmap(
        override val width: Int,
        override val height: Int
    ) : ImageBitmap {
        override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888
        override val colorSpace: ColorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int
        ) = Unit

        override fun prepareToDraw() = Unit
    }
}
