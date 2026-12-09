package com.example

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.LauncherPreferencesRepository
import com.example.data.backup.BackupErrorType
import com.example.data.backup.BackupParseResult
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.LauncherBackupManager
import com.example.data.backup.MAX_BACKUP_SIZE_BYTES
import com.example.data.workspace.RoomWorkspaceRepository
import com.example.data.workspace.WorkspaceDatabase
import com.example.data.workspace.WorkspaceItemModel
import com.example.model.AccentPalette
import com.example.model.DrawerLayoutMode
import com.example.model.LauncherPreferences
import com.example.model.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherBackupManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: WorkspaceDatabase
    private lateinit var workspaceRepo: RoomWorkspaceRepository
    private lateinit var prefsRepo: LauncherPreferencesRepository

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = WorkspaceDatabase.createInMemory(ctx)
        workspaceRepo = RoomWorkspaceRepository(db)
        val dataStore = PreferenceDataStoreFactory.create(
            produceFile = { tempFolder.newFile("backup_test.preferences_pb") }
        )
        prefsRepo = LauncherPreferencesRepository(dataStore)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun roundTripExportAndRestore_preservesPagesFoldersPrefs_andTurnsWidgetsIntoPlaceholders() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(
            listOf("com.clock/Main", "com.missing/Gone"),
            listOf("com.phone/Dialer"),
            "Primary"
        )
        workspaceRepo.createFolder(
            pageId = page1,
            name = "Work",
            componentKeys = listOf("com.mail/Main", "com.missing/AlsoGone"),
            dockComponents = setOf("com.phone/Dialer")
        )
        workspaceRepo.addWidget(
            pageId = page1,
            appWidgetId = 999,
            providerComponent = "com.weather/ClockWidget",
            label = "Weather",
            colSpan = 4,
            rowSpan = 2
        )
        val page2 = workspaceRepo.createPage("Media")!!
        workspaceRepo.addAppToPage(page2, "com.music/Main", setOf("com.phone/Dialer"))

        val originalPrefs = LauncherPreferences(
            themeMode = ThemeMode.LIGHT,
            accentPalette = AccentPalette.ELECTRIC_BLUE,
            homeColumns = 5,
            drawerColumns = 4,
            drawerLayout = DrawerLayoutMode.LIST,
            dockComponents = listOf("com.phone/Dialer", "com.missing/DockGone"),
            hiddenPackages = setOf("com.hidden"),
            selectedIconPackPackage = "com.pack.missing",
            notificationDotsEnabled = true
        )

        val json = LauncherBackupManager.exportToJson(
            preferences = originalPrefs,
            workspace = workspaceRepo.getSnapshot()
        )
        // Ensure raw runtime widget ID 999 is NOT exported as active binding
        assertFalse(json.contains("\"appWidgetId\""))

        val installedKeys = setOf(
            "com.clock/Main",
            "com.mail/Main",
            "com.music/Main",
            "com.phone/Dialer"
        )

        val result = LauncherBackupManager.restoreFromJson(
            rawJson = json,
            installedComponentKeys = installedKeys,
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertTrue(result is BackupRestoreResult.Success)
        val success = result as BackupRestoreResult.Success
        assertEquals(2, success.summary.pageCount)
        assertEquals(1, success.summary.restoredFolderCount)
        assertEquals(1, success.summary.widgetPlaceholderCount)
        assertEquals(3, success.summary.skippedMissingAppsCount)
        assertTrue(success.summary.iconPackFallbackToDefault)
        assertEquals(listOf(999), success.previousWidgetIdsToRelease)

        val restoredPrefs = prefsRepo.preferencesFlow.first()
        assertEquals(ThemeMode.LIGHT, restoredPrefs.themeMode)
        assertEquals(AccentPalette.ELECTRIC_BLUE, restoredPrefs.accentPalette)
        assertEquals(5, restoredPrefs.homeColumns)
        assertEquals(DrawerLayoutMode.LIST, restoredPrefs.drawerLayout)
        assertEquals(listOf("com.phone/Dialer"), restoredPrefs.dockComponents)
        assertNull(restoredPrefs.selectedIconPackPackage)
        assertTrue(restoredPrefs.notificationDotsEnabled)

        val restoredSnap = workspaceRepo.getSnapshot()
        assertEquals(listOf("Primary", "Media"), restoredSnap.pages.map { it.title })
        val restoredWidget = restoredSnap.pages[0].items
            .filterIsInstance<WorkspaceItemModel.WidgetItem>()
            .single()
        assertEquals(AppWidgetManager.INVALID_APPWIDGET_ID, restoredWidget.appWidgetId)
        assertTrue(restoredWidget.needsRebind)
        assertEquals("com.weather/ClockWidget", restoredWidget.providerComponent)
        // Restore journal must be cleared on success
        assertNull(workspaceRepo.getRestoreJournal())
    }

    @Test
    fun invalidBackups_areRejectedAtomicallyWithoutMutatingExistingWorkspace() = runTest {
        val initialPageId = workspaceRepo.migrateLegacyHomeIfNeeded(
            listOf("com.keep/Main"),
            emptyList(),
            "SafePage"
        )
        prefsRepo.setThemeMode(ThemeMode.DARK)

        // 1. Malformed JSON
        val badJsonRes = LauncherBackupManager.restoreFromJson(
            rawJson = "{ not valid json",
            installedComponentKeys = setOf("com.keep/Main"),
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertTrue(badJsonRes is BackupRestoreResult.Failure)
        assertEquals(BackupErrorType.INVALID_JSON, (badJsonRes as BackupRestoreResult.Failure).errorType)

        // 2. Unsupported schema version
        val futureSchema = """{"schemaVersion":99,"preferences":{},"pages":[]}"""
        val futureRes = LauncherBackupManager.parseAndValidate(futureSchema)
        assertTrue(futureRes is BackupParseResult.Invalid)
        assertEquals(
            BackupErrorType.UNSUPPORTED_SCHEMA_VERSION,
            (futureRes as BackupParseResult.Invalid).errorType
        )

        // 3. Oversized file (> 2 MB)
        val oversized = " ".repeat(MAX_BACKUP_SIZE_BYTES + 128)
        val oversizedRes = LauncherBackupManager.parseAndValidate(oversized)
        assertTrue(oversizedRes is BackupParseResult.Invalid)
        assertEquals(BackupErrorType.FILE_TOO_LARGE, (oversizedRes as BackupParseResult.Invalid).errorType)

        // 4. Duplicate explicit item IDs
        val dupIdsJson = """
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
                "swipeDownAction": "QUICK_SEARCH",
                "dockComponents": [],
                "hiddenPackages": []
              },
              "pages": [
                {
                  "id": 1,
                  "title": "Home",
                  "items": [
                    { "id": 10, "type": "APP", "componentKey": "com.a/A" },
                    { "id": 10, "type": "APP", "componentKey": "com.b/B" }
                  ]
                }
              ]
            }
        """.trimIndent()
        val dupRes = LauncherBackupManager.restoreFromJson(
            rawJson = dupIdsJson,
            installedComponentKeys = setOf("com.a/A", "com.b/B"),
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertTrue(dupRes is BackupRestoreResult.Failure)
        assertEquals(BackupErrorType.VALIDATION_FAILED, (dupRes as BackupRestoreResult.Failure).errorType)

        // Verify original data remained 100% untouched after all failed restores
        val intact = workspaceRepo.getSnapshot()
        assertEquals(1, intact.pages.size)
        assertEquals(initialPageId, intact.pages[0].id)
        assertEquals("SafePage", intact.pages[0].title)
        assertEquals(ThemeMode.DARK, prefsRepo.preferencesFlow.first().themeMode)
    }

    @Test
    fun restoreFromJson_whenRoomWriteFails_preservesDataStoreRoomAndBoundWidgetIds() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(
            listOf("com.orig/Main"),
            listOf("com.dock/Orig"),
            "OriginalPage"
        )
        workspaceRepo.addWidget(page1, 501, "com.clock/LiveWidget", "Clock", 4, 2)
        prefsRepo.setThemeMode(ThemeMode.DARK)
        prefsRepo.setAccentPalette(AccentPalette.NOTHING_RED)
        prefsRepo.saveDockComponents(listOf("com.dock/Orig"))
        prefsRepo.setActiveHomePageId(page1)

        val snapshotBefore = workspaceRepo.getSnapshot()
        val prefsBefore = prefsRepo.readCurrentPreferences()

        val failingRoomRepo = object : com.example.data.workspace.WorkspaceRepository by workspaceRepo {
            override suspend fun applyRestoreWithJournal(
                pages: List<com.example.data.workspace.RestorePageSpec>,
                buildJournal: (firstPageId: Long, previousWidgetIds: List<Int>) -> com.example.data.workspace.RestoreJournalEntity
            ): com.example.data.workspace.WorkspaceRestoreCommitResult {
                throw IllegalStateException("Simulated SQLite write failure")
            }
        }

        val incomingJson = buildValidBackupJson(
            pageTitle = "IncomingPage",
            appKey = "com.new/Main",
            themeMode = ThemeMode.LIGHT,
            accentPalette = AccentPalette.SOFT_AMBER
        )

        val releasedWidgetIds = mutableListOf<Int>()
        val result = LauncherBackupManager.restoreFromJson(
            rawJson = incomingJson,
            installedComponentKeys = setOf("com.orig/Main", "com.new/Main", "com.dock/Orig"),
            isIconPackInstalled = { false },
            workspaceRepository = failingRoomRepo,
            preferencesRepository = prefsRepo
        )
        if (result is BackupRestoreResult.Success) {
            releasedWidgetIds += result.previousWidgetIdsToRelease
        }

        assertTrue(result is BackupRestoreResult.Failure)
        assertEquals(BackupErrorType.PERSISTENCE_ERROR, (result as BackupRestoreResult.Failure).errorType)
        assertTrue(releasedWidgetIds.isEmpty())
        assertEquals(snapshotBefore, workspaceRepo.getSnapshot())
        assertEquals(prefsBefore, prefsRepo.readCurrentPreferences())
        assertNull(workspaceRepo.getRestoreJournal())
    }

    @Test
    fun restoreFromJson_whenDataStoreWriteFailsAfterRoomCommit_rollsBackRoomWithBoundWidgetsIntact() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(
            listOf("com.orig/Main"),
            listOf("com.dock/Orig"),
            "OriginalHome"
        )
        workspaceRepo.createFolder(page1, "Daily", listOf("com.notes/Main"), setOf("com.dock/Orig"))
        workspaceRepo.addWidget(page1, 612, "com.weather/LiveWidget", "Live Weather", 4, 2)
        prefsRepo.setThemeMode(ThemeMode.DARK)
        prefsRepo.setAccentPalette(AccentPalette.SOFT_AMBER)
        prefsRepo.saveDockComponents(listOf("com.dock/Orig"))
        prefsRepo.setActiveHomePageId(page1)

        val snapshotBefore = workspaceRepo.getSnapshot()
        val prefsBefore = prefsRepo.readCurrentPreferences()

        var applyCalls = 0
        val failingPrefsStore = object : com.example.data.PreferencesBackupStore {
            override suspend fun readCurrentPreferences(): LauncherPreferences =
                prefsRepo.readCurrentPreferences()

            override suspend fun applyRestoredPreferences(
                restored: LauncherPreferences,
                firstPageId: Long
            ) {
                applyCalls++
                if (applyCalls == 1) {
                    throw java.io.IOException("Simulated DataStore disk full error")
                }
                prefsRepo.applyRestoredPreferences(restored, firstPageId)
            }
        }

        val incomingJson = buildValidBackupJson(
            pageTitle = "NewPage",
            appKey = "com.new/Main",
            themeMode = ThemeMode.LIGHT,
            accentPalette = AccentPalette.ELECTRIC_BLUE
        )

        val releasedWidgetIds = mutableListOf<Int>()
        val result = LauncherBackupManager.restoreFromJson(
            rawJson = incomingJson,
            installedComponentKeys = setOf("com.orig/Main", "com.notes/Main", "com.new/Main", "com.dock/Orig"),
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = failingPrefsStore
        )
        if (result is BackupRestoreResult.Success) {
            releasedWidgetIds += result.previousWidgetIdsToRelease
        }

        // Restore must report failure and NEVER delete bound widget IDs
        assertTrue(result is BackupRestoreResult.Failure)
        assertEquals(BackupErrorType.PERSISTENCE_ERROR, (result as BackupRestoreResult.Failure).errorType)
        assertTrue(releasedWidgetIds.isEmpty())

        // Room must be rolled back to the EXACT pre-restore workspace including bound appWidgetId = 612
        val snapshotAfter = workspaceRepo.getSnapshot()
        assertEquals(snapshotBefore, snapshotAfter)
        val restoredWidget = snapshotAfter.pages.single().items
            .filterIsInstance<WorkspaceItemModel.WidgetItem>()
            .single()
        assertEquals(612, restoredWidget.appWidgetId)
        assertFalse(restoredWidget.needsRebind)
        assertEquals("Live Weather", restoredWidget.label)

        // DataStore must remain at pre-restore settings and rollback journal must be cleared
        assertEquals(prefsBefore, prefsRepo.readCurrentPreferences())
        assertNull(workspaceRepo.getRestoreJournal())
    }

    @Test
    fun recoverInterruptedRestoreIfNeeded_afterSimulatedProcessDeath_rollsBackBothRoomAndDataStore() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(
            listOf("com.orig/Main"),
            listOf("com.dock/Orig"),
            "BeforeCrashPage"
        )
        workspaceRepo.addWidget(page1, 777, "com.clock/LiveClock", "Live Clock", 4, 2)
        prefsRepo.setThemeMode(ThemeMode.DARK)
        prefsRepo.setAccentPalette(AccentPalette.NOTHING_RED)
        prefsRepo.saveDockComponents(listOf("com.dock/Orig"))
        prefsRepo.setActiveHomePageId(page1)

        val snapshotBefore = workspaceRepo.getSnapshot()
        val prefsBefore = prefsRepo.readCurrentPreferences()

        // Simulate process death right after Phase 1 (Room committed new workspace + restore_journal)
        // and even partial DataStore drift before journal cleanup.
        val prevWorkspaceJson = LauncherBackupManager.encodeExactSnapshot(snapshotBefore)
        val exportedBeforeJson = LauncherBackupManager.exportToJson(prefsBefore, snapshotBefore)
        val prevPrefsJson = org.json.JSONObject(exportedBeforeJson)
            .getJSONObject("preferences")
            .apply {
                put("homePinnedComponents", org.json.JSONArray(prefsBefore.homePinnedComponents))
                put("hasInitializedDefaults", prefsBefore.hasInitializedDefaults)
                put("activeHomePageId", prefsBefore.activeHomePageId)
            }
            .toString()

        workspaceRepo.applyRestoreWithJournal(
            pages = listOf(
                com.example.data.workspace.RestorePageSpec(
                    title = "UnfinishedRestorePage",
                    items = listOf(com.example.data.workspace.RestoreItemSpec.App("com.new/Main"))
                )
            )
        ) { _, prevWidgetIds ->
            com.example.data.workspace.RestoreJournalEntity(
                phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = prevWorkspaceJson,
                previousPreferencesJson = prevPrefsJson,
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = prevWidgetIds.joinToString(","),
                createdAtEpochMs = 1000L
            )
        }
        // Simulate partial DataStore mutation before crash
        prefsRepo.setThemeMode(ThemeMode.LIGHT)

        // Confirm journal exists and Room currently shows the interrupted state
        assertTrue(workspaceRepo.getRestoreJournal() != null)
        assertEquals("UnfinishedRestorePage", workspaceRepo.getSnapshot().pages.single().title)

        // Simulate fresh app launch inspecting the database
        val freshWorkspaceRepo = RoomWorkspaceRepository(db)
        val recovery = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
            workspaceRepository = freshWorkspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertEquals(com.example.data.backup.RestoreRecoveryResult.RolledBackInterruptedRestore, recovery)

        // Verify both Room (with original bound widget ID 777) and DataStore rolled back cleanly
        val recoveredSnap = freshWorkspaceRepo.getSnapshot()
        assertEquals(snapshotBefore, recoveredSnap)
        val widget = recoveredSnap.pages.single().items
            .filterIsInstance<WorkspaceItemModel.WidgetItem>()
            .single()
        assertEquals(777, widget.appWidgetId)
        assertFalse(widget.needsRebind)

        val recoveredPrefs = prefsRepo.readCurrentPreferences()
        assertEquals(ThemeMode.DARK, recoveredPrefs.themeMode)
        assertEquals(AccentPalette.NOTHING_RED, recoveredPrefs.accentPalette)
        assertEquals(listOf("com.dock/Orig"), recoveredPrefs.dockComponents)
        assertEquals(page1, recoveredPrefs.activeHomePageId)
        assertNull(freshWorkspaceRepo.getRestoreJournal())

        // Subsequent launch must see no pending recovery
        val secondRecovery = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
            workspaceRepository = freshWorkspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertEquals(com.example.data.backup.RestoreRecoveryResult.NoPendingRecovery, secondRecovery)
    }

    @Test
    fun obsoleteWidgetIds_notDeletedOnFailure_deletedOnlyAfterSuccessfulCommit() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(listOf("com.orig/Main"), emptyList(), "Home")
        workspaceRepo.addWidget(page1, 801, "com.w/One", "W1", 4, 2)
        workspaceRepo.addWidget(page1, 802, "com.w/Two", "W2", 4, 2)

        val deletedHostWidgetIds = mutableListOf<Int>()
        val validBackup = buildValidBackupJson(
            pageTitle = "Restored",
            appKey = "com.orig/Main",
            themeMode = ThemeMode.LIGHT,
            accentPalette = AccentPalette.ELECTRIC_BLUE
        )

        // 1. Failing DataStore attempt -> 0 widget IDs deleted
        val alwaysFailingPrefs = object : com.example.data.PreferencesBackupStore {
            override suspend fun readCurrentPreferences(): LauncherPreferences =
                prefsRepo.readCurrentPreferences()

            override suspend fun applyRestoredPreferences(
                restored: LauncherPreferences,
                firstPageId: Long
            ) {
                throw IllegalStateException("Forced DataStore failure")
            }
        }
        val failedResult = LauncherBackupManager.restoreFromJson(
            rawJson = validBackup,
            installedComponentKeys = setOf("com.orig/Main"),
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = alwaysFailingPrefs
        )
        if (failedResult is BackupRestoreResult.Success) {
            deletedHostWidgetIds += failedResult.previousWidgetIdsToRelease
        }
        assertTrue(failedResult is BackupRestoreResult.Failure)
        assertTrue(deletedHostWidgetIds.isEmpty())

        // 2. Subsequent healthy restore -> both obsolete bound IDs returned strictly after commit
        val successResult = LauncherBackupManager.restoreFromJson(
            rawJson = validBackup,
            installedComponentKeys = setOf("com.orig/Main"),
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertTrue(successResult is BackupRestoreResult.Success)
        deletedHostWidgetIds += (successResult as BackupRestoreResult.Success).previousWidgetIdsToRelease
        assertEquals(listOf(801, 802), deletedHostWidgetIds)
        assertNull(workspaceRepo.getRestoreJournal())
    }

    @Test
    fun restoreFromJson_whenDataStoreRollbackFails_preservesJournalAndReportsFailureHonestly() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(
            listOf("com.secret.app/SecretActivity"),
            listOf("com.dock/Orig"),
            "SecretHomePage"
        )
        workspaceRepo.createFolder(page1, "SecretWorkFolder", listOf("com.notes/Main"), setOf("com.dock/Orig"))
        workspaceRepo.addWidget(page1, 901, "com.weather/LiveWidget", "Weather", 4, 2)
        prefsRepo.setThemeMode(ThemeMode.DARK)
        prefsRepo.setActiveHomePageId(page1)

        val snapshotBefore = workspaceRepo.getSnapshot()
        val alwaysFailingPrefs = object : com.example.data.PreferencesBackupStore {
            override suspend fun readCurrentPreferences(): LauncherPreferences =
                prefsRepo.readCurrentPreferences()

            override suspend fun applyRestoredPreferences(
                restored: LauncherPreferences,
                firstPageId: Long
            ) {
                throw java.io.IOException("Simulated DataStore write failure")
            }
        }

        val incomingJson = buildValidBackupJson(
            pageTitle = "NewPage",
            appKey = "com.new/Main",
            themeMode = ThemeMode.LIGHT,
            accentPalette = AccentPalette.ELECTRIC_BLUE
        )

        val result = LauncherBackupManager.restoreFromJson(
            rawJson = incomingJson,
            installedComponentKeys = setOf("com.secret.app/SecretActivity", "com.notes/Main", "com.new/Main", "com.dock/Orig"),
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = alwaysFailingPrefs
        )

        assertTrue(result is BackupRestoreResult.Failure)
        val failure = result as BackupRestoreResult.Failure
        assertEquals(BackupErrorType.PERSISTENCE_ERROR, failure.errorType)
        assertFalse(failure.rollbackSucceeded)
        assertTrue(failure.recoveryPending)
        assertEquals(com.example.data.backup.RecoveryFailureReason.DATASTORE_ROLLBACK_FAILED, failure.failureReason)
        // Diagnostics must preserve original & recovery error stages without exposing sensitive user data
        assertTrue(failure.detail.contains("phase2_datastore_commit"))
        assertTrue(failure.detail.contains("datastore_rollback"))
        assertFalse(failure.detail.contains("SecretWorkFolder"))
        assertFalse(failure.detail.contains("com.secret.app"))

        // Room rolled back to the previous workspace (including live bound widget ID 901)...
        val snapshotAfter = workspaceRepo.getSnapshot()
        assertEquals(snapshotBefore, snapshotAfter)
        val boundWidget = snapshotAfter.pages.single().items
            .filterIsInstance<WorkspaceItemModel.WidgetItem>()
            .single()
        assertEquals(901, boundWidget.appWidgetId)
        assertFalse(boundWidget.needsRebind)

        // ...AND Critical: journal MUST remain intact in Room because DataStore rollback failed!
        val preservedJournal = workspaceRepo.getRestoreJournal()
        assertTrue(preservedJournal != null)
    }

    @Test
    fun restoreFromJson_whenBothDataStoreAndRoomRollbacksFail_preservesJournalAndReportsBothFailed() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(
            listOf("com.orig/Main"),
            emptyList(),
            "OriginalPage"
        )
        workspaceRepo.addWidget(page1, 903, "com.clock/Widget", "Clock", 4, 2)
        prefsRepo.setThemeMode(ThemeMode.DARK)
        prefsRepo.setActiveHomePageId(page1)

        val alwaysFailingPrefs = object : com.example.data.PreferencesBackupStore {
            override suspend fun readCurrentPreferences(): LauncherPreferences =
                prefsRepo.readCurrentPreferences()

            override suspend fun applyRestoredPreferences(restored: LauncherPreferences, firstPageId: Long) {
                throw java.io.IOException("Simulated DataStore failure")
            }
        }

        val failingRoomRollbackRepo = object : com.example.data.workspace.WorkspaceRepository by workspaceRepo {
            override suspend fun rollbackRestoreToSnapshot(
                snapshot: com.example.data.workspace.WorkspaceSnapshot,
                clearJournal: Boolean
            ) {
                throw IllegalStateException("Simulated Room rollback failure")
            }
        }

        val result = LauncherBackupManager.restoreFromJson(
            rawJson = buildValidBackupJson("Incoming", "com.new/Main", ThemeMode.LIGHT, AccentPalette.ELECTRIC_BLUE),
            installedComponentKeys = setOf("com.orig/Main", "com.new/Main"),
            isIconPackInstalled = { false },
            workspaceRepository = failingRoomRollbackRepo,
            preferencesRepository = alwaysFailingPrefs
        )

        assertTrue(result is BackupRestoreResult.Failure)
        val failure = result as BackupRestoreResult.Failure
        assertFalse(failure.rollbackSucceeded)
        assertTrue(failure.recoveryPending)
        assertEquals(com.example.data.backup.RecoveryFailureReason.BOTH_STORES_ROLLBACK_FAILED, failure.failureReason)
        assertTrue(failure.detail.contains("datastore_rollback"))
        assertTrue(failure.detail.contains("room_rollback"))
        // Journal MUST remain intact in Room
        assertTrue(workspaceRepo.getRestoreJournal() != null)
    }

    @Test
    fun restoreAndRecover_whenCancelled_rethrowsCancellationAndPreservesJournal() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(listOf("com.orig/Main"), emptyList(), "Home")
        workspaceRepo.addWidget(page1, 904, "com.clock/Widget", "Clock", 4, 2)
        prefsRepo.setThemeMode(ThemeMode.DARK)
        prefsRepo.setActiveHomePageId(page1)

        val cancellingPrefs = object : com.example.data.PreferencesBackupStore {
            override suspend fun readCurrentPreferences(): LauncherPreferences =
                prefsRepo.readCurrentPreferences()

            override suspend fun applyRestoredPreferences(restored: LauncherPreferences, firstPageId: Long) {
                throw kotlinx.coroutines.CancellationException("Simulated coroutine cancellation")
            }
        }

        var restoreCancelled = false
        try {
            LauncherBackupManager.restoreFromJson(
                rawJson = buildValidBackupJson("Incoming", "com.orig/Main", ThemeMode.LIGHT, AccentPalette.SOFT_AMBER),
                installedComponentKeys = setOf("com.orig/Main"),
                isIconPackInstalled = { false },
                workspaceRepository = workspaceRepo,
                preferencesRepository = cancellingPrefs
            )
        } catch (_: kotlinx.coroutines.CancellationException) {
            restoreCancelled = true
        }
        assertTrue(restoreCancelled)
        // Cancellation during Phase 2 MUST leave restore_journal intact for startup recovery
        val journalAfterRestoreCancel = workspaceRepo.getRestoreJournal()
        assertTrue(journalAfterRestoreCancel != null)

        var recoverCancelled = false
        try {
            LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
                workspaceRepository = workspaceRepo,
                preferencesRepository = cancellingPrefs
            )
        } catch (_: kotlinx.coroutines.CancellationException) {
            recoverCancelled = true
        }
        assertTrue(recoverCancelled)
        // Cancellation during recovery MUST preserve restore_journal intact
        assertEquals(journalAfterRestoreCancel, workspaceRepo.getRestoreJournal())
    }

    @Test
    fun restoreFromJson_whenRoomRollbackFails_preservesJournalAndReportsFailureHonestly() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(
            listOf("com.orig/Main"),
            emptyList(),
            "OriginalPage"
        )
        workspaceRepo.addWidget(page1, 902, "com.clock/Widget", "Clock", 4, 2)
        prefsRepo.setThemeMode(ThemeMode.DARK)
        prefsRepo.setActiveHomePageId(page1)

        var applyCount = 0
        val failFirstDataStoreWrite = object : com.example.data.PreferencesBackupStore {
            override suspend fun readCurrentPreferences(): LauncherPreferences =
                prefsRepo.readCurrentPreferences()

            override suspend fun applyRestoredPreferences(restored: LauncherPreferences, firstPageId: Long) {
                applyCount++
                if (applyCount == 1) {
                    throw java.io.IOException("Simulated Phase 2 DataStore failure")
                }
                prefsRepo.applyRestoredPreferences(restored, firstPageId)
            }
        }

        val failingRoomRollbackRepo = object : com.example.data.workspace.WorkspaceRepository by workspaceRepo {
            override suspend fun rollbackRestoreToSnapshot(
                snapshot: com.example.data.workspace.WorkspaceSnapshot,
                clearJournal: Boolean
            ) {
                throw IllegalStateException("Simulated Room rollback failure")
            }
        }

        val result = LauncherBackupManager.restoreFromJson(
            rawJson = buildValidBackupJson("Incoming", "com.new/Main", ThemeMode.LIGHT, AccentPalette.SOFT_AMBER),
            installedComponentKeys = setOf("com.orig/Main", "com.new/Main"),
            isIconPackInstalled = { false },
            workspaceRepository = failingRoomRollbackRepo,
            preferencesRepository = failFirstDataStoreWrite
        )

        assertTrue(result is BackupRestoreResult.Failure)
        val failure = result as BackupRestoreResult.Failure
        assertFalse(failure.rollbackSucceeded)
        assertTrue(failure.recoveryPending)
        assertEquals(com.example.data.backup.RecoveryFailureReason.ROOM_ROLLBACK_FAILED, failure.failureReason)
        assertTrue(failure.detail.contains("phase2_datastore_commit"))
        assertTrue(failure.detail.contains("room_rollback"))
        // Journal MUST remain intact in Room
        assertTrue(workspaceRepo.getRestoreJournal() != null)
    }

    @Test
    fun recoverInterruptedRestore_whenDataStoreRollbackFails_keepsJournalIntactAndAllowsCleanRetry() = runTest {
        val (snapshotBefore, prefsBefore) = seedInterruptedRestoreJournal(
            pageTitle = "BeforeCrash",
            widgetId = 911
        )

        val failingPrefs = object : com.example.data.PreferencesBackupStore {
            override suspend fun readCurrentPreferences(): LauncherPreferences =
                prefsRepo.readCurrentPreferences()

            override suspend fun applyRestoredPreferences(restored: LauncherPreferences, firstPageId: Long) {
                throw java.io.IOException("Simulated DataStore recovery failure")
            }
        }

        val firstAttempt = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
            workspaceRepository = workspaceRepo,
            preferencesRepository = failingPrefs
        )
        assertTrue(firstAttempt is com.example.data.backup.RestoreRecoveryResult.RecoveryFailed)
        val failed = firstAttempt as com.example.data.backup.RestoreRecoveryResult.RecoveryFailed
        assertEquals(com.example.data.backup.RecoveryFailureReason.DATASTORE_ROLLBACK_FAILED, failed.reason)
        assertTrue(failed.journalPreserved)
        // Journal must still exist in Room
        assertTrue(workspaceRepo.getRestoreJournal() != null)

        // Retry with healthy DataStore must succeed cleanly and restore both stores
        val retryAttempt = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertEquals(com.example.data.backup.RestoreRecoveryResult.RolledBackInterruptedRestore, retryAttempt)
        assertEquals(snapshotBefore, workspaceRepo.getSnapshot())
        assertEquals(prefsBefore, prefsRepo.readCurrentPreferences())
        assertNull(workspaceRepo.getRestoreJournal())
    }

    @Test
    fun recoverInterruptedRestore_whenRoomRollbackFails_keepsJournalAndRetryIsIdempotentWithoutDuplicates() = runTest {
        val (snapshotBefore, prefsBefore) = seedInterruptedRestoreJournal(
            pageTitle = "IdempotentHome",
            widgetId = 912
        )

        val failingRoomRollbackRepo = object : com.example.data.workspace.WorkspaceRepository by workspaceRepo {
            override suspend fun rollbackRestoreToSnapshot(
                snapshot: com.example.data.workspace.WorkspaceSnapshot,
                clearJournal: Boolean
            ) {
                throw IllegalStateException("Simulated SQLite rollback failure")
            }
        }

        val firstAttempt = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
            workspaceRepository = failingRoomRollbackRepo,
            preferencesRepository = prefsRepo
        )
        assertTrue(firstAttempt is com.example.data.backup.RestoreRecoveryResult.RecoveryFailed)
        val failed = firstAttempt as com.example.data.backup.RestoreRecoveryResult.RecoveryFailed
        assertEquals(com.example.data.backup.RecoveryFailureReason.ROOM_ROLLBACK_FAILED, failed.reason)
        assertTrue(failed.journalPreserved)
        assertTrue(workspaceRepo.getRestoreJournal() != null)

        // Retry #2 (healthy Room): DataStore was already restored in attempt #1; retrying must be idempotent
        val secondAttempt = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertEquals(com.example.data.backup.RestoreRecoveryResult.RolledBackInterruptedRestore, secondAttempt)

        val restoredSnap = workspaceRepo.getSnapshot()
        assertEquals(snapshotBefore, restoredSnap)
        assertEquals(1, restoredSnap.pages.size)
        assertEquals(snapshotBefore.pages.single().items.size, restoredSnap.pages.single().items.size)
        assertEquals(prefsBefore, prefsRepo.readCurrentPreferences())
        assertNull(workspaceRepo.getRestoreJournal())

        // Retry #3: idempotent NoPendingRecovery
        val thirdAttempt = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertEquals(com.example.data.backup.RestoreRecoveryResult.NoPendingRecovery, thirdAttempt)
    }

    @Test
    fun rollbackRestoreToSnapshot_defaultClearJournalFalse_preservesJournalUntilExplicitlyCleared() = runTest {
        val (snapshotBefore, _) = seedInterruptedRestoreJournal(
            pageTitle = "KeepJournalPage",
            widgetId = 913
        )
        assertTrue(workspaceRepo.getRestoreJournal() != null)

        // Default clearJournal = false must keep restore_journal intact
        workspaceRepo.rollbackRestoreToSnapshot(snapshotBefore)
        assertEquals(snapshotBefore, workspaceRepo.getSnapshot())
        assertTrue(workspaceRepo.getRestoreJournal() != null)

        // Explicit clearJournal = true clears it atomically inside Room transaction
        workspaceRepo.rollbackRestoreToSnapshot(snapshotBefore, clearJournal = true)
        assertEquals(snapshotBefore, workspaceRepo.getSnapshot())
        assertNull(workspaceRepo.getRestoreJournal())
    }

    @Test
    fun restoreFromJson_whenPhase3JournalClearFailsAndRollbackFails_doesNotReleaseOldWidgetIds() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(listOf("com.orig/Main"), emptyList(), "Home")
        workspaceRepo.addWidget(page1, 955, "com.w/Widget", "W", 4, 2)
        prefsRepo.setActiveHomePageId(page1)

        val failingClearAndRollbackRepo = object : com.example.data.workspace.WorkspaceRepository by workspaceRepo {
            override suspend fun clearRestoreJournal() {
                throw IllegalStateException("Simulated Phase 3 journal clear failure")
            }

            override suspend fun rollbackRestoreToSnapshot(
                snapshot: com.example.data.workspace.WorkspaceSnapshot,
                clearJournal: Boolean
            ) {
                throw IllegalStateException("Simulated rollback failure after Phase 3 error")
            }
        }

        val releasedWidgets = mutableListOf<Int>()
        val result = LauncherBackupManager.restoreFromJson(
            rawJson = buildValidBackupJson("Restored", "com.orig/Main", ThemeMode.LIGHT, AccentPalette.ELECTRIC_BLUE),
            installedComponentKeys = setOf("com.orig/Main"),
            isIconPackInstalled = { false },
            workspaceRepository = failingClearAndRollbackRepo,
            preferencesRepository = prefsRepo
        )
        if (result is BackupRestoreResult.Success) {
            releasedWidgets += result.previousWidgetIdsToRelease
        }

        assertTrue(result is BackupRestoreResult.Failure)
        val failure = result as BackupRestoreResult.Failure
        assertFalse(failure.rollbackSucceeded)
        assertTrue(failure.recoveryPending)
        assertTrue(releasedWidgets.isEmpty())
        assertTrue(workspaceRepo.getRestoreJournal() != null)
    }

    @Test
    fun recoverInterruptedRestore_whenWorkspaceOrPreferencesJsonMalformed_preservesJournal() = runTest {
        val validPrefsJson = buildJournalPreferencesJson(LauncherPreferences(hasInitializedDefaults = true))
        val validWorkspaceJson = LauncherBackupManager.encodeExactSnapshot(
            com.example.data.workspace.WorkspaceSnapshot(isLoaded = true, pages = emptyList())
        )

        // 1. Malformed workspace JSON
        val badWorkspaceJournal = com.example.data.workspace.RestoreJournalEntity(
            phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
            previousWorkspaceJson = "{ truncated json",
            previousPreferencesJson = validPrefsJson,
            targetPreferencesJson = "{}",
            previousWidgetIdsCsv = "",
            createdAtEpochMs = 1234L
        )
        db.workspaceDao().upsertRestoreJournal(badWorkspaceJournal)

        val res1 = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(workspaceRepo, prefsRepo)
        assertTrue(res1 is com.example.data.backup.RestoreRecoveryResult.RecoveryFailed)
        val fail1 = res1 as com.example.data.backup.RestoreRecoveryResult.RecoveryFailed
        assertEquals(com.example.data.backup.RecoveryFailureReason.CORRUPTED_JOURNAL, fail1.reason)
        assertTrue(fail1.journalPreserved)
        assertEquals(badWorkspaceJournal, workspaceRepo.getRestoreJournal())

        // 2. Malformed preferences JSON
        val badPrefsJournal = badWorkspaceJournal.copy(
            previousWorkspaceJson = validWorkspaceJson,
            previousPreferencesJson = "not-json-at-all"
        )
        db.workspaceDao().upsertRestoreJournal(badPrefsJournal)

        val res2 = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(workspaceRepo, prefsRepo)
        assertTrue(res2 is com.example.data.backup.RestoreRecoveryResult.RecoveryFailed)
        val fail2 = res2 as com.example.data.backup.RestoreRecoveryResult.RecoveryFailed
        assertEquals(com.example.data.backup.RecoveryFailureReason.CORRUPTED_JOURNAL, fail2.reason)
        assertTrue(fail2.journalPreserved)
        assertEquals(badPrefsJournal, workspaceRepo.getRestoreJournal())
    }

    @Test
    fun recoverInterruptedRestore_whenJournalHasMissingFieldsInvalidIdsOrInconsistentData_preservesJournal() = runTest {
        val validPrefsJson = buildJournalPreferencesJson(
            LauncherPreferences(hasInitializedDefaults = true, activeHomePageId = 1L)
        )
        val validWorkspaceJson = """
            {
              "journalSchemaVersion": 1,
              "pages": [
                {
                  "id": 1,
                  "title": "Home",
                  "sortOrder": 0,
                  "items": [
                    { "id": 10, "type": "APP", "sortOrder": 0, "componentKey": "com.a/Main" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val corruptedCases = listOf(
            // Missing pages array
            com.example.data.workspace.RestoreJournalEntity(
                phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = """{"journalSchemaVersion":1}""",
                previousPreferencesJson = validPrefsJson,
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = "",
                createdAtEpochMs = 1L
            ),
            // Unknown item type
            com.example.data.workspace.RestoreJournalEntity(
                phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = """
                    {"journalSchemaVersion":1,"pages":[{"id":1,"title":"Home","sortOrder":0,"items":[{"id":10,"type":"UNKNOWN","sortOrder":0}]}]}
                """.trimIndent(),
                previousPreferencesJson = validPrefsJson,
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = "",
                createdAtEpochMs = 2L
            ),
            // Duplicate item IDs
            com.example.data.workspace.RestoreJournalEntity(
                phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = """
                    {"journalSchemaVersion":1,"pages":[{"id":1,"title":"Home","sortOrder":0,"items":[
                      {"id":10,"type":"APP","sortOrder":0,"componentKey":"com.a/A"},
                      {"id":10,"type":"APP","sortOrder":1,"componentKey":"com.b/B"}
                    ]}]}
                """.trimIndent(),
                previousPreferencesJson = validPrefsJson,
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = "",
                createdAtEpochMs = 3L
            ),
            // Inconsistent bound widget (needsRebind = false with INVALID_APPWIDGET_ID)
            com.example.data.workspace.RestoreJournalEntity(
                phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = """
                    {"journalSchemaVersion":1,"pages":[{"id":1,"title":"Home","sortOrder":0,"items":[
                      {"id":10,"type":"WIDGET","sortOrder":0,"appWidgetId":0,"providerComponent":"com.w/W","label":"W","colSpan":4,"rowSpan":2,"needsRebind":false}
                    ]}]}
                """.trimIndent(),
                previousPreferencesJson = validPrefsJson,
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = "",
                createdAtEpochMs = 4L
            ),
            // Inconsistent activeHomePageId referencing non-existent page
            com.example.data.workspace.RestoreJournalEntity(
                phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = validWorkspaceJson,
                previousPreferencesJson = buildJournalPreferencesJson(
                    LauncherPreferences(hasInitializedDefaults = true, activeHomePageId = 999L)
                ),
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = "",
                createdAtEpochMs = 5L
            ),
            // Missing required preferences field (hasInitializedDefaults)
            com.example.data.workspace.RestoreJournalEntity(
                phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = validWorkspaceJson,
                previousPreferencesJson = org.json.JSONObject(validPrefsJson)
                    .apply { remove("hasInitializedDefaults") }
                    .toString(),
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = "",
                createdAtEpochMs = 6L
            ),
            // Invalid previousWidgetIdsCsv token
            com.example.data.workspace.RestoreJournalEntity(
                phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = validWorkspaceJson,
                previousPreferencesJson = validPrefsJson,
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = "101,corrupt_id",
                createdAtEpochMs = 7L
            )
        )

        corruptedCases.forEach { journal ->
            db.workspaceDao().upsertRestoreJournal(journal)
            val result = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(workspaceRepo, prefsRepo)
            assertTrue("Expected RecoveryFailed for case ${journal.createdAtEpochMs}", result is com.example.data.backup.RestoreRecoveryResult.RecoveryFailed)
            val failed = result as com.example.data.backup.RestoreRecoveryResult.RecoveryFailed
            assertEquals(com.example.data.backup.RecoveryFailureReason.CORRUPTED_JOURNAL, failed.reason)
            assertTrue(failed.journalPreserved)
            assertEquals(
                "Journal must not be deleted for case ${journal.createdAtEpochMs}",
                journal,
                workspaceRepo.getRestoreJournal()
            )
        }
    }

    @Test
    fun recoverInterruptedRestore_whenJournalHasUnsupportedVersionOrPhase_preservesJournal() = runTest {
        val validPrefsJson = buildJournalPreferencesJson(LauncherPreferences(hasInitializedDefaults = true))
        val validWorkspaceJson = LauncherBackupManager.encodeExactSnapshot(
            com.example.data.workspace.WorkspaceSnapshot(isLoaded = true, pages = emptyList())
        )

        val unsupportedVersionJournal = com.example.data.workspace.RestoreJournalEntity(
            phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
            previousWorkspaceJson = """{"journalSchemaVersion":99,"pages":[]}""",
            previousPreferencesJson = validPrefsJson,
            targetPreferencesJson = "{}",
            previousWidgetIdsCsv = "",
            createdAtEpochMs = 2001L
        )
        db.workspaceDao().upsertRestoreJournal(unsupportedVersionJournal)

        val resVersion = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(workspaceRepo, prefsRepo)
        assertTrue(resVersion is com.example.data.backup.RestoreRecoveryResult.RecoveryFailed)
        assertEquals(
            com.example.data.backup.RecoveryFailureReason.UNSUPPORTED_JOURNAL_VERSION,
            (resVersion as com.example.data.backup.RestoreRecoveryResult.RecoveryFailed).reason
        )
        assertEquals(unsupportedVersionJournal, workspaceRepo.getRestoreJournal())

        val unsupportedPhaseJournal = com.example.data.workspace.RestoreJournalEntity(
            phase = "FUTURE_PHASE_V2",
            previousWorkspaceJson = validWorkspaceJson,
            previousPreferencesJson = validPrefsJson,
            targetPreferencesJson = "{}",
            previousWidgetIdsCsv = "",
            createdAtEpochMs = 2002L
        )
        db.workspaceDao().upsertRestoreJournal(unsupportedPhaseJournal)

        val resPhase = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(workspaceRepo, prefsRepo)
        assertTrue(resPhase is com.example.data.backup.RestoreRecoveryResult.RecoveryFailed)
        assertEquals(
            com.example.data.backup.RecoveryFailureReason.UNSUPPORTED_JOURNAL_VERSION,
            (resPhase as com.example.data.backup.RestoreRecoveryResult.RecoveryFailed).reason
        )
        assertEquals(unsupportedPhaseJournal, workspaceRepo.getRestoreJournal())
    }

    @Test
    fun recoverInterruptedRestore_withLegacyV151JournalWithoutSchemaVersion_migratesNonDestructivelyAndRecovers() = runTest {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(listOf("com.orig/Main"), emptyList(), "LegacyHome")
        workspaceRepo.addWidget(page1, 933, "com.clock/Widget", "Clock", 4, 2)
        prefsRepo.setThemeMode(ThemeMode.DARK)
        prefsRepo.setActiveHomePageId(page1)

        val snapshotBefore = workspaceRepo.getSnapshot()
        val prefsBefore = prefsRepo.readCurrentPreferences()

        // Strip journalSchemaVersion to simulate an authentic v1.5.1 journal row
        val legacyWorkspaceJson = org.json.JSONObject(LauncherBackupManager.encodeExactSnapshot(snapshotBefore))
            .apply { remove("journalSchemaVersion") }
            .toString()
        val legacyPrefsJson = org.json.JSONObject(buildJournalPreferencesJson(prefsBefore))
            .apply { remove("journalSchemaVersion") }
            .toString()

        workspaceRepo.applyRestoreWithJournal(
            pages = listOf(
                com.example.data.workspace.RestorePageSpec(
                    title = "InterruptedPage",
                    items = emptyList()
                )
            )
        ) { _, prevIds ->
            com.example.data.workspace.RestoreJournalEntity(
                phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = legacyWorkspaceJson,
                previousPreferencesJson = legacyPrefsJson,
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = prevIds.joinToString(","),
                createdAtEpochMs = 3000L
            )
        }
        prefsRepo.setThemeMode(ThemeMode.LIGHT)

        val recovery = LauncherBackupManager.recoverInterruptedRestoreIfNeeded(workspaceRepo, prefsRepo)
        assertEquals(com.example.data.backup.RestoreRecoveryResult.RolledBackInterruptedRestore, recovery)
        assertEquals(snapshotBefore, workspaceRepo.getSnapshot())
        assertEquals(prefsBefore, prefsRepo.readCurrentPreferences())
        assertNull(workspaceRepo.getRestoreJournal())
    }

    @Test
    fun restoreFromJson_whenCorruptedJournalExists_abortsWithoutOverwritingCorruptedJournal() = runTest {
        val corruptedJournal = com.example.data.workspace.RestoreJournalEntity(
            phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
            previousWorkspaceJson = "{corrupted_snapshot_payload",
            previousPreferencesJson = "{corrupted_prefs_payload",
            targetPreferencesJson = "{}",
            previousWidgetIdsCsv = "",
            createdAtEpochMs = 4000L
        )
        db.workspaceDao().upsertRestoreJournal(corruptedJournal)

        val result = LauncherBackupManager.restoreFromJson(
            rawJson = buildValidBackupJson("ShouldNotApply", "com.new/Main", ThemeMode.LIGHT, AccentPalette.ELECTRIC_BLUE),
            installedComponentKeys = setOf("com.new/Main"),
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )

        assertTrue(result is BackupRestoreResult.Failure)
        val failure = result as BackupRestoreResult.Failure
        assertEquals(BackupErrorType.PERSISTENCE_ERROR, failure.errorType)
        assertFalse(failure.rollbackSucceeded)
        assertTrue(failure.recoveryPending)
        assertEquals(com.example.data.backup.RecoveryFailureReason.CORRUPTED_JOURNAL, failure.failureReason)
        // Corrupted journal must remain untouched (never overwritten by a new restore)
        assertEquals(corruptedJournal, workspaceRepo.getRestoreJournal())
    }

    private suspend fun seedInterruptedRestoreJournal(
        pageTitle: String,
        widgetId: Int
    ): Pair<com.example.data.workspace.WorkspaceSnapshot, LauncherPreferences> {
        val page1 = workspaceRepo.migrateLegacyHomeIfNeeded(
            listOf("com.orig/Main"),
            listOf("com.dock/Orig"),
            pageTitle
        )
        workspaceRepo.createFolder(page1, "Tools", listOf("com.calc/Main"), setOf("com.dock/Orig"))
        workspaceRepo.addWidget(page1, widgetId, "com.clock/LiveClock", "Live Clock", 4, 2)
        prefsRepo.setThemeMode(ThemeMode.DARK)
        prefsRepo.setAccentPalette(AccentPalette.NOTHING_RED)
        prefsRepo.saveDockComponents(listOf("com.dock/Orig"))
        prefsRepo.setActiveHomePageId(page1)

        val snapshotBefore = workspaceRepo.getSnapshot()
        val prefsBefore = prefsRepo.readCurrentPreferences()

        val prevWorkspaceJson = LauncherBackupManager.encodeExactSnapshot(snapshotBefore)
        val prevPrefsJson = buildJournalPreferencesJson(prefsBefore)

        workspaceRepo.applyRestoreWithJournal(
            pages = listOf(
                com.example.data.workspace.RestorePageSpec(
                    title = "UnfinishedRestorePage",
                    items = listOf(com.example.data.workspace.RestoreItemSpec.App("com.new/Main"))
                )
            )
        ) { _, prevWidgetIds ->
            com.example.data.workspace.RestoreJournalEntity(
                phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                previousWorkspaceJson = prevWorkspaceJson,
                previousPreferencesJson = prevPrefsJson,
                targetPreferencesJson = "{}",
                previousWidgetIdsCsv = prevWidgetIds.joinToString(","),
                createdAtEpochMs = 1500L
            )
        }
        prefsRepo.setThemeMode(ThemeMode.LIGHT)
        return snapshotBefore to prefsBefore
    }

    private fun buildJournalPreferencesJson(prefs: LauncherPreferences): String {
        val exported = LauncherBackupManager.exportToJson(
            preferences = prefs,
            workspace = com.example.data.workspace.WorkspaceSnapshot(isLoaded = true, pages = emptyList())
        )
        return org.json.JSONObject(exported)
            .getJSONObject("preferences")
            .apply {
                put("journalSchemaVersion", com.example.data.backup.JOURNAL_SCHEMA_VERSION)
                put("homePinnedComponents", org.json.JSONArray(prefs.homePinnedComponents))
                put("hasInitializedDefaults", prefs.hasInitializedDefaults)
                put("activeHomePageId", prefs.activeHomePageId)
            }
            .toString()
    }

    private fun buildValidBackupJson(
        pageTitle: String,
        appKey: String,
        themeMode: ThemeMode,
        accentPalette: AccentPalette
    ): String {
        return """
            {
              "schemaVersion": 1,
              "appVersion": "1.5.2",
              "exportedAtEpochMs": 1700000000000,
              "preferences": {
                "themeMode": "${themeMode.name}",
                "accentPalette": "${accentPalette.name}",
                "useDynamicColor": false,
                "homeColumns": 4,
                "drawerColumns": 4,
                "drawerLayout": "GRID",
                "iconSize": "MEDIUM",
                "showIconLabels": true,
                "showClock": true,
                "showDate": true,
                "use24HourClock": true,
                "showSystemWallpaper": false,
                "monochromeIcons": false,
                "animationLevel": "STANDARD",
                "autoFocusSearch": false,
                "swipeDownAction": "QUICK_SEARCH",
                "selectedIconPackPackage": null,
                "notificationDotsEnabled": false,
                "dockComponents": [],
                "hiddenPackages": []
              },
              "pages": [
                {
                  "id": 1,
                  "title": "$pageTitle",
                  "sortOrder": 0,
                  "items": [
                    { "id": 10, "type": "APP", "sortOrder": 0, "componentKey": "$appKey" }
                  ]
                }
              ]
            }
        """.trimIndent()
    }
}
