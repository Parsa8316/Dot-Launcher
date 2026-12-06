package com.example.data.workspace

import android.appwidget.AppWidgetManager
import androidx.compose.runtime.Immutable

/**
 * Domain model representing a single persistent Home Screen page in Dot Launcher 1.5.
 */
@Immutable
data class HomePageModel(
    val id: Long,
    val title: String,
    val sortOrder: Int,
    val items: List<WorkspaceItemModel> = emptyList()
)

/**
 * Sealed hierarchy for items placed on a Home Screen page.
 */
@Immutable
sealed interface WorkspaceItemModel {
    val id: Long
    val pageId: Long
    val sortOrder: Int

    @Immutable
    data class AppItem(
        override val id: Long,
        override val pageId: Long,
        override val sortOrder: Int,
        val componentKey: String
    ) : WorkspaceItemModel

    @Immutable
    data class FolderItem(
        override val id: Long,
        override val pageId: Long,
        override val sortOrder: Int,
        val name: String,
        val appComponentKeys: List<String>
    ) : WorkspaceItemModel

    @Immutable
    data class WidgetItem(
        override val id: Long,
        override val pageId: Long,
        override val sortOrder: Int,
        val appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID,
        val providerComponent: String,
        val label: String,
        val colSpan: Int = 4,
        val rowSpan: Int = 2,
        val needsRebind: Boolean = false
    ) : WorkspaceItemModel
}

/**
 * Complete immutable snapshot of all Home pages and their ordered items.
 */
@Immutable
data class WorkspaceSnapshot(
    val pages: List<HomePageModel> = emptyList(),
    val isLoaded: Boolean = false
) {
    /** All app component keys placed anywhere on Home pages or inside Home folders. */
    fun allPlacedComponentKeys(): Set<String> {
        val result = LinkedHashSet<String>()
        pages.forEach { page ->
            page.items.forEach { item ->
                when (item) {
                    is WorkspaceItemModel.AppItem -> result += item.componentKey
                    is WorkspaceItemModel.FolderItem -> result += item.appComponentKeys
                    is WorkspaceItemModel.WidgetItem -> Unit
                }
            }
        }
        return result
    }

    /** All active bound widget IDs currently tracked in the workspace. */
    fun allBoundWidgetIds(): Set<Int> {
        val result = LinkedHashSet<Int>()
        pages.forEach { page ->
            page.items.forEach { item ->
                if (item is WorkspaceItemModel.WidgetItem &&
                    !item.needsRebind &&
                    item.appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID
                ) {
                    result += item.appWidgetId
                }
            }
        }
        return result
    }

    fun findFolder(folderId: Long): WorkspaceItemModel.FolderItem? {
        pages.forEach { page ->
            page.items.forEach { item ->
                if (item is WorkspaceItemModel.FolderItem && item.id == folderId) {
                    return item
                }
            }
        }
        return null
    }
}
