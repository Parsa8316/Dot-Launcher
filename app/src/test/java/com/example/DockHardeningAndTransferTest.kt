package com.example

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AndroidAppRepository
import com.example.data.AppRepository
import com.example.data.LauncherPreferencesRepository
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.LauncherBackupManager
import com.example.data.backup.StartupRecoveryState
import com.example.data.iconpack.IconPackInfo
import com.example.data.workspace.RestoreJournalEntity
import com.example.data.workspace.RoomWorkspaceRepository
import com.example.data.workspace.WorkspaceDatabase
import com.example.data.workspace.WorkspaceRepository
import com.example.data.workspace.WorkspaceResult
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.HomeGestureAction
import com.example.model.LauncherPreferences
import com.example.viewmodel.LauncherViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DockHardeningAndTransferTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var dataStoreScope: kotlinx.coroutines.CoroutineScope
    private lateinit var db: WorkspaceDatabase

    private val sixApps = listOf(
        AppInfo("com.one", ".Main", "One", "one", 'O'),
        AppInfo("com.two", ".Main", "Two", "two", 'T'),
        AppInfo("com.three", ".Main", "Three", "three", 'T'),
        AppInfo("com.four", ".Main", "Four", "four", 'F'),
        AppInfo("com.five", ".Main", "Five", "five", 'F'),
        AppInfo("com.six", ".Main", "Six", "six", 'S'),
        AppInfo("com.seven", ".Main", "Seven", "seven", 'S')
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        viewModelStore = ViewModelStore()
        dataStoreScope = kotlinx.coroutines.CoroutineScope(
            Dispatchers.IO + kotlinx.coroutines.SupervisorJob()
        )
        db = Room.inMemoryDatabaseBuilder(context, WorkspaceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        kotlinx.coroutines.CoroutineScope(dataStoreScope.coroutineContext).let {
            it.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
        db.close()
        Dispatchers.resetMain()
    }

    // =========================================================================
    // Issue 4 — Honest Notification Settings Gesture Behavior & Localization
    // =========================================================================

    @Test
    fun openNotificationSettings_launchesAndroidNotificationSettingsIntent_andLabelsAreHonest() {
        val repo = AndroidAppRepository(context)
        val result = repo.openNotificationSettings()
        assertTrue(result.isSuccess)

        val startedIntent = Shadows.shadowOf(context as Application).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS, startedIntent.action)

        // Verify EN strings explicitly say Notification settings (not claiming shade pull-down)
        val enLabel = context.getString(R.string.gesture_action_open_notifications)
        val enNote = context.getString(R.string.gesture_action_open_notifications_note)
        assertTrue("Expected honest EN label, got: $enLabel", enLabel.contains("Notification settings", ignoreCase = true))
        assertTrue("Expected honest EN note, got: $enNote", enNote.contains("does not expand", ignoreCase = true))

        // Verify FA strings explicitly say تنظیمات اعلان‌ها
        val faConfig = Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("fa"))
        }
        val faContext = context.createConfigurationContext(faConfig)
        val faLabel = faContext.getString(R.string.gesture_action_open_notifications)
        val faNote = faContext.getString(R.string.gesture_action_open_notifications_note)
        assertTrue("Expected honest FA label, got: $faLabel", faLabel.contains("تنظیمات اعلان"))
        assertTrue("Expected honest FA note, got: $faNote", faNote.contains("مستقیماً باز نمی‌کند"))
    }

    // =========================================================================
    // Issue 5 — Safe Dock Capacity Reduction & Overflow Management
    // =========================================================================

    @Test
    fun dockCapacityReduction6To3_preservesOrderAndRestoresWhenIncreasedTo6() = runBlocking {
        val prefsRepo = createPrefsRepo()
        val workspaceRepo = RoomWorkspaceRepository(db)
        val pinnedSix = sixApps.take(6).map { it.componentKey }
        prefsRepo.saveInitialDefaults(homeComponents = listOf(sixApps[6].componentKey), dockComponents = pinnedSix)
        prefsRepo.setDockSlotCount(6)

        val vm = createViewModel("dock_cap", prefsRepo, workspaceRepo)
        waitUntil {
            vm.startupRecoveryState.value is StartupRecoveryState.Ready &&
                vm.uiState.value.preferences.dockSlotCount == 6 &&
                vm.uiState.value.preferences.dockComponents == pinnedSix
        }

        // Reduce capacity from 6 -> 3: all 6 apps preserved in exact order + notice emitted
        var noticeOverflow = -1
        var noticeVisible = -1
        vm.setDockSlotCount(3) { overflow, visible ->
            noticeOverflow = overflow
            noticeVisible = visible
            "Moved $overflow to overflow (visible: $visible)"
        }
        waitUntil {
            vm.uiState.value.preferences.dockSlotCount == 3 && noticeOverflow == 3
        }

        assertEquals(3, vm.uiState.value.preferences.dockSlotCount)
        assertEquals(pinnedSix, vm.uiState.value.preferences.dockComponents)
        assertEquals(3, noticeOverflow)
        assertEquals(3, noticeVisible)

        // Moving an overflow app back to Home removes it from Dock safely and adds it to Room
        vm.moveDockAppToHome(sixApps[5], homeFullMessage = "Full", movedMessage = "Moved")
        waitUntil {
            sixApps[5].componentKey !in vm.uiState.value.preferences.dockComponents &&
                sixApps[5].componentKey in workspaceRepo.getSnapshot().allPlacedComponentKeys()
        }
        assertFalse(sixApps[5].componentKey in vm.uiState.value.preferences.dockComponents)
        assertTrue(sixApps[5].componentKey in workspaceRepo.getSnapshot().allPlacedComponentKeys())

        // Increasing capacity back to 6 restores all remaining 5 pinned apps in preserved order
        vm.setDockSlotCount(6)
        waitUntil { vm.uiState.value.preferences.dockSlotCount == 6 }
        assertEquals(6, vm.uiState.value.preferences.dockSlotCount)
        assertEquals(pinnedSix.take(5), vm.uiState.value.preferences.dockComponents)
    }

    // =========================================================================
    // Issue 6 — Crash-Safe Home-to-Dock Transfer (All Failure & Recovery Paths)
    // =========================================================================

    @Test
    fun homeToDockTransfer_dataStoreFailure_leavesRoomUntouchedWithZeroLoss() = runBlocking {
        val realDataStore = createRawDataStore()
        val failingDataStore = FailingDataStore(realDataStore)
        val prefsRepo = LauncherPreferencesRepository(failingDataStore)
        val workspaceRepo = RoomWorkspaceRepository(db)

        val homeApp = sixApps[0]
        prefsRepo.saveInitialDefaults(homeComponents = listOf(homeApp.componentKey), dockComponents = emptyList())
        val pageId = workspaceRepo.migrateLegacyHomeIfNeeded(listOf(homeApp.componentKey), emptyList(), "Home")
        assertTrue(pageId > 0L)
        assertTrue(homeApp.componentKey in workspaceRepo.getSnapshot().allPlacedComponentKeys())

        val vm = createViewModel("ds_fail", prefsRepo, workspaceRepo)
        waitUntil {
            vm.startupRecoveryState.value is StartupRecoveryState.Ready &&
                homeApp.componentKey in vm.workspace.value.allPlacedComponentKeys()
        }

        // Inject DataStore write failure BEFORE Room is touched
        failingDataStore.failNextWrites = 1
        vm.togglePinToDock(homeApp, fullMessage = "Full", transferErrorMessage = "Dock error")
        waitUntil { vm.uiState.value.snackbarMessage == "Dock error" }

        // Room placement MUST remain 100% intact and Dock unchanged (zero app loss!)
        assertTrue(homeApp.componentKey in workspaceRepo.getSnapshot().allPlacedComponentKeys())
        assertFalse(homeApp.componentKey in prefsRepo.readCurrentPreferences().dockComponents)
        assertTrue(prefsRepo.readPendingDockCleanupComponents().isEmpty())
        assertEquals("Dock error", vm.uiState.value.snackbarMessage)
    }

    @Test
    fun homeToDockTransfer_roomFailure_keepsDockAndMarker_andRetryResolvesCleanly() = runBlocking {
        val prefsRepo = createPrefsRepo()
        val realWorkspaceRepo = RoomWorkspaceRepository(db)
        val flakyWorkspaceRepo = FlakyRemoveWorkspaceRepository(realWorkspaceRepo)

        val homeApp = sixApps[0]
        prefsRepo.saveInitialDefaults(homeComponents = listOf(homeApp.componentKey), dockComponents = emptyList())
        realWorkspaceRepo.migrateLegacyHomeIfNeeded(listOf(homeApp.componentKey), emptyList(), "Home")

        val vm = createViewModel("room_fail", prefsRepo, flakyWorkspaceRepo)
        waitUntil {
            vm.startupRecoveryState.value is StartupRecoveryState.Ready &&
                homeApp.componentKey in vm.workspace.value.allPlacedComponentKeys()
        }

        // Inject Room deletion failure AFTER DataStore commits
        flakyWorkspaceRepo.failRemoveApp = true
        vm.togglePinToDock(homeApp, fullMessage = "Full", transferErrorMessage = "Sync retry")
        waitUntil {
            vm.dockReconciliationError.value &&
                homeApp.componentKey in prefsRepo.readPendingDockCleanupComponents()
        }

        // App is safely pinned in Dock, pending marker is retained, reconciliation error surfaced
        assertTrue(homeApp.componentKey in prefsRepo.readCurrentPreferences().dockComponents)
        assertTrue(homeApp.componentKey in prefsRepo.readPendingDockCleanupComponents())
        assertTrue(vm.dockReconciliationError.value)

        // Room recovers -> retry completes cleanup and clears marker
        flakyWorkspaceRepo.failRemoveApp = false
        vm.retryPendingDockReconciliation("Sync retry")
        waitUntil {
            prefsRepo.readPendingDockCleanupComponents().isEmpty() && !vm.dockReconciliationError.value
        }

        assertTrue(homeApp.componentKey in prefsRepo.readCurrentPreferences().dockComponents)
        assertFalse(homeApp.componentKey in realWorkspaceRepo.getSnapshot().allPlacedComponentKeys())
        assertTrue(prefsRepo.readPendingDockCleanupComponents().isEmpty())
        assertFalse(vm.dockReconciliationError.value)
    }

    @Test
    fun simulatedProcessDeath_afterDataStoreCommitBeforeRoomCleanup_reconcilesOnStartup() = runBlocking {
        val prefsRepo = createPrefsRepo()
        val workspaceRepo = RoomWorkspaceRepository(db)

        val homeApp = sixApps[0]
        prefsRepo.saveInitialDefaults(homeComponents = listOf(homeApp.componentKey), dockComponents = emptyList())
        workspaceRepo.migrateLegacyHomeIfNeeded(listOf(homeApp.componentKey), emptyList(), "Home")

        // Simulate crash immediately after Phase 1 (DataStore committed Dock + marker, Room NOT yet cleaned)
        prefsRepo.commitDockAdditionWithPendingCleanup(
            dockComponents = listOf(homeApp.componentKey),
            componentKeyToCleanFromRoom = homeApp.componentKey
        )
        assertTrue(homeApp.componentKey in workspaceRepo.getSnapshot().allPlacedComponentKeys())
        assertEquals(setOf(homeApp.componentKey), prefsRepo.readPendingDockCleanupComponents())

        // Fresh ViewModel simulates app restart after process death
        val restartedVm = createViewModel("restart_before_room", prefsRepo, workspaceRepo)
        waitUntil {
            restartedVm.startupRecoveryState.value is StartupRecoveryState.Ready &&
                prefsRepo.readPendingDockCleanupComponents().isEmpty()
        }

        assertTrue(restartedVm.startupRecoveryState.value is StartupRecoveryState.Ready)
        assertTrue(homeApp.componentKey in prefsRepo.readCurrentPreferences().dockComponents)
        assertFalse(homeApp.componentKey in workspaceRepo.getSnapshot().allPlacedComponentKeys())
        assertTrue(prefsRepo.readPendingDockCleanupComponents().isEmpty())
        assertFalse(restartedVm.dockReconciliationError.value)
    }

    @Test
    fun simulatedProcessDeath_afterRoomCleanupBeforeMarkerClear_reconcilesIdempotently() = runBlocking {
        val prefsRepo = createPrefsRepo()
        val workspaceRepo = RoomWorkspaceRepository(db)

        val homeApp = sixApps[0]
        prefsRepo.saveInitialDefaults(homeComponents = listOf(homeApp.componentKey), dockComponents = emptyList())
        workspaceRepo.migrateLegacyHomeIfNeeded(listOf(homeApp.componentKey), emptyList(), "Home")

        // Phase 1 committed AND Room already removed the app, then crash happened BEFORE clearing marker
        prefsRepo.commitDockAdditionWithPendingCleanup(
            dockComponents = listOf(homeApp.componentKey),
            componentKeyToCleanFromRoom = homeApp.componentKey
        )
        workspaceRepo.removeAppByComponent(homeApp.componentKey)
        assertFalse(homeApp.componentKey in workspaceRepo.getSnapshot().allPlacedComponentKeys())
        assertEquals(setOf(homeApp.componentKey), prefsRepo.readPendingDockCleanupComponents())

        val restartedVm = createViewModel("restart_after_room", prefsRepo, workspaceRepo)
        waitUntil {
            restartedVm.startupRecoveryState.value is StartupRecoveryState.Ready &&
                prefsRepo.readPendingDockCleanupComponents().isEmpty()
        }

        assertTrue(homeApp.componentKey in prefsRepo.readCurrentPreferences().dockComponents)
        assertTrue(prefsRepo.readPendingDockCleanupComponents().isEmpty())
        assertFalse(restartedVm.dockReconciliationError.value)
    }

    @Test
    fun uninstalledApp_beforePendingReconciliationCompletes_isPrunedCleanly() = runBlocking {
        val prefsRepo = createPrefsRepo()
        val realWorkspaceRepo = RoomWorkspaceRepository(db)
        val flakyRepo = FlakyRemoveWorkspaceRepository(realWorkspaceRepo)

        val homeApp = sixApps[0]
        prefsRepo.saveInitialDefaults(homeComponents = listOf(homeApp.componentKey), dockComponents = emptyList())
        realWorkspaceRepo.migrateLegacyHomeIfNeeded(listOf(homeApp.componentKey), emptyList(), "Home")

        val vm = createViewModel("uninstall_prune", prefsRepo, flakyRepo)
        waitUntil {
            vm.startupRecoveryState.value is StartupRecoveryState.Ready &&
                homeApp.componentKey in vm.workspace.value.allPlacedComponentKeys()
        }

        // Pin fails Room cleanup, leaving pending marker
        flakyRepo.failRemoveApp = true
        vm.togglePinToDock(homeApp, fullMessage = "Full")
        waitUntil { homeApp.componentKey in prefsRepo.readPendingDockCleanupComponents() }

        // App gets uninstalled before reconciliation completes
        vm.handlePackageUninstalled(homeApp.packageName)
        waitUntil {
            homeApp.componentKey !in prefsRepo.readCurrentPreferences().dockComponents &&
                prefsRepo.readPendingDockCleanupComponents().isEmpty() &&
                homeApp.componentKey !in realWorkspaceRepo.getSnapshot().allPlacedComponentKeys()
        }

        assertFalse(homeApp.componentKey in prefsRepo.readCurrentPreferences().dockComponents)
        assertFalse(homeApp.componentKey in realWorkspaceRepo.getSnapshot().allPlacedComponentKeys())
        assertTrue(prefsRepo.readPendingDockCleanupComponents().isEmpty())
    }

    @Test
    fun legacyInstallationWithoutRoom_pinsAndUnpinsDockSafely() = runBlocking {
        val prefsRepo = createPrefsRepo()
        prefsRepo.saveInitialDefaults(homeComponents = listOf(sixApps[0].componentKey), dockComponents = emptyList())

        val vm = createViewModel("legacy_no_room", prefsRepo, workspaceRepo = null)
        waitUntil { vm.startupRecoveryState.value is StartupRecoveryState.Ready }

        vm.togglePinToDock(sixApps[0], fullMessage = "Full")
        waitUntil { prefsRepo.readCurrentPreferences().dockComponents == listOf(sixApps[0].componentKey) }
        assertEquals(listOf(sixApps[0].componentKey), prefsRepo.readCurrentPreferences().dockComponents)
        assertTrue(prefsRepo.readPendingDockCleanupComponents().isEmpty())

        vm.togglePinToDock(sixApps[0], fullMessage = "Full")
        waitUntil { prefsRepo.readCurrentPreferences().dockComponents.isEmpty() }
        assertTrue(prefsRepo.readCurrentPreferences().dockComponents.isEmpty())
    }

    @Test
    fun startupBackupRecoveryGate_blocksPendingDockReconciliationWhileRecoveryFailed() = runBlocking {
        val prefsRepo = createPrefsRepo()
        val workspaceRepo = RoomWorkspaceRepository(db)

        val homeApp = sixApps[0]
        prefsRepo.saveInitialDefaults(homeComponents = listOf(homeApp.componentKey), dockComponents = emptyList())
        workspaceRepo.migrateLegacyHomeIfNeeded(listOf(homeApp.componentKey), emptyList(), "Home")
        prefsRepo.commitDockAdditionWithPendingCleanup(
            dockComponents = listOf(homeApp.componentKey),
            componentKeyToCleanFromRoom = homeApp.componentKey
        )

        // Plant a corrupted backup restore journal so startup backup recovery is BLOCKED
        db.workspaceDao().upsertRestoreJournal(
            RestoreJournalEntity(
                id = RestoreJournalEntity.SINGLETON_ID,
                phase = "WORKSPACE_APPLIED",
                previousWorkspaceJson = "{ corrupted_json",
                previousPreferencesJson = "{ corrupted_json",
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = "",
                createdAtEpochMs = 1L
            )
        )

        val blockedVm = createViewModel("blocked_recovery", prefsRepo, workspaceRepo)
        waitUntil { blockedVm.startupRecoveryState.value is StartupRecoveryState.Failed }
        // Give any accidental race coroutine time to run if it were not gated
        delay(100)

        assertTrue(blockedVm.startupRecoveryState.value is StartupRecoveryState.Failed)
        // Pending Dock cleanup MUST NOT have mutated Room or cleared the marker while blocked!
        assertTrue(homeApp.componentKey in workspaceRepo.getSnapshot().allPlacedComponentKeys())
        assertEquals(setOf(homeApp.componentKey), prefsRepo.readPendingDockCleanupComponents())
    }

    @Test
    fun backupRestore_clearsStalePendingDockMarkerAndPreservesV1AndV2Compatibility() = runBlocking {
        val prefsRepo = createPrefsRepo()
        val workspaceRepo = RoomWorkspaceRepository(db)
        workspaceRepo.migrateLegacyHomeIfNeeded(listOf(sixApps[2].componentKey), emptyList(), "Home")

        val appA = sixApps[0]
        prefsRepo.commitDockAdditionWithPendingCleanup(
            dockComponents = listOf(appA.componentKey),
            componentKeyToCleanFromRoom = appA.componentKey
        )
        assertEquals(setOf(appA.componentKey), prefsRepo.readPendingDockCleanupComponents())

        val backupJson = LauncherBackupManager.exportToJson(
            preferences = LauncherPreferences(
                dockSlotCount = 5,
                dockComponents = listOf(sixApps[1].componentKey),
                swipeDownGestureAction = HomeGestureAction.OPEN_NOTIFICATIONS
            ),
            workspace = workspaceRepo.getSnapshot(),
            appVersion = "2.0.0"
        )

        val restoreResult = LauncherBackupManager.restoreFromJson(
            rawJson = backupJson,
            installedComponentKeys = sixApps.map { it.componentKey }.toSet(),
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertTrue("Expected Success, got $restoreResult", restoreResult is BackupRestoreResult.Success)
        assertTrue(prefsRepo.readPendingDockCleanupComponents().isEmpty())
        assertEquals(HomeGestureAction.OPEN_NOTIFICATIONS, prefsRepo.readCurrentPreferences().swipeDownGestureAction)
        assertEquals(5, prefsRepo.readCurrentPreferences().dockSlotCount)

        // Plant another stale pending marker, then verify legacy v1 backup JSON also restores cleanly and clears it
        prefsRepo.commitDockAdditionWithPendingCleanup(
            dockComponents = listOf(appA.componentKey),
            componentKeyToCleanFromRoom = appA.componentKey
        )
        val legacyV1Json = """
            {
              "schemaVersion": 1,
              "preferences": {
                "themeMode": "DARK",
                "accentPalette": "NOTHING_RED",
                "homeColumns": 4,
                "drawerColumns": 4,
                "drawerLayout": "GRID",
                "iconSize": "MEDIUM",
                "animationLevel": "STANDARD",
                "swipeDownAction": "NOTIFICATIONS",
                "dockComponents": ["${sixApps[3].componentKey}"],
                "hiddenPackages": []
              },
              "pages": [
                {
                  "id": 1,
                  "title": "Home",
                  "items": [
                    { "id": 10, "type": "APP", "componentKey": "${sixApps[4].componentKey}" }
                  ]
                }
              ]
            }
        """.trimIndent()
        val v1Result = LauncherBackupManager.restoreFromJson(
            rawJson = legacyV1Json,
            installedComponentKeys = sixApps.map { it.componentKey }.toSet(),
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertTrue("Expected v1 restore Success, got $v1Result", v1Result is BackupRestoreResult.Success)
        assertTrue(prefsRepo.readPendingDockCleanupComponents().isEmpty())
        assertEquals(listOf(sixApps[3].componentKey), prefsRepo.readCurrentPreferences().dockComponents)
        assertEquals(HomeGestureAction.OPEN_NOTIFICATIONS, prefsRepo.readCurrentPreferences().swipeDownGestureAction)
    }

    // =========================================================================
    // Test Helpers
    // =========================================================================

    private fun createRawDataStore(): DataStore<Preferences> {
        val file = tempFolder.newFile("prefs_${System.nanoTime()}.preferences_pb")
        return PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { file })
    }

    private fun createPrefsRepo(): LauncherPreferencesRepository {
        return LauncherPreferencesRepository(createRawDataStore())
    }

    private fun createViewModel(
        key: String,
        prefsRepo: LauncherPreferencesRepository,
        workspaceRepo: WorkspaceRepository?
    ): LauncherViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return LauncherViewModel(
                    appRepository = FakeAppRepo(sixApps),
                    preferencesRepository = prefsRepo,
                    workspaceRepository = workspaceRepo,
                    preferencesBackupStore = prefsRepo,
                    ioDispatcher = Dispatchers.IO
                ) as T
            }
        }
        return ViewModelProvider(viewModelStore, factory)[key, LauncherViewModel::class.java]
    }

    private suspend fun waitUntil(timeoutMs: Long = 5_000L, predicate: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(20)
        }
        assertTrue("Condition did not become true within ${timeoutMs}ms", predicate())
    }

    private class FailingDataStore(
        private val delegate: DataStore<Preferences>
    ) : DataStore<Preferences> {
        var failNextWrites: Int = 0
        override val data: Flow<Preferences> get() = delegate.data
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            if (failNextWrites > 0) {
                failNextWrites--
                throw IOException("Injected DataStore write failure")
            }
            return delegate.updateData(transform)
        }
    }

    private class FlakyRemoveWorkspaceRepository(
        private val delegate: RoomWorkspaceRepository
    ) : WorkspaceRepository by delegate {
        var failRemoveApp: Boolean = false
        override suspend fun removeAppByComponent(componentKey: String): WorkspaceResult {
            if (failRemoveApp) {
                throw IOException("Injected Room removal failure")
            }
            return delegate.removeAppByComponent(componentKey)
        }
    }

    private class FakeAppRepo(private val apps: List<AppInfo>) : AppRepository {
        override suspend fun loadInstalledApps(): List<AppInfo> = apps
        override fun getCachedIcon(componentKey: String) = null
        override suspend fun loadAppIcon(app: AppInfo) = null
        override fun invalidatePackageIcon(packageName: String) = Unit
        override fun clearIconCache() = Unit
        override fun trimIconCache(fraction: Float) = Unit
        override fun cachedIconCount(): Int = 0
        override fun iconCacheBytes(): Long = 0L
        override fun iconCacheBudgetBytes(): Long = 1024L
        override fun launchApp(app: AppInfo): Result<Unit> = Result.success(Unit)
        override suspend fun loadAppShortcuts(packageName: String): List<AppShortcutItem> = emptyList()
        override fun launchShortcut(shortcut: AppShortcutItem): Result<Unit> = Result.success(Unit)
        override fun openAppInfo(packageName: String): Result<Unit> = Result.success(Unit)
        override fun requestUninstall(packageName: String): Result<Unit> = Result.success(Unit)
        override fun openClockApp(): Result<Unit> = Result.success(Unit)
        override fun openWallpaperPicker(): Result<Unit> = Result.success(Unit)
        override fun openNotificationSettings(): Result<Unit> = Result.success(Unit)
        override fun openHomeSettings(): Result<Unit> = Result.success(Unit)
        override fun isDefaultLauncher(): Boolean = true
        override fun createDefaultLauncherIntent() = android.content.Intent()
        override fun discoverIconPacks(): List<IconPackInfo> = emptyList()
        override fun isIconPackInstalled(packageName: String): Boolean = false
        override fun setSelectedIconPack(packageName: String?) = Unit
        override fun registerPackageChangeCallback(onPackagesChanged: () -> Unit): () -> Unit = {}
        override fun registerPackageEventCallback(
            onPackageRemoved: (String) -> Unit,
            onPackagesChanged: () -> Unit
        ): () -> Unit = {}

        override fun release() = Unit
    }
}
