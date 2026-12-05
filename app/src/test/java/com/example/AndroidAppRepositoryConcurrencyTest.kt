package com.example

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.test.core.app.ApplicationProvider
import com.example.data.AndroidAppRepository
import com.example.data.AppIconCache
import com.example.data.CachedIconEntry
import com.example.model.AppInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
    fun `concurrent loadAppIcon callers share a single decode and clean up inFlight map`() = runBlocking {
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
        val d1 = async(Dispatchers.Default) { repo.loadAppIcon(app) }
        val d2 = async(Dispatchers.Default) { repo.loadAppIcon(app) }
        val d3 = async(Dispatchers.Default) { repo.loadAppIcon(app) }

        assertTrue(decodeStarted.await(5, TimeUnit.SECONDS))
        allowDecodeFinish.countDown()

        val results = awaitAll(d1, d2, d3)
        assertEquals(1, decodeCount.get())
        results.forEach { assertSame(decodedBitmap, it) }
        assertSame(decodedBitmap, cache.getIfRevisionMatches(app.packageName, 0, app.componentKey))
        assertEquals(4096L, cache.sizeBytes())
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

            // Revision must ALREADY have advanced to 1 before rev-0 decoder is released
            assertEquals(1, cache.getRevision(appRev0.packageName))
            assertNull("Stale rev-0 request after invalidation must immediately return null", repo.loadAppIcon(appRev0))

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
            assertSame(freshBitmap, cache.getIfRevisionMatches(appRev1.packageName, 1, appRev1.componentKey))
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
            val caller2 = async(Dispatchers.Default) { repo.loadAppIcon(app) }

            assertTrue(decodeStarted.await(5, TimeUnit.SECONDS))
            caller1.cancel()
            caller1.join()
            assertTrue("Cancelled caller must observe CancellationException", caller1Cancelled)

            allowDecodeFinish.countDown()
            val caller2Result = caller2.await()
            assertSame(sharedBitmap, caller2Result)
            assertEquals(1, decodeCount.get())
            assertEquals(0, repo.inFlightLoadCount())
            assertNotNull(cache.getIfRevisionMatches(app.packageName, 0, app.componentKey))
        }

    @Test
    fun `obsolete deferred finishing after replacement cannot remove newer in-flight entry under same key`() =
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

            // Remove old Deferred from map via clearIconCache while its blocking decoder is still running
            repo.clearIconCache()
            assertEquals(0, repo.inFlightLoadCount())

            // Start a newer Deferred under the SAME loadKey (componentKey#0)
            val newCallerA = async(Dispatchers.Default) { repo.loadAppIcon(app) }
            assertTrue(secondDecodeStarted.await(5, TimeUnit.SECONDS))
            assertEquals(1, repo.inFlightLoadCount())

            // Release the older obsolete Deferred so its finally/completion runs while newer Deferred is still in-flight
            allowFirstFinish.countDown()
            assertTrue(firstExited.await(5, TimeUnit.SECONDS))
            assertNull(oldCaller.await())

            // Newer Deferred must still remain registered in inFlightIconLoads so another caller deduplicates onto it
            assertEquals(
                "Obsolete Deferred must never remove newer Deferred registered under the same key",
                1,
                repo.inFlightLoadCount()
            )
            val newCallerB = async(Dispatchers.Default) { repo.loadAppIcon(app) }

            allowSecondFinish.countDown()
            val results = awaitAll(newCallerA, newCallerB)
            results.forEach { assertSame(bitmap2, it) }
            assertEquals("Third caller should have shared decode #2, not started decode #3", 2, decodeIndex.get())
            assertEquals(0, repo.inFlightLoadCount())
        }

    @Test
    fun `failed decode does not leak in-flight entry and allows subsequent retry to succeed`() =
        runBlocking {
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

            val app = sampleApp()
            assertNull(repo.loadAppIcon(app))
            assertEquals(0, repo.inFlightLoadCount())

            assertNull(repo.loadAppIcon(app))
            assertEquals(0, repo.inFlightLoadCount())

            val recovered = repo.loadAppIcon(app)
            assertSame(recoveredBitmap, recovered)
            assertEquals(3, attempts.get())
            assertEquals(0, repo.inFlightLoadCount())
            assertEquals(4096L, cache.sizeBytes())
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
