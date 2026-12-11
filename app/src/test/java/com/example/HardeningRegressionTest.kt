package com.example

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AndroidAppRepository
import com.example.data.AppIconCache
import com.example.data.AppRepository
import com.example.data.CachedIconEntry
import com.example.data.LauncherPreferencesRepository
import com.example.data.PreferencesBackupStore
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.LauncherBackupManager
import com.example.data.backup.RestoreRecoveryResult
import com.example.data.backup.StartupRecoveryState
import com.example.data.iconpack.IconPackInfo
import com.example.data.workspace.RoomWorkspaceRepository
import com.example.data.workspace.WorkspaceDatabase
import com.example.data.workspace.WorkspaceItemModel
import com.example.data.workspace.WorkspaceResult
import com.example.model.AccentPalette
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.LauncherPreferences
import com.example.model.LauncherScreen
import com.example.model.ThemeMode
import com.example.notifications.NotificationDotStore
import com.example.viewmodel.LauncherViewModel
import com.example.widgets.AndroidWidgetHostBridge
import com.example.widgets.LauncherAppWidgetHost
import com.example.widgets.LauncherAppWidgetHostView
import com.example.widgets.WidgetBindStartResult
import com.example.widgets.WidgetFlowController
import com.example.widgets.WidgetHostBridge
import com.example.widgets.WidgetProviderOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HardeningRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        viewModelStore = ViewModelStore()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        dataStoreScope.cancel()
        Dispatchers.resetMain()
    }

    private fun newBitmapEntry(width: Int = 64, height: Int = 64): CachedIconEntry {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return CachedIconEntry(
            bitmap = bmp.asImageBitmap(),
            sizeBytes = bmp.allocationByteCount.coerceAtLeast(1)
        )
    }

    private fun createViewModel(
        key: String,
        appRepo: AppRepository,
        prefsRepo: LauncherPreferencesRepository,
        workspaceRepo: RoomWorkspaceRepository,
        widgetBridge: WidgetHostBridge? = null,
        dotStore: NotificationDotStore = NotificationDotStore(initialEnabled = false),
        notifAccessGranted: Boolean = false
    ): LauncherViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return LauncherViewModel(
                    appRepository = appRepo,
                    preferencesRepository = prefsRepo,
                    workspaceRepository = workspaceRepo,
                    widgetHostBridge = widgetBridge,
                    notificationDotStore = dotStore,
                    notificationAccessChecker = { notifAccessGranted },
                    packageRefreshDebounceMs = 0L,
                    ioDispatcher = Dispatchers.Unconfined
                ) as T
            }
        }
        return ViewModelProvider(viewModelStore, factory)[key, LauncherViewModel::class.java]
    }

    private suspend fun waitUntil(timeoutMs: Long = 4_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition")
            }
            delay(15)
        }
    }

    // -------------------------------------------------------------------------
    // 1. Icon Cache Stress, Invalidation, Eviction, Failure & Memory Trim
    // -------------------------------------------------------------------------

    @Test
    fun iconCache_concurrentLoadTrimClearAndRevisionBump_respectsBudgetAndNeverPoisonsCache() =
        runBlocking {
            val budgetBytes = 128L * 1024L // ~8 icons at 16KB each (64x64 ARGB_8888)
            val cache = AppIconCache(maxBytes = budgetBytes)
            val apps = (1..20).map { i ->
                AppInfo("com.stress.app$i", ".Main", "App $i", "app $i", 'A', iconRevision = 0)
            }
            val shouldFailApp5 = AtomicBoolean(true)
            val repo = AndroidAppRepository(
                context = context,
                iconCache = cache,
                iconDecoder = { app ->
                    if (app.packageName == "com.stress.app5" && shouldFailApp5.get()) {
                        null
                    } else {
                        newBitmapEntry(64, 64)
                    }
                }
            )
            try {
                val jobs = (1..20).map { idx ->
                    async(Dispatchers.Default) {
                        val app = apps[idx - 1]
                        repo.loadAppIcon(app)
                        if (idx % 4 == 0) repo.invalidatePackageIcon(app.packageName)
                        if (idx % 5 == 0) repo.trimIconCache(0.5f)
                        if (idx % 9 == 0) repo.clearIconCache()
                    }
                }
                jobs.awaitAll()

                assertTrue(
                    "Icon cache bytes (${repo.iconCacheBytes()}) must never exceed budget ($budgetBytes)",
                    repo.iconCacheBytes() <= budgetBytes
                )

                // Failed decode for app5 must NOT poison the cache once decoder succeeds
                assertNull(repo.getCachedIcon(apps[4].componentKey))
                shouldFailApp5.set(false)
                val recovered = repo.loadAppIcon(apps[4])
                assertNotNull("Icon load should succeed cleanly after transient failure", recovered)

                // Trim to 0f empties cache cleanly
                repo.trimIconCache(0f)
                assertEquals(0, repo.cachedIconCount())
                assertEquals(0L, repo.iconCacheBytes())
            } finally {
                repo.release()
            }
        }

    @Test
    fun iconCache_clearDuringInFlightDecode_blocksStaleRepopulationAndServesFreshRequest() =
        runBlocking {
            val oldDecodeStarted = CountDownLatch(1)
            val allowOldDecodeFinish = CountDownLatch(1)
            val freshDecodeStarted = CountDownLatch(1)
            val allowFreshDecodeFinish = CountDownLatch(1)
            val decodeInvocations = AtomicInteger(0)

            val staleEntry = newBitmapEntry(32, 32)
            val freshEntry = newBitmapEntry(64, 64)
            assertNotSame(staleEntry.bitmap, freshEntry.bitmap)

            val cache = AppIconCache(maxBytes = 512L * 1024L)
            val repo = AndroidAppRepository(
                context = context,
                iconCache = cache,
                iconDecoder = {
                    when (decodeInvocations.incrementAndGet()) {
                        1 -> {
                            oldDecodeStarted.countDown()
                            assertTrue(allowOldDecodeFinish.await(5, TimeUnit.SECONDS))
                            staleEntry
                        }

                        else -> {
                            freshDecodeStarted.countDown()
                            assertTrue(allowFreshDecodeFinish.await(5, TimeUnit.SECONDS))
                            freshEntry
                        }
                    }
                }
            )
            try {
                val app = AppInfo("com.race.app", ".Main", "RaceApp", "raceapp", 'R', iconRevision = 0)

                // 1-2. Start icon decode and pause it deterministically before cache insertion
                val preClearCaller1 = async(Dispatchers.Default) { repo.loadAppIcon(app) }
                assertTrue(oldDecodeStarted.await(5, TimeUnit.SECONDS))
                assertEquals(0L, cache.getGeneration())
                assertEquals(1, decodeInvocations.get())

                // Attach a second concurrent caller waiting on the same pre-clear in-flight decode
                val preClearCaller2 = async(start = CoroutineStart.UNDISPATCHED) { repo.loadAppIcon(app) }
                assertTrue(preClearCaller2.isActive)
                assertEquals(1, repo.inFlightLoadCount())

                // 3. Clear cache and advance its generation while decode #1 is paused
                repo.clearIconCache()
                assertEquals(1L, cache.getGeneration())
                assertEquals(0, repo.cachedIconCount())
                assertEquals(0L, repo.iconCacheBytes())
                assertEquals(0, repo.inFlightLoadCount())

                // 4. Resume the old decode and await both pre-clear callers
                allowOldDecodeFinish.countDown()
                val preClearResults = awaitAll(preClearCaller1, preClearCaller2)

                // 5. Verify neither caller received stale bitmap AND stale result did NOT repopulate cache
                preClearResults.forEach { result ->
                    assertNull("Pre-clear caller must not receive stale bitmap after cache clear", result)
                }
                assertNull(
                    "Stale pre-clear decode must never repopulate cache after generation advance",
                    repo.getCachedIcon(app.componentKey)
                )
                assertEquals(0, repo.cachedIconCount())
                assertEquals(0L, repo.iconCacheBytes())

                // 6. Verify subsequent concurrent fresh requests execute a new decode and succeed cleanly
                val freshCaller1 = async(Dispatchers.Default) { repo.loadAppIcon(app) }
                assertTrue(freshDecodeStarted.await(5, TimeUnit.SECONDS))
                val freshCaller2 = async(start = CoroutineStart.UNDISPATCHED) { repo.loadAppIcon(app) }
                assertTrue(freshCaller2.isActive)
                assertEquals(2, decodeInvocations.get())

                allowFreshDecodeFinish.countDown()
                val freshResults = awaitAll(freshCaller1, freshCaller2)
                freshResults.forEach { result ->
                    assertSame("Fresh concurrent callers must receive fresh bitmap", freshEntry.bitmap, result)
                }
                assertSame(freshEntry.bitmap, repo.getCachedIcon(app.componentKey))
                assertEquals(1, repo.cachedIconCount())
                assertEquals(freshEntry.sizeBytes.toLong(), repo.iconCacheBytes())
                assertEquals(0, repo.inFlightLoadCount())
            } finally {
                repo.release()
            }
        }

    // -------------------------------------------------------------------------
    // 2. Backup & Restore Edge Cases (Deduplication & Repeated Recovery Retry)
    // -------------------------------------------------------------------------

    @Test
    fun backupRestore_deduplicatesDockAndFolderEntriesAcrossRoundTrip() = runBlocking {
        val db = WorkspaceDatabase.createInMemory(context)
        try {
            val workspaceRepo = RoomWorkspaceRepository(db)
            val dsFile = File(tempFolder.newFolder(), "dedup_prefs.preferences_pb")
            val prefsRepo = LauncherPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dsFile })
            )
            val pageId = workspaceRepo.migrateLegacyHomeIfNeeded(emptyList(), emptyList(), "Home")
            workspaceRepo.addAppToPage(pageId, "com.alpha/.Main", emptySet())

            val baseJson = LauncherBackupManager.exportToJson(
                appVersion = "2.0.1",
                preferences = LauncherPreferences(
                    dockComponents = listOf("com.dock1/.Main", "com.dock2/.Main"),
                    favoriteDrawerComponents = listOf("com.fav1/.Main")
                ),
                workspace = workspaceRepo.getSnapshot()
            )
            // Inject duplicate dock, drawer favorite, and folder entries into valid v2 backup payload
            val root = org.json.JSONObject(baseJson)
            root.getJSONObject("preferences").apply {
                put("dockComponents", org.json.JSONArray(listOf("com.dock1/.Main", "com.dock1/.Main", "com.dock2/.Main")))
                put("favoriteDrawerComponents", org.json.JSONArray(listOf("com.fav1/.Main", "com.fav1/.Main")))
            }
            val folderItem = org.json.JSONObject().apply {
                put("type", "FOLDER")
                put("name", "Tools")
                put("apps", org.json.JSONArray(listOf("com.tool1/.Main", "com.tool1/.Main", "com.tool2/.Main")))
            }
            val pageObj = org.json.JSONObject().apply {
                put("title", "Main")
                put("items", org.json.JSONArray().put(folderItem))
            }
            root.put("pages", org.json.JSONArray().put(pageObj))

            val installedKeys = setOf(
                "com.alpha/.Main",
                "com.dock1/.Main",
                "com.dock2/.Main",
                "com.fav1/.Main",
                "com.tool1/.Main",
                "com.tool2/.Main"
            )
            val result = LauncherBackupManager.restoreFromJson(
                rawJson = root.toString(),
                installedComponentKeys = installedKeys,
                isIconPackInstalled = { false },
                workspaceRepository = workspaceRepo,
                preferencesRepository = prefsRepo
            )
            assertTrue("Expected restore success but got $result", result is BackupRestoreResult.Success)

            val restoredPrefs = prefsRepo.readCurrentPreferences()
            assertEquals(listOf("com.dock1/.Main", "com.dock2/.Main"), restoredPrefs.dockComponents)
            assertEquals(listOf("com.fav1/.Main"), restoredPrefs.favoriteDrawerComponents)

            val restoredFolder = workspaceRepo.getSnapshot().pages.first().items
                .filterIsInstance<WorkspaceItemModel.FolderItem>()
                .single()
            assertEquals(listOf("com.tool1/.Main", "com.tool2/.Main"), restoredFolder.appComponentKeys)
        } finally {
            db.close()
        }
    }

    @Test
    fun backupRestore_repeatedInterruptedRecoveryRetry_isIdempotentAndPreservesJournalUntilSuccess() =
        runBlocking {
            val db = WorkspaceDatabase.createInMemory(context)
            try {
                val workspaceRepo = RoomWorkspaceRepository(db)
                val dsFile = File(tempFolder.newFolder(), "retry_prefs.preferences_pb")
                val realPrefs = LauncherPreferencesRepository(
                    PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dsFile })
                )
                val pageId = workspaceRepo.migrateLegacyHomeIfNeeded(
                    legacyHomeComponents = listOf("com.orig/.Main"),
                    dockComponents = emptyList(),
                    defaultPageTitle = "Original"
                )
                realPrefs.setThemeMode(ThemeMode.LIGHT)
                realPrefs.setActiveHomePageId(pageId)

                val failPrefsWrites = AtomicBoolean(true)
                val flakyPrefsStore = object : PreferencesBackupStore {
                    override suspend fun readCurrentPreferences(): LauncherPreferences =
                        realPrefs.readCurrentPreferences()

                    override suspend fun applyRestoredPreferences(
                        restored: LauncherPreferences,
                        firstPageId: Long
                    ) {
                        if (failPrefsWrites.get()) {
                            throw IOException("Simulated DataStore write failure")
                        }
                        realPrefs.applyRestoredPreferences(restored, firstPageId)
                    }
                }

                val targetJson = LauncherBackupManager.exportToJson(
                    appVersion = "2.0.1",
                    preferences = LauncherPreferences(themeMode = ThemeMode.DARK),
                    workspace = workspaceRepo.getSnapshot()
                )

                // Restore fails at DataStore step and rollback also fails while DataStore is down -> journal preserved
                val failedRestore = LauncherBackupManager.restoreFromJson(
                    rawJson = targetJson,
                    installedComponentKeys = setOf("com.orig/.Main"),
                    isIconPackInstalled = { false },
                    workspaceRepository = workspaceRepo,
                    preferencesRepository = flakyPrefsStore
                )
                assertTrue(failedRestore is BackupRestoreResult.Failure)
                assertTrue((failedRestore as BackupRestoreResult.Failure).recoveryPending)
                assertNotNull(workspaceRepo.getRestoreJournal())

                // First startup recovery retry while DataStore is still failing must preserve journal
                val retry1 = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
                    workspaceRepository = workspaceRepo,
                    preferencesRepository = flakyPrefsStore
                )
                assertTrue(retry1 is RestoreRecoveryResult.RecoveryFailed)
                assertNotNull(workspaceRepo.getRestoreJournal())

                // Once DataStore recovers, retry succeeds cleanly and clears journal
                failPrefsWrites.set(false)
                val retry2 = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
                    workspaceRepository = workspaceRepo,
                    preferencesRepository = flakyPrefsStore
                )
                assertTrue(retry2 is RestoreRecoveryResult.RolledBackInterruptedRestore)
                assertNull(workspaceRepo.getRestoreJournal())
                assertEquals(ThemeMode.LIGHT, realPrefs.readCurrentPreferences().themeMode)

                // A third call is a safe idempotent NoPendingRecovery
                val retry3 = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
                    workspaceRepository = workspaceRepo,
                    preferencesRepository = flakyPrefsStore
                )
                assertTrue(retry3 is RestoreRecoveryResult.NoPendingRecovery)
            } finally {
                db.close()
            }
        }

    // -------------------------------------------------------------------------
    // 3. Widget Lifecycle, Recycled IDs, Size IPC Deduplication & Page Deletion
    // -------------------------------------------------------------------------

    @Test
    fun widgetFlowController_recycledWidgetIdAfterDeletion_bindsCleanly() {
        val bridge = RecyclingWidgetHostBridge(recycledIds = ArrayDeque(listOf(42, 42)))
        bridge.registerProvider("com.clock/Widget", allowDirectBind = true)
        val controller = WidgetFlowController(bridge)

        val first = controller.beginAddOrRebindWidget("com.clock/Widget", "Clock", 1L, 2, 2)
        assertTrue(first is WidgetBindStartResult.BoundReadyToPersist)
        assertEquals(42, (first as WidgetBindStartResult.BoundReadyToPersist).request.appWidgetId)

        // Delete widget 42, then simulate OS AppWidgetHost recycling ID 42 for a brand new widget
        controller.deleteWidgetIds(listOf(42))
        assertEquals(listOf(42), bridge.deletedIds)

        val second = controller.beginAddOrRebindWidget("com.clock/Widget", "Clock", 1L, 2, 2)
        assertTrue(
            "Recycled widget ID must bind cleanly instead of returning AlreadyCompleted, got $second",
            second is WidgetBindStartResult.BoundReadyToPersist
        )
    }

    @Test
    fun widgetFlowController_repeatedAborts_stayBoundedAndDeleteEachIdOnce() {
        val ids = ArrayDeque((1..180).toList())
        val bridge = RecyclingWidgetHostBridge(recycledIds = ids)
        bridge.registerProvider("com.notes/Widget", allowDirectBind = false)
        val controller = WidgetFlowController(bridge)

        repeat(180) {
            val start = controller.beginAddOrRebindWidget("com.notes/Widget", "Notes", 1L, 2, 2)
            assertTrue(start is WidgetBindStartResult.NeedsBindPermission)
            val req = (start as WidgetBindStartResult.NeedsBindPermission).request
            val denied = controller.onBindPermissionResult(req, granted = false)
            assertTrue(denied is WidgetBindStartResult.Failed)
        }
        assertEquals(180, bridge.deletedIds.size)
        assertEquals(180, bridge.deletedIds.distinct().size)
    }

    @Test
    fun widgetHostView_updateHostViewSize_deduplicatesUnchangedDimensions() {
        val hostView = LauncherAppWidgetHostView(context)
        assertTrue(
            "First size update should dispatch",
            AndroidWidgetHostBridge.updateHostViewSize(hostView, 220, 152)
        )
        assertFalse(
            "Identical dimensions should skip redundant Binder IPC",
            AndroidWidgetHostBridge.updateHostViewSize(hostView, 220, 152)
        )
        assertTrue(
            "Changed dimensions should dispatch new size update",
            AndroidWidgetHostBridge.updateHostViewSize(hostView, 300, 152)
        )
        assertFalse(
            "Clamped minimum dimensions equal to previous clamped dimensions should skip IPC",
            AndroidWidgetHostBridge.updateHostViewSize(hostView, 300, 152)
        )
    }

    @Test
    fun androidWidgetHostBridge_startAndStopListening_enforceCallCountsStateTransitionsAndFailureRollback() {
        val countingHost = CountingLauncherAppWidgetHost(context)
        val bridge = AndroidWidgetHostBridge(context, countingHost)

        // Initial state: not listening; premature stopListening() must be a no-op
        assertFalse(bridge.isListening)
        assertEquals(0, countingHost.startCalls.get())
        assertEquals(0, countingHost.stopCalls.get())
        bridge.stopListening()
        assertFalse(bridge.isListening)
        assertEquals(0, countingHost.stopCalls.get())

        // Repeated startListening() must invoke underlying host exactly once
        bridge.startListening()
        bridge.startListening()
        assertTrue(bridge.isListening)
        assertEquals(1, countingHost.startCalls.get())
        assertEquals(0, countingHost.stopCalls.get())

        // Repeated stopListening() must invoke underlying host exactly once
        bridge.stopListening()
        bridge.stopListening()
        assertFalse(bridge.isListening)
        assertEquals(1, countingHost.startCalls.get())
        assertEquals(1, countingHost.stopCalls.get())

        // Second start/stop cycle transitions cleanly
        bridge.startListening()
        assertTrue(bridge.isListening)
        assertEquals(2, countingHost.startCalls.get())
        bridge.stopListening()
        assertFalse(bridge.isListening)
        assertEquals(2, countingHost.stopCalls.get())

        // Failure in host.startListening() must roll back listening state so retry succeeds
        countingHost.failNextStart.set(true)
        bridge.startListening()
        assertFalse("Failed startListening must roll back isListening to false", bridge.isListening)
        assertEquals(3, countingHost.startCalls.get())

        bridge.startListening()
        assertTrue("Retry after failed startListening must succeed", bridge.isListening)
        assertEquals(4, countingHost.startCalls.get())
        bridge.stopListening()
        assertFalse(bridge.isListening)
        assertEquals(3, countingHost.stopCalls.get())
    }

    @Test
    fun mainActivity_lifecycleStartStopRestart_drivesWidgetHostBridgeIdempotently() {
        val countingHost = CountingLauncherAppWidgetHost(context)
        val bridge = AndroidWidgetHostBridge(context, countingHost)
        val previousProvider = MainActivity.testWidgetHostBridgeProvider
        MainActivity.testWidgetHostBridgeProvider = { bridge }
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        try {
            controller.create().start()
            assertTrue(bridge.isListening)
            assertEquals(1, countingHost.startCalls.get())
            assertEquals(0, countingHost.stopCalls.get())

            // Resume, attach window, and pause must not cause duplicate startListening or premature stopListening
            controller.resume().visible().pause()
            assertTrue(bridge.isListening)
            assertEquals(1, countingHost.startCalls.get())
            assertEquals(0, countingHost.stopCalls.get())

            // onStop() detaches widget host listening exactly once
            controller.stop()
            assertFalse(bridge.isListening)
            assertEquals(1, countingHost.startCalls.get())
            assertEquals(1, countingHost.stopCalls.get())

            // Returning to foreground (onRestart -> onStart) re-attaches cleanly
            controller.restart().resume()
            assertTrue(bridge.isListening)
            assertEquals(2, countingHost.startCalls.get())
            assertEquals(1, countingHost.stopCalls.get())

            // Final teardown stops listening cleanly without double-stop
            controller.pause().stop().destroy()
            assertFalse(bridge.isListening)
            assertEquals(2, countingHost.startCalls.get())
            assertEquals(2, countingHost.stopCalls.get())
        } finally {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            MainActivity.testWidgetHostBridgeProvider = previousProvider
        }
    }

    @Test
    fun workspacePageDeletion_returnsRemovedWidgetIdsForHostCleanup() = runBlocking {
        val db = WorkspaceDatabase.createInMemory(context)
        try {
            val repo = RoomWorkspaceRepository(db)
            val bridge = RecyclingWidgetHostBridge(recycledIds = ArrayDeque(listOf(77)))
            val controller = WidgetFlowController(bridge)

            repo.migrateLegacyHomeIfNeeded(emptyList(), emptyList(), "Home")
            val page2 = repo.createPage("Widgets")!!
            repo.addWidget(page2, 77, "com.weather/Widget", "Weather", 4, 2)

            val deleteResult = repo.deletePage(page2)
            assertTrue(deleteResult is WorkspaceResult.WidgetRemoved)
            val removedIds = (deleteResult as WorkspaceResult.WidgetRemoved).removedWidgetIds
            assertEquals(listOf(77), removedIds)

            controller.deleteWidgetIds(removedIds)
            assertEquals(listOf(77), bridge.deletedIds)
        } finally {
            db.close()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Navigation, Persistence, Customization, Clock Cache & Notification Dots
    // -------------------------------------------------------------------------

    @Test
    fun launcherViewModel_backNavigation_clearsSearchAndUnwindsScreensCorrectly() = runBlocking {
        val db = WorkspaceDatabase.createInMemory(context)
        try {
            val workspaceRepo = RoomWorkspaceRepository(db)
            val dsFile = File(tempFolder.newFolder(), "nav_prefs.preferences_pb")
            val prefsRepo = LauncherPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dsFile })
            )
            val fakeApps = FakeHardeningAppRepository(sampleApps())
            val vm = createViewModel("nav_vm", fakeApps, prefsRepo, workspaceRepo)

            waitUntil { vm.startupRecoveryState.value is StartupRecoveryState.Ready }
            assertEquals(LauncherScreen.HOME, vm.uiState.value.currentScreen)

            // Drawer with active query: first Back clears query, second Back returns Home
            vm.openDrawer(focusSearch = false)
            assertEquals(LauncherScreen.DRAWER, vm.uiState.value.currentScreen)
            vm.updateSearchQuery("cam")
            assertEquals("cam", vm.uiState.value.searchQuery)

            vm.handleBackNavigation()
            assertEquals(LauncherScreen.DRAWER, vm.uiState.value.currentScreen)
            assertEquals("", vm.uiState.value.searchQuery)

            vm.handleBackNavigation()
            assertEquals(LauncherScreen.HOME, vm.uiState.value.currentScreen)

            // Settings -> HiddenApps -> Back to Settings -> Back to Home
            vm.openSettings()
            assertEquals(LauncherScreen.SETTINGS, vm.uiState.value.currentScreen)
            vm.openHiddenApps()
            assertEquals(LauncherScreen.HIDDEN_APPS, vm.uiState.value.currentScreen)

            vm.handleBackNavigation()
            assertEquals(LauncherScreen.SETTINGS, vm.uiState.value.currentScreen)
            vm.handleBackNavigation()
            assertEquals(LauncherScreen.HOME, vm.uiState.value.currentScreen)
        } finally {
            viewModelStore.clear()
            db.close()
        }
    }

    @Test
    fun launcherViewModel_persistenceAcrossRestart_preservesThemeAccentPagesAndFolderOrder() =
        runBlocking {
            val dbName = "hardening_persist_${System.nanoTime()}.db"
            val dsFile = File(tempFolder.newFolder(), "persist_prefs.preferences_pb")

            val db1 = Room.databaseBuilder(context, WorkspaceDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var folderId: Long = -1L
            var page2Id: Long = -1L
            try {
                val workspaceRepo1 = RoomWorkspaceRepository(db1)
                val prefsRepo1 = LauncherPreferencesRepository(
                    PreferenceDataStoreFactory.create(scope = scope1, produceFile = { dsFile })
                )
                val vm1 = createViewModel("vm1", FakeHardeningAppRepository(sampleApps()), prefsRepo1, workspaceRepo1)
                waitUntil {
                    vm1.startupRecoveryState.value is StartupRecoveryState.Ready &&
                        vm1.workspace.value.isLoaded &&
                        vm1.workspace.value.pages.isNotEmpty()
                }

                vm1.setThemeMode(ThemeMode.LIGHT)
                vm1.setAccentPalette(AccentPalette.SOFT_AMBER)

                page2Id = workspaceRepo1.createPage("Work")!!
                folderId = workspaceRepo1.createFolder(
                    pageId = page2Id,
                    name = "Productivity",
                    componentKeys = listOf("com.alpha/.Main", "com.beta/.Main", "com.gamma/.Main"),
                    dockComponents = emptySet()
                )!!
                workspaceRepo1.reorderFolderApps(folderId, 2, 0)
                vm1.selectActiveHomePage(page2Id)

                waitUntil {
                    vm1.uiState.value.preferences.themeMode == ThemeMode.LIGHT &&
                        vm1.uiState.value.preferences.accentPalette == AccentPalette.SOFT_AMBER &&
                        vm1.uiState.value.preferences.activeHomePageId == page2Id
                }
            } finally {
                viewModelStore.clear()
                scope1.cancel()
                db1.close()
            }

            // Reopen from disk with a brand-new ViewModel instance
            val db2 = Room.databaseBuilder(context, WorkspaceDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val workspaceRepo2 = RoomWorkspaceRepository(db2)
                val prefsRepo2 = LauncherPreferencesRepository(
                    PreferenceDataStoreFactory.create(scope = scope2, produceFile = { dsFile })
                )
                val vm2 = createViewModel("vm2", FakeHardeningAppRepository(sampleApps()), prefsRepo2, workspaceRepo2)
                waitUntil {
                    vm2.startupRecoveryState.value is StartupRecoveryState.Ready &&
                        vm2.workspace.value.isLoaded &&
                        vm2.workspace.value.pages.size == 2 &&
                        vm2.uiState.value.preferences.themeMode == ThemeMode.LIGHT
                }

                assertEquals(ThemeMode.LIGHT, vm2.uiState.value.preferences.themeMode)
                assertEquals(AccentPalette.SOFT_AMBER, vm2.uiState.value.preferences.accentPalette)
                assertEquals(page2Id, vm2.uiState.value.preferences.activeHomePageId)

                val page2 = vm2.workspace.value.pages.first { it.id == page2Id }
                assertEquals("Work", page2.title)
                val folder = page2.items
                    .filterIsInstance<WorkspaceItemModel.FolderItem>()
                    .first { it.id == folderId }
                assertEquals(
                    listOf("com.gamma/.Main", "com.alpha/.Main", "com.beta/.Main"),
                    folder.appComponentKeys
                )
            } finally {
                viewModelStore.clear()
                scope2.cancel()
                db2.close()
                context.deleteDatabase(dbName)
            }
        }

    @Test
    fun launcherViewModel_iconPackUninstallFallback_clearsSelectionAndCache() = runBlocking {
        val db = WorkspaceDatabase.createInMemory(context)
        try {
            val workspaceRepo = RoomWorkspaceRepository(db)
            val dsFile = File(tempFolder.newFolder(), "iconpack_prefs.preferences_pb")
            val prefsRepo = LauncherPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dsFile })
            )
            val fakeRepo = FakeHardeningAppRepository(
                apps = sampleApps(),
                installedPacks = mutableListOf(IconPackInfo("com.pack.dot", "Dot Pack"))
            )
            val vm = createViewModel("pack_vm", fakeRepo, prefsRepo, workspaceRepo)
            waitUntil { vm.startupRecoveryState.value is StartupRecoveryState.Ready }
            vm.onLauncherVisible()

            vm.selectIconPack("com.pack.dot", "Applied")
            waitUntil { vm.uiState.value.preferences.selectedIconPackPackage == "com.pack.dot" }
            val clearsBeforeUninstall = fakeRepo.clearCacheCount.get()

            // Simulate uninstalling the active icon pack while launcher is visible
            fakeRepo.simulateIconPackUninstall("com.pack.dot")
            waitUntil { vm.uiState.value.preferences.selectedIconPackPackage == null }

            assertNull(fakeRepo.getSelectedIconPack())
            assertTrue(
                "Uninstalling active icon pack must invalidate/clear cached icons",
                fakeRepo.clearCacheCount.get() > clearsBeforeUninstall
            )
            vm.onLauncherHidden()
        } finally {
            viewModelStore.clear()
            db.close()
        }
    }

    @Test
    fun launcherViewModel_clockStateCache_reactsImmediatelyToLocaleAndTimeZoneChanges() {
        val originalLocale = Locale.getDefault()
        val originalTz = TimeZone.getDefault()
        try {
            // Fixed epoch: 2026-05-12T10:30:00Z (Tuesday, 12 May 2026, 10:30 AM UTC)
            val fixedInstant = Date(1778581800000L)
            val utc = TimeZone.getTimeZone("UTC")
            val tehran = TimeZone.getTimeZone("Asia/Tehran")
            val persianLocale = Locale.forLanguageTag("fa-IR")

            // 1. Verify initial Locale (en-US) and TimeZone (UTC)
            Locale.setDefault(Locale.US)
            TimeZone.setDefault(utc)
            val utcUs = LauncherViewModel.buildClockState(fixedInstant)
            assertEquals("10", utcUs.hour24)
            assertEquals("10", utcUs.hour12)
            assertEquals("30", utcUs.minute)
            assertEquals("AM", utcUs.amPm)
            assertEquals("TUE // 12 MAY", utcUs.dateLine)

            // Same locale/tz hits cache cleanly with identical output
            val utcUsRepeat = LauncherViewModel.buildClockState(fixedInstant)
            assertEquals(utcUs, utcUsRepeat)

            // 2. Change Locale to fa-IR while KEEPING the same TimeZone (UTC)
            Locale.setDefault(persianLocale)
            val utcFa = LauncherViewModel.buildClockState(fixedInstant)
            val expectedFaHour24 = SimpleDateFormat("HH", persianLocale).apply { timeZone = utc }.format(fixedInstant)
            val expectedFaHour12 = SimpleDateFormat("hh", persianLocale).apply { timeZone = utc }.format(fixedInstant)
            val expectedFaMinute = SimpleDateFormat("mm", persianLocale).apply { timeZone = utc }.format(fixedInstant)
            val expectedFaAmPm = SimpleDateFormat("a", persianLocale).apply { timeZone = utc }.format(fixedInstant)
                .uppercase(persianLocale)
            val expectedFaDay = SimpleDateFormat("EEE", persianLocale).apply { timeZone = utc }.format(fixedInstant)
                .uppercase(persianLocale)
            val expectedFaDate = SimpleDateFormat("dd MMM", persianLocale).apply { timeZone = utc }.format(fixedInstant)
                .uppercase(persianLocale)
            val expectedFaDateLine = "$expectedFaDay // $expectedFaDate"

            assertEquals(expectedFaHour24, utcFa.hour24)
            assertEquals(expectedFaHour12, utcFa.hour12)
            assertEquals(expectedFaMinute, utcFa.minute)
            assertEquals(expectedFaAmPm, utcFa.amPm)
            assertEquals(expectedFaDateLine, utcFa.dateLine)
            assertNotEquals("Localized AM/PM must change when Locale switches en-US -> fa-IR", utcUs.amPm, utcFa.amPm)
            assertNotEquals("Localized date line must change when Locale switches en-US -> fa-IR", utcUs.dateLine, utcFa.dateLine)

            // 3. Switch back to Locale.US and change TimeZone to Asia/Tehran (+03:30)
            Locale.setDefault(Locale.US)
            TimeZone.setDefault(tehran)
            val tehranUs = LauncherViewModel.buildClockState(fixedInstant)
            assertEquals("14", tehranUs.hour24)
            assertEquals("02", tehranUs.hour12)
            assertEquals("00", tehranUs.minute)
            assertEquals("PM", tehranUs.amPm)
            assertEquals("TUE // 12 MAY", tehranUs.dateLine)
        } finally {
            Locale.setDefault(originalLocale)
            TimeZone.setDefault(originalTz)
        }
    }

    @Test
    fun notificationDotStore_disableAndPermissionRevocation_clearsStateImmediately() {
        val store = NotificationDotStore(initialEnabled = false)
        store.onNotificationPosted("com.msg", "k1")
        assertEquals(0, store.retainedEntryCount())
        assertTrue(store.activeCounts.value.isEmpty())

        store.setEnabled(true)
        store.onNotificationPosted("com.msg", "k1")
        assertEquals(1, store.retainedEntryCount())
        assertTrue(store.hasActiveNotification("com.msg"))

        store.setEnabled(false)
        assertEquals(0, store.retainedEntryCount())
        assertFalse(store.hasActiveNotification("com.msg"))

        store.setEnabled(true)
        store.onNotificationPosted("com.msg", "k2")
        assertEquals(1, store.retainedEntryCount())

        store.onPermissionRevoked()
        assertFalse(store.isEnabled())
        assertEquals(0, store.retainedEntryCount())
        assertTrue(store.activeCounts.value.isEmpty())
    }

    @Test
    fun defaultBuild_notificationDotsDisabledAndFailClosed_withoutAffectingAppDiscovery() = runBlocking {
        assertFalse(
            "Default sideloadable build must keep NOTIFICATION_DOTS_SUPPORTED = false",
            BuildConfig.NOTIFICATION_DOTS_SUPPORTED
        )
        assertFalse(
            com.example.notifications.NotificationAccessHelper.isNotificationAccessGranted(context)
        )
        assertFalse(
            com.example.notifications.NotificationAccessHelper.openNotificationListenerSettings(context)
        )

        val db = WorkspaceDatabase.createInMemory(context)
        try {
            val workspaceRepo = RoomWorkspaceRepository(db)
            val dsFile = File(tempFolder.newFolder(), "notif_disabled_prefs.preferences_pb")
            val prefsRepo = LauncherPreferencesRepository(
                PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dsFile })
            )
            val store = NotificationDotStore(initialEnabled = true)
            val vm = LauncherViewModel(
                appRepository = FakeHardeningAppRepository(sampleApps()),
                preferencesRepository = prefsRepo,
                workspaceRepository = workspaceRepo,
                notificationDotStore = store,
                notificationAccessChecker = { true }
            )
            waitUntil { vm.startupRecoveryState.value is StartupRecoveryState.Ready }

            vm.refreshNotificationAccessStatus()
            assertFalse(vm.notificationAccessGranted.value)
            assertFalse(store.isEnabled())

            vm.setNotificationDotsEnabled(true)
            waitUntil { !vm.uiState.value.preferences.notificationDotsEnabled && !store.isEnabled() }
            assertFalse(vm.notificationAccessGranted.value)
            assertFalse(store.isEnabled())
            assertEquals(4, vm.uiState.value.allApps.size)
        } finally {
            db.close()
        }
    }

    private fun sampleApps(): List<AppInfo> = listOf(
        AppInfo("com.alpha", ".Main", "Alpha", "alpha", 'A'),
        AppInfo("com.beta", ".Main", "Beta", "beta", 'B'),
        AppInfo("com.gamma", ".Main", "Gamma", "gamma", 'G'),
        AppInfo("com.camera", ".Main", "Camera", "camera", 'C')
    )

    private class CountingLauncherAppWidgetHost(
        context: Context
    ) : LauncherAppWidgetHost(context) {
        val startCalls = AtomicInteger(0)
        val stopCalls = AtomicInteger(0)
        val failNextStart = AtomicBoolean(false)

        override fun startListening() {
            startCalls.incrementAndGet()
            if (failNextStart.compareAndSet(true, false)) {
                throw SecurityException("Simulated AppWidgetHost startListening failure")
            }
        }

        override fun stopListening() {
            stopCalls.incrementAndGet()
        }
    }

    private class RecyclingWidgetHostBridge(
        private val recycledIds: ArrayDeque<Int>
    ) : WidgetHostBridge {
        val deletedIds = mutableListOf<Int>()
        private val providers = LinkedHashMap<String, Pair<AppWidgetProviderInfo, Boolean>>()

        fun registerProvider(componentFlat: String, allowDirectBind: Boolean) {
            val comp = ComponentName.unflattenFromString(componentFlat)!!
            val info = AppWidgetProviderInfo().apply {
                provider = comp
                minWidth = 200
                minHeight = 110
                resizeMode = AppWidgetProviderInfo.RESIZE_BOTH
            }
            providers[comp.flattenToString()] = info to allowDirectBind
            providers[componentFlat] = info to allowDirectBind
        }

        override fun startListening() = Unit
        override fun stopListening() = Unit
        override fun discoverProviders(): List<WidgetProviderOption> = emptyList()
        override fun getProviderInfo(providerComponent: String): AppWidgetProviderInfo? =
            providers[providerComponent]?.first

        override fun getBoundProviderInfo(appWidgetId: Int): AppWidgetProviderInfo? = null
        override fun allocateAppWidgetId(): Int =
            recycledIds.removeFirstOrNull() ?: AppWidgetManager.INVALID_APPWIDGET_ID

        override fun bindAppWidgetIdIfAllowed(appWidgetId: Int, provider: ComponentName): Boolean =
            providers[provider.flattenToString()]?.second ?: false

        override fun createBindIntent(appWidgetId: Int, provider: ComponentName): Intent =
            Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)

        override fun deleteAppWidgetId(appWidgetId: Int) {
            deletedIds += appWidgetId
        }

        override fun createHostView(
            activityContext: Context,
            appWidgetId: Int,
            providerInfo: AppWidgetProviderInfo
        ): AppWidgetHostView? = null

        override fun startConfigureActivity(activity: Activity, appWidgetId: Int, requestCode: Int): Boolean = true
    }

    private class FakeHardeningAppRepository(
        private var apps: List<AppInfo>,
        private val installedPacks: MutableList<IconPackInfo> = mutableListOf()
    ) : AppRepository {
        val clearCacheCount = AtomicInteger(0)
        private var selectedPack: String? = null
        private var onPackageRemoved: ((String) -> Unit)? = null
        private var onPackagesChanged: (() -> Unit)? = null

        fun simulateIconPackUninstall(packPackage: String) {
            installedPacks.removeAll { it.packageName == packPackage }
            onPackageRemoved?.invoke(packPackage)
            onPackagesChanged?.invoke()
        }

        override suspend fun loadInstalledApps(): List<AppInfo> = apps
        override fun getCachedIcon(componentKey: String): ImageBitmap? = null
        override suspend fun loadAppIcon(app: AppInfo): ImageBitmap? = null
        override fun cachedIconCount(): Int = 0
        override fun iconCacheBytes(): Long = 0L
        override fun iconCacheBudgetBytes(): Long = 8L * 1024L * 1024L
        override fun trimIconCache(fraction: Float) = Unit
        override fun clearIconCache() {
            clearCacheCount.incrementAndGet()
        }

        override fun invalidatePackageIcon(packageName: String) = Unit
        override fun launchApp(app: AppInfo): Result<Unit> = Result.success(Unit)
        override suspend fun loadAppShortcuts(packageName: String): List<AppShortcutItem> = emptyList()
        override fun launchShortcut(shortcut: AppShortcutItem): Result<Unit> = Result.success(Unit)
        override fun openAppInfo(packageName: String): Result<Unit> = Result.success(Unit)
        override fun requestUninstall(packageName: String): Result<Unit> = Result.success(Unit)
        override fun openWallpaperPicker(): Result<Unit> = Result.success(Unit)
        override fun openClockApp(): Result<Unit> = Result.success(Unit)
        override fun openNotificationSettings(): Result<Unit> = Result.success(Unit)
        override fun createDefaultLauncherIntent(): Intent = Intent(Intent.ACTION_MAIN)
        override fun openHomeSettings(): Result<Unit> = Result.success(Unit)
        override fun isDefaultLauncher(): Boolean = true
        override fun registerPackageChangeCallback(onPackagesChanged: () -> Unit): () -> Unit {
            this.onPackagesChanged = onPackagesChanged
            return { this.onPackagesChanged = null }
        }

        override fun registerPackageEventCallback(
            onPackageRemoved: (String) -> Unit,
            onPackagesChanged: () -> Unit
        ): () -> Unit {
            this.onPackageRemoved = onPackageRemoved
            this.onPackagesChanged = onPackagesChanged
            return {
                this.onPackageRemoved = null
                this.onPackagesChanged = null
            }
        }

        override fun setSelectedIconPack(packageName: String?) {
            if (selectedPack != packageName) {
                selectedPack = packageName
                clearCacheCount.incrementAndGet()
            }
        }

        override fun getSelectedIconPack(): String? = selectedPack
        override fun discoverIconPacks(): List<IconPackInfo> = installedPacks.toList()
        override fun isIconPackInstalled(packageName: String): Boolean =
            installedPacks.any { it.packageName == packageName }

        override fun release() = Unit
    }
}
