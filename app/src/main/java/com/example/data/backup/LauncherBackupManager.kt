package com.example.data.backup

import com.example.data.LauncherPreferencesRepository
import com.example.data.workspace.RestoreItemSpec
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
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local Storage Access Framework (SAF) JSON backup & restore engine for Dot Launcher 1.5.
 *
 * Security & correctness invariants:
 * - Zero storage permissions required (uses SAF document URIs supplied by the user).
 * - Never exports notification data, cached bitmaps, APKs, or runtime widget host IDs.
 * - Strictly validates file size, JSON syntax, schema version, IDs, enums, and component keys
 *   BEFORE mutating any local database or DataStore state.
 * - Restores widgets strictly as unbound metadata placeholders (`needsRebind = true`).
 */
object LauncherBackupManager {

    private val COMPONENT_KEY_REGEX = Regex("""^[a-zA-Z0-9._-]+/[a-zA-Z0-9._$-]+$""")
    private val PACKAGE_NAME_REGEX = Regex("""^[a-zA-Z0-9._-]+$""")

    fun exportToJson(
        preferences: LauncherPreferences,
        workspace: WorkspaceSnapshot,
        appVersion: String = "1.5.0",
        exportedAtEpochMs: Long = System.currentTimeMillis()
    ): String {
        val root = JSONObject()
        root.put("schemaVersion", BACKUP_SCHEMA_VERSION)
        root.put("appVersion", appVersion)
        root.put("exportedAtEpochMs", exportedAtEpochMs)

        val prefsObj = JSONObject().apply {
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
        }
        root.put("preferences", prefsObj)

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

        val preferences = parsePreferences(prefsObj)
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
                appVersion = root.optString("appVersion", "1.5.0"),
                exportedAtEpochMs = root.optLong("exportedAtEpochMs", 0L),
                preferences = preferences,
                pages = parsedPages
            )
        )
    }

    /**
     * Validates and atomically restores backup data into Room and DataStore.
     * Existing state is untouched if validation fails.
     */
    suspend fun restoreFromJson(
        rawJson: String,
        installedComponentKeys: Set<String>,
        isIconPackInstalled: (String) -> Boolean,
        workspaceRepository: WorkspaceRepository,
        preferencesRepository: LauncherPreferencesRepository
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
            selectedIconPackPackage = if (iconPackFallback) null else requestedPack
        )

        val previousWidgetIds = workspaceRepository.replaceWorkspaceAtomic(filteredPages)
        val newSnapshot = workspaceRepository.getSnapshot()
        val firstPageId = newSnapshot.pages.firstOrNull()?.id ?: -1L
        preferencesRepository.applyRestoredPreferences(effectivePrefs, firstPageId)

        return BackupRestoreResult.Success(
            summary = BackupRestoreSummary(
                pageCount = newSnapshot.pages.size,
                restoredAppCount = restoredApps,
                restoredFolderCount = restoredFolders,
                widgetPlaceholderCount = widgetPlaceholders,
                skippedMissingAppsCount = skippedMissingApps,
                iconPackFallbackToDefault = iconPackFallback
            ),
            previousWidgetIdsToRelease = previousWidgetIds
        )
    }

    private fun parsePreferences(obj: JSONObject): LauncherPreferences? {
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
            dockComponents = dockComponents.distinct(),
            hiddenPackages = hiddenPackages,
            hasInitializedDefaults = true,
            selectedIconPackPackage = rawPack,
            notificationDotsEnabled = obj.optBoolean("notificationDotsEnabled", false)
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
