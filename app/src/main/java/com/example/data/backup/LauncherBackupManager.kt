package com.example.data.backup

import android.appwidget.AppWidgetManager
import com.example.data.PreferencesBackupStore
import com.example.data.workspace.HomePageModel
import com.example.data.workspace.RestoreItemSpec
import com.example.data.workspace.RestoreJournalEntity
import com.example.data.workspace.RestoreJournalPhase
import com.example.data.workspace.RestorePageSpec
import com.example.data.workspace.WorkspaceItemModel
import com.example.data.workspace.WorkspaceItemType
import com.example.data.workspace.WorkspaceRepository
import com.example.data.workspace.WorkspaceSnapshot
import com.example.model.AccentPalette
import com.example.model.AnimationLevel
import com.example.model.DrawerLayoutMode
import com.example.model.HomeGestureAction
import com.example.model.IconSizeOption
import com.example.model.LauncherPreferences
import com.example.model.LauncherUiState
import com.example.model.SwipeDownAction
import com.example.model.ThemeMode
import com.example.model.toHomeGestureAction
import com.example.model.toLegacySwipeDownAction
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local Storage Access Framework (SAF) JSON backup & restore engine for Dot Launcher.
 *
 * Security & reliability invariants:
 * - Zero storage permissions required (uses SAF document URIs supplied by the user).
 * - Never exports notification data, cached bitmaps, APKs, or runtime widget host IDs.
 * - Strictly validates file size, JSON syntax, schema version, IDs, enums, and component keys
 *   BEFORE mutating any local database or DataStore state.
 * - Room (SQLite) and Jetpack DataStore (protobuf file) are independent persistence engines and
 *   do NOT provide a single cross-store ACID transaction. Instead, this manager implements a
 *   durable journal-based compensating transaction strategy (`restore_journal`):
 *     0. Verify no unresolved/corrupted `restore_journal` exists. If a valid pending journal
 *        exists from an earlier interruption, resolve it first; if recovery fails or the journal
 *        is corrupted/unsupported, abort without overwriting or deleting the journal.
 *     1. Capture exact pre-restore Room snapshot (including live bound `appWidgetId`s) and
 *        pre-restore DataStore preferences.
 *     2. Atomically replace the Room workspace and write the `ROOM_COMMITTED` rollback journal
 *        (schema-versioned via `journalSchemaVersion = 1`) in a single Room SQLite transaction.
 *     3. Apply restored preferences to DataStore and verify read-back.
 *     4. Clear `restore_journal` and verify it is cleared.
 *     5. Return obsolete `previousWidgetIdsToRelease` ONLY after Steps 2, 3, and 4 all succeed
 *        and are verified.
 * - Coordinated Rollback & Journal Preservation:
 *     - Rollback restores DataStore first, verifies DataStore read-back, and ONLY THEN restores
 *       Room and clears `restore_journal` inside a single verified Room transaction.
 *     - If DataStore rollback fails (or fails verification), `restore_journal` is NEVER cleared,
 *       rollback is explicitly reported as incomplete (`rollbackSucceeded = false`,
 *       `recoveryPending = true`), and original widget IDs are NOT released.
 *     - If Room rollback fails, SQLite rolls back the transaction, `restore_journal` remains
 *       intact, and failure is reported honestly.
 *     - Corrupted, incomplete, or unsupported journals are NEVER deleted automatically; they are
 *       preserved intact and block destructive startup/restore operations.
 *     - Retrying recovery is idempotent and never duplicates pages, folders, or apps.
 * - Restored widgets are always stored as unbound metadata placeholders (`needsRebind = true`).
 */
object LauncherBackupManager {

    private val COMPONENT_KEY_REGEX = Regex("""^[a-zA-Z0-9._-]+/[a-zA-Z0-9._$-]+$""")
    private val PACKAGE_NAME_REGEX = Regex("""^[a-zA-Z0-9._-]+$""")

    private sealed interface JournalValidationResult {
        data class Valid(
            val previousSnapshot: WorkspaceSnapshot,
            val previousPreferences: LauncherPreferences
        ) : JournalValidationResult

        data class Invalid(
            val reason: RecoveryFailureReason,
            val detail: String
        ) : JournalValidationResult
    }

    private sealed interface CoordinatedRollbackResult {
        data object VerifiedComplete : CoordinatedRollbackResult
        data class Incomplete(
            val reason: RecoveryFailureReason,
            val detail: String
        ) : CoordinatedRollbackResult
    }

    fun exportToJson(
        preferences: LauncherPreferences,
        workspace: WorkspaceSnapshot,
        appVersion: String = "2.0.2",
        exportedAtEpochMs: Long = System.currentTimeMillis()
    ): String {
        val root = JSONObject()
        root.put("schemaVersion", BACKUP_SCHEMA_VERSION)
        root.put("appVersion", appVersion)
        root.put("exportedAtEpochMs", exportedAtEpochMs)
        root.put("preferences", encodePreferences(preferences, includeInternalFields = false))

        val pagesArray = JSONArray()
        workspace.pages.forEachIndexed { pageIdx, page ->
            val itemsArray = JSONArray()
            page.items.forEachIndexed { itemIdx, item ->
                val itemObj = JSONObject().apply {
                    put("id", item.id)
                    put("sortOrder", itemIdx)
                    when (item) {
                        is WorkspaceItemModel.AppItem -> {
                            put("type", WorkspaceItemType.APP)
                            put("componentKey", item.componentKey)
                        }

                        is WorkspaceItemModel.FolderItem -> {
                            put("type", WorkspaceItemType.FOLDER)
                            put("name", item.name)
                            put("apps", JSONArray(item.appComponentKeys))
                        }

                        is WorkspaceItemModel.WidgetItem -> {
                            put("type", WorkspaceItemType.WIDGET)
                            // Export portable provider + layout metadata ONLY (never runtime widget IDs)
                            put("providerComponent", item.providerComponent)
                            put("label", item.label)
                            put("colSpan", item.colSpan)
                            put("rowSpan", item.rowSpan)
                        }
                    }
                }
                itemsArray.put(itemObj)
            }
            val pageObj = JSONObject().apply {
                put("id", page.id)
                put("title", page.title)
                put("sortOrder", pageIdx)
                put("items", itemsArray)
            }
            pagesArray.put(pageObj)
        }
        root.put("pages", pagesArray)

        return root.toString(2)
    }

    fun parseAndValidate(rawJson: String): BackupParseResult {
        val rawBytes = rawJson.toByteArray(Charsets.UTF_8)
        if (rawBytes.size > MAX_BACKUP_SIZE_BYTES) {
            return BackupParseResult.Invalid(
                BackupErrorType.FILE_TOO_LARGE,
                "Backup file exceeds maximum supported size (${MAX_BACKUP_SIZE_BYTES / (1024 * 1024)} MB)."
            )
        }
        if (rawJson.isBlank()) {
            return BackupParseResult.Invalid(BackupErrorType.INVALID_JSON, "Backup file is empty.")
        }

        val root = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return BackupParseResult.Invalid(
                BackupErrorType.INVALID_JSON,
                "Malformed backup JSON."
            )
        }

        if (!root.has("schemaVersion") || root.isNull("schemaVersion")) {
            return BackupParseResult.Invalid(
                BackupErrorType.VALIDATION_FAILED,
                "Missing schemaVersion."
            )
        }
        val schemaVersion = readExactInt(root, "schemaVersion")
            ?: return BackupParseResult.Invalid(
                BackupErrorType.VALIDATION_FAILED,
                "Invalid schemaVersion type."
            )
        if (schemaVersion !in MIN_SUPPORTED_BACKUP_SCHEMA_VERSION..BACKUP_SCHEMA_VERSION) {
            return BackupParseResult.Invalid(
                BackupErrorType.UNSUPPORTED_SCHEMA_VERSION,
                "Unsupported backup schema version: $schemaVersion."
            )
        }

        val prefsObj = root.optJSONObject("preferences")
            ?: return BackupParseResult.Invalid(
                BackupErrorType.VALIDATION_FAILED,
                "Missing preferences section."
            )
        val pagesArray = root.optJSONArray("pages")
            ?: return BackupParseResult.Invalid(
                BackupErrorType.VALIDATION_FAILED,
                "Missing pages array."
            )

        if (pagesArray.length() == 0 || pagesArray.length() > WorkspaceRepository.MAX_PAGES) {
            return BackupParseResult.Invalid(
                BackupErrorType.VALIDATION_FAILED,
                "Pages count must be between 1 and ${WorkspaceRepository.MAX_PAGES}."
            )
        }

        val preferences = parsePreferences(
            obj = prefsObj,
            allowInternalFields = false,
            requireStrictJournalFields = false
        )
            ?: return BackupParseResult.Invalid(
                BackupErrorType.VALIDATION_FAILED,
                "Invalid or corrupted preference values."
            )

        val seenPageIds = HashSet<Long>()
        val seenItemIds = HashSet<Long>()
        val parsedPages = mutableListOf<RestorePageSpec>()

        for (p in 0 until pagesArray.length()) {
            val pageObj = pagesArray.optJSONObject(p)
                ?: return BackupParseResult.Invalid(
                    BackupErrorType.VALIDATION_FAILED,
                    "Page entry at index $p is not a JSON object."
                )

            if (pageObj.has("id") && !pageObj.isNull("id")) {
                val pageId = readExactLong(pageObj, "id")
                if (pageId == null || !seenPageIds.add(pageId)) {
                    return BackupParseResult.Invalid(
                        BackupErrorType.VALIDATION_FAILED,
                        "Duplicate or invalid page ID at index $p."
                    )
                }
            }

            val title = readString(pageObj, "title")?.trim().orEmpty()
            if (title.isEmpty() || title.length > 64) {
                return BackupParseResult.Invalid(
                    BackupErrorType.VALIDATION_FAILED,
                    "Invalid page title at index $p."
                )
            }

            val itemsArray = pageObj.optJSONArray("items")
                ?: return BackupParseResult.Invalid(
                    BackupErrorType.VALIDATION_FAILED,
                    "Missing items array on page $p."
                )
            if (itemsArray.length() > WorkspaceRepository.MAX_ITEMS_PER_PAGE) {
                return BackupParseResult.Invalid(
                    BackupErrorType.VALIDATION_FAILED,
                    "Page $p exceeds maximum item count."
                )
            }

            val parsedItems = mutableListOf<RestoreItemSpec>()
            for (i in 0 until itemsArray.length()) {
                val itemObj = itemsArray.optJSONObject(i)
                    ?: return BackupParseResult.Invalid(
                        BackupErrorType.VALIDATION_FAILED,
                        "Item at page $p index $i is not an object."
                    )

                if (itemObj.has("id") && !itemObj.isNull("id")) {
                    val itemId = readExactLong(itemObj, "id")
                    if (itemId == null || !seenItemIds.add(itemId)) {
                        return BackupParseResult.Invalid(
                            BackupErrorType.VALIDATION_FAILED,
                            "Duplicate or invalid item ID at page $p index $i."
                        )
                    }
                }

                when (val type = readString(itemObj, "type").orEmpty()) {
                    WorkspaceItemType.APP -> {
                        val comp = readString(itemObj, "componentKey")?.trim().orEmpty()
                        if (!isValidComponentKey(comp)) {
                            return BackupParseResult.Invalid(
                                BackupErrorType.VALIDATION_FAILED,
                                "Invalid app componentKey at page $p index $i."
                            )
                        }
                        parsedItems += RestoreItemSpec.App(comp)
                    }

                    WorkspaceItemType.FOLDER -> {
                        val folderName = readString(itemObj, "name")?.trim().orEmpty()
                        if (folderName.isEmpty() || folderName.length > 64) {
                            return BackupParseResult.Invalid(
                                BackupErrorType.VALIDATION_FAILED,
                                "Invalid folder name on page $p."
                            )
                        }
                        val appsArr = itemObj.optJSONArray("apps")
                            ?: return BackupParseResult.Invalid(
                                BackupErrorType.VALIDATION_FAILED,
                                "Missing folder apps array."
                            )
                        if (appsArr.length() > WorkspaceRepository.MAX_APPS_PER_FOLDER) {
                            return BackupParseResult.Invalid(
                                BackupErrorType.VALIDATION_FAILED,
                                "Folder on page $p exceeds maximum app limit."
                            )
                        }
                        val folderKeys = mutableListOf<String>()
                        for (a in 0 until appsArr.length()) {
                            val rawElem = appsArr.opt(a)
                            val appKey = (rawElem as? String)?.trim().orEmpty()
                            if (!isValidComponentKey(appKey)) {
                                return BackupParseResult.Invalid(
                                    BackupErrorType.VALIDATION_FAILED,
                                    "Invalid componentKey inside folder on page $p."
                                )
                            }
                            folderKeys += appKey
                        }
                        parsedItems += RestoreItemSpec.Folder(
                            name = folderName,
                            appComponentKeys = folderKeys
                        )
                    }

                    WorkspaceItemType.WIDGET -> {
                        val provider = readString(itemObj, "providerComponent")?.trim().orEmpty()
                        if (!isValidComponentKey(provider)) {
                            return BackupParseResult.Invalid(
                                BackupErrorType.VALIDATION_FAILED,
                                "Invalid widget providerComponent on page $p."
                            )
                        }
                        val label = readString(itemObj, "label")?.trim().orEmpty().take(64)
                        val colSpan = readExactInt(itemObj, "colSpan") ?: -1
                        val rowSpan = readExactInt(itemObj, "rowSpan") ?: -1
                        if (colSpan !in 1..5 || rowSpan !in 1..5) {
                            return BackupParseResult.Invalid(
                                BackupErrorType.VALIDATION_FAILED,
                                "Widget span out of valid range (1..5)."
                            )
                        }
                        parsedItems += RestoreItemSpec.Widget(
                            providerComponent = provider,
                            label = label,
                            colSpan = colSpan,
                            rowSpan = rowSpan
                        )
                    }

                    else -> return BackupParseResult.Invalid(
                        BackupErrorType.VALIDATION_FAILED,
                        "Unknown workspace item type at page $p index $i."
                    )
                }
            }

            parsedPages += RestorePageSpec(title = title, items = parsedItems)
        }

        return BackupParseResult.Valid(
            LauncherBackupPayload(
                schemaVersion = schemaVersion,
                appVersion = readString(root, "appVersion") ?: "2.0.2",
                exportedAtEpochMs = readExactLong(root, "exportedAtEpochMs") ?: 0L,
                preferences = preferences,
                pages = parsedPages
            )
        )
    }

    /**
     * Validates and performs a coordinated, journal-backed restore across Room and DataStore.
     *
     * Guarantees:
     * - Existing pending/corrupted journals are never silently overwritten. A valid pending journal
     *   is recovered first; a corrupted/unrecoverable journal aborts the restore immediately.
     * - Existing state and bound widget IDs are untouched if validation or Phase 1 (Room) fails.
     * - If Phase 2 (DataStore) or Phase 3 (journal finalization) fails after Room commits,
     *   coordinated rollback attempts to restore and verify BOTH DataStore and Room.
     * - The restore journal is NEVER cleared unless BOTH DataStore and Room rollback succeed and
     *   pass verification. If rollback fails in either store, the journal remains intact and the
     *   returned [BackupRestoreResult.Failure] explicitly sets `rollbackSucceeded = false` and
     *   `recoveryPending = true`.
     * - Callers must only release [BackupRestoreResult.Success.previousWidgetIdsToRelease] when
     *   this function returns [BackupRestoreResult.Success].
     */
    suspend fun restoreFromJson(
        rawJson: String,
        installedComponentKeys: Set<String>,
        isIconPackInstalled: (String) -> Boolean,
        workspaceRepository: WorkspaceRepository,
        preferencesRepository: PreferencesBackupStore
    ): BackupRestoreResult {
        val parsed = when (val result = parseAndValidate(rawJson)) {
            is BackupParseResult.Invalid -> {
                return BackupRestoreResult.Failure(
                    errorType = result.errorType,
                    detail = result.detail,
                    rollbackSucceeded = true,
                    recoveryPending = false
                )
            }

            is BackupParseResult.Valid -> result.payload
        }

        // Phase 0a: Inspect existing restore_journal BEFORE mutating anything.
        // Never overwrite an existing corrupted or unresolved journal with a new restore.
        val existingJournal = try {
            workspaceRepository.getRestoreJournal()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return BackupRestoreResult.Failure(
                errorType = BackupErrorType.PERSISTENCE_ERROR,
                detail = safeDiagnostic("journal_precheck", t),
                rollbackSucceeded = false,
                recoveryPending = true,
                failureReason = RecoveryFailureReason.JOURNAL_READ_FAILED
            )
        }

        if (existingJournal != null) {
            when (
                val recovery = recoverInterruptedRestoreIfNeeded(
                    workspaceRepository = workspaceRepository,
                    preferencesRepository = preferencesRepository
                )
            ) {
                RestoreRecoveryResult.NoPendingRecovery,
                RestoreRecoveryResult.RolledBackInterruptedRestore -> {
                    // Pending valid journal was cleanly rolled back and verified; safe to proceed.
                }

                is RestoreRecoveryResult.RecoveryFailed -> {
                    return BackupRestoreResult.Failure(
                        errorType = BackupErrorType.PERSISTENCE_ERROR,
                        detail = "Existing restore journal could not be resolved; restore aborted to preserve recovery data (${recovery.detail}).",
                        rollbackSucceeded = false,
                        recoveryPending = true,
                        failureReason = recovery.reason
                    )
                }
            }
        }

        var skippedMissingApps = 0
        var restoredApps = 0
        var restoredFolders = 0
        var widgetPlaceholders = 0

        val filteredDock = parsed.preferences.dockComponents.filter { key ->
            val present = key in installedComponentKeys
            if (!present) skippedMissingApps++
            present
        }
        val dockSet = filteredDock.toSet()

        val filteredPages = parsed.pages.map { page ->
            val filteredItems = mutableListOf<RestoreItemSpec>()
            page.items.forEach { item ->
                when (item) {
                    is RestoreItemSpec.App -> {
                        if (item.componentKey in installedComponentKeys && item.componentKey !in dockSet) {
                            filteredItems += item
                            restoredApps++
                        } else if (item.componentKey !in installedComponentKeys) {
                            skippedMissingApps++
                        }
                    }

                    is RestoreItemSpec.Folder -> {
                        val validMembers = item.appComponentKeys.filter { key ->
                            val present = key in installedComponentKeys && key !in dockSet
                            if (key !in installedComponentKeys) skippedMissingApps++
                            present
                        }
                        filteredItems += RestoreItemSpec.Folder(
                            name = item.name,
                            appComponentKeys = validMembers
                        )
                        restoredFolders++
                        restoredApps += validMembers.size
                    }

                    is RestoreItemSpec.Widget -> {
                        filteredItems += item
                        widgetPlaceholders++
                    }
                }
            }
            RestorePageSpec(title = page.title, items = filteredItems)
        }

        val requestedPack = parsed.preferences.selectedIconPackPackage
        val iconPackFallback = requestedPack != null && !isIconPackInstalled(requestedPack)
        val filteredFavorites = parsed.preferences.favoriteDrawerComponents
            .filter { it in installedComponentKeys }
            .distinct()
            .take(LauncherUiState.MAX_DRAWER_FAVORITES)
        val effectivePrefs = parsed.preferences.copy(
            dockComponents = filteredDock,
            favoriteDrawerComponents = filteredFavorites,
            swipeUpAppComponent = parsed.preferences.swipeUpAppComponent?.takeIf { it in installedComponentKeys },
            swipeDownAppComponent = parsed.preferences.swipeDownAppComponent?.takeIf { it in installedComponentKeys },
            doubleTapAppComponent = parsed.preferences.doubleTapAppComponent?.takeIf { it in installedComponentKeys },
            selectedIconPackPackage = if (iconPackFallback) null else requestedPack,
            hasInitializedDefaults = true
        )

        // Phase 0b: Capture exact before-images from both persistence stores before any mutation.
        val previousSnapshot: WorkspaceSnapshot
        val previousPrefs: LauncherPreferences
        try {
            previousSnapshot = workspaceRepository.getSnapshot()
            previousPrefs = preferencesRepository.readCurrentPreferences()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return BackupRestoreResult.Failure(
                errorType = BackupErrorType.PERSISTENCE_ERROR,
                detail = safeDiagnostic("pre_restore_snapshot", t),
                rollbackSucceeded = true,
                recoveryPending = false
            )
        }

        val previousWorkspaceJson = encodeExactSnapshot(previousSnapshot)
        val previousPreferencesJson = encodePreferences(
            preferences = previousPrefs,
            includeInternalFields = true
        ).toString()

        // Phase 1: Atomically replace Room workspace + persist durable rollback journal in one transaction.
        val commitResult = try {
            workspaceRepository.applyRestoreWithJournal(filteredPages) { firstPageId, prevWidgetIds ->
                val targetPrefsWithPage = effectivePrefs.copy(activeHomePageId = firstPageId)
                RestoreJournalEntity(
                    id = RestoreJournalEntity.SINGLETON_ID,
                    phase = RestoreJournalPhase.ROOM_COMMITTED,
                    previousWorkspaceJson = previousWorkspaceJson,
                    previousPreferencesJson = previousPreferencesJson,
                    targetPreferencesJson = encodePreferences(
                        preferences = targetPrefsWithPage,
                        includeInternalFields = true
                    ).toString(),
                    previousWidgetIdsCsv = prevWidgetIds.joinToString(","),
                    createdAtEpochMs = System.currentTimeMillis()
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            // Room transaction rolled back automatically; DataStore and old widget IDs were never touched.
            return BackupRestoreResult.Failure(
                errorType = BackupErrorType.PERSISTENCE_ERROR,
                detail = safeDiagnostic("phase1_room_commit", t),
                rollbackSucceeded = true,
                recoveryPending = false
            )
        }

        val firstPageId = commitResult.newSnapshot.pages.firstOrNull()?.id ?: -1L
        val expectedRestoredPrefs = effectivePrefs.copy(activeHomePageId = firstPageId)

        // Phase 2: Commit preferences to DataStore and verify read-back.
        // On cancellation, leave restore_journal intact for deterministic startup recovery.
        // On failure, run verified coordinated rollback; NEVER clear restore_journal unless
        // both DataStore and Room rollback succeed and verify.
        try {
            preferencesRepository.applyRestoredPreferences(effectivePrefs, firstPageId)
            val verifiedPrefs = preferencesRepository.readCurrentPreferences()
            if (!preferencesEquivalent(verifiedPrefs, expectedRestoredPrefs)) {
                throw IllegalStateException("Preferences verification mismatch after restore")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (phase2Error: Throwable) {
            val originalErrorDetail = safeDiagnostic("phase2_datastore_commit", phase2Error)
            return when (
                val rollback = executeCoordinatedRollback(
                    previousSnapshot = previousSnapshot,
                    previousPrefs = previousPrefs,
                    workspaceRepository = workspaceRepository,
                    preferencesRepository = preferencesRepository
                )
            ) {
                CoordinatedRollbackResult.VerifiedComplete -> BackupRestoreResult.Failure(
                    errorType = BackupErrorType.PERSISTENCE_ERROR,
                    detail = "Restore failed ($originalErrorDetail); previous workspace and preferences were verified and rolled back.",
                    rollbackSucceeded = true,
                    recoveryPending = false
                )

                is CoordinatedRollbackResult.Incomplete -> BackupRestoreResult.Failure(
                    errorType = BackupErrorType.PERSISTENCE_ERROR,
                    detail = "Restore failed ($originalErrorDetail); rollback incomplete (${rollback.detail}). Recovery journal preserved.",
                    rollbackSucceeded = false,
                    recoveryPending = true,
                    failureReason = rollback.reason
                )
            }
        }

        // Phase 3: Finalize by clearing the durable rollback journal and verifying cleanup.
        try {
            workspaceRepository.clearRestoreJournal()
            if (workspaceRepository.getRestoreJournal() != null) {
                throw IllegalStateException("Restore journal remained present after clear")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (phase3Error: Throwable) {
            val originalErrorDetail = safeDiagnostic("phase3_journal_clear", phase3Error)
            return when (
                val rollback = executeCoordinatedRollback(
                    previousSnapshot = previousSnapshot,
                    previousPrefs = previousPrefs,
                    workspaceRepository = workspaceRepository,
                    preferencesRepository = preferencesRepository
                )
            ) {
                CoordinatedRollbackResult.VerifiedComplete -> BackupRestoreResult.Failure(
                    errorType = BackupErrorType.PERSISTENCE_ERROR,
                    detail = "Journal finalization failed ($originalErrorDetail); previous workspace and preferences were verified and rolled back.",
                    rollbackSucceeded = true,
                    recoveryPending = false
                )

                is CoordinatedRollbackResult.Incomplete -> BackupRestoreResult.Failure(
                    errorType = BackupErrorType.PERSISTENCE_ERROR,
                    detail = "Journal finalization failed ($originalErrorDetail); rollback incomplete (${rollback.detail}). Recovery journal preserved.",
                    rollbackSucceeded = false,
                    recoveryPending = true,
                    failureReason = rollback.reason
                )
            }
        }

        // Phase 4: Both stores committed, verified, and journal finalized — safe to release old widget IDs.
        return BackupRestoreResult.Success(
            summary = BackupRestoreSummary(
                pageCount = commitResult.newSnapshot.pages.size,
                restoredAppCount = restoredApps,
                restoredFolderCount = restoredFolders,
                widgetPlaceholderCount = widgetPlaceholders,
                skippedMissingAppsCount = skippedMissingApps,
                iconPackFallbackToDefault = iconPackFallback
            ),
            previousWidgetIdsToRelease = commitResult.previousWidgetIds
        )
    }

    /**
     * Checks on startup (or retry) for an uncommitted `restore_journal` entry left behind by
     * process death or partial rollback failure.
     *
     * Guarantees:
     * - Strictly validates journal schema version, phase, IDs, workspace consistency, and
     *   preferences before mutating either store.
     * - NEVER deletes a corrupted, incomplete, or unsupported journal; preserves it intact and
     *   returns [RestoreRecoveryResult.RecoveryFailed].
     * - Restores and verifies DataStore FIRST, and ONLY THEN restores Room and clears the journal
     *   atomically inside Room's transaction.
     * - Safe and idempotent to retry any number of times without duplicating apps, folders, or pages.
     */
    suspend fun recoverInterruptedRestoreIfNeeded(
        workspaceRepository: WorkspaceRepository,
        preferencesRepository: PreferencesBackupStore
    ): RestoreRecoveryResult {
        val journal = try {
            workspaceRepository.getRestoreJournal()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return RestoreRecoveryResult.RecoveryFailed(
                detail = safeDiagnostic("journal_read", t),
                reason = RecoveryFailureReason.JOURNAL_READ_FAILED,
                journalPreserved = true
            )
        } ?: return RestoreRecoveryResult.NoPendingRecovery

        val validated = when (val validation = parseAndValidateJournal(journal)) {
            is JournalValidationResult.Invalid -> {
                // CRITICAL: Never delete a corrupted or unsupported journal automatically.
                return RestoreRecoveryResult.RecoveryFailed(
                    detail = validation.detail,
                    reason = validation.reason,
                    journalPreserved = true
                )
            }

            is JournalValidationResult.Valid -> validation
        }

        return when (
            val rollback = executeCoordinatedRollback(
                previousSnapshot = validated.previousSnapshot,
                previousPrefs = validated.previousPreferences,
                workspaceRepository = workspaceRepository,
                preferencesRepository = preferencesRepository
            )
        ) {
            CoordinatedRollbackResult.VerifiedComplete ->
                RestoreRecoveryResult.RolledBackInterruptedRestore

            is CoordinatedRollbackResult.Incomplete ->
                RestoreRecoveryResult.RecoveryFailed(
                    detail = rollback.detail,
                    reason = rollback.reason,
                    journalPreserved = true
                )
        }
    }

    /**
     * Coordinated, verified rollback across DataStore and Room.
     *
     * Ordering & journal-preservation guarantee:
     * 1. Attempt DataStore rollback to [previousPrefs] and verify read-back matches expected
     *    preferences. Track outcome explicitly without swallowing errors.
     * 2. Attempt Room rollback to [previousSnapshot] passing `clearJournal = dataStoreRestored`:
     *    - If DataStore succeeded and verified, Room restores the exact workspace, verifies
     *      in-transaction row equivalence, and clears `restore_journal` in one SQLite transaction.
     *    - If DataStore failed, Room still attempts to restore the previous workspace while
     *      keeping `restore_journal` strictly intact (`clearJournal = false`).
     * 3. Verify post-commit Room snapshot equivalence (and journal removal when DataStore succeeded).
     * 4. Report [CoordinatedRollbackResult.VerifiedComplete] ONLY when BOTH stores succeeded,
     *    passed verification, and `restore_journal` was confirmed cleared. Otherwise return
     *    [CoordinatedRollbackResult.Incomplete] with exact reason (`DATASTORE_ROLLBACK_FAILED`,
     *    `ROOM_ROLLBACK_FAILED`, `BOTH_STORES_ROLLBACK_FAILED`, or `VERIFICATION_FAILED`) while
     *    keeping `restore_journal` preserved for retry.
     */
    private suspend fun executeCoordinatedRollback(
        previousSnapshot: WorkspaceSnapshot,
        previousPrefs: LauncherPreferences,
        workspaceRepository: WorkspaceRepository,
        preferencesRepository: PreferencesBackupStore
    ): CoordinatedRollbackResult {
        // Step 1: Restore and verify DataStore BEFORE deciding whether restore_journal may be cleared.
        var dataStoreRestored = false
        var dataStoreFailureReason = RecoveryFailureReason.DATASTORE_ROLLBACK_FAILED
        var dataStoreErrorDetail: String? = null
        try {
            preferencesRepository.applyRestoredPreferences(
                restored = previousPrefs,
                firstPageId = previousPrefs.activeHomePageId
            )
            val verifiedPrefs = preferencesRepository.readCurrentPreferences()
            if (preferencesEquivalent(verifiedPrefs, previousPrefs)) {
                dataStoreRestored = true
            } else {
                dataStoreFailureReason = RecoveryFailureReason.VERIFICATION_FAILED
                dataStoreErrorDetail = "datastore_rollback_verification_mismatch"
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            dataStoreFailureReason = RecoveryFailureReason.DATASTORE_ROLLBACK_FAILED
            dataStoreErrorDetail = safeDiagnostic("datastore_rollback", t)
        }

        // Step 2: Restore Room. Clear restore_journal ONLY if DataStore rollback succeeded & verified.
        var roomRestored = false
        var roomFailureReason = RecoveryFailureReason.ROOM_ROLLBACK_FAILED
        var roomErrorDetail: String? = null
        try {
            workspaceRepository.rollbackRestoreToSnapshot(
                snapshot = previousSnapshot,
                clearJournal = dataStoreRestored
            )
            val verifiedSnapshot = workspaceRepository.getSnapshot()
            if (!snapshotsEquivalent(verifiedSnapshot, previousSnapshot)) {
                roomFailureReason = RecoveryFailureReason.VERIFICATION_FAILED
                roomErrorDetail = "room_rollback_verification_mismatch"
            } else if (dataStoreRestored && workspaceRepository.getRestoreJournal() != null) {
                roomFailureReason = RecoveryFailureReason.ROOM_ROLLBACK_FAILED
                roomErrorDetail = "restore_journal_not_cleared"
            } else {
                roomRestored = true
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            roomFailureReason = RecoveryFailureReason.ROOM_ROLLBACK_FAILED
            roomErrorDetail = safeDiagnostic("room_rollback", t)
        }

        return when {
            dataStoreRestored && roomRestored ->
                CoordinatedRollbackResult.VerifiedComplete

            !dataStoreRestored && !roomRestored ->
                CoordinatedRollbackResult.Incomplete(
                    reason = RecoveryFailureReason.BOTH_STORES_ROLLBACK_FAILED,
                    detail = "${dataStoreErrorDetail ?: "datastore_rollback_failed"}; ${roomErrorDetail ?: "room_rollback_failed"}"
                )

            !dataStoreRestored ->
                CoordinatedRollbackResult.Incomplete(
                    reason = dataStoreFailureReason,
                    detail = "${dataStoreErrorDetail ?: "datastore_rollback_failed"}; room_rollback: restored_journal_preserved"
                )

            else ->
                CoordinatedRollbackResult.Incomplete(
                    reason = roomFailureReason,
                    detail = roomErrorDetail ?: "room_rollback_failed"
                )
        }
    }

    private fun parseAndValidateJournal(journal: RestoreJournalEntity): JournalValidationResult {
        if (journal.id != RestoreJournalEntity.SINGLETON_ID) {
            return JournalValidationResult.Invalid(
                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                detail = "Invalid restore journal singleton ID."
            )
        }

        if (journal.phase.isBlank()) {
            return JournalValidationResult.Invalid(
                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                detail = "Missing restore journal phase."
            )
        }
        if (journal.phase != RestoreJournalPhase.ROOM_COMMITTED) {
            return JournalValidationResult.Invalid(
                reason = RecoveryFailureReason.UNSUPPORTED_JOURNAL_VERSION,
                detail = "Unsupported restore journal phase."
            )
        }

        if (journal.previousWidgetIdsCsv.isNotBlank()) {
            val tokens = journal.previousWidgetIdsCsv.split(",")
            for (rawToken in tokens) {
                val parsedId = rawToken.trim().toIntOrNull()
                if (parsedId == null || parsedId <= 0 || parsedId == AppWidgetManager.INVALID_APPWIDGET_ID) {
                    return JournalValidationResult.Invalid(
                        reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                        detail = "Invalid widget ID list in restore journal."
                    )
                }
            }
        }

        val workspaceResult = parseStrictJournalSnapshot(journal.previousWorkspaceJson)
        val previousSnapshot = when (workspaceResult) {
            is SnapshotValidationResult.Invalid -> {
                return JournalValidationResult.Invalid(
                    reason = workspaceResult.reason,
                    detail = workspaceResult.detail
                )
            }

            is SnapshotValidationResult.Valid -> workspaceResult.snapshot
        }

        val prefsResult = parseStrictJournalPreferences(
            rawJson = journal.previousPreferencesJson,
            snapshot = previousSnapshot
        )
        val previousPrefs = when (prefsResult) {
            is PreferencesValidationResult.Invalid -> {
                return JournalValidationResult.Invalid(
                    reason = prefsResult.reason,
                    detail = prefsResult.detail
                )
            }

            is PreferencesValidationResult.Valid -> prefsResult.preferences
        }

        return JournalValidationResult.Valid(
            previousSnapshot = previousSnapshot,
            previousPreferences = previousPrefs
        )
    }

    private sealed interface SnapshotValidationResult {
        data class Valid(val snapshot: WorkspaceSnapshot) : SnapshotValidationResult
        data class Invalid(val reason: RecoveryFailureReason, val detail: String) : SnapshotValidationResult
    }

    private sealed interface PreferencesValidationResult {
        data class Valid(val preferences: LauncherPreferences) : PreferencesValidationResult
        data class Invalid(val reason: RecoveryFailureReason, val detail: String) : PreferencesValidationResult
    }

    /**
     * Explicit, non-destructive validation and in-memory compatibility normalization for journal
     * workspace snapshots.
     *
     * Supports:
     * - Current schema: `"journalSchemaVersion": 1`
     * - Legacy v1.5.1 journals: missing `"journalSchemaVersion"` key, explicitly adapted in memory
     *   without modifying the persisted database row, while enforcing all strict structural checks.
     */
    private fun parseStrictJournalSnapshot(rawJson: String): SnapshotValidationResult {
        if (rawJson.isBlank() || rawJson.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_SIZE_BYTES) {
            return SnapshotValidationResult.Invalid(
                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                detail = "Restore journal workspace payload is empty or oversized."
            )
        }

        val root = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return SnapshotValidationResult.Invalid(
                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                detail = "Restore journal workspace JSON is malformed."
            )
        }

        // Explicit schema version check (non-destructive legacy v1.5.1 compatibility if absent)
        if (root.has("journalSchemaVersion")) {
            if (root.isNull("journalSchemaVersion")) {
                return SnapshotValidationResult.Invalid(
                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                    detail = "Restore journal schema version is null."
                )
            }
            val version = readExactInt(root, "journalSchemaVersion")
                ?: return SnapshotValidationResult.Invalid(
                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                    detail = "Restore journal schema version has invalid type."
                )
            if (version != JOURNAL_SCHEMA_VERSION) {
                return SnapshotValidationResult.Invalid(
                    reason = RecoveryFailureReason.UNSUPPORTED_JOURNAL_VERSION,
                    detail = "Unsupported restore journal schema version: $version."
                )
            }
        }

        val pagesArr = root.optJSONArray("pages")
            ?: return SnapshotValidationResult.Invalid(
                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                detail = "Restore journal workspace is missing pages array."
            )
        if (pagesArr.length() > WorkspaceRepository.MAX_PAGES) {
            return SnapshotValidationResult.Invalid(
                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                detail = "Restore journal exceeds maximum page count."
            )
        }

        val seenPageIds = HashSet<Long>()
        val seenItemIds = HashSet<Long>()
        val seenComponents = HashSet<String>()
        val pages = mutableListOf<HomePageModel>()

        for (p in 0 until pagesArr.length()) {
            val pageObj = pagesArr.optJSONObject(p)
                ?: return SnapshotValidationResult.Invalid(
                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                    detail = "Restore journal page entry is not an object."
                )

            val pageId = readExactLong(pageObj, "id")
            if (pageId == null || pageId <= 0L || !seenPageIds.add(pageId)) {
                return SnapshotValidationResult.Invalid(
                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                    detail = "Restore journal has missing, non-positive, or duplicate page ID."
                )
            }

            val title = readString(pageObj, "title")?.trim().orEmpty()
            if (title.isEmpty() || title.length > 64) {
                return SnapshotValidationResult.Invalid(
                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                    detail = "Restore journal page has missing or invalid title."
                )
            }

            val sortOrder = readExactInt(pageObj, "sortOrder")
            if (sortOrder == null || sortOrder < 0) {
                return SnapshotValidationResult.Invalid(
                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                    detail = "Restore journal page has missing or invalid sortOrder."
                )
            }

            val itemsArr = pageObj.optJSONArray("items")
                ?: return SnapshotValidationResult.Invalid(
                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                    detail = "Restore journal page is missing items array."
                )
            if (itemsArr.length() > WorkspaceRepository.MAX_ITEMS_PER_PAGE) {
                return SnapshotValidationResult.Invalid(
                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                    detail = "Restore journal page exceeds maximum item count."
                )
            }

            val items = mutableListOf<WorkspaceItemModel>()
            for (i in 0 until itemsArr.length()) {
                val itemObj = itemsArr.optJSONObject(i)
                    ?: return SnapshotValidationResult.Invalid(
                        reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                        detail = "Restore journal item entry is not an object."
                    )

                val itemId = readExactLong(itemObj, "id")
                if (itemId == null || itemId <= 0L || !seenItemIds.add(itemId)) {
                    return SnapshotValidationResult.Invalid(
                        reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                        detail = "Restore journal has missing, non-positive, or duplicate item ID."
                    )
                }

                val itemOrder = readExactInt(itemObj, "sortOrder")
                if (itemOrder == null || itemOrder < 0) {
                    return SnapshotValidationResult.Invalid(
                        reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                        detail = "Restore journal item has missing or invalid sortOrder."
                    )
                }

                when (readString(itemObj, "type")) {
                    WorkspaceItemType.APP -> {
                        val comp = readString(itemObj, "componentKey")?.trim().orEmpty()
                        if (!isValidComponentKey(comp) || !seenComponents.add(comp)) {
                            return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal has invalid or duplicate app componentKey."
                            )
                        }
                        items += WorkspaceItemModel.AppItem(
                            id = itemId,
                            pageId = pageId,
                            sortOrder = itemOrder,
                            componentKey = comp
                        )
                    }

                    WorkspaceItemType.FOLDER -> {
                        val folderName = readString(itemObj, "name")?.trim().orEmpty()
                        if (folderName.isEmpty() || folderName.length > 64) {
                            return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal folder has missing or invalid name."
                            )
                        }
                        val appsArr = itemObj.optJSONArray("apps")
                            ?: return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal folder is missing apps array."
                            )
                        if (appsArr.length() > WorkspaceRepository.MAX_APPS_PER_FOLDER) {
                            return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal folder exceeds maximum app count."
                            )
                        }
                        val members = mutableListOf<String>()
                        for (a in 0 until appsArr.length()) {
                            val key = (appsArr.opt(a) as? String)?.trim().orEmpty()
                            if (!isValidComponentKey(key) || !seenComponents.add(key)) {
                                return SnapshotValidationResult.Invalid(
                                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                    detail = "Restore journal folder has invalid or duplicate componentKey."
                                )
                            }
                            members += key
                        }
                        items += WorkspaceItemModel.FolderItem(
                            id = itemId,
                            pageId = pageId,
                            sortOrder = itemOrder,
                            name = folderName,
                            appComponentKeys = members
                        )
                    }

                    WorkspaceItemType.WIDGET -> {
                        val provider = readString(itemObj, "providerComponent")?.trim().orEmpty()
                        if (!isValidComponentKey(provider)) {
                            return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal widget has invalid providerComponent."
                            )
                        }
                        val appWidgetId = readExactInt(itemObj, "appWidgetId")
                            ?: return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal widget is missing appWidgetId."
                            )
                        val label = readString(itemObj, "label")
                            ?: return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal widget is missing label."
                            )
                        if (label.length > 64) {
                            return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal widget label exceeds max length."
                            )
                        }
                        val colSpan = readExactInt(itemObj, "colSpan")
                        val rowSpan = readExactInt(itemObj, "rowSpan")
                        if (colSpan == null || rowSpan == null || colSpan !in 1..5 || rowSpan !in 1..5) {
                            return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal widget span is missing or out of range."
                            )
                        }
                        val needsRebind = readBoolean(itemObj, "needsRebind")
                            ?: return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal widget is missing needsRebind flag."
                            )
                        if (appWidgetId < 0 || (!needsRebind && appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID)) {
                            return SnapshotValidationResult.Invalid(
                                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                                detail = "Restore journal widget has inconsistent appWidgetId and needsRebind state."
                            )
                        }
                        items += WorkspaceItemModel.WidgetItem(
                            id = itemId,
                            pageId = pageId,
                            sortOrder = itemOrder,
                            appWidgetId = appWidgetId,
                            providerComponent = provider,
                            label = label,
                            colSpan = colSpan,
                            rowSpan = rowSpan,
                            needsRebind = needsRebind
                        )
                    }

                    else -> return SnapshotValidationResult.Invalid(
                        reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                        detail = "Restore journal contains unknown or missing workspace item type."
                    )
                }
            }

            pages += HomePageModel(
                id = pageId,
                title = title,
                sortOrder = sortOrder,
                items = items
            )
        }

        return SnapshotValidationResult.Valid(WorkspaceSnapshot(pages = pages, isLoaded = true))
    }

    private fun parseStrictJournalPreferences(
        rawJson: String,
        snapshot: WorkspaceSnapshot
    ): PreferencesValidationResult {
        if (rawJson.isBlank() || rawJson.toByteArray(Charsets.UTF_8).size > MAX_BACKUP_SIZE_BYTES) {
            return PreferencesValidationResult.Invalid(
                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                detail = "Restore journal preferences payload is empty or oversized."
            )
        }

        val obj = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return PreferencesValidationResult.Invalid(
                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                detail = "Restore journal preferences JSON is malformed."
            )
        }

        if (obj.has("journalSchemaVersion")) {
            if (obj.isNull("journalSchemaVersion")) {
                return PreferencesValidationResult.Invalid(
                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                    detail = "Restore journal preferences schema version is null."
                )
            }
            val version = readExactInt(obj, "journalSchemaVersion")
                ?: return PreferencesValidationResult.Invalid(
                    reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                    detail = "Restore journal preferences schema version has invalid type."
                )
            if (version != JOURNAL_SCHEMA_VERSION) {
                return PreferencesValidationResult.Invalid(
                    reason = RecoveryFailureReason.UNSUPPORTED_JOURNAL_VERSION,
                    detail = "Unsupported restore journal preferences schema version: $version."
                )
            }
        }

        val prefs = parsePreferences(
            obj = obj,
            allowInternalFields = true,
            requireStrictJournalFields = true
        ) ?: return PreferencesValidationResult.Invalid(
            reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
            detail = "Restore journal preferences failed strict field validation."
        )

        if (prefs.activeHomePageId < -1L) {
            return PreferencesValidationResult.Invalid(
                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                detail = "Restore journal activeHomePageId is invalid."
            )
        }
        if (prefs.activeHomePageId > 0L && snapshot.pages.none { it.id == prefs.activeHomePageId }) {
            return PreferencesValidationResult.Invalid(
                reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                detail = "Restore journal activeHomePageId references a non-existent page."
            )
        }

        return PreferencesValidationResult.Valid(prefs)
    }

    internal fun encodeExactSnapshot(snapshot: WorkspaceSnapshot): String {
        val pagesArray = JSONArray()
        snapshot.pages.forEachIndexed { pageIdx, page ->
            val itemsArray = JSONArray()
            page.items.forEachIndexed { itemIdx, item ->
                val itemObj = JSONObject().apply {
                    put("id", item.id)
                    put("sortOrder", itemIdx)
                    when (item) {
                        is WorkspaceItemModel.AppItem -> {
                            put("type", WorkspaceItemType.APP)
                            put("componentKey", item.componentKey)
                        }

                        is WorkspaceItemModel.FolderItem -> {
                            put("type", WorkspaceItemType.FOLDER)
                            put("name", item.name)
                            put("apps", JSONArray(item.appComponentKeys))
                        }

                        is WorkspaceItemModel.WidgetItem -> {
                            put("type", WorkspaceItemType.WIDGET)
                            put("appWidgetId", item.appWidgetId)
                            put("providerComponent", item.providerComponent)
                            put("label", item.label)
                            put("colSpan", item.colSpan)
                            put("rowSpan", item.rowSpan)
                            put("needsRebind", item.needsRebind)
                        }
                    }
                }
                itemsArray.put(itemObj)
            }
            pagesArray.put(
                JSONObject().apply {
                    put("id", page.id)
                    put("title", page.title)
                    put("sortOrder", pageIdx)
                    put("items", itemsArray)
                }
            )
        }
        return JSONObject().apply {
            put("journalSchemaVersion", JOURNAL_SCHEMA_VERSION)
            put("pages", pagesArray)
        }.toString()
    }

    internal fun decodeExactSnapshot(rawJson: String): WorkspaceSnapshot? {
        return when (val res = parseStrictJournalSnapshot(rawJson)) {
            is SnapshotValidationResult.Valid -> res.snapshot
            is SnapshotValidationResult.Invalid -> null
        }
    }

    private fun encodePreferences(
        preferences: LauncherPreferences,
        includeInternalFields: Boolean
    ): JSONObject {
        return JSONObject().apply {
            if (includeInternalFields) {
                put("journalSchemaVersion", JOURNAL_SCHEMA_VERSION)
            }
            put("themeMode", preferences.themeMode.name)
            put("accentPalette", preferences.accentPalette.name)
            put("useDynamicColor", preferences.useDynamicColor)
            put("homeColumns", preferences.homeColumns)
            put("drawerColumns", preferences.drawerColumns)
            put("drawerLayout", preferences.drawerLayout.name)
            put("iconSize", preferences.iconSize.name)
            put("showIconLabels", preferences.showIconLabels)
            put("showClock", preferences.showClock)
            put("showDate", preferences.showDate)
            put("use24HourClock", preferences.use24HourClock)
            put("showSystemWallpaper", preferences.showSystemWallpaper)
            put("monochromeIcons", preferences.monochromeIcons)
            put("animationLevel", preferences.animationLevel.name)
            put("autoFocusSearch", preferences.autoFocusSearch)
            put("swipeDownAction", preferences.swipeDownGestureAction.toLegacySwipeDownAction().name)
            put("swipeUpAction", preferences.swipeUpAction.name)
            put("swipeDownGestureAction", preferences.swipeDownGestureAction.name)
            put("doubleTapAction", preferences.doubleTapAction.name)
            put("swipeUpAppComponent", preferences.swipeUpAppComponent ?: JSONObject.NULL)
            put("swipeDownAppComponent", preferences.swipeDownAppComponent ?: JSONObject.NULL)
            put("doubleTapAppComponent", preferences.doubleTapAppComponent ?: JSONObject.NULL)
            put("dockSlotCount", preferences.dockSlotCount)
            put("favoriteDrawerComponents", JSONArray(preferences.favoriteDrawerComponents))
            put("selectedIconPackPackage", preferences.selectedIconPackPackage ?: JSONObject.NULL)
            put("notificationDotsEnabled", preferences.notificationDotsEnabled)
            put("dockComponents", JSONArray(preferences.dockComponents))
            put("hiddenPackages", JSONArray(preferences.hiddenPackages.sorted()))
            if (includeInternalFields) {
                put("homePinnedComponents", JSONArray(preferences.homePinnedComponents))
                put("hasInitializedDefaults", preferences.hasInitializedDefaults)
                put("activeHomePageId", preferences.activeHomePageId)
            }
        }
    }

    private fun parsePreferences(
        obj: JSONObject,
        allowInternalFields: Boolean,
        requireStrictJournalFields: Boolean
    ): LauncherPreferences? {
        val themeMode = parseEnum<ThemeMode>(readString(obj, "themeMode").orEmpty()) ?: return null
        val accentPalette = parseEnum<AccentPalette>(readString(obj, "accentPalette").orEmpty()) ?: return null
        val drawerLayout = parseEnum<DrawerLayoutMode>(readString(obj, "drawerLayout").orEmpty()) ?: return null
        val iconSize = parseEnum<IconSizeOption>(readString(obj, "iconSize").orEmpty()) ?: return null
        val animationLevel = parseEnum<AnimationLevel>(readString(obj, "animationLevel").orEmpty()) ?: return null
        val swipeDownAction = parseEnum<SwipeDownAction>(readString(obj, "swipeDownAction").orEmpty()) ?: return null

        val swipeUpAction = if (obj.has("swipeUpAction") && !obj.isNull("swipeUpAction")) {
            parseEnum<HomeGestureAction>(readString(obj, "swipeUpAction").orEmpty()) ?: return null
        } else {
            HomeGestureAction.OPEN_APP_DRAWER
        }
        val swipeDownGestureAction = if (obj.has("swipeDownGestureAction") && !obj.isNull("swipeDownGestureAction")) {
            parseEnum<HomeGestureAction>(readString(obj, "swipeDownGestureAction").orEmpty()) ?: return null
        } else {
            swipeDownAction.toHomeGestureAction()
        }
        val doubleTapAction = if (obj.has("doubleTapAction") && !obj.isNull("doubleTapAction")) {
            parseEnum<HomeGestureAction>(readString(obj, "doubleTapAction").orEmpty()) ?: return null
        } else {
            HomeGestureAction.NONE
        }

        val swipeUpApp = readOptionalComponentKey(obj, "swipeUpAppComponent") ?: return null
        val swipeDownApp = readOptionalComponentKey(obj, "swipeDownAppComponent") ?: return null
        val doubleTapApp = readOptionalComponentKey(obj, "doubleTapAppComponent") ?: return null

        val homeColumns = readExactInt(obj, "homeColumns") ?: return null
        val drawerColumns = readExactInt(obj, "drawerColumns") ?: return null
        if (homeColumns !in 3..5 || drawerColumns !in 3..5) return null

        val dockArray = if (obj.has("dockComponents") && !obj.isNull("dockComponents")) {
            obj.optJSONArray("dockComponents") ?: return null
        } else if (requireStrictJournalFields) {
            return null
        } else {
            JSONArray()
        }
        if (dockArray.length() > LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS) return null
        val dockComponents = mutableListOf<String>()
        for (i in 0 until dockArray.length()) {
            val comp = (dockArray.opt(i) as? String)?.trim().orEmpty()
            if (!isValidComponentKey(comp)) return null
            dockComponents += comp
        }

        val dockSlotCount = if (obj.has("dockSlotCount") && !obj.isNull("dockSlotCount")) {
            val parsedSlots = readExactInt(obj, "dockSlotCount") ?: return null
            if (parsedSlots !in LauncherUiState.MIN_DOCK_SLOTS..LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS) {
                return null
            }
            parsedSlots
        } else {
            maxOf(LauncherUiState.DEFAULT_DOCK_SLOTS, dockComponents.size)
                .coerceIn(LauncherUiState.MIN_DOCK_SLOTS, LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS)
        }

        val favoriteDrawerComponents = if (
            obj.has("favoriteDrawerComponents") && !obj.isNull("favoriteDrawerComponents")
        ) {
            val favArray = obj.optJSONArray("favoriteDrawerComponents") ?: return null
            if (favArray.length() > LauncherUiState.MAX_DRAWER_FAVORITES) return null
            val list = mutableListOf<String>()
            for (i in 0 until favArray.length()) {
                val comp = (favArray.opt(i) as? String)?.trim().orEmpty()
                if (!isValidComponentKey(comp)) return null
                list += comp
            }
            list.distinct()
        } else {
            emptyList()
        }

        val hiddenArray = if (obj.has("hiddenPackages") && !obj.isNull("hiddenPackages")) {
            obj.optJSONArray("hiddenPackages") ?: return null
        } else if (requireStrictJournalFields) {
            return null
        } else {
            JSONArray()
        }
        if (hiddenArray.length() > 500) return null
        val hiddenPackages = LinkedHashSet<String>()
        for (i in 0 until hiddenArray.length()) {
            val pkg = (hiddenArray.opt(i) as? String)?.trim().orEmpty()
            if (!PACKAGE_NAME_REGEX.matches(pkg)) return null
            hiddenPackages += pkg
        }

        val rawPack = if (!obj.has("selectedIconPackPackage") || obj.isNull("selectedIconPackPackage")) {
            null
        } else {
            val str = readString(obj, "selectedIconPackPackage") ?: return null
            str.trim().takeIf { it.isNotEmpty() }
        }
        if (rawPack != null && !PACKAGE_NAME_REGEX.matches(rawPack)) return null

        val useDynamicColor = readBooleanWithDefault(obj, "useDynamicColor", false) ?: return null
        val showIconLabels = readBooleanWithDefault(obj, "showIconLabels", true) ?: return null
        val showClock = readBooleanWithDefault(obj, "showClock", true) ?: return null
        val showDate = readBooleanWithDefault(obj, "showDate", true) ?: return null
        val use24HourClock = readBooleanWithDefault(obj, "use24HourClock", true) ?: return null
        val showSystemWallpaper = readBooleanWithDefault(obj, "showSystemWallpaper", false) ?: return null
        val monochromeIcons = readBooleanWithDefault(obj, "monochromeIcons", false) ?: return null
        val autoFocusSearch = readBooleanWithDefault(obj, "autoFocusSearch", false) ?: return null
        val notificationDotsEnabled = readBooleanWithDefault(obj, "notificationDotsEnabled", false) ?: return null

        val homePinned = if (allowInternalFields) {
            if (obj.has("homePinnedComponents") && !obj.isNull("homePinnedComponents")) {
                val arr = obj.optJSONArray("homePinnedComponents") ?: return null
                if (arr.length() > LauncherUiState.MAX_HOME_PINNED_APPS) return null
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val key = (arr.opt(i) as? String)?.trim().orEmpty()
                    if (!isValidComponentKey(key)) return null
                    list += key
                }
                list.distinct()
            } else if (requireStrictJournalFields) {
                return null
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        val hasInitializedDefaults = if (allowInternalFields) {
            if (requireStrictJournalFields) {
                readBoolean(obj, "hasInitializedDefaults") ?: return null
            } else {
                readBooleanWithDefault(obj, "hasInitializedDefaults", false) ?: return null
            }
        } else {
            true
        }

        val activeHomePageId = if (allowInternalFields) {
            if (requireStrictJournalFields) {
                readExactLong(obj, "activeHomePageId") ?: return null
            } else if (obj.has("activeHomePageId") && !obj.isNull("activeHomePageId")) {
                readExactLong(obj, "activeHomePageId") ?: return null
            } else {
                -1L
            }
        } else {
            -1L
        }

        return LauncherPreferences(
            themeMode = themeMode,
            accentPalette = accentPalette,
            useDynamicColor = useDynamicColor,
            homeColumns = homeColumns,
            drawerColumns = drawerColumns,
            drawerLayout = drawerLayout,
            iconSize = iconSize,
            showIconLabels = showIconLabels,
            showClock = showClock,
            showDate = showDate,
            use24HourClock = use24HourClock,
            showSystemWallpaper = showSystemWallpaper,
            monochromeIcons = monochromeIcons,
            animationLevel = animationLevel,
            autoFocusSearch = autoFocusSearch,
            swipeDownAction = swipeDownGestureAction.toLegacySwipeDownAction(),
            swipeUpAction = swipeUpAction,
            swipeDownGestureAction = swipeDownGestureAction,
            doubleTapAction = doubleTapAction,
            swipeUpAppComponent = swipeUpApp.value,
            swipeDownAppComponent = swipeDownApp.value,
            doubleTapAppComponent = doubleTapApp.value,
            dockSlotCount = dockSlotCount,
            favoriteDrawerComponents = favoriteDrawerComponents,
            homePinnedComponents = homePinned,
            dockComponents = dockComponents.distinct(),
            hiddenPackages = hiddenPackages,
            hasInitializedDefaults = hasInitializedDefaults,
            selectedIconPackPackage = rawPack,
            notificationDotsEnabled = notificationDotsEnabled,
            activeHomePageId = activeHomePageId
        )
    }

    private data class OptionalComponentResult(val value: String?)

    private fun readOptionalComponentKey(obj: JSONObject, key: String): OptionalComponentResult? {
        if (!obj.has(key) || obj.isNull(key)) return OptionalComponentResult(null)
        val raw = readString(obj, key) ?: return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return OptionalComponentResult(null)
        if (!isValidComponentKey(trimmed)) return null
        return OptionalComponentResult(trimmed)
    }

    private fun preferencesEquivalent(
        actual: LauncherPreferences,
        expected: LauncherPreferences
    ): Boolean {
        val normalizedExpected = expected.copy(
            homeColumns = expected.homeColumns.coerceIn(3, 5),
            drawerColumns = expected.drawerColumns.coerceIn(3, 5),
            swipeDownAction = expected.swipeDownGestureAction.toLegacySwipeDownAction(),
            swipeUpAppComponent = expected.swipeUpAppComponent?.trim()?.takeIf { it.isNotEmpty() },
            swipeDownAppComponent = expected.swipeDownAppComponent?.trim()?.takeIf { it.isNotEmpty() },
            doubleTapAppComponent = expected.doubleTapAppComponent?.trim()?.takeIf { it.isNotEmpty() },
            dockSlotCount = expected.dockSlotCount.coerceIn(
                LauncherUiState.MIN_DOCK_SLOTS,
                LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS
            ),
            favoriteDrawerComponents = expected.favoriteDrawerComponents
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(LauncherUiState.MAX_DRAWER_FAVORITES),
            homePinnedComponents = expected.homePinnedComponents
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(LauncherUiState.MAX_HOME_PINNED_APPS),
            dockComponents = expected.dockComponents
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS),
            hiddenPackages = expected.hiddenPackages.filter { it.isNotBlank() }.toSet(),
            selectedIconPackPackage = expected.selectedIconPackPackage?.trim()?.takeIf { it.isNotEmpty() }
        )
        return actual == normalizedExpected
    }

    private fun snapshotsEquivalent(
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
                val matches = when {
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
                if (!matches) return false
            }
        }
        return true
    }

    private fun readString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.opt(key) as? String
    }

    private fun readBoolean(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.opt(key) as? Boolean
    }

    private fun readBooleanWithDefault(obj: JSONObject, key: String, defaultValue: Boolean): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return defaultValue
        return obj.opt(key) as? Boolean
    }

    private fun readExactInt(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.opt(key) ?: return null
        return when (value) {
            is Int -> value
            is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
            else -> null
        }
    }

    private fun readExactLong(obj: JSONObject, key: String): Long? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val value = obj.opt(key) ?: return null
        return when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> null
        }
    }

    private fun safeDiagnostic(stage: String, error: Throwable): String {
        val typeName = error::class.java.simpleName.ifBlank { "Error" }
        return "$stage: $typeName"
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String): T? {
        if (raw.isBlank()) return null
        return runCatching { enumValueOf<T>(raw) }.getOrNull()
    }

    private fun isValidComponentKey(value: String): Boolean {
        return value.length in 3..240 && COMPONENT_KEY_REGEX.matches(value)
    }
}
