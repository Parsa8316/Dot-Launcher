package com.example

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.test.core.app.ApplicationProvider
import com.example.data.AndroidAppRepository
import com.example.data.AppIconCache
import com.example.data.iconpack.AndroidIconPackManager
import com.example.data.iconpack.AppFilterParseResult
import com.example.data.iconpack.AppFilterParser
import com.example.data.iconpack.IconPackInfo
import com.example.data.iconpack.IconPackProvider
import com.example.model.AppInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IconPackManagerTest {

    @Test
    fun appFilterParser_parsesComponentMappingsAndPackageFallback() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <resources>
                <item component="ComponentInfo{com.whatsapp/com.whatsapp.Main}" drawable="ic_whatsapp" />
                <item component="ComponentInfo{com.camera/.CameraActivity}" drawable="ic_camera" />
                <item component="ComponentInfo{com.notes}" drawable="ic_notes_pkg" />
                <item component="InvalidFormat" drawable="ignored" />
            </resources>
        """.trimIndent()

        val result = AppFilterParser.parse(xml)
        assertTrue(result is AppFilterParseResult.Success)
        val index = (result as AppFilterParseResult.Success).index

        assertEquals("ic_whatsapp", index.lookupDrawableName("com.whatsapp", "com.whatsapp.Main"))
        assertEquals("ic_whatsapp", index.lookupDrawableName("com.whatsapp", "com.whatsapp.OtherActivity"))
        assertEquals("ic_camera", index.lookupDrawableName("com.camera", "com.camera.CameraActivity"))
        assertEquals("ic_camera", index.lookupDrawableName("com.camera", ".CameraActivity"))
        assertEquals("ic_notes_pkg", index.lookupDrawableName("com.notes", "com.notes.Launcher"))
        assertNull(index.lookupDrawableName("com.unknown", "com.unknown.Main"))
    }

    @Test
    fun appFilterParser_rejectsMalformedXmlGracefully() {
        val malformed = "<resources><item component=\"ComponentInfo{com.a/A}\" drawable=\"x\""
        val result = AppFilterParser.parse(malformed)
        assertTrue(result is AppFilterParseResult.Failure)

        val emptyResult = AppFilterParser.parse("   ")
        assertTrue(emptyResult is AppFilterParseResult.Failure)
    }

    @Test
    fun switchingIconPack_invalidatesIconCacheGenerationAndReloadsPackDrawable() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = AppIconCache(maxBytes = 4L * 1024L * 1024L)
        val fakeProvider = object : IconPackProvider {
            var loadCount = 0
            override fun discoverInstalledIconPacks(): List<IconPackInfo> =
                listOf(IconPackInfo("com.pack.red", "Red Pack"))

            override fun isIconPackInstalled(packageName: String): Boolean =
                packageName == "com.pack.red"

            override fun loadIconDrawable(
                iconPackPackage: String,
                appPackageName: String,
                appActivityName: String
            ): Drawable? {
                if (iconPackPackage == "com.pack.red" && appPackageName == "com.target") {
                    loadCount++
                    return ColorDrawable(Color.RED)
                }
                return null
            }

            override fun invalidatePackCache(packageName: String?) = Unit
        }

        val repo = AndroidAppRepository(
            context = context,
            iconCache = cache,
            iconPackProvider = fakeProvider
        )
        try {
            val app = AppInfo(
                packageName = "com.target",
                activityName = "com.target.Main",
                label = "Target",
                normalizedLabel = "target",
                sectionLetter = 'T',
                iconRevision = cache.getRevision("com.target")
            )

            // Activate icon pack -> loads red pack icon into cache
            val genBefore = cache.getGeneration()
            repo.setSelectedIconPack("com.pack.red")
            assertTrue(cache.getGeneration() > genBefore)

            val packIcon = repo.loadAppIcon(app)
            assertNotNull(packIcon)
            assertEquals(1, fakeProvider.loadCount)
            assertNotNull(repo.getCachedIcon(app.componentKey))

            // Switch back to system default -> cache MUST be cleared and generation bumped
            val genMid = cache.getGeneration()
            repo.setSelectedIconPack(null)
            assertTrue(cache.getGeneration() > genMid)
            assertNull(repo.getCachedIcon(app.componentKey))
            assertEquals(0, repo.cachedIconCount())
        } finally {
            repo.release()
        }
    }

    @Test
    fun discoverInstalledIconPacks_findsStandardThemePackages() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)

        val resolveInfo = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.example.iconpack.mono"
                name = "com.example.iconpack.mono.MainActivity"
                applicationInfo = ApplicationInfo().apply {
                    packageName = "com.example.iconpack.mono"
                    nonLocalizedLabel = "Mono Dot Pack"
                }
            }
        }
        shadowPm.addResolveInfoForIntent(Intent("org.adw.launcher.THEMES"), resolveInfo)

        val manager = AndroidIconPackManager(context)
        val packs = manager.discoverInstalledIconPacks()
        assertTrue(packs.any { it.packageName == "com.example.iconpack.mono" })
    }
}
