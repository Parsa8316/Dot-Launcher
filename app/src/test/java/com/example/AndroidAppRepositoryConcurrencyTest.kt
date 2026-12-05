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
import kotlinx.coroutines.delay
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
    fun `cache invalidation mid-decode prevents stale insertion and stale return value`() = runBlocking {
        val decodeStarted = CountDownLatch(1)
        val allowDecodeFinish = CountDownLatch(1)
        val staleBitmap = TestBitmap(12, 12)
        val freshBitmap = TestBitmap(24, 24)
        val decodeCount = AtomicInteger(0)

        val cache = AppIconCache(maxBytes = 512L * 1024L)
        val repo = createRepo(cache) { app ->
            val call = decodeCount.incrementAndGet()
            if (call == 1) {
                decodeStarted.countDown()
                assertTrue(allowDecodeFinish.await(5, TimeUnit.SECONDS))
                CachedIconEntry(staleBitmap, 4096)
            } else {
                CachedIconEntry(freshBitmap, 8192)
            }
        }

        val appRev0 = sampleApp(revision = 0)
        val callerFuture = async(Dispatchers.Default) { repo.loadAppIcon(appRev0) }

        assertTrue(decodeStarted.await(5, TimeUnit.SECONDS))
        // Simulate package invalidation while decode #1 is still in flight
        val bumpedRevision = cache.invalidatePackage(appRev0.packageName)
        assertEquals(1, bumpedRevision)
        allowDecodeFinish.countDown()

        val staleResult = callerFuture.await()
        assertNull("Caller must not receive stale bitmap after revision bump", staleResult)
        assertNull("Cache must not contain stale bitmap", cache.get(appRev0.componentKey))
        assertEquals(0L, cache.sizeBytes())
        assertEquals(0, repo.inFlightLoadCount())

        // Fresh request with updated revision decodes and caches new icon
        val appRev1 = appRev0.copy(iconRevision = 1)
        val freshResult = repo.loadAppIcon(appRev1)
        assertSame(freshBitmap, freshResult)
        assertSame(freshBitmap, cache.getIfRevisionMatches(appRev1.packageName, 1, appRev1.componentKey))
        assertEquals(8192L, cache.sizeBytes())
        assertEquals(0, repo.inFlightLoadCount())
    }

    @Test
    fun `repository invalidatePackageIcon cancels in-flight decode cleanly and allows revision 1 load`() =
        runBlocking {
            val decodeStarted = CountDownLatch(1)
            val allowDecodeFinish = CountDownLatch(1)
            val staleBitmap = TestBitmap(12, 12)
            val freshBitmap = TestBitmap(20, 20)
            val decodeCalls = AtomicInteger(0)

            val cache = AppIconCache(maxBytes = 512L * 1024L)
            val repo = createRepo(cache) { app ->
                if (app.iconRevision == 0) {
                    decodeCalls.incrementAndGet()
                    decodeStarted.countDown()
                    allowDecodeFinish.await(5, TimeUnit.SECONDS)
                    CachedIconEntry(staleBitmap, 4096)
                } else {
                    decodeCalls.incrementAndGet()
                    CachedIconEntry(freshBitmap, 6144)
                }
            }

            val appRev0 = sampleApp(revision = 0)
            val callerJob = async(Dispatchers.Default) { repo.loadAppIcon(appRev0) }

            assertTrue(decodeStarted.await(5, TimeUnit.SECONDS))
            repo.invalidatePackageIcon(appRev0.packageName)
            allowDecodeFinish.countDown()

            val resultRev0 = callerJob.await()
            assertNull("Active caller should receive null rather than stale icon", resultRev0)
            assertNull(cache.get(appRev0.componentKey))
            assertEquals(1, cache.getRevision(appRev0.packageName))
            assertEquals(0, repo.inFlightLoadCount())

            val resultRev1 = repo.loadAppIcon(appRev0.copy(iconRevision = 1))
            assertSame(freshBitmap, resultRev1)
            assertEquals(0, repo.inFlightLoadCount())
        }

    @Test
    fun `cancelling one caller does not abort shared decode for another caller and cleans up map`() =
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
            assertTrue(caller1Cancelled)

            allowDecodeFinish.countDown()
            val caller2Result = caller2.await()
            assertSame(sharedBitmap, caller2Result)
            assertEquals(1, decodeCount.get())

            // Allow invokeOnCompletion callback on Dispatchers.IO to complete
            var remaining = repo.inFlightLoadCount()
            repeat(20) {
                if (remaining == 0) return@repeat
                delay(20)
                remaining = repo.inFlightLoadCount()
            }
            assertEquals(0, remaining)
            assertNotNull(cache.getIfRevisionMatches(app.packageName, 0, app.componentKey))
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
