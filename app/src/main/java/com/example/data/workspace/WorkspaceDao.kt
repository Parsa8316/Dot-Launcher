package com.example.data.workspace

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkspaceDao {

    @Query("SELECT * FROM home_pages ORDER BY sortOrder ASC, id ASC")
    fun observePages(): Flow<List<HomePageEntity>>

    @Query("SELECT * FROM workspace_items ORDER BY pageId ASC, sortOrder ASC, id ASC")
    fun observeItems(): Flow<List<WorkspaceItemEntity>>

    @Query("SELECT * FROM folder_apps ORDER BY folderId ASC, sortOrder ASC, id ASC")
    fun observeFolderApps(): Flow<List<FolderAppEntity>>

    @Query("SELECT * FROM home_pages ORDER BY sortOrder ASC, id ASC")
    suspend fun getPagesSync(): List<HomePageEntity>

    @Query("SELECT * FROM home_pages WHERE id = :pageId LIMIT 1")
    suspend fun getPageById(pageId: Long): HomePageEntity?

    @Query("SELECT COUNT(*) FROM home_pages")
    suspend fun getPageCount(): Int

    @Query("SELECT * FROM workspace_items ORDER BY pageId ASC, sortOrder ASC, id ASC")
    suspend fun getAllItemsSync(): List<WorkspaceItemEntity>

    @Query("SELECT * FROM workspace_items WHERE pageId = :pageId ORDER BY sortOrder ASC, id ASC")
    suspend fun getItemsForPage(pageId: Long): List<WorkspaceItemEntity>

    @Query("SELECT * FROM workspace_items WHERE id = :itemId LIMIT 1")
    suspend fun getItemById(itemId: Long): WorkspaceItemEntity?

    @Query("SELECT * FROM folder_apps ORDER BY folderId ASC, sortOrder ASC, id ASC")
    suspend fun getAllFolderAppsSync(): List<FolderAppEntity>

    @Query("SELECT * FROM folder_apps WHERE folderId = :folderId ORDER BY sortOrder ASC, id ASC")
    suspend fun getFolderApps(folderId: Long): List<FolderAppEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPage(page: HomePageEntity): Long

    @Update
    suspend fun updatePage(page: HomePageEntity)

    @Update
    suspend fun updatePages(pages: List<HomePageEntity>)

    @Query("DELETE FROM home_pages WHERE id = :pageId")
    suspend fun deletePageById(pageId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItem(item: WorkspaceItemEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItems(items: List<WorkspaceItemEntity>): List<Long>

    @Update
    suspend fun updateItem(item: WorkspaceItemEntity)

    @Update
    suspend fun updateItems(items: List<WorkspaceItemEntity>)

    @Query("DELETE FROM workspace_items WHERE id = :itemId")
    suspend fun deleteItemById(itemId: Long)

    @Query("DELETE FROM workspace_items WHERE type = 'APP' AND componentKey = :componentKey")
    suspend fun deleteAppItemByComponent(componentKey: String)

    @Query("DELETE FROM workspace_items WHERE type = 'APP' AND componentKey LIKE :packagePrefix")
    suspend fun deleteAppItemsForPackage(packagePrefix: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolderApp(folderApp: FolderAppEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolderApps(folderApps: List<FolderAppEntity>)

    @Update
    suspend fun updateFolderApps(folderApps: List<FolderAppEntity>)

    @Query("DELETE FROM folder_apps WHERE folderId = :folderId AND componentKey = :componentKey")
    suspend fun deleteFolderApp(folderId: Long, componentKey: String)

    @Query("DELETE FROM folder_apps WHERE componentKey = :componentKey")
    suspend fun deleteFolderAppByComponent(componentKey: String)

    @Query("DELETE FROM folder_apps WHERE componentKey LIKE :packagePrefix")
    suspend fun deleteFolderAppsForPackage(packagePrefix: String)

    @Query("DELETE FROM folder_apps")
    suspend fun clearAllFolderApps()

    @Query("DELETE FROM workspace_items")
    suspend fun clearAllItems()

    @Query("DELETE FROM home_pages")
    suspend fun clearAllPages()

    @Query("SELECT * FROM restore_journal WHERE id = 1 LIMIT 1")
    suspend fun getRestoreJournal(): RestoreJournalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRestoreJournal(entry: RestoreJournalEntity)

    @Query("DELETE FROM restore_journal")
    suspend fun clearRestoreJournal()
}
