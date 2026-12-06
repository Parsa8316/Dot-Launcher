package com.example.data.backup

import com.example.data.workspace.RestorePageSpec
import com.example.model.LauncherPreferences

const val BACKUP_SCHEMA_VERSION = 1
const val MAX_BACKUP_SIZE_BYTES = 2 * 1024 * 1024 // 2 MB strict ceiling

enum class BackupErrorType {
    FILE_TOO_LARGE,
    INVALID_JSON,
    UNSUPPORTED_SCHEMA_VERSION,
    VALIDATION_FAILED,
    PERSISTENCE_ERROR,
    IO_ERROR
}

data class LauncherBackupPayload(
    val schemaVersion: Int = BACKUP_SCHEMA_VERSION,
    val appVersion: String = "1.5.1",
    val exportedAtEpochMs: Long = 0L,
    val preferences: LauncherPreferences,
    val pages: List<RestorePageSpec>
)

data class BackupRestoreSummary(
    val pageCount: Int,
    val restoredAppCount: Int,
    val restoredFolderCount: Int,
    val widgetPlaceholderCount: Int,
    val skippedMissingAppsCount: Int,
    val iconPackFallbackToDefault: Boolean
)

sealed interface BackupParseResult {
    data class Valid(val payload: LauncherBackupPayload) : BackupParseResult
    data class Invalid(val errorType: BackupErrorType, val detail: String) : BackupParseResult
}

sealed interface BackupRestoreResult {
    data class Success(
        val summary: BackupRestoreSummary,
        val previousWidgetIdsToRelease: List<Int>
    ) : BackupRestoreResult

    data class Failure(
        val errorType: BackupErrorType,
        val detail: String
    ) : BackupRestoreResult
}

/**
 * Outcome of startup check for an interrupted two-phase backup restore left behind
 * by process death between Room and DataStore commits.
 */
sealed interface RestoreRecoveryResult {
    data object NoPendingRecovery : RestoreRecoveryResult
    data object RolledBackInterruptedRestore : RestoreRecoveryResult
    data class RecoveryFailed(val detail: String) : RestoreRecoveryResult
}
