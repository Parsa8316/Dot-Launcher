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

object RestoreJournalPhase {
    const val ROOM_COMMITTED = "ROOM_COMMITTED"
}

/**
 * Durable single-row rollback journal persisted inside the same Room transaction as a backup
 * workspace replacement. If DataStore fails or the process terminates before coordinated restore
 * completes, startup recovery reads this row to roll both Room and DataStore back to the exact
 * pre-restore state (preserving live bound AppWidget IDs).
 */
@Entity(tableName = "restore_journal")
data class RestoreJournalEntity(
    @PrimaryKey
    val id: Int = SINGLETON_ID,
    val phase: String,
    val previousWorkspaceJson: String,
    val previousPreferencesJson: String,
    val targetPreferencesJson: String,
    val previousWidgetIdsCsv: String,
    val createdAtEpochMs: Long
) {
    companion object {
        const val SINGLETON_ID = 1
    }
}
