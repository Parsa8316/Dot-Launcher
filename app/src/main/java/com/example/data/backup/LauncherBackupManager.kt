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
import com.example.model.IconSizeOption
import com.example.model.LauncherPreferences
import com.example.model.LauncherUiState
import com.example.model.SwipeDownAction
import com.example.model.ThemeMode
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
 * - Coordinates Room (SQLite) and DataStore (protobuf) via a durable Room-backed rollback journal
 *   (`restore_journal`) written inside the same SQLite transaction as the new workspace:
 *     1. Capture exact pre-restore Room snapshot (including live bound `appWidgetId`s) and
 *        pre-restore DataStore preferences.
 *     2. Atomically replace the Room workspace and write the `ROOM_COMMITTED` rollback journal.
 *     3. Apply restored preferences to DataStore.
 *     4. Clear the rollback journal.
 *     5. Return obsolete `previousWidgetIdsToRelease` ONLY after Steps 2, 3, and 4 all succeed.
 * - If Room fails, DataStore is untouched and old widget IDs remain intact.
 * - If DataStore or journal finalization fails, live rollback immediately restores the exact
 *   pre-restore Room workspace (including bound widget IDs) and pre-restore preferences, and
 *   reports failure without deleting any old widget IDs.
 * - If the process dies between Step 2 and Step 4, [recoverInterruptedRestoreIfNeeded] detects
 *   the persisted rollback journal on next launch and restores both DataStore and Room cleanly
 *   to the pre-restore state with existing widget IDs preserved.
 * - Restored widgets are always stored as unbound metadata placeholders (`needsRebind = true`).
 */
object LauncherBackupManager {

    private val COMPONENT_KEY_REGEX = Regex("""^[a-zA-Z0-9._-]+/[a-zA-Z0-9._$-]+$""")
    private val PACKAGE_NAME_REGEX = Regex("""^[a-zA-Z0-9._-]+$""")

    fun exportToJson(
        preferences: LauncherPreferences,
        workspace: WorkspaceSnapshot,
        appVersion: String = "1.5.1",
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
        } catch (e: Exception) {
            return BackupParseResult.Invalid(
                BackupErrorType.INVALID_JSON,
                "Malformed JSON: ${e.message ?: "parse error"}"
            )
        }

        if (!root.has("schemaVersion") || root.isNull("schemaVersion")) {
            return BackupParseResult.Invalid(
                BackupErrorType.VALIDATION_FAILED,
                "Missing schemaVersion."
            )
        }
        val schemaVersion = root.optInt("schemaVersion", -1)
        if (schemaVersion != BACKUP_SCHEMA_VERSION) {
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

        val preferences = parsePreferences(prefsObj, allowInternalFields = false)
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
                val pageId = pageObj.optLong("id", Long.MIN_VALUE)
                if (pageId == Long.MIN_VALUE || !seenPageIds.add(pageId)) {
                    return BackupParseResult.Invalid(
                        BackupErrorType.VALIDATION_FAILED,
                        "Duplicate or invalid page ID at index $p."
                    )
                }
            }

            val title = pageObj.optString("title", "").trim()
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
                    val itemId = itemObj.optLong("id", Long.MIN_VALUE)
                    if (itemId == Long.MIN_VALUE || !seenItemIds.add(itemId)) {
                        return BackupParseResult.Invalid(
                            BackupErrorType.VALIDATION_FAILED,
                            "Duplicate or invalid item ID $itemId."
                        )
                    }
                }

                when (val type = itemObj.optString("type", "")) {
                    WorkspaceItemType.APP -> {
                        val comp = itemObj.optString("componentKey", "").trim()
                        if (!isValidComponentKey(comp)) {
                            return BackupParseResult.Invalid(
                                BackupErrorType.VALIDATION_FAILED,
                                "Invalid app componentKey: '$comp'."
                            )
                        }
                        parsedItems += RestoreItemSpec.App(comp)
                    }

                    WorkspaceItemType.FOLDER -> {
                        val folderName = itemObj.optString("name", "").trim()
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
                                "Folder '$folderName' exceeds maximum app limit."
                            )
                        }
                        val folderKeys = mutableListOf<String>()
                        for (a in 0 until appsArr.length()) {
                            val appKey = appsArr.optString(a, "").trim()
                            if (!isValidComponentKey(appKey)) {
                                return BackupParseResult.Invalid(
                                    BackupErrorType.VALIDATION_FAILED,
                                    "Invalid componentKey '$appKey' inside folder '$folderName'."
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
                        val provider = itemObj.optString("providerComponent", "").trim()
                        if (!isValidComponentKey(provider)) {
                            return BackupParseResult.Invalid(
                                BackupErrorType.VALIDATION_FAILED,
                                "Invalid widget providerComponent: '$provider'."
                            )
                        }
                        val label = itemObj.optString("label", "").trim().take(64)
                        val colSpan = itemObj.optInt("colSpan", -1)
                        val rowSpan = itemObj.optInt("rowSpan", -1)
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
                        "Unknown workspace item type '$type'."
                    )
                }
            }

            parsedPages += RestorePageSpec(title = title, items = parsedItems)
        }

        return BackupParseResult.Valid(
            LauncherBackupPayload(
                schemaVersion = schemaVersion,
                appVersion = root.optString("appVersion", "1.5.1"),
                exportedAtEpochMs = root.optLong("exportedAtEpochMs", 0L),
                preferences = preferences,
                pages = parsedPages
            )
        )
    }

    /**
     * Validates and performs a coordinated, recoverable two-phase restore across Room and DataStore.
     *
     * Guarantees:
     * - Existing state and bound widget IDs are untouched if validation or Room fails.
     * - If DataStore or journal finalization fails after Room commits, both Room (with original
     *   bound `appWidgetId`s) and DataStore are rolled back to their pre-restore state and failure
     *   is returned without releasing any old widget IDs.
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
                return BackupRestoreResult.Failure(result.errorType, result.detail)
            }

            is BackupParseResult.Valid -> result.payload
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
        val effectivePrefs = parsed.preferences.copy(
            dockComponents = filteredDock,
            selectedIconPackPackage = if (iconPackFallback) null else requestedPack,
            hasInitializedDefaults = true
        )

        // Phase 0: Capture exact before-images from both persistence stores before any mutation.
        val previousSnapshot: WorkspaceSnapshot
        val previousPrefs: LauncherPreferences
        try {
            previousSnapshot = workspaceRepository.getSnapshot()
            previousPrefs = preferencesRepository.readCurrentPreferences()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return BackupRestoreResult.Failure(
                BackupErrorType.PERSISTENCE_ERROR,
                "Failed to read current launcher state before restore: ${t.message ?: "storage error"}"
            )
        }

        val previousWorkspaceJson = encodeExactSnapshot(previousSnapshot)
        val previousPreferencesJson = encodePreferences(previousPrefs, includeInternalFields = true).toString()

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
                        targetPrefsWithPage,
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
                BackupErrorType.PERSISTENCE_ERROR,
                "Workspace database restore failed: ${t.message ?: "database error"}"
            )
        }

        val firstPageId = commitResult.newSnapshot.pages.firstOrNull()?.id ?: -1L

        // Phase 2: Commit preferences to DataStore. On failure, roll back Room to exact pre-restore snapshot.
        try {
            preferencesRepository.applyRestoredPreferences(effectivePrefs, firstPageId)
        } catch (ce: CancellationException) {
            rollbackBothStoresQuietly(
                previousSnapshot = previousSnapshot,
                previousPrefs = previousPrefs,
                workspaceRepository = workspaceRepository,
                preferencesRepository = preferencesRepository,
                restorePreferences = false
            )
            throw ce
        } catch (t: Throwable) {
            rollbackBothStoresQuietly(
                previousSnapshot = previousSnapshot,
                previousPrefs = previousPrefs,
                workspaceRepository = workspaceRepository,
                preferencesRepository = preferencesRepository,
                restorePreferences = true
            )
            return BackupRestoreResult.Failure(
                BackupErrorType.PERSISTENCE_ERROR,
                "Preferences restore failed; previous layout and widgets were restored: ${t.message ?: "datastore error"}"
            )
        }

        // Phase 3: Finalize by clearing the durable rollback journal.
        // If clearing fails, roll back both stores so process restart and live state remain consistent
        // and never delete old widget IDs without a clean commit.
        try {
            workspaceRepository.clearRestoreJournal()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            rollbackBothStoresQuietly(
                previousSnapshot = previousSnapshot,
                previousPrefs = previousPrefs,
                workspaceRepository = workspaceRepository,
                preferencesRepository = preferencesRepository,
                restorePreferences = true
            )
            return BackupRestoreResult.Failure(
                BackupErrorType.PERSISTENCE_ERROR,
                "Failed to finalize restore journal; previous state restored: ${t.message ?: "database error"}"
            )
        }

        // Phase 4: Both stores committed and journal finalized — safe to return old widget IDs for release.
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
     * Checks on startup for an uncommitted `restore_journal` entry left behind by process death
     * during a previous restore. If found, rolls both DataStore and Room back to the exact
     * pre-restore state (preserving all original bound AppWidget IDs) and clears the journal.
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
                "Unable to inspect restore journal: ${t.message ?: "database error"}"
            )
        } ?: return RestoreRecoveryResult.NoPendingRecovery

        val previousSnapshot = decodeExactSnapshot(journal.previousWorkspaceJson)
        val previousPrefs = runCatching {
            parsePreferences(JSONObject(journal.previousPreferencesJson), allowInternalFields = true)
        }.getOrNull()

        if (previousSnapshot == null || previousPrefs == null) {
            // Corrupted journal cannot be replayed; clear it so startup does not loop forever.
            runCatching { workspaceRepository.clearRestoreJournal() }
            return RestoreRecoveryResult.RecoveryFailed("Restore journal payload was unreadable.")
        }

        return try {
            preferencesRepository.applyRestoredPreferences(
                restored = previousPrefs,
                firstPageId = previousPrefs.activeHomePageId
            )
            workspaceRepository.rollbackRestoreToSnapshot(previousSnapshot)
            RestoreRecoveryResult.RolledBackInterruptedRestore
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            RestoreRecoveryResult.RecoveryFailed(
                "Interrupted restore rollback failed: ${t.message ?: "storage error"}"
            )
        }
    }

    private suspend fun rollbackBothStoresQuietly(
        previousSnapshot: WorkspaceSnapshot,
        previousPrefs: LauncherPreferences,
        workspaceRepository: WorkspaceRepository,
        preferencesRepository: PreferencesBackupStore,
        restorePreferences: Boolean
    ) {
        if (restorePreferences) {
            runCatching {
                preferencesRepository.applyRestoredPreferences(
                    restored = previousPrefs,
                    firstPageId = previousPrefs.activeHomePageId
                )
            }
        }
        runCatching {
            workspaceRepository.rollbackRestoreToSnapshot(previousSnapshot)
        }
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
            put("pages", pagesArray)
        }.toString()
    }

    internal fun decodeExactSnapshot(rawJson: String): WorkspaceSnapshot? {
        return runCatching {
            val root = JSONObject(rawJson)
            val pagesArr = root.getJSONArray("pages")
            val pages = mutableListOf<HomePageModel>()
            for (p in 0 until pagesArr.length()) {
                val pageObj = pagesArr.getJSONObject(p)
                val pageId = pageObj.optLong("id", 0L)
                val title = pageObj.optString("title", "Home")
                val sortOrder = pageObj.optInt("sortOrder", p)
                val itemsArr = pageObj.getJSONArray("items")
                val items = mutableListOf<WorkspaceItemModel>()
                for (i in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.getJSONObject(i)
                    val itemId = itemObj.optLong("id", 0L)
                    val itemOrder = itemObj.optInt("sortOrder", i)
                    when (itemObj.optString("type", "")) {
                        WorkspaceItemType.APP -> {
                            items += WorkspaceItemModel.AppItem(
                                id = itemId,
                                pageId = pageId,
                                sortOrder = itemOrder,
                                componentKey = itemObj.getString("componentKey")
                            )
                        }

                        WorkspaceItemType.FOLDER -> {
                            val appsArr = itemObj.getJSONArray("apps")
                            val members = mutableListOf<String>()
                            for (a in 0 until appsArr.length()) {
                                members += appsArr.getString(a)
                            }
                            items += WorkspaceItemModel.FolderItem(
                                id = itemId,
                                pageId = pageId,
                                sortOrder = itemOrder,
                                name = itemObj.optString("name", "Folder"),
                                appComponentKeys = members
                            )
                        }

                        WorkspaceItemType.WIDGET -> {
                            items += WorkspaceItemModel.WidgetItem(
                                id = itemId,
                                pageId = pageId,
                                sortOrder = itemOrder,
                                appWidgetId = itemObj.optInt(
                                    "appWidgetId",
                                    AppWidgetManager.INVALID_APPWIDGET_ID
                                ),
                                providerComponent = itemObj.getString("providerComponent"),
                                label = itemObj.optString("label", ""),
                                colSpan = itemObj.optInt("colSpan", 4).coerceIn(1, 5),
                                rowSpan = itemObj.optInt("rowSpan", 2).coerceIn(1, 5),
                                needsRebind = itemObj.optBoolean("needsRebind", false)
                            )
                        }
                    }
                }
                pages += HomePageModel(
                    id = pageId,
                    title = title,
                    sortOrder = sortOrder,
                    items = items
                )
            }
            WorkspaceSnapshot(pages = pages, isLoaded = true)
        }.getOrNull()
    }

    private fun encodePreferences(
        preferences: LauncherPreferences,
        includeInternalFields: Boolean
    ): JSONObject {
        return JSONObject().apply {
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
            put("swipeDownAction", preferences.swipeDownAction.name)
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
        allowInternalFields: Boolean
    ): LauncherPreferences? {
        val themeMode = parseEnum<ThemeMode>(obj.optString("themeMode", "")) ?: return null
        val accentPalette = parseEnum<AccentPalette>(obj.optString("accentPalette", "")) ?: return null
        val drawerLayout = parseEnum<DrawerLayoutMode>(obj.optString("drawerLayout", "")) ?: return null
        val iconSize = parseEnum<IconSizeOption>(obj.optString("iconSize", "")) ?: return null
        val animationLevel = parseEnum<AnimationLevel>(obj.optString("animationLevel", "")) ?: return null
        val swipeDownAction = parseEnum<SwipeDownAction>(obj.optString("swipeDownAction", "")) ?: return null

        val homeColumns = obj.optInt("homeColumns", -1)
        val drawerColumns = obj.optInt("drawerColumns", -1)
        if (homeColumns !in 3..5 || drawerColumns !in 3..5) return null

        val dockArray = obj.optJSONArray("dockComponents") ?: JSONArray()
        if (dockArray.length() > LauncherUiState.MAX_DOCK_APPS) return null
        val dockComponents = mutableListOf<String>()
        for (i in 0 until dockArray.length()) {
            val comp = dockArray.optString(i, "").trim()
            if (!isValidComponentKey(comp)) return null
            dockComponents += comp
        }

        val hiddenArray = obj.optJSONArray("hiddenPackages") ?: JSONArray()
        if (hiddenArray.length() > 500) return null
        val hiddenPackages = LinkedHashSet<String>()
        for (i in 0 until hiddenArray.length()) {
            val pkg = hiddenArray.optString(i, "").trim()
            if (!PACKAGE_NAME_REGEX.matches(pkg)) return null
            hiddenPackages += pkg
        }

        val rawPack = if (obj.isNull("selectedIconPackPackage")) {
            null
        } else {
            obj.optString("selectedIconPackPackage", "").trim().takeIf { it.isNotEmpty() }
        }
        if (rawPack != null && !PACKAGE_NAME_REGEX.matches(rawPack)) return null

        val homePinned = if (allowInternalFields) {
            val arr = obj.optJSONArray("homePinnedComponents")
            val list = mutableListOf<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val key = arr.optString(i, "").trim()
                    if (key.isNotEmpty()) list += key
                }
            }
            list.distinct()
        } else {
            emptyList()
        }

        val hasInitializedDefaults = if (allowInternalFields) {
            obj.optBoolean("hasInitializedDefaults", false)
        } else {
            true
        }
        val activeHomePageId = if (allowInternalFields) {
            obj.optLong("activeHomePageId", -1L)
        } else {
            -1L
        }

        return LauncherPreferences(
            themeMode = themeMode,
            accentPalette = accentPalette,
            useDynamicColor = obj.optBoolean("useDynamicColor", false),
            homeColumns = homeColumns,
            drawerColumns = drawerColumns,
            drawerLayout = drawerLayout,
            iconSize = iconSize,
            showIconLabels = obj.optBoolean("showIconLabels", true),
            showClock = obj.optBoolean("showClock", true),
            showDate = obj.optBoolean("showDate", true),
            use24HourClock = obj.optBoolean("use24HourClock", true),
            showSystemWallpaper = obj.optBoolean("showSystemWallpaper", false),
            monochromeIcons = obj.optBoolean("monochromeIcons", false),
            animationLevel = animationLevel,
            autoFocusSearch = obj.optBoolean("autoFocusSearch", false),
            swipeDownAction = swipeDownAction,
            homePinnedComponents = homePinned,
            dockComponents = dockComponents.distinct(),
            hiddenPackages = hiddenPackages,
            hasInitializedDefaults = hasInitializedDefaults,
            selectedIconPackPackage = rawPack,
            notificationDotsEnabled = obj.optBoolean("notificationDotsEnabled", false),
            activeHomePageId = activeHomePageId
        )
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String): T? {
        if (raw.isBlank()) return null
        return runCatching { enumValueOf<T>(raw) }.getOrNull()
    }

    private fun isValidComponentKey(value: String): Boolean {
        return value.length in 3..240 && COMPONENT_KEY_REGEX.matches(value)
    }
}
