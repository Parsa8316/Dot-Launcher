package com.example.data.workspace

import android.appwidget.AppWidgetManager
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

sealed interface WorkspaceResult {
    data object Success : WorkspaceResult
    data object AlreadyPlaced : WorkspaceResult
    data object NotFound : WorkspaceResult
    data object CannotDeleteLastPage : WorkspaceResult
    data object LimitReached : WorkspaceResult
    data class WidgetRemoved(val removedWidgetIds: List<Int>) : WorkspaceResult
}

/**
 * Input specification used when atomically restoring or replacing the workspace.
 */
data class RestorePageSpec(
    val title: String,
    val items: List<RestoreItemSpec>
)

sealed interface RestoreItemSpec {
    data class App(val componentKey: String) : RestoreItemSpec
    data class Folder(val name: String, val appComponentKeys: List<String>) : RestoreItemSpec
    data class Widget(
        val providerComponent: String,
        val label: String,
        val colSpan: Int,
        val rowSpan: Int
    ) : RestoreItemSpec
}

/**
 * Outcome returned when Room atomically replaces the workspace together with a durable
 * rollback journal entry inside a single transaction.
 */
data class WorkspaceRestoreCommitResult(
    val newSnapshot: WorkspaceSnapshot,
    val previousWidgetIds: List<Int>
)

interface WorkspaceRepository {
    val workspace: Flow<WorkspaceSnapshot>

    suspend fun getSnapshot(): WorkspaceSnapshot

    /**
     * One-time idempotent migration from legacy v1.0-v1.2 `homePinnedComponents` DataStore list
     * into Page 1 of the Room workspace database. Does nothing if pages already exist.
     */
    suspend fun migrateLegacyHomeIfNeeded(
        legacyHomeComponents: List<String>,
        dockComponents: List<String>,
        defaultPageTitle: String
    ): Long

    suspend fun createPage(title: String): Long?
    suspend fun renamePage(pageId: Long, newTitle: String): WorkspaceResult
    suspend fun deletePage(pageId: Long): WorkspaceResult
    suspend fun reorderPages(orderedPageIds: List<Long>): WorkspaceResult

    suspend fun addAppToPage(
        pageId: Long,
        componentKey: String,
        dockComponents: Set<String>
    ): WorkspaceResult

    suspend fun removeItem(itemId: Long): WorkspaceResult
    suspend fun removeAppByComponent(componentKey: String): WorkspaceResult
    suspend fun reorderPageItems(pageId: Long, fromIndex: Int, toIndex: Int): WorkspaceResult
    suspend fun moveItemToPage(itemId: Long, targetPageId: Long): WorkspaceResult

    suspend fun createFolder(
        pageId: Long,
        name: String,
        componentKeys: List<String>,
        dockComponents: Set<String>
    ): Long?

    suspend fun mergeAppsIntoFolder(
        pageId: Long,
        draggedItemId: Long,
        targetItemId: Long,
        defaultFolderName: String
    ): Long?

    suspend fun renameFolder(folderId: Long, newName: String): WorkspaceResult
    suspend fun addAppToFolder(
        folderId: Long,
        componentKey: String,
        dockComponents: Set<String>
    ): WorkspaceResult

    suspend fun removeAppFromFolder(folderId: Long, componentKey: String): WorkspaceResult
    suspend fun moveAppFromFolderToPage(
        folderId: Long,
        componentKey: String,
        targetPageId: Long
    ): WorkspaceResult

    suspend fun reorderFolderApps(folderId: Long, fromIndex: Int, toIndex: Int): WorkspaceResult
    suspend fun deleteFolder(
        folderId: Long,
        releaseAppsToPage: Boolean,
        dockComponents: Set<String> = emptySet()
    ): WorkspaceResult

    suspend fun addWidget(
        pageId: Long,
        appWidgetId: Int,
        providerComponent: String,
        label: String,
        colSpan: Int,
        rowSpan: Int,
        needsRebind: Boolean = false
    ): Long?

    suspend fun updateWidgetSpan(itemId: Long, colSpan: Int, rowSpan: Int): WorkspaceResult
    suspend fun rebindWidget(
        itemId: Long,
        newAppWidgetId: Int,
        providerComponent: String,
        label: String
    ): WorkspaceResult

    suspend fun markWidgetNeedsRebind(itemId: Long): WorkspaceResult
    suspend fun handlePackageRemoved(packageName: String): List<Int>
    suspend fun replaceWorkspaceAtomic(pages: List<RestorePageSpec>): List<Int>

    suspend fun applyRestoreWithJournal(
        pages: List<RestorePageSpec>,
        buildJournal: (firstPageId: Long, previousWidgetIds: List<Int>) -> RestoreJournalEntity
    ): WorkspaceRestoreCommitResult

    suspend fun rollbackRestoreToSnapshot(
        snapshot: WorkspaceSnapshot,
        clearJournal: Boolean = false
    )
    suspend fun getRestoreJournal(): RestoreJournalEntity?
    suspend fun clearRestoreJournal()

    companion object {
        const val MAX_PAGES = 12
        const val MAX_ITEMS_PER_PAGE = 32
        const val MAX_APPS_PER_FOLDER = 24
        const val MAX_TITLE_LENGTH = 32
    }
}

class RoomWorkspaceRepository(
    private val database: WorkspaceDatabase
) : WorkspaceRepository {

    private val dao: WorkspaceDao = database.workspaceDao()

    override val workspace: Flow<WorkspaceSnapshot> = combine(
        dao.observePages(),
        dao.observeItems(),
        dao.observeFolderApps()
    ) { pages, items, folderApps ->
        buildSnapshot(pages, items, folderApps)
    }

    override suspend fun getSnapshot(): WorkspaceSnapshot {
        return database.withTransaction {
            buildSnapshot(
                pages = dao.getPagesSync(),
                items = dao.getAllItemsSync(),
                folderApps = dao.getAllFolderAppsSync()
            )
        }
    }

    override suspend fun migrateLegacyHomeIfNeeded(
        legacyHomeComponents: List<String>,
        dockComponents: List<String>,
        defaultPageTitle: String
    ): Long {
        return database.withTransaction {
            val existingPages = dao.getPagesSync()
            if (existingPages.isNotEmpty()) {
                return@withTransaction existingPages.first().id
            }

            val pageId = dao.insertPage(
                HomePageEntity(
                    title = sanitizeTitle(defaultPageTitle, fallback = "Home"),
                    sortOrder = 0
                )
            )
            val dockSet = dockComponents.toSet()
            val deduped = legacyHomeComponents
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && it !in dockSet }
                .distinct()
                .take(WorkspaceRepository.MAX_ITEMS_PER_PAGE)
                .toList()

            deduped.forEachIndexed { index, componentKey ->
                dao.insertItem(
                    WorkspaceItemEntity(
                        pageId = pageId,
                        type = WorkspaceItemType.APP,
                        sortOrder = index,
                        componentKey = componentKey,
                        colSpan = 1,
                        rowSpan = 1
                    )
                )
            }
            pageId
        }
    }

    override suspend fun createPage(title: String): Long? {
        return database.withTransaction {
            val existing = dao.getPagesSync()
            if (existing.size >= WorkspaceRepository.MAX_PAGES) return@withTransaction null
            val nextOrder = (existing.maxOfOrNull { it.sortOrder } ?: -1) + 1
            val fallbackTitle = "Page ${existing.size + 1}"
            dao.insertPage(
                HomePageEntity(
                    title = sanitizeTitle(title, fallbackTitle),
                    sortOrder = nextOrder
                )
            )
        }
    }

    override suspend fun renamePage(pageId: Long, newTitle: String): WorkspaceResult {
        return database.withTransaction {
            val page = dao.getPageById(pageId) ?: return@withTransaction WorkspaceResult.NotFound
            val sanitized = sanitizeTitle(newTitle, page.title)
            dao.updatePage(page.copy(title = sanitized))
            WorkspaceResult.Success
        }
    }

    override suspend fun deletePage(pageId: Long): WorkspaceResult {
        return database.withTransaction {
            val pages = dao.getPagesSync()
            if (pages.size <= 1) return@withTransaction WorkspaceResult.CannotDeleteLastPage
            if (pages.none { it.id == pageId }) return@withTransaction WorkspaceResult.NotFound

            val removedWidgetIds = dao.getItemsForPage(pageId)
                .filter { it.type == WorkspaceItemType.WIDGET && !it.needsRebind }
                .mapNotNull { it.appWidgetId }
                .filter { it != AppWidgetManager.INVALID_APPWIDGET_ID }

            dao.deletePageById(pageId)
            val remaining = dao.getPagesSync()
            dao.updatePages(
                remaining.mapIndexed { idx, entity -> entity.copy(sortOrder = idx) }
            )
            if (removedWidgetIds.isNotEmpty()) {
                WorkspaceResult.WidgetRemoved(removedWidgetIds)
            } else {
                WorkspaceResult.Success
            }
        }
    }

    override suspend fun reorderPages(orderedPageIds: List<Long>): WorkspaceResult {
        return database.withTransaction {
            val existing = dao.getPagesSync()
            val byId = existing.associateBy { it.id }
            val reordered = mutableListOf<HomePageEntity>()
            orderedPageIds.distinct().forEach { id ->
                byId[id]?.let { reordered += it }
            }
            existing.forEach { page ->
                if (reordered.none { it.id == page.id }) {
                    reordered += page
                }
            }
            dao.updatePages(reordered.mapIndexed { idx, entity -> entity.copy(sortOrder = idx) })
            WorkspaceResult.Success
        }
    }

    override suspend fun addAppToPage(
        pageId: Long,
        componentKey: String,
        dockComponents: Set<String>
    ): WorkspaceResult {
        val trimmed = componentKey.trim()
        if (trimmed.isEmpty()) return WorkspaceResult.NotFound
        return database.withTransaction {
            if (dao.getPageById(pageId) == null) return@withTransaction WorkspaceResult.NotFound
            if (trimmed in dockComponents) return@withTransaction WorkspaceResult.AlreadyPlaced
            if (isComponentPlacedAnywhereLocked(trimmed)) {
                return@withTransaction WorkspaceResult.AlreadyPlaced
            }
            val pageItems = dao.getItemsForPage(pageId)
            if (pageItems.size >= WorkspaceRepository.MAX_ITEMS_PER_PAGE) {
                return@withTransaction WorkspaceResult.LimitReached
            }
            val nextOrder = (pageItems.maxOfOrNull { it.sortOrder } ?: -1) + 1
            dao.insertItem(
                WorkspaceItemEntity(
                    pageId = pageId,
                    type = WorkspaceItemType.APP,
                    sortOrder = nextOrder,
                    componentKey = trimmed
                )
            )
            WorkspaceResult.Success
        }
    }

    override suspend fun removeItem(itemId: Long): WorkspaceResult {
        return database.withTransaction {
            val item = dao.getItemById(itemId) ?: return@withTransaction WorkspaceResult.NotFound
            val removedWidgetId = if (
                item.type == WorkspaceItemType.WIDGET &&
                !item.needsRebind &&
                item.appWidgetId != null &&
                item.appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID
            ) {
                item.appWidgetId
            } else {
                null
            }
            dao.deleteItemById(itemId)
            compactPageItemsLocked(item.pageId)
            if (removedWidgetId != null) {
                WorkspaceResult.WidgetRemoved(listOf(removedWidgetId))
            } else {
                WorkspaceResult.Success
            }
        }
    }

    override suspend fun removeAppByComponent(componentKey: String): WorkspaceResult {
        return database.withTransaction {
            val allItems = dao.getAllItemsSync()
            val affectedPages = allItems
                .filter { it.type == WorkspaceItemType.APP && it.componentKey == componentKey }
                .map { it.pageId }
                .distinct()
            dao.deleteAppItemByComponent(componentKey)
            dao.deleteFolderAppByComponent(componentKey)
            affectedPages.forEach { compactPageItemsLocked(it) }
            WorkspaceResult.Success
        }
    }

    override suspend fun reorderPageItems(
        pageId: Long,
        fromIndex: Int,
        toIndex: Int
    ): WorkspaceResult {
        return database.withTransaction {
            val items = dao.getItemsForPage(pageId).toMutableList()
            if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) {
                return@withTransaction WorkspaceResult.Success
            }
            val moved = items.removeAt(fromIndex)
            items.add(toIndex, moved)
            dao.updateItems(items.mapIndexed { idx, entity -> entity.copy(sortOrder = idx) })
            WorkspaceResult.Success
        }
    }

    override suspend fun moveItemToPage(itemId: Long, targetPageId: Long): WorkspaceResult {
        return database.withTransaction {
            val item = dao.getItemById(itemId) ?: return@withTransaction WorkspaceResult.NotFound
            if (dao.getPageById(targetPageId) == null) return@withTransaction WorkspaceResult.NotFound
            if (item.pageId == targetPageId) return@withTransaction WorkspaceResult.Success

            val targetItems = dao.getItemsForPage(targetPageId)
            if (targetItems.size >= WorkspaceRepository.MAX_ITEMS_PER_PAGE) {
                return@withTransaction WorkspaceResult.LimitReached
            }
            val sourcePageId = item.pageId
            val nextOrder = (targetItems.maxOfOrNull { it.sortOrder } ?: -1) + 1
            dao.updateItem(item.copy(pageId = targetPageId, sortOrder = nextOrder))
            compactPageItemsLocked(sourcePageId)
            WorkspaceResult.Success
        }
    }

    override suspend fun createFolder(
        pageId: Long,
        name: String,
        componentKeys: List<String>,
        dockComponents: Set<String>
    ): Long? {
        return database.withTransaction {
            if (dao.getPageById(pageId) == null) return@withTransaction null
            val pageItems = dao.getItemsForPage(pageId)
            if (pageItems.size >= WorkspaceRepository.MAX_ITEMS_PER_PAGE) return@withTransaction null

            val eligibleKeys = componentKeys
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && it !in dockComponents }
                .distinct()
                .take(WorkspaceRepository.MAX_APPS_PER_FOLDER)
                .toList()

            // Remove any prior standalone or folder placement to prevent duplicates.
            val affectedPages = LinkedHashSet<Long>()
            if (eligibleKeys.isNotEmpty()) {
                val existingItems = dao.getAllItemsSync()
                eligibleKeys.forEach { key ->
                    existingItems
                        .filter { it.type == WorkspaceItemType.APP && it.componentKey == key }
                        .forEach { affectedPages += it.pageId }
                    dao.deleteAppItemByComponent(key)
                    dao.deleteFolderAppByComponent(key)
                }
            }
            affectedPages.forEach { compactPageItemsLocked(it) }

            val updatedPageItems = dao.getItemsForPage(pageId)
            val nextOrder = (updatedPageItems.maxOfOrNull { it.sortOrder } ?: -1) + 1
            val folderId = dao.insertItem(
                WorkspaceItemEntity(
                    pageId = pageId,
                    type = WorkspaceItemType.FOLDER,
                    sortOrder = nextOrder,
                    folderName = sanitizeTitle(name, fallback = "Folder")
                )
            )
            eligibleKeys.forEachIndexed { idx, key ->
                dao.insertFolderApp(
                    FolderAppEntity(
                        folderId = folderId,
                        componentKey = key,
                        sortOrder = idx
                    )
                )
            }
            folderId
        }
    }

    override suspend fun mergeAppsIntoFolder(
        pageId: Long,
        draggedItemId: Long,
        targetItemId: Long,
        defaultFolderName: String
    ): Long? {
        if (draggedItemId == targetItemId) return null
        return database.withTransaction {
            val dragged = dao.getItemById(draggedItemId) ?: return@withTransaction null
            val target = dao.getItemById(targetItemId) ?: return@withTransaction null
            if (dragged.type != WorkspaceItemType.APP || dragged.componentKey.isNullOrBlank()) {
                return@withTransaction null
            }

            if (target.type == WorkspaceItemType.FOLDER) {
                val existingApps = dao.getFolderApps(target.id)
                if (existingApps.size >= WorkspaceRepository.MAX_APPS_PER_FOLDER) {
                    return@withTransaction null
                }
                if (existingApps.none { it.componentKey == dragged.componentKey }) {
                    dao.deleteItemById(dragged.id)
                    dao.insertFolderApp(
                        FolderAppEntity(
                            folderId = target.id,
                            componentKey = dragged.componentKey,
                            sortOrder = (existingApps.maxOfOrNull { it.sortOrder } ?: -1) + 1
                        )
                    )
                    compactPageItemsLocked(dragged.pageId)
                }
                return@withTransaction target.id
            }

            if (target.type != WorkspaceItemType.APP || target.componentKey.isNullOrBlank()) {
                return@withTransaction null
            }
            val targetOrder = target.sortOrder
            val targetPage = target.pageId
            val draggedPage = dragged.pageId
            dao.deleteItemById(dragged.id)
            dao.deleteItemById(target.id)
            val folderId = dao.insertItem(
                WorkspaceItemEntity(
                    pageId = targetPage,
                    type = WorkspaceItemType.FOLDER,
                    sortOrder = targetOrder,
                    folderName = sanitizeTitle(defaultFolderName, fallback = "Folder")
                )
            )
            dao.insertFolderApps(
                listOf(
                    FolderAppEntity(
                        folderId = folderId,
                        componentKey = target.componentKey,
                        sortOrder = 0
                    ),
                    FolderAppEntity(
                        folderId = folderId,
                        componentKey = dragged.componentKey,
                        sortOrder = 1
                    )
                )
            )
            compactPageItemsLocked(targetPage)
            if (draggedPage != targetPage) {
                compactPageItemsLocked(draggedPage)
            }
            folderId
        }
    }

    override suspend fun renameFolder(folderId: Long, newName: String): WorkspaceResult {
        return database.withTransaction {
            val item = dao.getItemById(folderId) ?: return@withTransaction WorkspaceResult.NotFound
            if (item.type != WorkspaceItemType.FOLDER) return@withTransaction WorkspaceResult.NotFound
            val sanitized = sanitizeTitle(newName, fallback = item.folderName ?: "Folder")
            dao.updateItem(item.copy(folderName = sanitized))
            WorkspaceResult.Success
        }
    }

    override suspend fun addAppToFolder(
        folderId: Long,
        componentKey: String,
        dockComponents: Set<String>
    ): WorkspaceResult {
        val trimmed = componentKey.trim()
        if (trimmed.isEmpty()) return WorkspaceResult.NotFound
        return database.withTransaction {
            val folder = dao.getItemById(folderId) ?: return@withTransaction WorkspaceResult.NotFound
            if (folder.type != WorkspaceItemType.FOLDER) return@withTransaction WorkspaceResult.NotFound
            if (trimmed in dockComponents) return@withTransaction WorkspaceResult.AlreadyPlaced

            val currentApps = dao.getFolderApps(folderId)
            if (currentApps.any { it.componentKey == trimmed }) {
                return@withTransaction WorkspaceResult.AlreadyPlaced
            }
            if (currentApps.size >= WorkspaceRepository.MAX_APPS_PER_FOLDER) {
                return@withTransaction WorkspaceResult.LimitReached
            }

            // Ensure uniqueness across the whole workspace by removing prior Home/folder entries first.
            val affectedPages = dao.getAllItemsSync()
                .filter { it.type == WorkspaceItemType.APP && it.componentKey == trimmed }
                .map { it.pageId }
                .distinct()
            dao.deleteAppItemByComponent(trimmed)
            dao.deleteFolderAppByComponent(trimmed)
            affectedPages.forEach { compactPageItemsLocked(it) }

            val nextOrder = (currentApps.maxOfOrNull { it.sortOrder } ?: -1) + 1
            dao.insertFolderApp(
                FolderAppEntity(
                    folderId = folderId,
                    componentKey = trimmed,
                    sortOrder = nextOrder
                )
            )
            WorkspaceResult.Success
        }
    }

    override suspend fun removeAppFromFolder(
        folderId: Long,
        componentKey: String
    ): WorkspaceResult {
        return database.withTransaction {
            dao.deleteFolderApp(folderId, componentKey)
            val remaining = dao.getFolderApps(folderId)
            dao.updateFolderApps(remaining.mapIndexed { idx, app -> app.copy(sortOrder = idx) })
            WorkspaceResult.Success
        }
    }

    override suspend fun moveAppFromFolderToPage(
        folderId: Long,
        componentKey: String,
        targetPageId: Long
    ): WorkspaceResult {
        return database.withTransaction {
            if (dao.getPageById(targetPageId) == null) return@withTransaction WorkspaceResult.NotFound
            val folderApps = dao.getFolderApps(folderId)
            if (folderApps.none { it.componentKey == componentKey }) {
                return@withTransaction WorkspaceResult.NotFound
            }
            val targetItems = dao.getItemsForPage(targetPageId)
            if (targetItems.size >= WorkspaceRepository.MAX_ITEMS_PER_PAGE) {
                return@withTransaction WorkspaceResult.LimitReached
            }

            dao.deleteFolderApp(folderId, componentKey)
            val remaining = dao.getFolderApps(folderId)
            dao.updateFolderApps(remaining.mapIndexed { idx, app -> app.copy(sortOrder = idx) })

            val nextOrder = (targetItems.maxOfOrNull { it.sortOrder } ?: -1) + 1
            dao.insertItem(
                WorkspaceItemEntity(
                    pageId = targetPageId,
                    type = WorkspaceItemType.APP,
                    sortOrder = nextOrder,
                    componentKey = componentKey
                )
            )
            WorkspaceResult.Success
        }
    }

    override suspend fun reorderFolderApps(
        folderId: Long,
        fromIndex: Int,
        toIndex: Int
    ): WorkspaceResult {
        return database.withTransaction {
            val apps = dao.getFolderApps(folderId).toMutableList()
            if (fromIndex !in apps.indices || toIndex !in apps.indices || fromIndex == toIndex) {
                return@withTransaction WorkspaceResult.Success
            }
            val moved = apps.removeAt(fromIndex)
            apps.add(toIndex, moved)
            dao.updateFolderApps(apps.mapIndexed { idx, app -> app.copy(sortOrder = idx) })
            WorkspaceResult.Success
        }
    }

    override suspend fun deleteFolder(
        folderId: Long,
        releaseAppsToPage: Boolean,
        dockComponents: Set<String>
    ): WorkspaceResult {
        return database.withTransaction {
            val folder = dao.getItemById(folderId) ?: return@withTransaction WorkspaceResult.NotFound
            if (folder.type != WorkspaceItemType.FOLDER) return@withTransaction WorkspaceResult.NotFound
            val pageId = folder.pageId
            val pageItems = dao.getItemsForPage(pageId)
            val folderApps = dao.getFolderApps(folderId)

            if (!releaseAppsToPage) {
                dao.deleteItemById(folderId)
                compactPageItemsLocked(pageId)
                return@withTransaction WorkspaceResult.Success
            }

            // Compute exact non-duplicate apps to restore BEFORE making any destructive DB change.
            val allOtherPlacedComponents = HashSet<String>(dockComponents)
            dao.getAllItemsSync().forEach { item ->
                if (item.type == WorkspaceItemType.APP && !item.componentKey.isNullOrBlank()) {
                    allOtherPlacedComponents += item.componentKey
                }
            }
            dao.getAllFolderAppsSync().forEach { entry ->
                if (entry.folderId != folderId && entry.componentKey.isNotBlank()) {
                    allOtherPlacedComponents += entry.componentKey
                }
            }

            val appsToRestore = LinkedHashSet<String>()
            folderApps.forEach { entry ->
                val key = entry.componentKey.trim()
                if (key.isNotEmpty() && key !in allOtherPlacedComponents) {
                    appsToRestore += key
                }
            }

            // Removing the folder frees its own 1 slot on pageId; every restored app must fit.
            val remainingCountAfterFolderRemoval = (pageItems.size - 1).coerceAtLeast(0)
            val availableSlots = (WorkspaceRepository.MAX_ITEMS_PER_PAGE - remainingCountAfterFolderRemoval)
                .coerceAtLeast(0)
            if (appsToRestore.size > availableSlots) {
                return@withTransaction WorkspaceResult.LimitReached
            }

            // Safe to apply mutation: delete folder and splice restored apps at the folder's
            // original position, preserving both Home page item order and folder app order.
            val folderIndex = pageItems.indexOfFirst { it.id == folderId }.coerceAtLeast(0)
            val itemsBefore = pageItems.subList(0, folderIndex).filter { it.id != folderId }
            val itemsAfter = pageItems.subList(
                (folderIndex + 1).coerceAtMost(pageItems.size),
                pageItems.size
            ).filter { it.id != folderId }

            dao.deleteItemById(folderId)

            var order = 0
            if (itemsBefore.isNotEmpty()) {
                dao.updateItems(itemsBefore.map { entity -> entity.copy(sortOrder = order++) })
            }
            appsToRestore.forEach { componentKey ->
                dao.insertItem(
                    WorkspaceItemEntity(
                        pageId = pageId,
                        type = WorkspaceItemType.APP,
                        sortOrder = order++,
                        componentKey = componentKey
                    )
                )
            }
            if (itemsAfter.isNotEmpty()) {
                dao.updateItems(itemsAfter.map { entity -> entity.copy(sortOrder = order++) })
            }
            WorkspaceResult.Success
        }
    }

    override suspend fun addWidget(
        pageId: Long,
        appWidgetId: Int,
        providerComponent: String,
        label: String,
        colSpan: Int,
        rowSpan: Int,
        needsRebind: Boolean
    ): Long? {
        return database.withTransaction {
            if (dao.getPageById(pageId) == null) return@withTransaction null
            val pageItems = dao.getItemsForPage(pageId)
            if (pageItems.size >= WorkspaceRepository.MAX_ITEMS_PER_PAGE) return@withTransaction null
            val nextOrder = (pageItems.maxOfOrNull { it.sortOrder } ?: -1) + 1
            dao.insertItem(
                WorkspaceItemEntity(
                    pageId = pageId,
                    type = WorkspaceItemType.WIDGET,
                    sortOrder = nextOrder,
                    appWidgetId = appWidgetId,
                    widgetProvider = providerComponent,
                    widgetLabel = label.take(64),
                    colSpan = colSpan.coerceIn(1, 5),
                    rowSpan = rowSpan.coerceIn(1, 5),
                    needsRebind = needsRebind
                )
            )
        }
    }

    override suspend fun updateWidgetSpan(
        itemId: Long,
        colSpan: Int,
        rowSpan: Int
    ): WorkspaceResult {
        return database.withTransaction {
            val item = dao.getItemById(itemId) ?: return@withTransaction WorkspaceResult.NotFound
            if (item.type != WorkspaceItemType.WIDGET) return@withTransaction WorkspaceResult.NotFound
            dao.updateItem(
                item.copy(
                    colSpan = colSpan.coerceIn(1, 5),
                    rowSpan = rowSpan.coerceIn(1, 5)
                )
            )
            WorkspaceResult.Success
        }
    }

    override suspend fun rebindWidget(
        itemId: Long,
        newAppWidgetId: Int,
        providerComponent: String,
        label: String
    ): WorkspaceResult {
        return database.withTransaction {
            val item = dao.getItemById(itemId) ?: return@withTransaction WorkspaceResult.NotFound
            if (item.type != WorkspaceItemType.WIDGET) return@withTransaction WorkspaceResult.NotFound
            dao.updateItem(
                item.copy(
                    appWidgetId = newAppWidgetId,
                    widgetProvider = providerComponent,
                    widgetLabel = label.take(64),
                    needsRebind = false
                )
            )
            WorkspaceResult.Success
        }
    }

    override suspend fun markWidgetNeedsRebind(itemId: Long): WorkspaceResult {
        return database.withTransaction {
            val item = dao.getItemById(itemId) ?: return@withTransaction WorkspaceResult.NotFound
            if (item.type != WorkspaceItemType.WIDGET) return@withTransaction WorkspaceResult.NotFound
            dao.updateItem(
                item.copy(
                    appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID,
                    needsRebind = true
                )
            )
            WorkspaceResult.Success
        }
    }

    override suspend fun handlePackageRemoved(packageName: String): List<Int> {
        val prefix = "$packageName/%"
        return database.withTransaction {
            val allItems = dao.getAllItemsSync()
            val affectedPages = allItems
                .filter {
                    it.type == WorkspaceItemType.APP &&
                        it.componentKey?.startsWith("$packageName/") == true
                }
                .map { it.pageId }
                .distinct()

            dao.deleteAppItemsForPackage(prefix)
            dao.deleteFolderAppsForPackage(prefix)
            affectedPages.forEach { compactPageItemsLocked(it) }

            val orphanedWidgetIds = mutableListOf<Int>()
            allItems
                .filter {
                    it.type == WorkspaceItemType.WIDGET &&
                        it.widgetProvider?.startsWith("$packageName/") == true
                }
                .forEach { widget ->
                    val wid = widget.appWidgetId
                    if (!widget.needsRebind && wid != null && wid != AppWidgetManager.INVALID_APPWIDGET_ID) {
                        orphanedWidgetIds += wid
                    }
                    dao.updateItem(
                        widget.copy(
                            appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID,
                            needsRebind = true
                        )
                    )
                }
            orphanedWidgetIds
        }
    }

    override suspend fun replaceWorkspaceAtomic(pages: List<RestorePageSpec>): List<Int> {
        require(pages.isNotEmpty()) { "Workspace restore requires at least one page." }
        return database.withTransaction {
            replaceWorkspaceLocked(pages).second
        }
    }

    override suspend fun applyRestoreWithJournal(
        pages: List<RestorePageSpec>,
        buildJournal: (firstPageId: Long, previousWidgetIds: List<Int>) -> RestoreJournalEntity
    ): WorkspaceRestoreCommitResult {
        require(pages.isNotEmpty()) { "Workspace restore requires at least one page." }
        return database.withTransaction {
            val (firstPageId, previousWidgetIds) = replaceWorkspaceLocked(pages)
            val journalEntry = buildJournal(firstPageId, previousWidgetIds)
            dao.upsertRestoreJournal(journalEntry)
            val snapshot = buildSnapshot(
                pages = dao.getPagesSync(),
                items = dao.getAllItemsSync(),
                folderApps = dao.getAllFolderAppsSync()
            )
            WorkspaceRestoreCommitResult(
                newSnapshot = snapshot,
                previousWidgetIds = previousWidgetIds
            )
        }
    }

    override suspend fun rollbackRestoreToSnapshot(
        snapshot: WorkspaceSnapshot,
        clearJournal: Boolean
    ) {
        database.withTransaction {
            dao.clearAllFolderApps()
            dao.clearAllItems()
            dao.clearAllPages()

            snapshot.pages.forEachIndexed { pageIdx, page ->
                val insertedPageId = dao.insertPage(
                    HomePageEntity(
                        id = if (page.id > 0L) page.id else 0L,
                        title = page.title,
                        sortOrder = pageIdx
                    )
                )
                page.items.forEachIndexed { itemIdx, item ->
                    when (item) {
                        is WorkspaceItemModel.AppItem -> {
                            dao.insertItem(
                                WorkspaceItemEntity(
                                    id = if (item.id > 0L) item.id else 0L,
                                    pageId = insertedPageId,
                                    type = WorkspaceItemType.APP,
                                    sortOrder = itemIdx,
                                    componentKey = item.componentKey
                                )
                            )
                        }

                        is WorkspaceItemModel.FolderItem -> {
                            val folderId = dao.insertItem(
                                WorkspaceItemEntity(
                                    id = if (item.id > 0L) item.id else 0L,
                                    pageId = insertedPageId,
                                    type = WorkspaceItemType.FOLDER,
                                    sortOrder = itemIdx,
                                    folderName = item.name
                                )
                            )
                            item.appComponentKeys.forEachIndexed { appIdx, key ->
                                dao.insertFolderApp(
                                    FolderAppEntity(
                                        folderId = folderId,
                                        componentKey = key,
                                        sortOrder = appIdx
                                    )
                                )
                            }
                        }

                        is WorkspaceItemModel.WidgetItem -> {
                            // Preserve exact original appWidgetId & needsRebind state on rollback
                            dao.insertItem(
                                WorkspaceItemEntity(
                                    id = if (item.id > 0L) item.id else 0L,
                                    pageId = insertedPageId,
                                    type = WorkspaceItemType.WIDGET,
                                    sortOrder = itemIdx,
                                    appWidgetId = item.appWidgetId,
                                    widgetProvider = item.providerComponent,
                                    widgetLabel = item.label,
                                    colSpan = item.colSpan.coerceIn(1, 5),
                                    rowSpan = item.rowSpan.coerceIn(1, 5),
                                    needsRebind = item.needsRebind
                                )
                            )
                        }
                    }
                }
            }

            val restoredSnapshot = buildSnapshot(
                pages = dao.getPagesSync(),
                items = dao.getAllItemsSync(),
                folderApps = dao.getAllFolderAppsSync()
            )
            if (!snapshotsMatchForRollback(restoredSnapshot, snapshot)) {
                throw IllegalStateException("Workspace rollback verification failed")
            }

            if (clearJournal) {
                dao.clearRestoreJournal()
            }
        }
    }

    private fun snapshotsMatchForRollback(
        actual: WorkspaceSnapshot,
        expected: WorkspaceSnapshot
    ): Boolean {
        if (actual.pages.size != expected.pages.size) return false
        for (p in expected.pages.indices) {
            val expPage = expected.pages[p]
            val actPage = actual.pages[p]
            if (expPage.id > 0L && actPage.id != expPage.id) return false
            if (actPage.title != expPage.title) return false
            if (actPage.items.size != expPage.items.size) return false
            for (i in expPage.items.indices) {
                val expItem = expPage.items[i]
                val actItem = actPage.items[i]
                if (expItem.id > 0L && actItem.id != expItem.id) return false
                val itemMatches = when {
                    expItem is WorkspaceItemModel.AppItem && actItem is WorkspaceItemModel.AppItem ->
                        actItem.componentKey == expItem.componentKey

                    expItem is WorkspaceItemModel.FolderItem && actItem is WorkspaceItemModel.FolderItem ->
                        actItem.name == expItem.name && actItem.appComponentKeys == expItem.appComponentKeys

                    expItem is WorkspaceItemModel.WidgetItem && actItem is WorkspaceItemModel.WidgetItem ->
                        actItem.appWidgetId == expItem.appWidgetId &&
                            actItem.providerComponent == expItem.providerComponent &&
                            actItem.label == expItem.label &&
                            actItem.colSpan == expItem.colSpan.coerceIn(1, 5) &&
                            actItem.rowSpan == expItem.rowSpan.coerceIn(1, 5) &&
                            actItem.needsRebind == (
                                expItem.needsRebind ||
                                    expItem.appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID
                                )

                    else -> false
                }
                if (!itemMatches) return false
            }
        }
        return true
    }

    override suspend fun getRestoreJournal(): RestoreJournalEntity? {
        return dao.getRestoreJournal()
    }

    override suspend fun clearRestoreJournal() {
        dao.clearRestoreJournal()
    }

    private suspend fun replaceWorkspaceLocked(pages: List<RestorePageSpec>): Pair<Long, List<Int>> {
        val previousWidgetIds = dao.getAllItemsSync()
            .filter { it.type == WorkspaceItemType.WIDGET && !it.needsRebind }
            .mapNotNull { it.appWidgetId }
            .filter { it != AppWidgetManager.INVALID_APPWIDGET_ID }

        dao.clearAllFolderApps()
        dao.clearAllItems()
        dao.clearAllPages()

        var firstPageId = -1L
        val seenComponents = LinkedHashSet<String>()
        pages.take(WorkspaceRepository.MAX_PAGES).forEachIndexed { pageIdx, pageSpec ->
            val pageId = dao.insertPage(
                HomePageEntity(
                    title = sanitizeTitle(pageSpec.title, fallback = "Page ${pageIdx + 1}"),
                    sortOrder = pageIdx
                )
            )
            if (pageIdx == 0) {
                firstPageId = pageId
            }
            var itemOrder = 0
            pageSpec.items.take(WorkspaceRepository.MAX_ITEMS_PER_PAGE).forEach { itemSpec ->
                when (itemSpec) {
                    is RestoreItemSpec.App -> {
                        val key = itemSpec.componentKey.trim()
                        if (key.isNotEmpty() && seenComponents.add(key)) {
                            dao.insertItem(
                                WorkspaceItemEntity(
                                    pageId = pageId,
                                    type = WorkspaceItemType.APP,
                                    sortOrder = itemOrder++,
                                    componentKey = key
                                )
                            )
                        }
                    }

                    is RestoreItemSpec.Folder -> {
                        val folderId = dao.insertItem(
                            WorkspaceItemEntity(
                                pageId = pageId,
                                type = WorkspaceItemType.FOLDER,
                                sortOrder = itemOrder++,
                                folderName = sanitizeTitle(itemSpec.name, fallback = "Folder")
                            )
                        )
                        var appOrder = 0
                        itemSpec.appComponentKeys
                            .take(WorkspaceRepository.MAX_APPS_PER_FOLDER)
                            .forEach { rawKey ->
                                val key = rawKey.trim()
                                if (key.isNotEmpty() && seenComponents.add(key)) {
                                    dao.insertFolderApp(
                                        FolderAppEntity(
                                            folderId = folderId,
                                            componentKey = key,
                                            sortOrder = appOrder++
                                        )
                                    )
                                }
                            }
                    }

                    is RestoreItemSpec.Widget -> {
                        // Android AppWidget IDs are host/device-local and non-portable across
                        // restores. Always persist as unbound placeholders requiring user rebind.
                        dao.insertItem(
                            WorkspaceItemEntity(
                                pageId = pageId,
                                type = WorkspaceItemType.WIDGET,
                                sortOrder = itemOrder++,
                                appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID,
                                widgetProvider = itemSpec.providerComponent.trim(),
                                widgetLabel = itemSpec.label.trim().take(64),
                                colSpan = itemSpec.colSpan.coerceIn(1, 5),
                                rowSpan = itemSpec.rowSpan.coerceIn(1, 5),
                                needsRebind = true
                            )
                        )
                    }
                }
            }
        }
        return firstPageId to previousWidgetIds
    }

    private suspend fun isComponentPlacedAnywhereLocked(componentKey: String): Boolean {
        val placedAsApp = dao.getAllItemsSync()
            .any { it.type == WorkspaceItemType.APP && it.componentKey == componentKey }
        if (placedAsApp) return true
        return dao.getAllFolderAppsSync().any { it.componentKey == componentKey }
    }

    private suspend fun compactPageItemsLocked(pageId: Long) {
        val remaining = dao.getItemsForPage(pageId)
        dao.updateItems(remaining.mapIndexed { idx, entity -> entity.copy(sortOrder = idx) })
    }

    private fun buildSnapshot(
        pages: List<HomePageEntity>,
        items: List<WorkspaceItemEntity>,
        folderApps: List<FolderAppEntity>
    ): WorkspaceSnapshot {
        val appsByFolderId = folderApps.groupBy { it.folderId }
        val itemsByPageId = items.groupBy { it.pageId }
        val domainPages = pages.map { page ->
            val pageItems = itemsByPageId[page.id].orEmpty().mapNotNull { entity ->
                when (entity.type) {
                    WorkspaceItemType.APP -> {
                        val key = entity.componentKey ?: return@mapNotNull null
                        WorkspaceItemModel.AppItem(
                            id = entity.id,
                            pageId = entity.pageId,
                            sortOrder = entity.sortOrder,
                            componentKey = key
                        )
                    }

                    WorkspaceItemType.FOLDER -> {
                        val members = appsByFolderId[entity.id].orEmpty().map { it.componentKey }
                        WorkspaceItemModel.FolderItem(
                            id = entity.id,
                            pageId = entity.pageId,
                            sortOrder = entity.sortOrder,
                            name = entity.folderName.orEmpty().ifBlank { "Folder" },
                            appComponentKeys = members
                        )
                    }

                    WorkspaceItemType.WIDGET -> {
                        val provider = entity.widgetProvider ?: return@mapNotNull null
                        WorkspaceItemModel.WidgetItem(
                            id = entity.id,
                            pageId = entity.pageId,
                            sortOrder = entity.sortOrder,
                            appWidgetId = entity.appWidgetId ?: AppWidgetManager.INVALID_APPWIDGET_ID,
                            providerComponent = provider,
                            label = entity.widgetLabel.orEmpty(),
                            colSpan = entity.colSpan.coerceIn(1, 5),
                            rowSpan = entity.rowSpan.coerceIn(1, 5),
                            needsRebind = entity.needsRebind ||
                                entity.appWidgetId == null ||
                                entity.appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID
                        )
                    }

                    else -> null
                }
            }
            HomePageModel(
                id = page.id,
                title = page.title,
                sortOrder = page.sortOrder,
                items = pageItems
            )
        }
        return WorkspaceSnapshot(pages = domainPages, isLoaded = true)
    }

    private fun sanitizeTitle(raw: String, fallback: String): String {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        return if (cleaned.isEmpty()) fallback else cleaned.take(WorkspaceRepository.MAX_TITLE_LENGTH)
    }
}
