package com.example

import android.appwidget.AppWidgetManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.workspace.RoomWorkspaceRepository
import com.example.data.workspace.WorkspaceDatabase
import com.example.data.workspace.WorkspaceItemModel
import com.example.data.workspace.WorkspaceResult
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkspaceDatabaseAndMigrationTest {

    private lateinit var context: Context
    private lateinit var db: WorkspaceDatabase
    private lateinit var repo: RoomWorkspaceRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = WorkspaceDatabase.createInMemory(context)
        repo = RoomWorkspaceRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun legacyHomeMigration_isIdempotent_andExcludesDockDuplicates() = runTest {
        val dock = listOf("com.phone/Dialer", "com.cam/Camera")
        val legacyHome = listOf(
            "com.clock/Main",
            "com.phone/Dialer", // duplicate of Dock -> must be skipped
            "com.notes/Main",
            "com.clock/Main"    // duplicate in legacy list -> must be deduped
        )

        val pageId = repo.migrateLegacyHomeIfNeeded(legacyHome, dock, "Home")
        val firstSnapshot = repo.getSnapshot()
        assertEquals(1, firstSnapshot.pages.size)
        assertEquals(pageId, firstSnapshot.pages[0].id)
        val apps = firstSnapshot.pages[0].items.filterIsInstance<WorkspaceItemModel.AppItem>()
        assertEquals(listOf("com.clock/Main", "com.notes/Main"), apps.map { it.componentKey })

        // Calling migration again with different data must be a strict no-op (never overwrites)
        repo.migrateLegacyHomeIfNeeded(listOf("com.other/Main"), emptyList(), "Overwritten")
        val secondSnapshot = repo.getSnapshot()
        assertEquals(1, secondSnapshot.pages.size)
        assertEquals("Home", secondSnapshot.pages[0].title)
        assertEquals(2, secondSnapshot.pages[0].items.size)
    }

    @Test
    fun pages_createRenameReorderDelete_andCannotDeleteLastPage() = runTest {
        val page1 = repo.migrateLegacyHomeIfNeeded(listOf("com.a/Main"), emptyList(), "Home")
        // Cannot delete last remaining page
        assertEquals(WorkspaceResult.CannotDeleteLastPage, repo.deletePage(page1))

        val page2 = repo.createPage("Work")!!
        val page3 = repo.createPage("Media")!!
        assertEquals(listOf("Home", "Work", "Media"), repo.getSnapshot().pages.map { it.title })

        repo.renamePage(page2, "Focus")
        assertEquals("Focus", repo.getSnapshot().pages.first { it.id == page2 }.title)

        repo.reorderPages(listOf(page3, page1, page2))
        assertEquals(listOf(page3, page1, page2), repo.getSnapshot().pages.map { it.id })

        // Move app from page1 to page2
        val appItemId = repo.getSnapshot().pages.first { it.id == page1 }.items.first().id
        assertEquals(WorkspaceResult.Success, repo.moveItemToPage(appItemId, page2))
        assertTrue(repo.getSnapshot().pages.first { it.id == page1 }.items.isEmpty())
        assertEquals(1, repo.getSnapshot().pages.first { it.id == page2 }.items.size)

        // Delete page2 cleanly
        assertEquals(WorkspaceResult.Success, repo.deletePage(page2))
        assertEquals(listOf(page3, page1), repo.getSnapshot().pages.map { it.id })
    }

    @Test
    fun folders_createRenameAddRemoveReorderMoveToPageDelete_andDuplicatePrevention() = runTest {
        val dock = setOf("com.dock/App")
        val page1 = repo.migrateLegacyHomeIfNeeded(
            listOf("com.a/Main", "com.b/Main", "com.c/Main"),
            dock.toList(),
            "Home"
        )

        // Duplicate prevention across page & dock
        assertEquals(WorkspaceResult.AlreadyPlaced, repo.addAppToPage(page1, "com.a/Main", dock))
        assertEquals(WorkspaceResult.AlreadyPlaced, repo.addAppToPage(page1, "com.dock/App", dock))

        // Merge com.a and com.b into a folder
        val pageItems = repo.getSnapshot().pages.first().items
        val folderId = repo.mergeAppsIntoFolder(
            pageId = page1,
            draggedItemId = pageItems[1].id,
            targetItemId = pageItems[0].id,
            defaultFolderName = "Tools"
        )!!

        var folder = repo.getSnapshot().findFolder(folderId)!!
        assertEquals("Tools", folder.name)
        assertEquals(listOf("com.a/Main", "com.b/Main"), folder.appComponentKeys)

        // Rename folder
        repo.renameFolder(folderId, "Daily")
        assertEquals("Daily", repo.getSnapshot().findFolder(folderId)!!.name)

        // Add com.c/Main into folder -> removes standalone Home placement automatically (no duplicates!)
        assertEquals(WorkspaceResult.Success, repo.addAppToFolder(folderId, "com.c/Main", dock))
        folder = repo.getSnapshot().findFolder(folderId)!!
        assertEquals(listOf("com.a/Main", "com.b/Main", "com.c/Main"), folder.appComponentKeys)
        assertTrue(
            repo.getSnapshot().pages.first().items
                .filterIsInstance<WorkspaceItemModel.AppItem>()
                .none { it.componentKey == "com.c/Main" }
        )

        // Reorder apps inside folder
        repo.reorderFolderApps(folderId, 2, 0)
        assertEquals(
            listOf("com.c/Main", "com.a/Main", "com.b/Main"),
            repo.getSnapshot().findFolder(folderId)!!.appComponentKeys
        )

        // Move one app from folder back to Home page
        assertEquals(WorkspaceResult.Success, repo.moveAppFromFolderToPage(folderId, "com.c/Main", page1))
        assertEquals(
            listOf("com.a/Main", "com.b/Main"),
            repo.getSnapshot().findFolder(folderId)!!.appComponentKeys
        )
        assertTrue(
            repo.getSnapshot().pages.first().items
                .filterIsInstance<WorkspaceItemModel.AppItem>()
                .any { it.componentKey == "com.c/Main" }
        )

        // Remove app from folder
        repo.removeAppFromFolder(folderId, "com.b/Main")
        assertEquals(listOf("com.a/Main"), repo.getSnapshot().findFolder(folderId)!!.appComponentKeys)

        // Delete folder releasing remaining apps back to page
        repo.deleteFolder(folderId, releaseAppsToPage = true)
        assertEquals(null, repo.getSnapshot().findFolder(folderId))
        val remainingApps = repo.getSnapshot().pages.first().items
            .filterIsInstance<WorkspaceItemModel.AppItem>()
            .map { it.componentKey }
        assertTrue("com.a/Main" in remainingApps)
        assertTrue("com.c/Main" in remainingApps)

        // Verify persistence via fresh repository over same database
        val freshRepo = RoomWorkspaceRepository(db)
        assertEquals(remainingApps, freshRepo.getSnapshot().pages.first().items
            .filterIsInstance<WorkspaceItemModel.AppItem>()
            .map { it.componentKey })
    }

    @Test
    fun handlePackageRemoved_cleansAppsFoldersAndMarksWidgetsNeedingRebind() = runTest {
        val page1 = repo.migrateLegacyHomeIfNeeded(listOf("com.gone/Main", "com.keep/Main"), emptyList(), "Home")
        val folderId = repo.createFolder(page1, "Mix", listOf("com.gone/Other", "com.keep/Other"), emptySet())!!
        val widgetId = repo.addWidget(page1, 55, "com.gone/WidgetProvider", "Gone Widget", 4, 2)!!

        val orphanedIds = repo.handlePackageRemoved("com.gone")
        assertEquals(listOf(55), orphanedIds)

        val snap = repo.getSnapshot()
        assertFalse("com.gone/Main" in snap.allPlacedComponentKeys())
        assertTrue("com.keep/Main" in snap.allPlacedComponentKeys())
        assertEquals(listOf("com.keep/Other"), snap.findFolder(folderId)!!.appComponentKeys)

        val widget = snap.pages.first().items
            .filterIsInstance<WorkspaceItemModel.WidgetItem>()
            .first { it.id == widgetId }
        assertTrue(widget.needsRebind)
        assertEquals(AppWidgetManager.INVALID_APPWIDGET_ID, widget.appWidgetId)
    }

    @Test
    fun deleteFolder_releasingAppsWhenAllFitAtExactLimit_restoresEveryAppOnceInOrder() = runTest {
        // 30 standalone apps + 1 folder containing 2 apps = 31 items.
        // Deleting the folder frees 1 slot and releases 2 apps -> exact MAX_ITEMS_PER_PAGE (32).
        val standaloneBefore = (1..2).map { "com.before$it/Main" }
        val standaloneAfter = (3..30).map { "com.after$it/Main" }
        val page1 = repo.migrateLegacyHomeIfNeeded(standaloneBefore, emptyList(), "Home")
        val folderId = repo.createFolder(
            pageId = page1,
            name = "FullFit",
            componentKeys = listOf("com.folder.first/Main", "com.folder.second/Main"),
            dockComponents = emptySet()
        )!!
        standaloneAfter.forEach { key ->
            assertEquals(WorkspaceResult.Success, repo.addAppToPage(page1, key, emptySet()))
        }
        assertEquals(31, repo.getSnapshot().pages.first().items.size)

        val result = repo.deleteFolder(folderId, releaseAppsToPage = true, dockComponents = emptySet())
        assertEquals(WorkspaceResult.Success, result)

        val snap = repo.getSnapshot()
        assertEquals(null, snap.findFolder(folderId))
        val items = snap.pages.first().items
        assertEquals(com.example.data.workspace.WorkspaceRepository.MAX_ITEMS_PER_PAGE, items.size)

        val keys = items.map { (it as WorkspaceItemModel.AppItem).componentKey }
        val expectedOrder = standaloneBefore +
            listOf("com.folder.first/Main", "com.folder.second/Main") +
            standaloneAfter
        assertEquals(expectedOrder, keys)
        assertEquals(keys.size, keys.toSet().size)
        assertEquals((0 until 32).toList(), items.map { it.sortOrder })
    }

    @Test
    fun deleteFolder_releasingAppsWhenDestinationPageLacksCapacity_abortsWithZeroMutation() = runTest {
        // 31 standalone apps + 1 folder containing 2 apps = 32 items (full page).
        // Deleting folder frees 1 slot, which cannot fit 2 apps -> must abort cleanly!
        val standaloneApps = (1..31).map { "com.app$it/Main" }
        val page1 = repo.migrateLegacyHomeIfNeeded(standaloneApps.take(5), emptyList(), "Home")
        val folderId = repo.createFolder(
            pageId = page1,
            name = "KeepMe",
            componentKeys = listOf("com.f.alpha/Main", "com.f.beta/Main"),
            dockComponents = emptySet()
        )!!
        standaloneApps.drop(5).forEach { key ->
            assertEquals(WorkspaceResult.Success, repo.addAppToPage(page1, key, emptySet()))
        }

        val snapshotBefore = repo.getSnapshot()
        assertEquals(32, snapshotBefore.pages.first().items.size)

        val result = repo.deleteFolder(folderId, releaseAppsToPage = true, dockComponents = emptySet())
        assertEquals(WorkspaceResult.LimitReached, result)

        // Entire workspace snapshot (pages, item IDs, sortOrders, folder name, folder apps) must be identical
        val snapshotAfter = repo.getSnapshot()
        assertEquals(snapshotBefore, snapshotAfter)

        val survivingFolder = snapshotAfter.findFolder(folderId)
        assertNotNull(survivingFolder)
        assertEquals("KeepMe", survivingFolder!!.name)
        assertEquals(listOf("com.f.alpha/Main", "com.f.beta/Main"), survivingFolder.appComponentKeys)
        assertTrue("com.f.alpha/Main" in snapshotAfter.allPlacedComponentKeys())
        assertTrue("com.f.beta/Main" in snapshotAfter.allPlacedComponentKeys())
    }

    @Test
    fun deleteFolder_releasingAppsRespectsDuplicatePreventionAcrossPagesFoldersAndDock() = runTest {
        // 31 standalone apps + 1 folder with 2 apps where 1 app is now in Dock -> only 1 net app to release -> fits in 32!
        val standaloneApps = (1..31).map { "com.app$it/Main" }
        val page1 = repo.migrateLegacyHomeIfNeeded(standaloneApps, emptyList(), "Home")
        // Temporarily make room? No, 31 standalone + 1 folder = 32 items total on page1.
        val folderId = repo.createFolder(
            pageId = page1,
            name = "WithDockDup",
            componentKeys = listOf("com.docked/Main", "com.unique/Main"),
            dockComponents = emptySet()
        )!!
        assertEquals(32, repo.getSnapshot().pages.first().items.size)

        // Now com.docked/Main is in Dock -> only com.unique/Main needs to be released (1 slot freed, 1 needed)
        val result = repo.deleteFolder(
            folderId = folderId,
            releaseAppsToPage = true,
            dockComponents = setOf("com.docked/Main")
        )
        assertEquals(WorkspaceResult.Success, result)

        val pageItems = repo.getSnapshot().pages.first().items
            .filterIsInstance<WorkspaceItemModel.AppItem>()
            .map { it.componentKey }
        assertEquals(32, pageItems.size)
        assertTrue("com.unique/Main" in pageItems)
        assertFalse("com.docked/Main" in pageItems)
        assertEquals(pageItems.size, pageItems.toSet().size)
    }

    @Test
    fun deleteFolder_destructiveMode_removesFolderWithoutReleasingAppsEvenWhenPageFull() = runTest {
        val standaloneApps = (1..31).map { "com.app$it/Main" }
        val page1 = repo.migrateLegacyHomeIfNeeded(standaloneApps, emptyList(), "Home")
        val folderId = repo.createFolder(
            pageId = page1,
            name = "Discard",
            componentKeys = listOf("com.drop1/Main", "com.drop2/Main"),
            dockComponents = emptySet()
        )!!
        assertEquals(32, repo.getSnapshot().pages.first().items.size)

        val result = repo.deleteFolder(folderId, releaseAppsToPage = false)
        assertEquals(WorkspaceResult.Success, result)

        val snap = repo.getSnapshot()
        assertEquals(null, snap.findFolder(folderId))
        assertEquals(31, snap.pages.first().items.size)
        assertFalse("com.drop1/Main" in snap.allPlacedComponentKeys())
        assertFalse("com.drop2/Main" in snap.allPlacedComponentKeys())
    }

    @Test
    fun roomMigration_v1ToV3_preservesExistingPagesItemsFoldersAndWidgets() = runTest {
        val dbName = "migration_test_workspace_v1_v3.db"
        context.deleteDatabase(dbName)

        // 1. Create a real SQLite database matching schema v1 (before widgetLabel, needsRebind & restore_journal)
        val v1Helper = object : SQLiteOpenHelper(context, dbName, null, 1) {
            override fun onCreate(sqlite: SQLiteDatabase) {
                sqlite.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `home_pages` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_home_pages_sortOrder` ON `home_pages` (`sortOrder`)")
                sqlite.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `workspace_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `pageId` INTEGER NOT NULL,
                        `type` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL,
                        `componentKey` TEXT,
                        `folderName` TEXT,
                        `appWidgetId` INTEGER,
                        `widgetProvider` TEXT,
                        `colSpan` INTEGER NOT NULL,
                        `rowSpan` INTEGER NOT NULL,
                        FOREIGN KEY(`pageId`) REFERENCES `home_pages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_workspace_items_pageId_sortOrder` ON `workspace_items` (`pageId`, `sortOrder`)")
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_workspace_items_componentKey` ON `workspace_items` (`componentKey`)")
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_workspace_items_appWidgetId` ON `workspace_items` (`appWidgetId`)")
                sqlite.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `folder_apps` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `folderId` INTEGER NOT NULL,
                        `componentKey` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL,
                        FOREIGN KEY(`folderId`) REFERENCES `workspace_items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_apps_folderId_sortOrder` ON `folder_apps` (`folderId`, `sortOrder`)")
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_apps_componentKey` ON `folder_apps` (`componentKey`)")

                sqlite.execSQL("INSERT INTO home_pages (id, title, sortOrder) VALUES (1, 'Primary', 0)")
                sqlite.execSQL(
                    "INSERT INTO workspace_items (id, pageId, type, sortOrder, componentKey, colSpan, rowSpan) VALUES (10, 1, 'APP', 0, 'com.clock/Main', 1, 1)"
                )
                sqlite.execSQL(
                    "INSERT INTO workspace_items (id, pageId, type, sortOrder, folderName, colSpan, rowSpan) VALUES (11, 1, 'FOLDER', 1, 'Social', 1, 1)"
                )
                sqlite.execSQL(
                    "INSERT INTO folder_apps (id, folderId, componentKey, sortOrder) VALUES (100, 11, 'com.chat/Main', 0)"
                )
                sqlite.execSQL(
                    "INSERT INTO workspace_items (id, pageId, type, sortOrder, appWidgetId, widgetProvider, colSpan, rowSpan) VALUES (12, 1, 'WIDGET', 2, 77, 'com.weather/Widget', 4, 2)"
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v1Helper.writableDatabase.close()
        v1Helper.close()

        // 2. Open with Room v3 + explicit MIGRATION_1_2 & MIGRATION_2_3 and verify every row survived intact
        val migratedDb = Room.databaseBuilder(context, WorkspaceDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .addMigrations(WorkspaceDatabase.MIGRATION_1_2, WorkspaceDatabase.MIGRATION_2_3)
            .build()
        try {
            val migratedRepo = RoomWorkspaceRepository(migratedDb)
            val snap = migratedRepo.getSnapshot()
            assertEquals(1, snap.pages.size)
            assertEquals("Primary", snap.pages[0].title)
            assertEquals(3, snap.pages[0].items.size)

            val app = snap.pages[0].items[0] as WorkspaceItemModel.AppItem
            assertEquals("com.clock/Main", app.componentKey)

            val folder = snap.pages[0].items[1] as WorkspaceItemModel.FolderItem
            assertEquals("Social", folder.name)
            assertEquals(listOf("com.chat/Main"), folder.appComponentKeys)

            val widget = snap.pages[0].items[2] as WorkspaceItemModel.WidgetItem
            assertEquals(77, widget.appWidgetId)
            assertEquals("com.weather/Widget", widget.providerComponent)
            assertFalse(widget.needsRebind)
            assertNotNull(widget.label)
            assertEquals(null, migratedRepo.getRestoreJournal())
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun roomMigration_v2ToV3_preservesExistingWorkspaceAndAddsRestoreJournalTable() = runTest {
        val dbName = "migration_test_workspace_v2_v3.db"
        context.deleteDatabase(dbName)

        // 1. Create a real SQLite database matching schema v2 (v1.5.0 schema without restore_journal)
        val v2Helper = object : SQLiteOpenHelper(context, dbName, null, 2) {
            override fun onCreate(sqlite: SQLiteDatabase) {
                sqlite.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `home_pages` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_home_pages_sortOrder` ON `home_pages` (`sortOrder`)")
                sqlite.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `workspace_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `pageId` INTEGER NOT NULL,
                        `type` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL,
                        `componentKey` TEXT,
                        `folderName` TEXT,
                        `appWidgetId` INTEGER,
                        `widgetProvider` TEXT,
                        `widgetLabel` TEXT,
                        `colSpan` INTEGER NOT NULL,
                        `rowSpan` INTEGER NOT NULL,
                        `needsRebind` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`pageId`) REFERENCES `home_pages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_workspace_items_pageId_sortOrder` ON `workspace_items` (`pageId`, `sortOrder`)")
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_workspace_items_componentKey` ON `workspace_items` (`componentKey`)")
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_workspace_items_appWidgetId` ON `workspace_items` (`appWidgetId`)")
                sqlite.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `folder_apps` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `folderId` INTEGER NOT NULL,
                        `componentKey` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL,
                        FOREIGN KEY(`folderId`) REFERENCES `workspace_items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_apps_folderId_sortOrder` ON `folder_apps` (`folderId`, `sortOrder`)")
                sqlite.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_apps_componentKey` ON `folder_apps` (`componentKey`)")

                sqlite.execSQL("INSERT INTO home_pages (id, title, sortOrder) VALUES (1, 'Home', 0)")
                sqlite.execSQL(
                    "INSERT INTO workspace_items (id, pageId, type, sortOrder, appWidgetId, widgetProvider, widgetLabel, colSpan, rowSpan, needsRebind) VALUES (20, 1, 'WIDGET', 0, 88, 'com.clock/Widget', 'Dot Clock', 4, 2, 0)"
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        v2Helper.writableDatabase.close()
        v2Helper.close()

        // 2. Open with Room v3 + MIGRATION_2_3 and verify data + restore_journal read/write
        val migratedDb = Room.databaseBuilder(context, WorkspaceDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .addMigrations(WorkspaceDatabase.MIGRATION_2_3)
            .build()
        try {
            val migratedRepo = RoomWorkspaceRepository(migratedDb)
            val snap = migratedRepo.getSnapshot()
            assertEquals(1, snap.pages.size)
            val widget = snap.pages[0].items.single() as WorkspaceItemModel.WidgetItem
            assertEquals(88, widget.appWidgetId)
            assertEquals("Dot Clock", widget.label)
            assertFalse(widget.needsRebind)
            assertEquals(null, migratedRepo.getRestoreJournal())

            migratedDb.workspaceDao().upsertRestoreJournal(
                com.example.data.workspace.RestoreJournalEntity(
                    phase = com.example.data.workspace.RestoreJournalPhase.ROOM_COMMITTED,
                    previousWorkspaceJson = """{"pages":[]}""",
                    previousPreferencesJson = "{}",
                    targetPreferencesJson = "{}",
                    previousWidgetIdsCsv = "88",
                    createdAtEpochMs = 123456L
                )
            )
            assertEquals("88", migratedRepo.getRestoreJournal()?.previousWidgetIdsCsv)
            migratedRepo.clearRestoreJournal()
            assertEquals(null, migratedRepo.getRestoreJournal())
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }
}
