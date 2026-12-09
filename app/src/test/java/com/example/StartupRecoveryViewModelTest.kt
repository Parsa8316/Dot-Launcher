package com.example

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppRepository
import com.example.data.LauncherPreferencesRepository
import com.example.data.PreferencesBackupStore
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.JOURNAL_SCHEMA_VERSION
import com.example.data.backup.LauncherBackupManager
import com.example.data.backup.RecoveryFailureReason
import com.example.data.backup.StartupRecoveryState
import com.example.data.workspace.RestoreItemSpec
import com.example.data.workspace.RestoreJournalEntity
import com.example.data.workspace.RestoreJournalPhase
import com.example.data.workspace.RestorePageSpec
import com.example.data.workspace.RoomWorkspaceRepository
import com.example.data.workspace.WorkspaceDatabase
import com.example.data.workspace.WorkspaceItemModel
import com.example.data.workspace.WorkspaceRepository
import com.example.data.workspace.WorkspaceSnapshot
import com.example.model.AccentPalette
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.LauncherPreferences
import com.example.model.ThemeMode
import com.example.viewmodel.LauncherViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StartupRecoveryViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var db: WorkspaceDatabase
    private lateinit var workspaceRepo: RoomWorkspaceRepository
    private lateinit var prefsRepo: LauncherPreferencesRepository
    private lateinit var fakeAppRepo: StartupFakeAppRepository

    private val sampleApps = listOf(
        AppInfo("com.clock", "com.clock.Main", "Clock", "clock", 'C'),
        AppInfo("com.phone", "com.phone.Main", "Phone", "phone", 'P'),
        AppInfo("com.mail", "com.mail.Main", "Mail", "mail", 'M'),
        AppInfo("com.notes", "com.notes.Main", "Notes", "notes", 'N')
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        viewModelStore = ViewModelStore()
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, WorkspaceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        workspaceRepo = RoomWorkspaceRepository(db)
        val dataStore = PreferenceDataStoreFactory.create(
            produceFile = { tempFolder.newFile("startup_recovery_${System.nanoTime()}.preferences_pb") }
        )
        prefsRepo = LauncherPreferencesRepository(dataStore)
        fakeAppRepo = StartupFakeAppRepository(sampleApps)
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        db.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        workspaceRepository: WorkspaceRepository = workspaceRepo,
        preferencesBackupStore: PreferencesBackupStore = prefsRepo
    ): LauncherViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return LauncherViewModel(
                    appRepository = fakeAppRepo,
                    preferencesRepository = prefsRepo,
                    workspaceRepository = workspaceRepository,
                    preferencesBackupStore = preferencesBackupStore,
                    ioDispatcher = Dispatchers.IO
                ) as T
            }
        }
        return ViewModelProvider(viewModelStore, factory)["vm_${System.nanoTime()}", LauncherViewModel::class.java]
    }

    private suspend fun awaitUntil(
        timeoutMs: Long = 5_000L,
        condition: suspend () -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            delay(15)
        }
        assertTrue("Condition not satisfied within ${timeoutMs}ms", condition())
    }

    @Test
    fun noPendingRecovery_allowsNormalStartupSeedingAndMutations() = runBlocking {
        val viewModel = createViewModel()

        awaitUntil {
            viewModel.startupRecoveryState.value == StartupRecoveryState.Ready &&
                prefsRepo.readCurrentPreferences().hasInitializedDefaults &&
                workspaceRepo.getSnapshot().pages.isNotEmpty()
        }

        assertEquals(StartupRecoveryState.Ready, viewModel.startupRecoveryState.value)
        assertTrue(viewModel.isStartupRecoveryCompleted)

        viewModel.createHomePage("SecondPage", "Limit reached")
        awaitUntil { workspaceRepo.getSnapshot().pages.any { it.title == "SecondPage" } }
        assertTrue(workspaceRepo.getSnapshot().pages.any { it.title == "SecondPage" })
    }

    @Test
    fun successfulRollback_restoresPreviousStateAndAllowsNormalStartupWithoutOverwriting() = runBlocking {
        val (snapshotBefore, prefsBefore) = seedInterruptedJournal(
            pageTitle = "RestoredHome",
            widgetId = 444
        )

        val viewModel = createViewModel()

        awaitUntil { viewModel.startupRecoveryState.value == StartupRecoveryState.Ready }
        delay(80)

        assertEquals(StartupRecoveryState.Ready, viewModel.startupRecoveryState.value)
        assertTrue(viewModel.isStartupRecoveryCompleted)
        assertNull(workspaceRepo.getRestoreJournal())

        val recoveredSnap = workspaceRepo.getSnapshot()
        assertEquals(snapshotBefore, recoveredSnap)
        val restoredWidget = recoveredSnap.pages.single().items
            .filterIsInstance<WorkspaceItemModel.WidgetItem>()
            .single()
        assertEquals(444, restoredWidget.appWidgetId)
        assertFalse(restoredWidget.needsRebind)
        assertEquals(prefsBefore.themeMode, prefsRepo.readCurrentPreferences().themeMode)
        assertEquals(prefsBefore.activeHomePageId, prefsRepo.readCurrentPreferences().activeHomePageId)

        // Normal mutations work after verified rollback
        viewModel.setThemeMode(ThemeMode.SYSTEM)
        awaitUntil { prefsRepo.readCurrentPreferences().themeMode == ThemeMode.SYSTEM }
        assertEquals(ThemeMode.SYSTEM, prefsRepo.readCurrentPreferences().themeMode)
    }

    @Test
    fun recoveryFailed_dueToDataStoreFailure_blocksStartupMigrationSeedingAndMutations_andPreservesJournal() =
        runBlocking {
            seedInterruptedJournal(pageTitle = "SafeBeforeCrash", widgetId = 445)
            // Ensure hasInitializedDefaults is false in current store so seeding would run if unblocked
            prefsRepo.resetAllPreferences()

            val migrateCalls = AtomicInteger(0)
            val trackingWorkspaceRepo = object : WorkspaceRepository by workspaceRepo {
                override suspend fun migrateLegacyHomeIfNeeded(
                    legacyHomeComponents: List<String>,
                    dockComponents: List<String>,
                    defaultPageTitle: String
                ): Long {
                    migrateCalls.incrementAndGet()
                    return workspaceRepo.migrateLegacyHomeIfNeeded(
                        legacyHomeComponents,
                        dockComponents,
                        defaultPageTitle
                    )
                }
            }

            val failingBackupStore = object : PreferencesBackupStore {
                override suspend fun readCurrentPreferences(): LauncherPreferences =
                    prefsRepo.readCurrentPreferences()

                override suspend fun applyRestoredPreferences(
                    restored: LauncherPreferences,
                    firstPageId: Long
                ) {
                    throw IOException("Simulated DataStore write failure during startup recovery")
                }
            }

            val viewModel = createViewModel(
                workspaceRepository = trackingWorkspaceRepo,
                preferencesBackupStore = failingBackupStore
            )

            awaitUntil { viewModel.startupRecoveryState.value is StartupRecoveryState.Failed }
            delay(80)

            val state = viewModel.startupRecoveryState.value
            assertTrue(state is StartupRecoveryState.Failed)
            assertEquals(
                RecoveryFailureReason.DATASTORE_ROLLBACK_FAILED,
                (state as StartupRecoveryState.Failed).reason
            )
            assertFalse(viewModel.isStartupRecoveryCompleted)
            // Neither legacy migration nor default seeding may have run
            assertEquals(0, migrateCalls.get())
            assertFalse(prefsRepo.readCurrentPreferences().hasInitializedDefaults)
            // Recovery journal must remain preserved
            assertTrue(workspaceRepo.getRestoreJournal() != null)

            // Destructive / mutating operations must be blocked while recovery is incomplete
            val snapBeforeAttempts = workspaceRepo.getSnapshot()
            val prefsBeforeAttempts = prefsRepo.readCurrentPreferences()
            viewModel.createHomePage("ShouldNotBeCreated", "Limit reached")
            viewModel.setThemeMode(ThemeMode.LIGHT)
            viewModel.resetAllSettings("Reset done")
            val restoreRes = viewModel.restoreFromBackupJson("{}")
            delay(80)

            assertTrue(restoreRes is BackupRestoreResult.Failure)
            assertTrue((restoreRes as BackupRestoreResult.Failure).recoveryPending)
            assertEquals(snapBeforeAttempts, workspaceRepo.getSnapshot())
            assertEquals(prefsBeforeAttempts, prefsRepo.readCurrentPreferences())
            assertTrue(workspaceRepo.getRestoreJournal() != null)
        }

    @Test
    fun recoveryFailed_dueToCorruptedJournal_blocksStartupAndPreservesCorruptedJournal() =
        runBlocking {
            val corrupted = RestoreJournalEntity(
                phase = RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = "{broken-json",
                previousPreferencesJson = "{broken-prefs",
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = "",
                createdAtEpochMs = 5555L
            )
            db.workspaceDao().upsertRestoreJournal(corrupted)

            val viewModel = createViewModel()

            awaitUntil { viewModel.startupRecoveryState.value is StartupRecoveryState.Failed }
            delay(80)

            val state = viewModel.startupRecoveryState.value
            assertTrue(state is StartupRecoveryState.Failed)
            assertEquals(
                RecoveryFailureReason.CORRUPTED_JOURNAL,
                (state as StartupRecoveryState.Failed).reason
            )
            assertFalse(viewModel.isStartupRecoveryCompleted)
            assertFalse(prefsRepo.readCurrentPreferences().hasInitializedDefaults)
            assertEquals(corrupted, workspaceRepo.getRestoreJournal())

            // Mutations must remain blocked
            viewModel.createHomePage("BlockedPage", "Limit reached")
            delay(80)
            assertTrue(workspaceRepo.getSnapshot().pages.isEmpty())
            assertEquals(corrupted, workspaceRepo.getRestoreJournal())
        }

    @Test
    fun recoveryFailed_whenUnexpectedExceptionThrown_blocksStartupAndDoesNotSwallowError() =
        runBlocking {
            val throwingWorkspaceRepo = object : WorkspaceRepository by workspaceRepo {
                override suspend fun getRestoreJournal(): RestoreJournalEntity? {
                    throw RuntimeException("Simulated SQLite I/O failure")
                }
            }

            val viewModel = createViewModel(workspaceRepository = throwingWorkspaceRepo)

            awaitUntil { viewModel.startupRecoveryState.value is StartupRecoveryState.Failed }
            delay(80)

            val state = viewModel.startupRecoveryState.value
            assertTrue(state is StartupRecoveryState.Failed)
            assertEquals(
                RecoveryFailureReason.JOURNAL_READ_FAILED,
                (state as StartupRecoveryState.Failed).reason
            )
            assertFalse(viewModel.isStartupRecoveryCompleted)
            assertFalse(prefsRepo.readCurrentPreferences().hasInitializedDefaults)
        }

    @Test
    fun defaultSeeding_cannotBypassStartupRecoveryGate_andRunsExactlyOnceAfterReady() =
        runBlocking {
            // Fresh install: hasInitializedDefaults is false, apps load immediately
            assertFalse(prefsRepo.readCurrentPreferences().hasInitializedDefaults)

            val gate = CompletableDeferred<RestoreJournalEntity?>()
            val migrateCalls = AtomicInteger(0)
            val gatedWorkspaceRepo = object : WorkspaceRepository by workspaceRepo {
                override suspend fun getRestoreJournal(): RestoreJournalEntity? = gate.await()

                override suspend fun migrateLegacyHomeIfNeeded(
                    legacyHomeComponents: List<String>,
                    dockComponents: List<String>,
                    defaultPageTitle: String
                ): Long {
                    migrateCalls.incrementAndGet()
                    return workspaceRepo.migrateLegacyHomeIfNeeded(
                        legacyHomeComponents,
                        dockComponents,
                        defaultPageTitle
                    )
                }
            }

            val viewModel = createViewModel(workspaceRepository = gatedWorkspaceRepo)

            awaitUntil { !viewModel.uiState.value.isLoadingApps && viewModel.uiState.value.allApps.size == 4 }
            delay(80)

            // Apps loaded, but recovery is still pending -> seeding MUST NOT have bypassed the gate
            assertEquals(StartupRecoveryState.Checking, viewModel.startupRecoveryState.value)
            assertFalse(viewModel.isStartupRecoveryCompleted)
            assertFalse(prefsRepo.readCurrentPreferences().hasInitializedDefaults)
            assertEquals(0, migrateCalls.get())
            assertTrue(workspaceRepo.getSnapshot().pages.isEmpty())

            // Release gate with NoPendingRecovery -> deferred seeding runs exactly once
            gate.complete(null)
            awaitUntil {
                viewModel.startupRecoveryState.value == StartupRecoveryState.Ready &&
                    prefsRepo.readCurrentPreferences().hasInitializedDefaults &&
                    workspaceRepo.getSnapshot().pages.size == 1
            }
            delay(80)

            assertEquals(StartupRecoveryState.Ready, viewModel.startupRecoveryState.value)
            assertTrue(viewModel.isStartupRecoveryCompleted)
            assertEquals(1, migrateCalls.get())
            assertEquals(1, workspaceRepo.getSnapshot().pages.size)

            // Triggering another app refresh does NOT re-seed or re-migrate
            viewModel.refreshInstalledApps(showLoadingIfEmpty = false)
            delay(80)
            assertEquals(1, migrateCalls.get())
            assertEquals(1, workspaceRepo.getSnapshot().pages.size)
        }

    @Test
    fun asyncStartupOperations_cannotRaceWithPendingRecovery_legacyMigrationWaitsUntilReady() =
        runBlocking {
            // Prepare legacy DataStore pins so migration would trigger immediately if not gated
            prefsRepo.saveInitialDefaults(
                homeComponents = listOf("com.clock/com.clock.Main"),
                dockComponents = listOf("com.phone/com.phone.Main")
            )

            val gate = CompletableDeferred<RestoreJournalEntity?>()
            val migrateCalls = AtomicInteger(0)
            val gatedWorkspaceRepo = object : WorkspaceRepository by workspaceRepo {
                override suspend fun getRestoreJournal(): RestoreJournalEntity? = gate.await()

                override suspend fun migrateLegacyHomeIfNeeded(
                    legacyHomeComponents: List<String>,
                    dockComponents: List<String>,
                    defaultPageTitle: String
                ): Long {
                    migrateCalls.incrementAndGet()
                    return workspaceRepo.migrateLegacyHomeIfNeeded(
                        legacyHomeComponents,
                        dockComponents,
                        defaultPageTitle
                    )
                }
            }

            val viewModel = createViewModel(workspaceRepository = gatedWorkspaceRepo)
            delay(100)

            assertEquals(StartupRecoveryState.Checking, viewModel.startupRecoveryState.value)
            assertFalse(viewModel.isStartupRecoveryCompleted)
            assertEquals(0, migrateCalls.get())
            assertTrue(workspaceRepo.getSnapshot().pages.isEmpty())

            // Attempting mutation while Checking must be rejected
            viewModel.createHomePage("EarlyMutation", "Limit reached")
            delay(80)
            assertTrue(workspaceRepo.getSnapshot().pages.isEmpty())

            // Release recovery gate with NoPendingRecovery
            gate.complete(null)
            awaitUntil {
                viewModel.startupRecoveryState.value == StartupRecoveryState.Ready &&
                    migrateCalls.get() == 1 &&
                    workspaceRepo.getSnapshot().pages.size == 1
            }
            delay(80)

            assertEquals(StartupRecoveryState.Ready, viewModel.startupRecoveryState.value)
            assertTrue(viewModel.isStartupRecoveryCompleted)
            assertEquals(1, migrateCalls.get())
            assertEquals(1, workspaceRepo.getSnapshot().pages.size)
        }

    @Test
    fun startupRecovery_whenCancelled_doesNotMarkCompletedOrClearJournal() = runBlocking {
        seedInterruptedJournal(pageTitle = "CancelSafeHome", widgetId = 447)
        val journalBefore = workspaceRepo.getRestoreJournal()
        assertTrue(journalBefore != null)

        val cancelledSignal = CompletableDeferred<Unit>()
        val cancellingBackupStore = object : PreferencesBackupStore {
            override suspend fun readCurrentPreferences(): LauncherPreferences =
                prefsRepo.readCurrentPreferences()

            override suspend fun applyRestoredPreferences(
                restored: LauncherPreferences,
                firstPageId: Long
            ) {
                cancelledSignal.complete(Unit)
                throw CancellationException("Simulated startup recovery cancellation")
            }
        }

        val viewModel = createViewModel(preferencesBackupStore = cancellingBackupStore)
        awaitUntil { cancelledSignal.isCompleted }
        delay(80)

        // Cancellation must NOT mark recovery completed, must NOT convert into RecoveryFailed,
        // and must NOT clear the durable journal.
        assertFalse(viewModel.isStartupRecoveryCompleted)
        assertEquals(StartupRecoveryState.Checking, viewModel.startupRecoveryState.value)
        assertEquals(journalBefore, workspaceRepo.getRestoreJournal())
    }

    @Test
    fun retryStartupRecovery_afterTransientFailure_recoversCleanlyAndUnblocksStartup() =
        runBlocking {
            val (snapshotBefore, prefsBefore) = seedInterruptedJournal(
                pageTitle = "RetryableHome",
                widgetId = 446
            )

            val failWrites = AtomicBoolean(true)
            val flakeyBackupStore = object : PreferencesBackupStore {
                override suspend fun readCurrentPreferences(): LauncherPreferences =
                    prefsRepo.readCurrentPreferences()

                override suspend fun applyRestoredPreferences(
                    restored: LauncherPreferences,
                    firstPageId: Long
                ) {
                    if (failWrites.get()) {
                        throw IOException("Transient DataStore failure")
                    }
                    prefsRepo.applyRestoredPreferences(restored, firstPageId)
                }
            }

            val viewModel = createViewModel(preferencesBackupStore = flakeyBackupStore)

            awaitUntil { viewModel.startupRecoveryState.value is StartupRecoveryState.Failed }
            assertFalse(viewModel.isStartupRecoveryCompleted)
            assertTrue(workspaceRepo.getRestoreJournal() != null)

            // Fix the transient DataStore error and retry via ViewModel
            failWrites.set(false)
            viewModel.retryStartupRecovery()
            awaitUntil { viewModel.startupRecoveryState.value == StartupRecoveryState.Ready }
            delay(80)

            assertEquals(StartupRecoveryState.Ready, viewModel.startupRecoveryState.value)
            assertTrue(viewModel.isStartupRecoveryCompleted)
            assertNull(workspaceRepo.getRestoreJournal())
            assertEquals(snapshotBefore, workspaceRepo.getSnapshot())
            assertEquals(prefsBefore.themeMode, prefsRepo.readCurrentPreferences().themeMode)

            // Mutations work once recovered
            viewModel.createHomePage("PostRetryPage", "Limit reached")
            awaitUntil { workspaceRepo.getSnapshot().pages.any { it.title == "PostRetryPage" } }
            assertTrue(workspaceRepo.getSnapshot().pages.any { it.title == "PostRetryPage" })
        }

    @Test
    fun restoreFromBackupJson_whenRollbackIncomplete_transitionsViewModelToBlockedRecoveryState() =
        runBlocking {
            val failBackupWrites = AtomicBoolean(false)
            val switchableBackupStore = object : PreferencesBackupStore {
                override suspend fun readCurrentPreferences(): LauncherPreferences =
                    prefsRepo.readCurrentPreferences()

                override suspend fun applyRestoredPreferences(
                    restored: LauncherPreferences,
                    firstPageId: Long
                ) {
                    if (failBackupWrites.get()) {
                        throw IOException("Simulated DataStore failure during restore and rollback")
                    }
                    prefsRepo.applyRestoredPreferences(restored, firstPageId)
                }
            }

            val viewModel = createViewModel(preferencesBackupStore = switchableBackupStore)

            awaitUntil {
                viewModel.startupRecoveryState.value == StartupRecoveryState.Ready &&
                    workspaceRepo.getSnapshot().pages.isNotEmpty()
            }

            val backupJson = LauncherBackupManager.exportToJson(
                preferences = LauncherPreferences(
                    themeMode = ThemeMode.LIGHT,
                    accentPalette = AccentPalette.ELECTRIC_BLUE
                ),
                workspace = workspaceRepo.getSnapshot()
            )

            failBackupWrites.set(true)
            val result = viewModel.restoreFromBackupJson(backupJson)

            assertTrue(result is BackupRestoreResult.Failure)
            val failure = result as BackupRestoreResult.Failure
            assertFalse(failure.rollbackSucceeded)
            assertTrue(failure.recoveryPending)
            // ViewModel must immediately gate mutations until recovery succeeds
            assertFalse(viewModel.isStartupRecoveryCompleted)
            assertTrue(viewModel.startupRecoveryState.value is StartupRecoveryState.Failed)
            assertTrue(workspaceRepo.getRestoreJournal() != null)

            // Retrying after DataStore becomes healthy unblocks the ViewModel cleanly
            failBackupWrites.set(false)
            viewModel.retryStartupRecovery()
            awaitUntil { viewModel.startupRecoveryState.value == StartupRecoveryState.Ready }
            delay(80)

            assertEquals(StartupRecoveryState.Ready, viewModel.startupRecoveryState.value)
            assertTrue(viewModel.isStartupRecoveryCompleted)
            assertNull(workspaceRepo.getRestoreJournal())
        }

    private suspend fun seedInterruptedJournal(
        pageTitle: String,
        widgetId: Int
    ): Pair<WorkspaceSnapshot, LauncherPreferences> {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(
            listOf("com.clock/com.clock.Main"),
            listOf("com.phone/com.phone.Main"),
            pageTitle
        )
        workspaceRepo.addWidget(page1, widgetId, "com.clock/Widget", "Clock", 4, 2)
        prefsRepo.setThemeMode(ThemeMode.DARK)
        prefsRepo.setAccentPalette(AccentPalette.NOTHING_RED)
        prefsRepo.saveInitialDefaults(
            homeComponents = listOf("com.clock/com.clock.Main"),
            dockComponents = listOf("com.phone/com.phone.Main")
        )
        prefsRepo.setActiveHomePageId(page1)

        val snapshotBefore = workspaceRepo.getSnapshot()
        val prefsBefore = prefsRepo.readCurrentPreferences()

        val prevWorkspaceJson = LauncherBackupManager.encodeExactSnapshot(snapshotBefore)
        val exported = LauncherBackupManager.exportToJson(prefsBefore, snapshotBefore)
        val prevPrefsJson = JSONObject(exported)
            .getJSONObject("preferences")
            .apply {
                put("journalSchemaVersion", JOURNAL_SCHEMA_VERSION)
                put("homePinnedComponents", JSONArray(prefsBefore.homePinnedComponents))
                put("hasInitializedDefaults", prefsBefore.hasInitializedDefaults)
                put("activeHomePageId", prefsBefore.activeHomePageId)
            }
            .toString()

        workspaceRepo.applyRestoreWithJournal(
            pages = listOf(
                RestorePageSpec(
                    title = "UnfinishedRestorePage",
                    items = listOf(RestoreItemSpec.App("com.mail/com.mail.Main"))
                )
            )
        ) { _, prevWidgetIds ->
            RestoreJournalEntity(
                phase = RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = prevWorkspaceJson,
                previousPreferencesJson = prevPrefsJson,
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = prevWidgetIds.joinToString(","),
                createdAtEpochMs = 1000L
            )
        }
        prefsRepo.setThemeMode(ThemeMode.LIGHT)
        return snapshotBefore to prefsBefore
    }
}

private class StartupFakeAppRepository(
    private val apps: List<AppInfo>
) : AppRepository {
    override suspend fun loadInstalledApps(): List<AppInfo> = apps
    override fun getCachedIcon(componentKey: String): ImageBitmap? = null
    override suspend fun loadAppIcon(app: AppInfo): ImageBitmap? = null
    override fun cachedIconCount(): Int = 0
    override fun iconCacheBytes(): Long = 0L
    override fun iconCacheBudgetBytes(): Long = 8L * 1024L * 1024L
    override fun trimIconCache(fraction: Float) {}
    override fun clearIconCache() {}
    override fun invalidatePackageIcon(packageName: String) {}
    override fun launchApp(app: AppInfo): Result<Unit> = Result.success(Unit)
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
    override fun registerPackageChangeCallback(onPackagesChanged: () -> Unit): () -> Unit = {}
    override fun release() {}
}
