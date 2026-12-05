package com.example

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.test.core.app.ApplicationProvider
import com.example.data.AndroidAppRepository
import com.example.data.AppIconCache
import com.example.data.CachedIconEntry
import com.example.data.IconCacheToken
import com.example.model.AppInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidAppRepositoryConcurrencyTest {

    private val createdRepos = mutableListOf<AndroidAppRepository>()

    @After
    fun tearDown() {
        createdRepos.forEach { it.release() }
        createdRepos.clear()
    }

    private fun createRepo(
        cache: AppIconCache = AppIconCache(maxBytes = 512L * 1024L),
        decoder: (AppInfo) -> CachedIconEntry?
    ): AndroidAppRepository {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return AndroidAppRepository(context, cache, decoder).also { createdRepos.add(it) }
    }

    private fun sampleApp(
        pkg: String = "com.example.alpha",
        revision: Int = 0
    ): AppInfo = AppInfo(
        packageName = pkg,
        activityName = ".MainActivity",
        label = "Alpha",
        normalizedLabel = "alpha",
        sectionLetter = 'A',
        iconRevision = revision
    )

    @Test
    fun `concurrent loadAppIcon callers deterministically share a single decode and clean up inFlight map`() =
        runBlocking {
            val decodeCount = AtomicInteger(0)
            val decodeStarted = CountDownLatch(1)
            val allowDecodeFinish = CountDownLatch(1)
            val decodedBitmap = TestBitmap(16, 16)

            val cache = AppIconCache(maxBytes = 512L * 1024L)
            val repo = createRepo(cache) {
                decodeCount.incrementAndGet()
                decodeStarted.countDown()
                assertTrue(allowDecodeFinish.await(5, TimeUnit.SECONDS))
                CachedIconEntry(decodedBitmap, 4096)
            }

            val app = sampleApp()
            // Start caller 1 and wait until the shared decode is actively blocked
            val d1 = async(Dispatchers.Default) { repo.loadAppIcon(app) }
            assertTrue(decodeStarted.await(5, TimeUnit.SECONDS))
            assertEquals(1, decodeCount.get())
            assertEquals(1, repo.inFlightLoadCount())

            // Start callers 2 and 3 UNDISPATCHED so both execute loadAppIcon() synchronously
            // up to deferred.await() and are guaranteed to have joined the shared Deferred
            // BEFORE allowDecodeFinish is released.
            val d2 = async(start = CoroutineStart.UNDISPATCHED) { repo.loadAppIcon(app) }
            val d3 = async(start = CoroutineStart.UNDISPATCHED) { repo.loadAppIcon(app) }

            assertTrue("Caller 1 must still be awaiting the blocked decode", d1.isActive)
            assertTrue("Caller 2 must be suspended on the shared Deferred", d2.isActive)
            assertTrue("Caller 3 must be suspended on the shared Deferred", d3.isActive)
            assertEquals(
                "All 3 concurrent callers must share exactly 1 decode while blocked",
                1,
                decodeCount.get()
            )
            assertEquals(
                "Exactly 1 in-flight entry must exist while all 3 callers are waiting",
                1,
                repo.inFlightLoadCount()
            )

            // Release the single shared decode
            allowDecodeFinish.countDown()

            val results = awaitAll(d1, d2, d3)
            assertEquals(1, decodeCount.get())
            results.forEach { assertSame(decodedBitmap, it) }
            assertSame(
                decodedBitmap,
                cache.getIfTokenMatches(app.packageName, IconCacheToken(0, 0L), app.componentKey)
            )
            assertEquals(4096L, cache.sizeBytes())
            assertEquals(0, repo.inFlightLoadCount())
        }

    @Test
    fun `clearIconCache while decoding blocks stale insertion and starts fresh decode for new request`() =
        runBlocking {
            val oldDecodeStarted = CountDownLatch(1)
            val allowOldDecodeFinish = CountDownLatch(1)
            val oldDecodeExited = CountDownLatch(1)
            val newDecodeStarted = CountDownLatch(1)
            val allowNewDecodeFinish = CountDownLatch(1)
            val decodeCount = AtomicInteger(0)

            val oldBitmap = TestBitmap(12, 12)
            val newBitmap = TestBitmap(24, 24)
            assertNotSame(oldBitmap, newBitmap)

            val cache = AppIconCache(maxBytes = 512L * 1024L)
            val repo = createRepo(cache) {
                val invocation = decodeCount.incrementAndGet()
                if (invocation == 1) {
                    oldDecodeStarted.countDown()
                    assertTrue(allowOldDecodeFinish.await(5, TimeUnit.SECONDS))
                    try {
                        CachedIconEntry(oldBitmap, 4096)
                    } finally {
                        oldDecodeExited.countDown()
                    }
                } else {
                    newDecodeStarted.countDown()
                    assertTrue(allowNewDecodeFinish.await(5, TimeUnit.SECONDS))
                    CachedIconEntry(newBitmap, 8192)
                }
            }

            val app = sampleApp(revision = 0)

            // 1. Start initial load (rev=0, gen=0) and block inside decoder #1
            val oldCaller = async(Dispatchers.Default) { repo.loadAppIcon(app) }
            assertTrue(oldDecodeStarted.await(5, TimeUnit.SECONDS))
            assertEquals(0L, cache.getGeneration())
            assertEquals(1, repo.inFlightLoadCount())

            // 2. Call clearIconCache() while decoder #1 is blocked
            repo.clearIconCache()

            // 3. Assert generation advanced, cache is empty, and old in-flight entry is invalidated
            assertEquals(1L, cache.getGeneration())
            assertEquals(0, cache.entryCount())
            assertEquals(0L, cache.sizeBytes())
            assertEquals(0, repo.inFlightLoadCount())

            // 4. While old decoder #1 is STILL blocked, start a new request for the SAME app (rev=0, gen=1)
            val newCaller = async(Dispatchers.Default) { repo.loadAppIcon(app) }
            assertTrue(newDecodeStarted.await(5, TimeUnit.SECONDS))
            assertEquals(
                "New request after clearIconCache must start a fresh decode instead of joining obsolete gen-0 decode",
                2,
                decodeCount.get()
            )
            assertEquals(1, repo.inFlightLoadCount())

            // 5. Complete the fresh gen-1 decode and verify newBitmap is returned and cached
            allowNewDecodeFinish.countDown()
            val newResult = newCaller.await()
            assertSame(newBitmap, newResult)
            assertSame(
                newBitmap,
                cache.getIfTokenMatches(app.packageName, IconCacheToken(0, 1L), app.componentKey)
            )
            assertEquals(8192L, cache.sizeBytes())
            assertEquals(1, cache.entryCount())
            assertEquals(0, repo.inFlightLoadCount())

            // 6. Now release the blocked obsolete gen-0 decoder #1
            allowOldDecodeFinish.countDown()
            assertTrue(oldDecodeExited.await(5, TimeUnit.SECONDS))
            val oldResult = oldCaller.await()

            // 7. Verify obsolete decode cannot return stale bitmap or corrupt post-clear cache state
            assertNull("Obsolete pre-clear caller must NOT receive stale oldBitmap", oldResult)
            assertSame(
                "Post-clear newBitmap must remain intact in cache after old decoder exits",
                newBitmap,
                cache.get(app.componentKey)
            )
            assertSame(
                newBitmap,
                cache.getIfTokenMatches(app.packageName, IconCacheToken(0, 1L), app.componentKey)
            )
            assertEquals("Byte accounting must remain exact for newBitmap", 8192L, cache.sizeBytes())
            assertEquals(1, cache.entryCount())
            assertEquals(0, repo.inFlightLoadCount())
        }

    @Test
    fun `invalidation advances revision before obsolete decode finishes, rejects stale bitmap, and allows fresh load`() =
        runBlocking {
            val decodeStarted = CountDownLatch(1)
            val allowOldDecodeFinish = CountDownLatch(1)
            val staleBitmap = TestBitmap(12, 12)
            val freshBitmap = TestBitmap(24, 24)
            val decodeCalls = AtomicInteger(0)

            val cache = AppIconCache(maxBytes = 512L * 1024L)
            val repo = createRepo(cache) { app ->
                decodeCalls.incrementAndGet()
                if (app.iconRevision == 0) {
                    decodeStarted.countDown()
                    assertTrue(allowOldDecodeFinish.await(5, TimeUnit.SECONDS))
                    CachedIconEntry(staleBitmap, 4096)
                } else {
                    CachedIconEntry(freshBitmap, 8192)
                }
            }

            val appRev0 = sampleApp(revision = 0)
            val rev0Caller = async(Dispatchers.Default) { repo.loadAppIcon(appRev0) }

            assertTrue(decodeStarted.await(5, TimeUnit.SECONDS))

            // Invalidate while rev-0 decode is blocked
            repo.invalidatePackageIcon(appRev0.packageName)

            // Revision must ALREADY have advanced to 1 before rev-0 decoder is released; generation stays 0
            assertEquals(1, cache.getRevision(appRev0.packageName))
            assertEquals(0L, cache.getGeneration())
            assertNull(
                "Stale rev-0 request after invalidation must immediately return null",
                repo.loadAppIcon(appRev0)
            )

            // Release blocked rev-0 decoder
            allowOldDecodeFinish.countDown()

            val rev0Result = rev0Caller.await()
            assertNull("Obsolete rev-0 decode must not return stale bitmap", rev0Result)
            assertNull("Stale bitmap must never be cached", cache.get(appRev0.componentKey))
            assertEquals(0L, cache.sizeBytes())
            assertEquals(0, repo.inFlightLoadCount())

            // Fresh request with revision 1 succeeds
            val appRev1 = appRev0.copy(iconRevision = 1)
            val rev1Result = repo.loadAppIcon(appRev1)
            assertSame(freshBitmap, rev1Result)
            assertSame(
                freshBitmap,
                cache.getIfTokenMatches(appRev1.packageName, IconCacheToken(1, 0L), appRev1.componentKey)
            )
            assertEquals(8192L, cache.sizeBytes())
            assertEquals(0, repo.inFlightLoadCount())
        }

    @Test
    fun `cancelling one caller propagates cancellation without aborting shared decode for other callers`() =
        runBlocking {
            val decodeStarted = CountDownLatch(1)
            val allowDecodeFinish = CountDownLatch(1)
            val sharedBitmap = TestBitmap(16, 16)
            val decodeCount = AtomicInteger(0)

            val cache = AppIconCache(maxBytes = 512L * 1024L)
            val repo = createRepo(cache) {
                decodeCount.incrementAndGet()
                decodeStarted.countDown()
                assertTrue(allowDecodeFinish.await(5, TimeUnit.SECONDS))
                CachedIconEntry(sharedBitmap, 4096)
            }

            val app = sampleApp()
            var caller1Cancelled = false
            val caller1 = launch(Dispatchers.Default) {
                try {
                    repo.loadAppIcon(app)
                } catch (_: CancellationException) {
                    caller1Cancelled = true
                }
            }
            assertTrue(decodeStarted.await(5, TimeUnit.SECONDS))

            // Join caller 2 deterministically BEFORE cancelling caller 1
            val caller2 = async(start = CoroutineStart.UNDISPATCHED) { repo.loadAppIcon(app) }
            assertTrue(caller2.isActive)
            assertEquals(1, decodeCount.get())
            assertEquals(1, repo.inFlightLoadCount())

            caller1.cancel()
            caller1.join()
            assertTrue("Cancelled caller must observe CancellationException", caller1Cancelled)

            allowDecodeFinish.countDown()
            val caller2Result = caller2.await()
            assertSame(sharedBitmap, caller2Result)
            assertEquals(1, decodeCount.get())
            assertEquals(0, repo.inFlightLoadCount())
            assertNotNull(cache.getIfTokenMatches(app.packageName, IconCacheToken(0, 0L), app.componentKey))
        }

    @Test
    fun `obsolete deferred exiting while newer generation decode is in-flight cannot remove newer entry`() =
        runBlocking {
            val firstDecodeStarted = CountDownLatch(1)
            val allowFirstFinish = CountDownLatch(1)
            val firstExited = CountDownLatch(1)
            val secondDecodeStarted = CountDownLatch(1)
            val allowSecondFinish = CountDownLatch(1)
            val decodeIndex = AtomicInteger(0)

            val bitmap1 = TestBitmap(8, 8)
            val bitmap2 = TestBitmap(16, 16)

            val cache = AppIconCache(maxBytes = 512L * 1024L)
            val repo = createRepo(cache) {
                val n = decodeIndex.incrementAndGet()
                if (n == 1) {
                    firstDecodeStarted.countDown()
                    assertTrue(allowFirstFinish.await(5, TimeUnit.SECONDS))
                    try {
                        CachedIconEntry(bitmap1, 2048)
                    } finally {
                        firstExited.countDown()
                    }
                } else {
                    secondDecodeStarted.countDown()
                    assertTrue(allowSecondFinish.await(5, TimeUnit.SECONDS))
                    CachedIconEntry(bitmap2, 4096)
                }
            }

            val app = sampleApp(revision = 0)
            val oldCaller = async(Dispatchers.Default) { repo.loadAppIcon(app) }
            assertTrue(firstDecodeStarted.await(5, TimeUnit.SECONDS))

            // Clear cache -> advances generation to 1 and cancels gen-0 in-flight entry
            repo.clearIconCache()
            assertEquals(1L, cache.getGeneration())
            assertEquals(0, repo.inFlightLoadCount())

            // Start newer gen-1 Deferred while old gen-0 decoder is still blocked
            val newCallerA = async(Dispatchers.Default) { repo.loadAppIcon(app) }
            assertTrue(secondDecodeStarted.await(5, TimeUnit.SECONDS))
            assertEquals(1, repo.inFlightLoadCount())

            // Release obsolete gen-0 Deferred while gen-1 Deferred is still in-flight
            allowFirstFinish.countDown()
            assertTrue(firstExited.await(5, TimeUnit.SECONDS))
            assertNull(oldCaller.await())

            // Newer gen-1 Deferred must remain registered so newCallerB deterministically deduplicates onto it
            assertEquals(
                "Obsolete Deferred must never remove newer Deferred registered for newer generation",
                1,
                repo.inFlightLoadCount()
            )
            val newCallerB = async(start = CoroutineStart.UNDISPATCHED) { repo.loadAppIcon(app) }
            assertTrue(newCallerB.isActive)
            assertEquals(2, decodeIndex.get())
            assertEquals(1, repo.inFlightLoadCount())

            allowSecondFinish.countDown()
            val results = awaitAll(newCallerA, newCallerB)
            results.forEach { assertSame(bitmap2, it) }
            assertEquals("Third caller must share decode #2, not start decode #3", 2, decodeIndex.get())
            assertSame(
                bitmap2,
                cache.getIfTokenMatches(app.packageName, IconCacheToken(0, 1L), app.componentKey)
            )
            assertEquals(4096L, cache.sizeBytes())
            assertEquals(0, repo.inFlightLoadCount())
        }

    @Test
    fun `custom decoder returning null does not fall back to PackageManager and allows subsequent retry`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val existingPkg = context.packageName
            // Ensure PackageManager has a real drawable icon for this package so any accidental
            // Elvis fallback to decodeIconEntry(app) would produce a non-null bitmap and fail this test.
            Shadows.shadowOf(context.packageManager)
                .setApplicationIcon(existingPkg, ColorDrawable(Color.RED))
            assertNotNull(context.packageManager.getApplicationIcon(existingPkg))

            val attempts = AtomicInteger(0)
            val recoveredBitmap = TestBitmap(16, 16)
            val cache = AppIconCache(maxBytes = 512L * 1024L)
            val repo = createRepo(cache) {
                when (attempts.incrementAndGet()) {
                    1 -> throw IllegalStateException("Transient PackageManager decode error")
                    2 -> null
                    else -> CachedIconEntry(recoveredBitmap, 4096)
                }
            }

            val app = sampleApp(pkg = existingPkg, revision = 0)

            // Attempt 1: exception returns null and cleans up in-flight entry
            assertNull(repo.loadAppIcon(app))
            assertEquals(1, attempts.get())
            assertEquals(0, repo.inFlightLoadCount())
            assertEquals(0L, cache.sizeBytes())

            // Attempt 2: injected custom decoder returns null -> MUST NOT fall back to PackageManager
            assertNull(
                "Returning null from customIconDecoder must NOT fall back to PackageManager",
                repo.loadAppIcon(app)
            )
            assertEquals(2, attempts.get())
            assertEquals(0, repo.inFlightLoadCount())
            assertEquals(0, cache.entryCount())
            assertEquals(0L, cache.sizeBytes())

            // Attempt 3: subsequent retry succeeds cleanly
            val recovered = repo.loadAppIcon(app)
            assertSame(recoveredBitmap, recovered)
            assertEquals(3, attempts.get())
            assertEquals(0, repo.inFlightLoadCount())
            assertEquals(4096L, cache.sizeBytes())
        }

    @Test
    fun `trimIconCache zero fraction while decoding advances generation, blocks stale insertion, and starts fresh decode`() =
        runBlocking {
            val oldDecodeStarted = CountDownLatch(1)
            val allowOldDecodeFinish = CountDownLatch(1)
            val oldDecodeExited = CountDownLatch(1)
            val newDecodeStarted = CountDownLatch(1)
            val allowNewDecodeFinish = CountDownLatch(1)
            val decodeCount = AtomicInteger(0)

            val oldBitmap = TestBitmap(12, 12)
            val newBitmap = TestBitmap(24, 24)
            assertNotSame(oldBitmap, newBitmap)

            val cache = AppIconCache(maxBytes = 512L * 1024L)
            val repo = createRepo(cache) {
                val invocation = decodeCount.incrementAndGet()
                if (invocation == 1) {
                    oldDecodeStarted.countDown()
                    assertTrue(allowOldDecodeFinish.await(5, TimeUnit.SECONDS))
                    try {
                        CachedIconEntry(oldBitmap, 4096)
                    } finally {
                        oldDecodeExited.countDown()
                    }
                } else {
                    newDecodeStarted.countDown()
                    assertTrue(allowNewDecodeFinish.await(5, TimeUnit.SECONDS))
                    CachedIconEntry(newBitmap, 8192)
                }
            }

            val app = sampleApp(revision = 0)

            // 1. Start decode with generation 0 and block inside decoder #1
            val oldCaller = async(Dispatchers.Default) { repo.loadAppIcon(app) }
            assertTrue(oldDecodeStarted.await(5, TimeUnit.SECONDS))
            assertEquals(0L, cache.getGeneration())
            assertEquals(1, repo.inFlightLoadCount())

            // 2. Invoke zero-fraction memory trim (TRIM_MEMORY_COMPLETE path)
            repo.trimIconCache(0f)

            // 3. Verify generation advances to 1, cache is empty, and obsolete in-flight entries are removed
            assertEquals(1L, cache.getGeneration())
            assertEquals(0, cache.entryCount())
            assertEquals(0L, cache.sizeBytes())
            assertEquals(0, repo.inFlightLoadCount())

            // 4. Start a new request for the same app while old decoder #1 remains blocked
            val newCaller = async(Dispatchers.Default) { repo.loadAppIcon(app) }
            assertTrue(newDecodeStarted.await(5, TimeUnit.SECONDS))
            assertEquals(
                "New request after trimIconCache(0f) must start a new decode instead of joining obsolete decode",
                2,
                decodeCount.get()
            )
            assertEquals(1, repo.inFlightLoadCount())

            // 5. Complete the new decode and verify newBitmap is cached
            allowNewDecodeFinish.countDown()
            val newResult = newCaller.await()
            assertSame(newBitmap, newResult)
            assertSame(
                newBitmap,
                cache.getIfTokenMatches(app.packageName, IconCacheToken(0, 1L), app.componentKey)
            )
            assertEquals(8192L, cache.sizeBytes())
            assertEquals(1, cache.entryCount())
            assertEquals(0, repo.inFlightLoadCount())

            // 6. Release old decoder #1 and verify stale bitmap is rejected without disturbing new cache state
            allowOldDecodeFinish.countDown()
            assertTrue(oldDecodeExited.await(5, TimeUnit.SECONDS))
            val oldResult = oldCaller.await()

            assertNull("Obsolete pre-trim caller must receive null", oldResult)
            assertSame(
                "Fresh post-trim bitmap must remain cached after old decoder finishes",
                newBitmap,
                cache.get(app.componentKey)
            )
            assertSame(
                newBitmap,
                cache.getIfTokenMatches(app.packageName, IconCacheToken(0, 1L), app.componentKey)
            )
            assertEquals(8192L, cache.sizeBytes())
            assertEquals(1, cache.entryCount())
            assertEquals(0, repo.inFlightLoadCount())
        }

    @Test
    fun `trimIconCache positive fraction trims LRU entries without advancing generation or cancelling in-flight decode`() =
        runBlocking {
            val decodeCStarted = CountDownLatch(1)
            val allowCFinish = CountDownLatch(1)

            val bitmapA = TestBitmap(16, 16)
            val bitmapB = TestBitmap(16, 16)
            val bitmapC = TestBitmap(16, 16)

            val appA = sampleApp(pkg = "com.example.a", revision = 0)
            val appB = sampleApp(pkg = "com.example.b", revision = 0)
            val appC = sampleApp(pkg = "com.example.c", revision = 0)

            // 128 KB budget -> 0.5f trim target is 64 KB
            val cache = AppIconCache(maxBytes = 128L * 1024L)
            val repo = createRepo(cache) { app ->
                when (app.packageName) {
                    appA.packageName -> CachedIconEntry(bitmapA, 40_000)
                    appB.packageName -> CachedIconEntry(bitmapB, 40_000)
                    appC.packageName -> {
                        decodeCStarted.countDown()
                        assertTrue(allowCFinish.await(5, TimeUnit.SECONDS))
                        CachedIconEntry(bitmapC, 24_000)
                    }
                    else -> null
                }
            }

            assertSame(bitmapA, repo.loadAppIcon(appA))
            assertSame(bitmapB, repo.loadAppIcon(appB))
            assertEquals(0L, cache.getGeneration())
            assertEquals(2, cache.entryCount())
            assertEquals(80_000L, cache.sizeBytes())

            // Start an in-flight decode for appC while generation is 0
            val callerC = async(Dispatchers.Default) { repo.loadAppIcon(appC) }
            assertTrue(decodeCStarted.await(5, TimeUnit.SECONDS))
            assertEquals(1, repo.inFlightLoadCount())

            // Partial trim (0.5f -> 64 KB target) should evict oldest entry appA without advancing generation
            repo.trimIconCache(0.5f)

            assertEquals("Positive-fraction trim must NOT advance cacheGeneration", 0L, cache.getGeneration())
            assertNull("Least-recently-used entry appA should be evicted to meet 64 KB target", cache.get(appA.componentKey))
            assertSame("More recent entry appB should remain cached", bitmapB, cache.get(appB.componentKey))
            assertEquals(40_000L, cache.sizeBytes())
            assertEquals(1, cache.entryCount())
            assertEquals("Positive-fraction trim must NOT cancel active in-flight decode", 1, repo.inFlightLoadCount())

            // Release appC decode and confirm it completes and caches cleanly at generation 0
            allowCFinish.countDown()
            assertSame(bitmapC, callerC.await())
            assertEquals(0L, cache.getGeneration())
            assertSame(
                bitmapC,
                cache.getIfTokenMatches(appC.packageName, IconCacheToken(0, 0L), appC.componentKey)
            )
            assertEquals(64_000L, cache.sizeBytes())
            assertEquals(2, cache.entryCount())
            assertEquals(0, repo.inFlightLoadCount())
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
