package com.example

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.example.data.AppIconCache
import com.example.data.CachedIconEntry
import com.example.data.IconCacheToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
                val capturedToken = cache.getToken(pkg)
                assertEquals(IconCacheToken(packageRevision = 0, cacheGeneration = 0L), capturedToken)
                decodeStarted.countDown()
                // Wait until invalidation bumps package revision while decoding was in flight
                assertTrue(invalidationCompleted.await(5, TimeUnit.SECONDS))
                val inserted = cache.putIfTokenMatches(
                    packageName = pkg,
                    expectedToken = capturedToken,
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
            assertEquals(
                "Package invalidation must NOT advance global cacheGeneration",
                0L,
                cache.getGeneration()
            )
            assertFalse(
                "Stale decode with revision 0 must NOT insert after invalidation bumped revision to 1",
                staleDecoderFuture.get(5, TimeUnit.SECONDS)
            )
            assertFalse(staleInsertResult.get())
            assertNull(cache.get(key))
            assertNull(cache.getIfTokenMatches(pkg, IconCacheToken(1, 0L), key))
            assertEquals(0L, cache.sizeBytes())
            assertEquals(0, cache.entryCount())

            // Fresh decode at revision 1, generation 0 must succeed
            val freshToken = cache.getToken(pkg)
            assertEquals(IconCacheToken(1, 0L), freshToken)
            val freshInserted = cache.putIfTokenMatches(
                packageName = pkg,
                expectedToken = freshToken,
                componentKey = key,
                entry = CachedIconEntry(freshBitmap, 4096)
            )
            assertTrue(freshInserted)
            assertSame(freshBitmap, cache.getIfTokenMatches(pkg, freshToken, key))
            assertNull(cache.getIfTokenMatches(pkg, IconCacheToken(0, 0L), key))
            assertEquals(4096L, cache.sizeBytes())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `clear advances cacheGeneration, preserves package revisions, and atomically rejects obsolete-generation writes`() {
        val cache = AppIconCache(maxBytes = 128L * 1024L)
        val pkgA = "com.example.alpha"
        val pkgB = "com.example.beta"
        val keyA = "$pkgA/.Main"
        val keyB = "$pkgB/.Main"
        val staleBitmap = TestBitmap(12, 12)
        val freshBitmap = TestBitmap(20, 20)

        assertEquals(0L, cache.getGeneration())

        // Package invalidation increments ONLY pkgA's revision, NOT cacheGeneration
        assertEquals(1, cache.invalidatePackage(pkgA))
        assertEquals(1, cache.getRevision(pkgA))
        assertEquals(0L, cache.getGeneration())

        // Capacity trim and LRU eviction do NOT increment cacheGeneration
        assertTrue(cache.putIfTokenMatches(pkgB, IconCacheToken(0, 0L), keyB, CachedIconEntry(TestBitmap(8, 8), 40_000)))
        cache.trimToFraction(0.5f)
        assertEquals(0L, cache.getGeneration())

        val decodeCapturedOldToken = CountDownLatch(1)
        val clearCompleted = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val obsoleteWriter = executor.submit(Callable {
                val oldToken = cache.getToken(pkgB)
                assertEquals(IconCacheToken(packageRevision = 0, cacheGeneration = 0L), oldToken)
                decodeCapturedOldToken.countDown()
                assertTrue(clearCompleted.await(5, TimeUnit.SECONDS))
                cache.putIfTokenMatches(
                    packageName = pkgB,
                    expectedToken = oldToken,
                    componentKey = keyB,
                    entry = CachedIconEntry(staleBitmap, 4096)
                )
            })

            val clearer = executor.submit(Callable {
                assertTrue(decodeCapturedOldToken.await(5, TimeUnit.SECONDS))
                val nextGeneration = cache.clear()
                clearCompleted.countDown()
                nextGeneration
            })

            assertEquals(1L, clearer.get(5, TimeUnit.SECONDS))
            assertEquals(1L, cache.getGeneration())
            assertEquals(
                "clear() must preserve existing per-package revisions",
                1,
                cache.getRevision(pkgA)
            )
            assertEquals(0, cache.getRevision(pkgB))
            assertFalse(
                "Obsolete generation write must be rejected atomically after clear()",
                obsoleteWriter.get(5, TimeUnit.SECONDS)
            )
            assertNull(cache.get(keyB))
            assertNull(cache.getIfTokenMatches(pkgB, IconCacheToken(0, 0L), keyB))
            assertEquals(0L, cache.sizeBytes())
            assertEquals(0, cache.entryCount())

            // Stale packageRevision (0) for pkgA is STILL rejected even with the new generation (1)
            assertFalse(
                cache.putIfTokenMatches(
                    packageName = pkgA,
                    expectedToken = IconCacheToken(packageRevision = 0, cacheGeneration = 1L),
                    componentKey = keyA,
                    entry = CachedIconEntry(staleBitmap, 4096)
                )
            )

            // Current token for pkgB (rev=0, gen=1) inserts and reads cleanly
            val currentTokenB = cache.getToken(pkgB)
            assertEquals(IconCacheToken(0, 1L), currentTokenB)
            assertTrue(
                cache.putIfTokenMatches(pkgB, currentTokenB, keyB, CachedIconEntry(freshBitmap, 8192))
            )
            assertSame(freshBitmap, cache.getIfTokenMatches(pkgB, currentTokenB, keyB))
            assertNull(cache.getIfTokenMatches(pkgB, IconCacheToken(0, 0L), keyB))
            assertEquals(8192L, cache.sizeBytes())
            assertEquals(1, cache.entryCount())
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
            cache.putIfTokenMatches("com.foo", IconCacheToken(0, 0L), "com.foo/.Main", CachedIconEntry(targetBitmap, 2048))
        )
        assertTrue(
            cache.putIfTokenMatches(
                "com.foo.bar",
                IconCacheToken(0, 0L),
                "com.foo.bar/.Main",
                CachedIconEntry(siblingBitmap, 4096)
            )
        )
        assertEquals(6144L, cache.sizeBytes())

        val newRev = cache.invalidatePackage("com.foo")
        assertEquals(1, newRev)
        assertEquals(0L, cache.getGeneration())
        assertNull(cache.get("com.foo/.Main"))
        assertSame(siblingBitmap, cache.getIfTokenMatches("com.foo.bar", IconCacheToken(0, 0L), "com.foo.bar/.Main"))
        assertEquals(0, cache.getRevision("com.foo.bar"))
        assertEquals(4096L, cache.sizeBytes())
        assertEquals(1, cache.entryCount())
    }

    @Test
    fun `byte accounting stays exact across overwrites, LRU eviction, invalidation, and clear`() {
        val budget = 64L * 1024L
        val cache = AppIconCache(maxBytes = budget)

        // Overwrite existing entry updates byte count accurately
        assertTrue(cache.putIfTokenMatches("pkg.a", IconCacheToken(0, 0L), "pkg.a/.Main", CachedIconEntry(TestBitmap(4, 4), 10_000)))
        assertEquals(10_000L, cache.sizeBytes())
        assertTrue(cache.putIfTokenMatches("pkg.a", IconCacheToken(0, 0L), "pkg.a/.Main", CachedIconEntry(TestBitmap(4, 4), 24_000)))
        assertEquals(24_000L, cache.sizeBytes())
        assertEquals(1, cache.entryCount())

        // Insert more entries to trigger LRU eviction without bumping generation
        assertTrue(cache.putIfTokenMatches("pkg.b", IconCacheToken(0, 0L), "pkg.b/.Main", CachedIconEntry(TestBitmap(4, 4), 24_000)))
        assertTrue(cache.putIfTokenMatches("pkg.c", IconCacheToken(0, 0L), "pkg.c/.Main", CachedIconEntry(TestBitmap(4, 4), 24_000)))
        assertEquals(0L, cache.getGeneration())
        assertTrue(cache.sizeBytes() <= budget)
        assertNull("Oldest pkg.a should be evicted", cache.get("pkg.a/.Main"))
        assertEquals(48_000L, cache.sizeBytes())
        assertEquals(2, cache.entryCount())

        // Entry larger than budget is rejected cleanly
        assertFalse(
            cache.putIfTokenMatches(
                "pkg.huge",
                IconCacheToken(0, 0L),
                "pkg.huge/.Main",
                CachedIconEntry(TestBitmap(4, 4), (budget + 1024).toInt())
            )
        )
        assertEquals(48_000L, cache.sizeBytes())

        // Invalidate remaining and clear
        cache.invalidatePackage("pkg.b")
        assertEquals(24_000L, cache.sizeBytes())
        assertEquals(0L, cache.getGeneration())
        val genAfterClear = cache.clear()
        assertEquals(1L, genAfterClear)
        assertEquals(1L, cache.getGeneration())
        assertEquals(1, cache.getRevision("pkg.b"))
        assertEquals(0L, cache.sizeBytes())
        assertEquals(0, cache.entryCount())
    }

    @Test
    fun `multi-threaded stress test preserves budget invariants, monotonic generation, and revision consistency`() {
        val budget = 128L * 1024L
        val cache = AppIconCache(maxBytes = budget)
        val stablePkg = "com.stable.pinned"
        val stableKey = "$stablePkg/.Main"
        val stableBitmap = TestBitmap(8, 8)
        assertTrue(
            cache.putIfTokenMatches(stablePkg, cache.getToken(stablePkg), stableKey, CachedIconEntry(stableBitmap, 2048))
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
                    var lastObservedGeneration = 0L
                    try {
                        for (i in 0 until iterationsPerThread) {
                            val pkgIndex = (threadId + i) % 5
                            val pkg = "com.stress.app$pkgIndex"
                            val key = "$pkg/.MainActivity"
                            when (i % 6) {
                                0, 1 -> {
                                    val token = cache.getToken(pkg)
                                    val entry = CachedIconEntry(TestBitmap(8, 8), 8192 + (i % 4) * 1024)
                                    cache.putIfTokenMatches(pkg, token, key, entry)
                                }
                                2 -> {
                                    val token = cache.getToken(pkg)
                                    cache.getIfTokenMatches(pkg, token, key)
                                    cache.get(key)
                                }
                                3 -> {
                                    cache.invalidatePackage(pkg)
                                }
                                4 -> {
                                    cache.getIfTokenMatches(stablePkg, cache.getToken(stablePkg), stableKey)
                                    if (i % 24 == 0) {
                                        cache.trimToFraction(0.75f)
                                    }
                                }
                                5 -> {
                                    if (threadId == 0 && i % 60 == 5) {
                                        cache.clear()
                                    }
                                }
                            }

                            val currentBytes = cache.sizeBytes()
                            val currentGen = cache.getGeneration()
                            if (currentGen < lastObservedGeneration) {
                                errors.incrementAndGet()
                            }
                            lastObservedGeneration = currentGen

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
            assertTrue("Periodic clear() calls should have advanced generation", cache.getGeneration() > 0L)
            assertEquals("Unrelated stable package revision must remain 0", 0, cache.getRevision(stablePkg))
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
