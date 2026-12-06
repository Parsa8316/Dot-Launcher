package com.example.data.workspace

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object WorkspaceItemType {
    const val APP = "APP"
    const val FOLDER = "FOLDER"
    const val WIDGET = "WIDGET"
}

@Entity(
    tableName = "home_pages",
    indices = [Index(value = ["sortOrder"])]
)
data class HomePageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val title: String,
    val sortOrder: Int
)

@Entity(
    tableName = "workspace_items",
    foreignKeys = [
        ForeignKey(
            entity = HomePageEntity::class,
            parentColumns = ["id"],
            childColumns = ["pageId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["pageId", "sortOrder"]),
        Index(value = ["componentKey"]),
        Index(value = ["appWidgetId"])
    ]
)
data class WorkspaceItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val pageId: Long,
    val type: String,
    val sortOrder: Int,
    val componentKey: String? = null,
    val folderName: String? = null,
    val appWidgetId: Int? = null,
    val widgetProvider: String? = null,
    val widgetLabel: String? = null,
    val colSpan: Int = 1,
    val rowSpan: Int = 1,
    val needsRebind: Boolean = false
)

@Entity(
    tableName = "folder_apps",
    foreignKeys = [
        ForeignKey(
            entity = WorkspaceItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["folderId", "sortOrder"]),
        Index(value = ["componentKey"])
    ]
)
data class FolderAppEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val folderId: Long,
    val componentKey: String,
    val sortOrder: Int
)
