package com.example

import android.content.Intent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.data.AndroidAppRepository
import com.example.data.AppIconCache
import com.example.data.AppRepository
import com.example.data.CachedIconEntry
import com.example.data.IconCacheToken
import com.example.data.LauncherPreferencesRepository
import com.example.model.AccentPalette
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.DrawerLayoutMode
import com.example.model.IconSizeOption
import com.example.model.LauncherPreferences
import com.example.model.LauncherScreen
import com.example.model.ThemeMode
import com.example.ui.theme.fallbackColorForPackage
import com.example.viewmodel.LauncherViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class LauncherUnitTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createTestApps(): List<AppInfo> = listOf(
        AppInfo("com.android.browser", ".BrowserActivity", "Browser", "browser", 'B', isSystemApp = false),
        AppInfo("com.android.camera", ".CameraActivity", "Camera", "camera", 'C', isSystemApp = true),
        AppInfo("com.android.dialer", ".DialerActivity", "Phone", "phone", 'P', isSystemApp = true),
        AppInfo("com.android.settings", ".SettingsActivity", "Settings", "settings", 'S', isSystemApp = true),
        AppInfo("org.example.notes", ".NotesActivity", "Notes", "notes", 'N', isSystemApp = false)
    )

    private class FakeAppRepository(
        var apps: List<AppInfo> = emptyList(),
        var shouldFailDiscovery: Boolean = false,
        var discoveryErrorMessage: String = "PackageManager query failed",
        private val iconDelayGate: CompletableDeferred<Unit>? = null
    ) : AppRepository {
        val launchedPackages = mutableListOf<String>()
        val loadInstalledAppsCalls = AtomicInteger(0)
        val iconDecodeCalls = AtomicInteger(0)
        val callbackRegistrations = AtomicInteger(0)
        val callbackUnregistrations = AtomicInteger(0)
        private var packageChangeListener: (() -> Unit)? = null
        private val fakeCache = AppIconCache(maxBytes = 256L * 1024L)
        private val inFlight = mutableMapOf<String, CompletableDeferred<ImageBitmap?>>()

        fun triggerPackageChanged() {
            packageChangeListener?.invoke()
        }

        override suspend fun loadInstalledApps(): List<AppInfo> {
            loadInstalledAppsCalls.incrementAndGet()
            if (shouldFailDiscovery) {
                throw IllegalStateException(discoveryErrorMessage)
            }
            return apps
        }

        override fun getCachedIcon(componentKey: String): ImageBitmap? = fakeCache.get(componentKey)

        override suspend fun loadAppIcon(app: AppInfo): ImageBitmap? {
            fakeCache.get(app.componentKey)?.let { return it }
            val existing = synchronized(inFlight) { inFlight[app.componentKey] }
            if (existing != null) return existing.await()

            val deferred = CompletableDeferred<ImageBitmap?>()
            val prev = synchronized(inFlight) { inFlight.putIfAbsent(app.componentKey, deferred) }
            if (prev != null) return prev.await()

            return try {
                val token = fakeCache.getToken(app.packageName)
                iconDecodeCalls.incrementAndGet()
                iconDelayGate?.await()
                val bitmap = TestImageBitmap(16, 16)
                val inserted = fakeCache.putIfTokenMatches(
                    packageName = app.packageName,
                    expectedToken = IconCacheToken(app.iconRevision, token.cacheGeneration),
                    componentKey = app.componentKey,
                    entry = CachedIconEntry(bitmap, 16 * 16 * 4)
                )
                val result = if (inserted) bitmap else null
                deferred.complete(result)
                result
            } finally {
                synchronized(inFlight) { inFlight.remove(app.componentKey) }
            }
        }

        override fun cachedIconCount(): Int = fakeCache.entryCount()
        override fun iconCacheBytes(): Long = fakeCache.sizeBytes()
        override fun iconCacheBudgetBytes(): Long = fakeCache.maxBudgetBytes
        override fun trimIconCache(fraction: Float) = fakeCache.trimToFraction(fraction)
        override fun clearIconCache() {
            fakeCache.clear()
        }
        override fun invalidatePackageIcon(packageName: String) {
            fakeCache.invalidatePackage(packageName)
        }

        override fun launchApp(app: AppInfo): Result<Unit> {
            launchedPackages.add(app.packageName)
            return Result.success(Unit)
        }

        override suspend fun loadAppShortcuts(packageName: String): List<AppShortcutItem> = emptyList()
        override fun launchShortcut(shortcut: AppShortcutItem): Result<Unit> = Result.success(Unit)
        override fun openAppInfo(packageName: String): Result<Unit> = Result.success(Unit)
        override fun requestUninstall(packageName: String): Result<Unit> = Result.success(Unit)
        override fun openWallpaperPicker(): Result<Unit> = Result.success(Unit)
        override fun openClockApp(): Result<Unit> = Result.success(Unit)
        override fun openNotificationSettings(): Result<Unit> = Result.success(Unit)
        override fun createDefaultLauncherIntent(): Intent = Intent()
        override fun openHomeSettings(): Result<Unit> = Result.success(Unit)
        override fun isDefaultLauncher(): Boolean = true

        override fun registerPackageChangeCallback(onPackagesChanged: () -> Unit): () -> Unit {
            callbackRegistrations.incrementAndGet()
            packageChangeListener = onPackagesChanged
            return {
                callbackUnregistrations.incrementAndGet()
                packageChangeListener = null
            }
        }

        override fun release() = Unit
    }

    // --- PART A & H: Preferences & Colorful Icon Defaults ---

    @Test
    fun `colorful icons are enabled by default in model and DataStore`() = runTest(testDispatcher) {
        assertFalse(LauncherPreferences().monochromeIcons)

        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("default_colorful.preferences_pb") }
        )
        val repo = LauncherPreferencesRepository(dataStore)
        val defaults = repo.preferencesFlow.first()

        assertFalse("Colorful icons should be the default (monochromeIcons = false)", defaults.monochromeIcons)
        assertEquals(ThemeMode.DARK, defaults.themeMode)
        assertEquals(4, defaults.homeColumns)
    }

    @Test
    fun `upgrade preserves existing DataStore settings and explicit monochrome preference`() =
        runTest(testDispatcher) {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("upgrade_preserve.preferences_pb") }
            )

            // Simulate v1.0 saved preferences where user customized home pins & columns but never touched monochrome
            dataStore.edit { prefs ->
                prefs[intPreferencesKey("home_columns")] = 5
                prefs[stringPreferencesKey("home_pinned_components_csv")] =
                    "com.android.camera/.CameraActivity,org.example.notes/.NotesActivity"
            }

            val repo = LauncherPreferencesRepository(dataStore)
            val upgraded = repo.preferencesFlow.first()
            assertEquals(5, upgraded.homeColumns)
            assertEquals(
                listOf("com.android.camera/.CameraActivity", "org.example.notes/.NotesActivity"),
                upgraded.homePinnedComponents
            )
            assertFalse(
                "Users who never explicitly enabled monochrome should receive colorful icons on 1.1",
                upgraded.monochromeIcons
            )

            // Now simulate a user who explicitly enabled monochrome mode
            dataStore.edit { prefs ->
                prefs[booleanPreferencesKey("monochrome_drawer_icons")] = true
            }
            val explicitMono = repo.preferencesFlow.first()
            assertTrue("Explicit monochrome preference must be preserved", explicitMono.monochromeIcons)
            assertEquals(5, explicitMono.homeColumns)
        }

    @Test
    fun `preferences persist and reset cleanly to colorful defaults via DataStore`() =
        runTest(testDispatcher) {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("prefs_test.preferences_pb") }
            )
            val repo = LauncherPreferencesRepository(dataStore)

            repo.setThemeMode(ThemeMode.LIGHT)
            repo.setHomeColumns(5)
            repo.setDrawerLayout(DrawerLayoutMode.LIST)
            repo.setIconSize(IconSizeOption.LARGE)
            repo.setMonochromeIcons(true)
            repo.setShowClock(false)
            repo.saveHiddenPackages(setOf("org.example.notes"))

            val saved = repo.preferencesFlow.first()
            assertEquals(ThemeMode.LIGHT, saved.themeMode)
            assertEquals(5, saved.homeColumns)
            assertEquals(DrawerLayoutMode.LIST, saved.drawerLayout)
            assertEquals(IconSizeOption.LARGE, saved.iconSize)
            assertTrue(saved.monochromeIcons)
            assertFalse(saved.showClock)
            assertTrue("org.example.notes" in saved.hiddenPackages)

            repo.resetAllPreferences()
            val reset = repo.preferencesFlow.first()
            assertEquals(ThemeMode.DARK, reset.themeMode)
            assertEquals(AccentPalette.NOTHING_RED, reset.accentPalette)
            assertFalse(reset.useDynamicColor)
            assertEquals(4, reset.homeColumns)
            assertEquals(DrawerLayoutMode.GRID, reset.drawerLayout)
            assertFalse(reset.monochromeIcons)
            assertTrue(reset.showClock)
            assertTrue(reset.hiddenPackages.isEmpty())
        }

    @Test
    fun `v1_2 accent palette and dynamic color persist, migrate safely, and handle unknown enum values`() =
        runTest(testDispatcher) {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("v12_prefs.preferences_pb") }
            )

            // Simulate v1.1 stored prefs plus an unknown/corrupted accent_palette string
            dataStore.edit { prefs ->
                prefs[intPreferencesKey("home_columns")] = 3
                prefs[booleanPreferencesKey("monochrome_drawer_icons")] = false
                prefs[stringPreferencesKey("accent_palette")] = "UNKNOWN_FUTURE_PALETTE"
            }

            val repo = LauncherPreferencesRepository(dataStore)
            val migrated = repo.preferencesFlow.first()
            assertEquals(3, migrated.homeColumns)
            assertFalse(migrated.monochromeIcons)
            assertEquals(AccentPalette.NOTHING_RED, migrated.accentPalette)
            assertFalse(migrated.useDynamicColor)

            // Update via ViewModel
            val vm = LauncherViewModel(FakeAppRepository(createTestApps()), repo)
            advanceUntilIdle()

            vm.setAccentPalette(AccentPalette.ELECTRIC_BLUE)
            vm.setUseDynamicColor(true)
            val updated = vm.uiState.first {
                it.preferences.accentPalette == AccentPalette.ELECTRIC_BLUE &&
                    it.preferences.useDynamicColor
            }
            assertEquals(AccentPalette.ELECTRIC_BLUE, updated.preferences.accentPalette)
            assertTrue(updated.preferences.useDynamicColor)
            assertEquals(3, updated.preferences.homeColumns)

            vm.setAccentPalette(AccentPalette.SOFT_AMBER)
            val amber = vm.uiState.first { it.preferences.accentPalette == AccentPalette.SOFT_AMBER }
            assertEquals(AccentPalette.SOFT_AMBER, amber.preferences.accentPalette)
        }

    // --- PART B: Byte-Aware Icon Cache, Invalidation & Fallback ---

    @Test
    fun `icon cache enforces memory budget and evicts least recently used entries`() {
        val budgetBytes = 128L * 1024L // 128 KB budget
        val cache = AppIconCache(maxBytes = budgetBytes)
        val entrySizeBytes = 40 * 1024 // 40 KB per icon -> max 3 icons fit (120 KB <= 128 KB)

        for (i in 1..6) {
            val bmp = TestImageBitmap(8, 8)
            val pkg = "pkg.$i"
            assertTrue(
                cache.putIfTokenMatches(pkg, cache.getToken(pkg), "$pkg/.Main", CachedIconEntry(bmp, entrySizeBytes))
            )
        }

        assertTrue(
            "Cache bytes (${cache.sizeBytes()}) must stay within budget ($budgetBytes)",
            cache.sizeBytes() <= cache.maxBudgetBytes
        )
        assertTrue(cache.entryCount() <= 3)
        assertNull("Oldest entry should be evicted by LRU", cache.get("pkg.1/.Main"))
        assertNotNull("Most recent entry should remain cached", cache.get("pkg.6/.Main"))
    }

    @Test
    fun `icon cache invalidates updated package and bumps revision without affecting others`() {
        val cache = AppIconCache(maxBytes = 512L * 1024L)
        val bmpA = TestImageBitmap(8, 8)
        val bmpB = TestImageBitmap(8, 8)
        assertTrue(
            cache.putIfTokenMatches("com.foo", cache.getToken("com.foo"), "com.foo/.Main", CachedIconEntry(bmpA, 4096))
        )
        assertTrue(
            cache.putIfTokenMatches("com.bar", cache.getToken("com.bar"), "com.bar/.Main", CachedIconEntry(bmpB, 4096))
        )

        assertEquals(0, cache.getRevision("com.foo"))
        assertEquals(0, cache.getRevision("com.bar"))

        val newRevision = cache.invalidatePackage("com.foo")
        assertEquals(1, newRevision)
        assertEquals(1, cache.getRevision("com.foo"))
        assertEquals(0, cache.getRevision("com.bar"))
        assertNull("Evicted package icon must be removed from cache", cache.get("com.foo/.Main"))
        assertNotNull("Unrelated package icon must remain cached", cache.get("com.bar/.Main"))
    }

    @Test
    fun `fallback icon color is deterministic and safe for Int MIN_VALUE hashCode`() {
        val c1 = fallbackColorForPackage("org.example.notes")
        val c2 = fallbackColorForPackage("org.example.notes")
        assertEquals(c1, c2)

        // "polygenelubricants" has Java/Kotlin String.hashCode() == Int.MIN_VALUE
        val minHashKey = "polygenelubricants"
        assertEquals(Int.MIN_VALUE, minHashKey.hashCode())
        val edgeColor = fallbackColorForPackage(minHashKey)
        assertEquals(edgeColor, fallbackColorForPackage(minHashKey))
        assertTrue(com.example.ui.theme.FallbackIconPalette.contains(edgeColor))
    }

    @Test
    fun `concurrent icon loads for same app are deduplicated and do not mutate LauncherUiState`() =
        runTest(testDispatcher) {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("dedup_test.preferences_pb") }
            )
            val gate = CompletableDeferred<Unit>()
            val apps = createTestApps()
            val fakeRepo = FakeAppRepository(apps = apps, iconDelayGate = gate)
            val vm = LauncherViewModel(fakeRepo, LauncherPreferencesRepository(dataStore))
            advanceUntilIdle()

            // Count uiState emissions while loading icons
            var stateEmissionsDuringIconLoad = 0
            val collectorJob = launch {
                var first = true
                vm.uiState.collect {
                    if (first) {
                        first = false
                    } else {
                        stateEmissionsDuringIconLoad++
                    }
                }
            }

            val target = apps.first()
            val d1 = async { vm.loadIcon(target) }
            val d2 = async { vm.loadIcon(target) }
            val d3 = async { vm.loadIcon(target) }
            gate.complete(Unit)
            val results = awaitAll(d1, d2, d3)

            collectorJob.cancel()

            assertTrue(results.all { it != null })
            assertEquals("Concurrent icon requests should decode once", 1, fakeRepo.iconDecodeCalls.get())
            assertEquals(
                "Icon loading must NOT trigger main LauncherUiState emissions",
                0,
                stateEmissionsDuringIconLoad
            )

            // Telemetry refreshes on demand (e.g. entering Settings)
            vm.openSettings()
            assertEquals(1, vm.telemetry.value.cachedIconCount)
            assertTrue(vm.telemetry.value.iconCacheBytes > 0L)
        }

    // --- PART D & E: Discovery Reliability, Retry, Debounce & Lifecycle ---

    @Test
    fun `app discovery failure resets loading state, exposes error, and recovers on retry`() =
        runTest(testDispatcher) {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("error_retry.preferences_pb") }
            )
            val fakeRepo = FakeAppRepository(
                apps = createTestApps(),
                shouldFailDiscovery = true,
                discoveryErrorMessage = "Simulated PackageManager failure"
            )
            val vm = LauncherViewModel(fakeRepo, LauncherPreferencesRepository(dataStore))
            advanceUntilIdle()

            assertFalse("isLoadingApps must reset to false after failure", vm.uiState.value.isLoadingApps)
            assertEquals("Simulated PackageManager failure", vm.uiState.value.appDiscoveryError)
            assertTrue(vm.uiState.value.allApps.isEmpty())

            // Now recover and retry
            fakeRepo.shouldFailDiscovery = false
            vm.retryAppDiscovery()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoadingApps)
            assertNull(vm.uiState.value.appDiscoveryError)
            assertEquals(5, vm.uiState.value.allApps.size)
        }

    @Test
    fun `failed refresh preserves previously loaded app list`() = runTest(testDispatcher) {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("preserve_list.preferences_pb") }
        )
        val fakeRepo = FakeAppRepository(apps = createTestApps(), shouldFailDiscovery = false)
        val vm = LauncherViewModel(fakeRepo, LauncherPreferencesRepository(dataStore))
        advanceUntilIdle()
        assertEquals(5, vm.uiState.value.allApps.size)

        // Subsequent refresh fails
        fakeRepo.shouldFailDiscovery = true
        vm.refreshInstalledApps(showLoadingIfEmpty = false)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoadingApps)
        assertNotNull(vm.uiState.value.appDiscoveryError)
        assertEquals(
            "Last successfully loaded apps must remain intact on refresh error",
            5,
            vm.uiState.value.allApps.size
        )
    }

    @Test
    fun `rapid package change callbacks debounce into a single refresh and obey lifecycle`() =
        runTest {
            val stdDispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(stdDispatcher)
            try {
                val dataStore = PreferenceDataStoreFactory.create(
                    scope = backgroundScope,
                    produceFile = { tempFolder.newFile("debounce_lifecycle.preferences_pb") }
                )
                val fakeRepo = FakeAppRepository(apps = createTestApps())
                val vm = LauncherViewModel(
                    appRepository = fakeRepo,
                    preferencesRepository = LauncherPreferencesRepository(dataStore),
                    packageRefreshDebounceMs = 200L
                )
                advanceUntilIdle()
                assertEquals(1, fakeRepo.loadInstalledAppsCalls.get())

                // Become visible -> registers callback
                vm.onLauncherVisible()
                assertEquals(1, fakeRepo.callbackRegistrations.get())

                // Fire 5 rapid package updates within 100ms -> should coalesce into 1 refresh
                repeat(5) {
                    fakeRepo.triggerPackageChanged()
                    advanceTimeBy(20L)
                }
                advanceTimeBy(250L)
                advanceUntilIdle()
                assertEquals(2, fakeRepo.loadInstalledAppsCalls.get())

                // Become hidden -> unregisters callback (zero background churn)
                vm.onLauncherHidden()
                assertEquals(1, fakeRepo.callbackUnregistrations.get())

                // Return visible -> re-registers callback & checks for updates missed while hidden
                vm.onLauncherVisible()
                advanceUntilIdle()
                assertEquals(2, fakeRepo.callbackRegistrations.get())
                assertEquals(3, fakeRepo.loadInstalledAppsCalls.get())
            } finally {
                Dispatchers.setMain(testDispatcher)
            }
        }

    // --- PART G: Internationalization & Unicode Grouping ---

    @Test
    fun `computeSectionLetter supports English, accented Latin, Persian, Arabic, digits, and symbols`() {
        // English & accented Latin
        assertEquals('A', AndroidAppRepository.computeSectionLetter("Android"))
        assertEquals('z'.uppercaseChar(), AndroidAppRepository.computeSectionLetter("zoom"))
        assertEquals('E', AndroidAppRepository.computeSectionLetter("Éclair"))

        // Persian letters
        assertEquals('پ', AndroidAppRepository.computeSectionLetter("پیام‌رسان"))
        assertEquals('ش', AndroidAppRepository.computeSectionLetter("شماره‌گیر"))
        assertEquals('ا', AndroidAppRepository.computeSectionLetter("آپ"))
        assertEquals('ک', AndroidAppRepository.computeSectionLetter("کتابخانه"))

        // Arabic letters & normalization
        assertEquals('م', AndroidAppRepository.computeSectionLetter("ملاحظات"))
        assertEquals('ا', AndroidAppRepository.computeSectionLetter("أخبار"))
        assertEquals('ی', AndroidAppRepository.computeSectionLetter("يوتيوب"))
        assertEquals('ک', AndroidAppRepository.computeSectionLetter("كاميرا"))

        // Digits (ASCII & Persian) and symbols -> '#'
        assertEquals('#', AndroidAppRepository.computeSectionLetter("1Password"))
        assertEquals('#', AndroidAppRepository.computeSectionLetter("۱۲۳ اپلیکیشن"))
        assertEquals('#', AndroidAppRepository.computeSectionLetter("@Notes"))
        assertEquals('#', AndroidAppRepository.computeSectionLetter("_Debug"))
        assertEquals('#', AndroidAppRepository.computeSectionLetter("   "))
    }

    @Test
    fun `drawer search supports Persian, Arabic keyboard variants, English, and hidden app filtering`() {
        val apps = createTestApps() + listOf(
            AppInfo(
                packageName = "ir.example.ketab",
                activityName = ".Main",
                label = "کتابخوان",
                normalizedLabel = AndroidAppRepository.normalizeSearchText("کتابخوان"),
                sectionLetter = AndroidAppRepository.computeSectionLetter("کتابخوان")
            ),
            AppInfo(
                packageName = "ir.example.payam",
                activityName = ".Main",
                label = "پیامک",
                normalizedLabel = AndroidAppRepository.normalizeSearchText("پیامک"),
                sectionLetter = AndroidAppRepository.computeSectionLetter("پیامک")
            )
        )

        // Search Persian app using Arabic Kaf (ك)
        val persianMatch = LauncherViewModel.filterDrawerApps(
            allApps = apps,
            hiddenPackages = emptySet(),
            query = "كتاب",
            sectionLetter = null
        )
        assertEquals(listOf("ir.example.ketab"), persianMatch.map { it.packageName })

        // English search
        val englishMatch = LauncherViewModel.filterDrawerApps(
            allApps = apps,
            hiddenPackages = emptySet(),
            query = "not",
            sectionLetter = null
        )
        assertEquals(listOf("org.example.notes"), englishMatch.map { it.packageName })

        // Hidden apps excluded
        val filteredHidden = LauncherViewModel.filterDrawerApps(
            allApps = apps,
            hiddenPackages = setOf("org.example.notes", "ir.example.payam"),
            query = "",
            sectionLetter = null
        )
        assertFalse(filteredHidden.any { it.packageName == "org.example.notes" })
        assertFalse(filteredHidden.any { it.packageName == "ir.example.payam" })
        assertEquals(5, filteredHidden.size)
    }

    @Test
    fun `viewModel discovers apps, launches app, reorders home grid, and navigates back`() =
        runTest(testDispatcher) {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("vm_test.preferences_pb") }
            )
            val prefsRepo = LauncherPreferencesRepository(dataStore)
            val apps = createTestApps()
            val fakeRepo = FakeAppRepository(apps)
            val vm = LauncherViewModel(fakeRepo, prefsRepo)

            advanceUntilIdle()

            assertEquals(5, vm.uiState.value.allApps.size)
            assertFalse(vm.uiState.value.isLoadingApps)

            // Pin two apps explicitly and reorder them
            val notes = apps.last()
            val browser = apps.first()
            prefsRepo.saveHomePinnedComponents(listOf(browser.componentKey, notes.componentKey))
            vm.uiState.first {
                it.preferences.homePinnedComponents == listOf(browser.componentKey, notes.componentKey)
            }

            vm.reorderHomePinned(0, 1)
            val reorderedState = vm.uiState.first {
                it.preferences.homePinnedComponents == listOf(notes.componentKey, browser.componentKey)
            }
            assertEquals(
                listOf(notes.componentKey, browser.componentKey),
                reorderedState.preferences.homePinnedComponents
            )

            // Launch app
            vm.launchApp(notes) { "Failed $it" }
            assertEquals(listOf("org.example.notes"), fakeRepo.launchedPackages)

            // Navigation backstack behavior
            vm.openSettings()
            assertEquals(LauncherScreen.SETTINGS, vm.uiState.value.currentScreen)
            vm.openHiddenApps()
            assertEquals(LauncherScreen.HIDDEN_APPS, vm.uiState.value.currentScreen)
            assertTrue(vm.handleBackNavigation())
            assertEquals(LauncherScreen.SETTINGS, vm.uiState.value.currentScreen)
            assertTrue(vm.handleBackNavigation())
            assertEquals(LauncherScreen.HOME, vm.uiState.value.currentScreen)
        }

    private class TestImageBitmap(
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
