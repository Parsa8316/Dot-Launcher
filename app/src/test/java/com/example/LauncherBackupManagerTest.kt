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
}
