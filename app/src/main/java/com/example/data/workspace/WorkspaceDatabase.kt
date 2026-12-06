package com.example.data.workspace

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Local Room database for Dot Launcher's relational workspace state:
 * Home pages, ordered Home items (apps, folders, app widgets), and folder contents.
 *
 * Schema history:
 * - v1: Initial relational tables (`home_pages`, `workspace_items`, `folder_apps`).
 * - v2: Adds `widgetLabel` and `needsRebind` columns to `workspace_items` for
 *       resilient widget placeholder & backup restore handling.
 */
@Database(
    entities = [
        HomePageEntity::class,
        WorkspaceItemEntity::class,
        FolderAppEntity::class
    ],
    version = WorkspaceDatabase.SCHEMA_VERSION,
    exportSchema = false
)
abstract class WorkspaceDatabase : RoomDatabase() {
    abstract fun workspaceDao(): WorkspaceDao

    companion object {
        const val DATABASE_NAME = "dot_launcher_workspace.db"
        const val SCHEMA_VERSION = 2

        /**
         * Explicit forward migration from v1 to v2 preserving all existing pages,
         * folders, apps, and widget entries.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE workspace_items ADD COLUMN widgetLabel TEXT DEFAULT NULL"
                )
                db.execSQL(
                    "ALTER TABLE workspace_items ADD COLUMN needsRebind INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        @Volatile
        private var instance: WorkspaceDatabase? = null

        fun getInstance(context: Context): WorkspaceDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    WorkspaceDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
        }

        /** Creates an isolated in-memory Room instance for deterministic Robolectric tests. */
        fun createInMemory(context: Context): WorkspaceDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                WorkspaceDatabase::class.java
            )
                .allowMainThreadQueries()
                .addMigrations(MIGRATION_1_2)
                .build()
        }
    }
}
