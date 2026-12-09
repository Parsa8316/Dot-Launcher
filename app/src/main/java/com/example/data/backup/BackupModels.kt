package com.example.data.backup

import com.example.data.workspace.RestorePageSpec
import com.example.model.LauncherPreferences

const val MIN_SUPPORTED_BACKUP_SCHEMA_VERSION = 1
const val BACKUP_SCHEMA_VERSION = 2
const val JOURNAL_SCHEMA_VERSION = 1
const val MAX_BACKUP_SIZE_BYTES = 2 * 1024 * 1024 // 2 MB strict ceiling

enum class BackupErrorType {
    FILE_TOO_LARGE,
    INVALID_JSON,
    UNSUPPORTED_SCHEMA_VERSION,
    VALIDATION_FAILED,
    PERSISTENCE_ERROR,
    IO_ERROR
}

enum class RecoveryFailureReason {
    JOURNAL_READ_FAILED,
    CORRUPTED_JOURNAL,
    UNSUPPORTED_JOURNAL_VERSION,
    DATASTORE_ROLLBACK_FAILED,
    ROOM_ROLLBACK_FAILED,
    BOTH_STORES_ROLLBACK_FAILED,
    VERIFICATION_FAILED,
    UNEXPECTED_ERROR
}

sealed interface StartupRecoveryState {
    data object Checking : StartupRecoveryState
    data object Ready : StartupRecoveryState
    data class Failed(
        val reason: RecoveryFailureReason,
        val isRetrying: Boolean = false
    ) : StartupRecoveryState
}

data class LauncherBackupPayload(
    val schemaVersion: Int = BACKUP_SCHEMA_VERSION,
    val appVersion: String = "2.0.1",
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
        val detail: String,
        val rollbackSucceeded: Boolean = true,
        val recoveryPending: Boolean = false,
        val failureReason: RecoveryFailureReason? = null
    ) : BackupRestoreResult
}

/**
 * Outcome of startup check for an interrupted two-phase backup restore left behind
 * by process death or a partial rollback failure between Room and DataStore commits.
 */
sealed interface RestoreRecoveryResult {
    data object NoPendingRecovery : RestoreRecoveryResult
    data object RolledBackInterruptedRestore : RestoreRecoveryResult
    data class RecoveryFailed(
        val detail: String,
        val reason: RecoveryFailureReason = RecoveryFailureReason.UNEXPECTED_ERROR,
        val journalPreserved: Boolean = true
    ) : RestoreRecoveryResult
}
