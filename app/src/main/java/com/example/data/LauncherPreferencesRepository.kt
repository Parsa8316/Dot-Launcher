package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AccentPalette
import com.example.model.AnimationLevel
import com.example.model.DrawerLayoutMode
import com.example.model.HomeGestureAction
import com.example.model.HomeGestureSlot
import com.example.model.IconSizeOption
import com.example.model.LauncherPreferences
import com.example.model.LauncherUiState
import com.example.model.SwipeDownAction
import com.example.model.ThemeMode
import com.example.model.toHomeGestureAction
import com.example.model.toLegacySwipeDownAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.launcherDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "dot_home_prefs"
)

/**
 * Injectable abstraction over DataStore preferences used by [com.example.data.backup.LauncherBackupManager]
 * for coordinated two-phase backup restoration, rollback, and deterministic failure-injection tests.
 */
interface PreferencesBackupStore {
    suspend fun readCurrentPreferences(): LauncherPreferences
    suspend fun applyRestoredPreferences(restored: LauncherPreferences, firstPageId: Long)
}

class LauncherPreferencesRepository(
    private val dataStore: DataStore<Preferences>
) : PreferencesBackupStore {
    constructor(context: Context) : this(context.applicationContext.launcherDataStore)

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ACCENT_PALETTE = stringPreferencesKey("accent_palette")
        val USE_DYNAMIC_COLOR = booleanPreferencesKey("use_dynamic_color")
        val HOME_COLUMNS = intPreferencesKey("home_columns")
        val DRAWER_COLUMNS = intPreferencesKey("drawer_columns")
        val DRAWER_LAYOUT = stringPreferencesKey("drawer_layout")
        val ICON_SIZE = stringPreferencesKey("icon_size")
        val SHOW_ICON_LABELS = booleanPreferencesKey("show_icon_labels")
        val SHOW_CLOCK = booleanPreferencesKey("show_clock")
        val SHOW_DATE = booleanPreferencesKey("show_date")
        val USE_24_HOUR_CLOCK = booleanPreferencesKey("use_24_hour_clock")
        val SHOW_SYSTEM_WALLPAPER = booleanPreferencesKey("show_system_wallpaper")
        val MONOCHROME_ICONS = booleanPreferencesKey("monochrome_drawer_icons")
        val ANIMATION_LEVEL = stringPreferencesKey("animation_level")
        val AUTO_FOCUS_SEARCH = booleanPreferencesKey("auto_focus_search")
        val SWIPE_DOWN_ACTION = stringPreferencesKey("swipe_down_action")
        val SWIPE_UP_ACTION = stringPreferencesKey("swipe_up_action")
        val SWIPE_DOWN_GESTURE_ACTION = stringPreferencesKey("swipe_down_gesture_action")
        val DOUBLE_TAP_ACTION = stringPreferencesKey("double_tap_action")
        val SWIPE_UP_APP_COMPONENT = stringPreferencesKey("swipe_up_app_component")
        val SWIPE_DOWN_APP_COMPONENT = stringPreferencesKey("swipe_down_app_component")
        val DOUBLE_TAP_APP_COMPONENT = stringPreferencesKey("double_tap_app_component")
        val DOCK_SLOT_COUNT = intPreferencesKey("dock_slot_count")
        val FAVORITE_DRAWER_COMPONENTS = stringPreferencesKey("favorite_drawer_components_csv")
        val HOME_PINNED_COMPONENTS = stringPreferencesKey("home_pinned_components_csv")
        val LEGACY_PINNED_PACKAGES = stringPreferencesKey("pinned_packages_csv")
        val DOCK_COMPONENTS = stringPreferencesKey("dock_components_csv")
        val HIDDEN_PACKAGES = stringSetPreferencesKey("hidden_packages_set")
        val HAS_INITIALIZED_DEFAULTS = booleanPreferencesKey("has_initialized_defaults")
        val SELECTED_ICON_PACK = stringPreferencesKey("selected_icon_pack_pkg")
        val NOTIFICATION_DOTS_ENABLED = booleanPreferencesKey("notification_dots_enabled")
        val ACTIVE_HOME_PAGE_ID = longPreferencesKey("active_home_page_id")
        val PENDING_DOCK_ROOM_CLEANUP_COMPONENTS =
            stringSetPreferencesKey("pending_dock_room_cleanup_set")
    }

    val preferencesFlow: Flow<LauncherPreferences> = dataStore.data.map { prefs ->
        val rawHome = prefs[Keys.HOME_PINNED_COMPONENTS] ?: prefs[Keys.LEGACY_PINNED_PACKAGES].orEmpty()
        val homePinned = parseOrderedCsv(rawHome, LauncherUiState.MAX_HOME_PINNED_APPS)
        val dockList = parseOrderedCsv(
            prefs[Keys.DOCK_COMPONENTS].orEmpty(),
            LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS
        )
        val favoriteDrawer = parseOrderedCsv(
            prefs[Keys.FAVORITE_DRAWER_COMPONENTS].orEmpty(),
            LauncherUiState.MAX_DRAWER_FAVORITES
        )
        val legacySwipeDown = enumOrDefault(prefs[Keys.SWIPE_DOWN_ACTION], SwipeDownAction.QUICK_SEARCH)
        val swipeDownGesture = prefs[Keys.SWIPE_DOWN_GESTURE_ACTION]?.let {
            enumOrDefault(it, legacySwipeDown.toHomeGestureAction())
        } ?: legacySwipeDown.toHomeGestureAction()
        val dockSlotCount = (prefs[Keys.DOCK_SLOT_COUNT] ?: LauncherUiState.DEFAULT_DOCK_SLOTS)
            .coerceIn(LauncherUiState.MIN_DOCK_SLOTS, LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS)

        LauncherPreferences(
            themeMode = enumOrDefault(prefs[Keys.THEME_MODE], ThemeMode.DARK),
            accentPalette = enumOrDefault(prefs[Keys.ACCENT_PALETTE], AccentPalette.NOTHING_RED),
            useDynamicColor = prefs[Keys.USE_DYNAMIC_COLOR] ?: false,
            homeColumns = (prefs[Keys.HOME_COLUMNS] ?: 4).coerceIn(3, 5),
            drawerColumns = (prefs[Keys.DRAWER_COLUMNS] ?: 4).coerceIn(3, 5),
            drawerLayout = enumOrDefault(prefs[Keys.DRAWER_LAYOUT], DrawerLayoutMode.GRID),
            iconSize = enumOrDefault(prefs[Keys.ICON_SIZE], IconSizeOption.MEDIUM),
            showIconLabels = prefs[Keys.SHOW_ICON_LABELS] ?: true,
            showClock = prefs[Keys.SHOW_CLOCK] ?: true,
            showDate = prefs[Keys.SHOW_DATE] ?: true,
            use24HourClock = prefs[Keys.USE_24_HOUR_CLOCK] ?: true,
            showSystemWallpaper = prefs[Keys.SHOW_SYSTEM_WALLPAPER] ?: false,
            monochromeIcons = prefs[Keys.MONOCHROME_ICONS] ?: false,
            animationLevel = enumOrDefault(prefs[Keys.ANIMATION_LEVEL], AnimationLevel.STANDARD),
            autoFocusSearch = prefs[Keys.AUTO_FOCUS_SEARCH] ?: false,
            swipeDownAction = legacySwipeDown,
            swipeUpAction = enumOrDefault(prefs[Keys.SWIPE_UP_ACTION], HomeGestureAction.OPEN_APP_DRAWER),
            swipeDownGestureAction = swipeDownGesture,
            doubleTapAction = enumOrDefault(prefs[Keys.DOUBLE_TAP_ACTION], HomeGestureAction.NONE),
            swipeUpAppComponent = prefs[Keys.SWIPE_UP_APP_COMPONENT]?.trim()?.takeIf { it.isNotEmpty() },
            swipeDownAppComponent = prefs[Keys.SWIPE_DOWN_APP_COMPONENT]?.trim()?.takeIf { it.isNotEmpty() },
            doubleTapAppComponent = prefs[Keys.DOUBLE_TAP_APP_COMPONENT]?.trim()?.takeIf { it.isNotEmpty() },
            dockSlotCount = dockSlotCount,
            favoriteDrawerComponents = favoriteDrawer,
            homePinnedComponents = homePinned,
            dockComponents = dockList,
            hiddenPackages = prefs[Keys.HIDDEN_PACKAGES] ?: emptySet(),
            hasInitializedDefaults = prefs[Keys.HAS_INITIALIZED_DEFAULTS] ?: false,
            selectedIconPackPackage = prefs[Keys.SELECTED_ICON_PACK]?.takeIf { it.isNotBlank() },
            notificationDotsEnabled = prefs[Keys.NOTIFICATION_DOTS_ENABLED] ?: false,
            activeHomePageId = prefs[Keys.ACTIVE_HOME_PAGE_ID] ?: -1L
        )
    }

    suspend fun saveInitialDefaults(homeComponents: List<String>, dockComponents: List<String>) {
        dataStore.edit { prefs ->
            if (prefs[Keys.HAS_INITIALIZED_DEFAULTS] != true) {
                prefs[Keys.HOME_PINNED_COMPONENTS] = sanitizeList(homeComponents, LauncherUiState.MAX_HOME_PINNED_APPS).joinToString(",")
                prefs[Keys.DOCK_COMPONENTS] = sanitizeList(dockComponents, LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS).joinToString(",")
                prefs[Keys.HAS_INITIALIZED_DEFAULTS] = true
            }
        }
    }

    suspend fun saveHomePinnedComponents(components: List<String>) {
        val sanitized = sanitizeList(components, LauncherUiState.MAX_HOME_PINNED_APPS)
        dataStore.edit { prefs ->
            prefs[Keys.HOME_PINNED_COMPONENTS] = sanitized.joinToString(",")
            prefs[Keys.HAS_INITIALIZED_DEFAULTS] = true
        }
    }

    val pendingDockCleanupFlow: Flow<Set<String>> = dataStore.data.map { prefs ->
        prefs[Keys.PENDING_DOCK_ROOM_CLEANUP_COMPONENTS]
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()
    }

    suspend fun readPendingDockCleanupComponents(): Set<String> {
        return pendingDockCleanupFlow.first()
    }

    suspend fun saveDockComponents(components: List<String>) {
        val sanitized = sanitizeList(components, LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS)
        dataStore.edit { prefs ->
            prefs[Keys.DOCK_COMPONENTS] = sanitized.joinToString(",")
            prefs[Keys.HAS_INITIALIZED_DEFAULTS] = true
        }
    }

    /**
     * Atomically commits the updated Dock list AND records [componentKeyToCleanFromRoom] as
     * pending Room workspace cleanup in a single DataStore transaction BEFORE Room is modified.
     *
     * If DataStore fails, Room remains untouched (zero app loss). If the process dies after
     * DataStore commits and before Room cleanup finishes, startup reconciliation removes the
     * duplicate from Room once backup recovery is verified Ready.
     */
    suspend fun commitDockAdditionWithPendingCleanup(
        dockComponents: List<String>,
        componentKeyToCleanFromRoom: String
    ) {
        val sanitized = sanitizeList(dockComponents, LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS)
        val cleanedKey = componentKeyToCleanFromRoom.trim()
        dataStore.edit { prefs ->
            prefs[Keys.DOCK_COMPONENTS] = sanitized.joinToString(",")
            prefs[Keys.HAS_INITIALIZED_DEFAULTS] = true
            if (cleanedKey.isNotEmpty()) {
                val existing = prefs[Keys.PENDING_DOCK_ROOM_CLEANUP_COMPONENTS].orEmpty()
                prefs[Keys.PENDING_DOCK_ROOM_CLEANUP_COMPONENTS] = existing + cleanedKey
            }
        }
    }

    suspend fun removeDockComponentAndPendingCleanup(
        updatedDockComponents: List<String>,
        removedComponentKey: String
    ) {
        val sanitized = sanitizeList(updatedDockComponents, LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS)
        val cleanedKey = removedComponentKey.trim()
        dataStore.edit { prefs ->
            prefs[Keys.DOCK_COMPONENTS] = sanitized.joinToString(",")
            prefs[Keys.HAS_INITIALIZED_DEFAULTS] = true
            val remaining = prefs[Keys.PENDING_DOCK_ROOM_CLEANUP_COMPONENTS].orEmpty() - cleanedKey
            if (remaining.isEmpty()) {
                prefs.remove(Keys.PENDING_DOCK_ROOM_CLEANUP_COMPONENTS)
            } else {
                prefs[Keys.PENDING_DOCK_ROOM_CLEANUP_COMPONENTS] = remaining
            }
        }
    }

    suspend fun clearPendingDockCleanupComponents(componentKeys: Set<String>) {
        if (componentKeys.isEmpty()) return
        dataStore.edit { prefs ->
            val existing = prefs[Keys.PENDING_DOCK_ROOM_CLEANUP_COMPONENTS].orEmpty()
            val remaining = existing - componentKeys
            if (remaining.isEmpty()) {
                prefs.remove(Keys.PENDING_DOCK_ROOM_CLEANUP_COMPONENTS)
            } else {
                prefs[Keys.PENDING_DOCK_ROOM_CLEANUP_COMPONENTS] = remaining
            }
        }
    }

    suspend fun setDockSlotCount(count: Int) {
        val clamped = count.coerceIn(
            LauncherUiState.MIN_DOCK_SLOTS,
            LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS
        )
        dataStore.edit { prefs ->
            prefs[Keys.DOCK_SLOT_COUNT] = clamped
        }
    }

    suspend fun saveFavoriteDrawerComponents(components: List<String>) {
        val sanitized = sanitizeList(components, LauncherUiState.MAX_DRAWER_FAVORITES)
        dataStore.edit { prefs ->
            prefs[Keys.FAVORITE_DRAWER_COMPONENTS] = sanitized.joinToString(",")
        }
    }

    suspend fun saveHiddenPackages(packages: Set<String>) {
        dataStore.edit { prefs ->
            prefs[Keys.HIDDEN_PACKAGES] = packages.filter { it.isNotBlank() }.toSet()
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setAccentPalette(palette: AccentPalette) {
        dataStore.edit { it[Keys.ACCENT_PALETTE] = palette.name }
    }

    suspend fun setUseDynamicColor(enabled: Boolean) {
        dataStore.edit { it[Keys.USE_DYNAMIC_COLOR] = enabled }
    }

    suspend fun setHomeColumns(columns: Int) {
        dataStore.edit { it[Keys.HOME_COLUMNS] = columns.coerceIn(3, 5) }
    }

    suspend fun setDrawerColumns(columns: Int) {
        dataStore.edit { it[Keys.DRAWER_COLUMNS] = columns.coerceIn(3, 5) }
    }

    suspend fun setDrawerLayout(layout: DrawerLayoutMode) {
        dataStore.edit { it[Keys.DRAWER_LAYOUT] = layout.name }
    }

    suspend fun setIconSize(size: IconSizeOption) {
        dataStore.edit { it[Keys.ICON_SIZE] = size.name }
    }

    suspend fun setShowIconLabels(show: Boolean) {
        dataStore.edit { it[Keys.SHOW_ICON_LABELS] = show }
    }

    suspend fun setShowClock(show: Boolean) {
        dataStore.edit { it[Keys.SHOW_CLOCK] = show }
    }

    suspend fun setShowDate(show: Boolean) {
        dataStore.edit { it[Keys.SHOW_DATE] = show }
    }

    suspend fun setUse24HourClock(enabled: Boolean) {
        dataStore.edit { it[Keys.USE_24_HOUR_CLOCK] = enabled }
    }

    suspend fun setShowSystemWallpaper(enabled: Boolean) {
        dataStore.edit { it[Keys.SHOW_SYSTEM_WALLPAPER] = enabled }
    }

    suspend fun setMonochromeIcons(enabled: Boolean) {
        dataStore.edit { it[Keys.MONOCHROME_ICONS] = enabled }
    }

    suspend fun setAnimationLevel(level: AnimationLevel) {
        dataStore.edit { it[Keys.ANIMATION_LEVEL] = level.name }
    }

    suspend fun setAutoFocusSearch(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_FOCUS_SEARCH] = enabled }
    }

    suspend fun setSwipeDownAction(action: SwipeDownAction) {
        dataStore.edit { prefs ->
            prefs[Keys.SWIPE_DOWN_ACTION] = action.name
            prefs[Keys.SWIPE_DOWN_GESTURE_ACTION] = action.toHomeGestureAction().name
        }
    }

    suspend fun setGestureAction(slot: HomeGestureSlot, action: HomeGestureAction) {
        dataStore.edit { prefs ->
            when (slot) {
                HomeGestureSlot.SWIPE_UP -> prefs[Keys.SWIPE_UP_ACTION] = action.name
                HomeGestureSlot.SWIPE_DOWN -> {
                    prefs[Keys.SWIPE_DOWN_GESTURE_ACTION] = action.name
                    prefs[Keys.SWIPE_DOWN_ACTION] = action.toLegacySwipeDownAction().name
                }
                HomeGestureSlot.DOUBLE_TAP -> prefs[Keys.DOUBLE_TAP_ACTION] = action.name
            }
        }
    }

    suspend fun setGestureAppComponent(slot: HomeGestureSlot, componentKey: String?) {
        val cleaned = componentKey?.trim().orEmpty()
        dataStore.edit { prefs ->
            val key = when (slot) {
                HomeGestureSlot.SWIPE_UP -> Keys.SWIPE_UP_APP_COMPONENT
                HomeGestureSlot.SWIPE_DOWN -> Keys.SWIPE_DOWN_APP_COMPONENT
                HomeGestureSlot.DOUBLE_TAP -> Keys.DOUBLE_TAP_APP_COMPONENT
            }
            if (cleaned.isEmpty()) {
                prefs.remove(key)
            } else {
                prefs[key] = cleaned
            }
        }
    }

    suspend fun setSelectedIconPack(packageName: String?) {
        dataStore.edit { prefs ->
            val cleaned = packageName?.trim().orEmpty()
            if (cleaned.isEmpty()) {
                prefs.remove(Keys.SELECTED_ICON_PACK)
            } else {
                prefs[Keys.SELECTED_ICON_PACK] = cleaned
            }
        }
    }

    suspend fun setNotificationDotsEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.NOTIFICATION_DOTS_ENABLED] = enabled }
    }

    suspend fun setActiveHomePageId(pageId: Long) {
        dataStore.edit { it[Keys.ACTIVE_HOME_PAGE_ID] = pageId }
    }

    override suspend fun readCurrentPreferences(): LauncherPreferences {
        return preferencesFlow.first()
    }

    override suspend fun applyRestoredPreferences(restored: LauncherPreferences, firstPageId: Long) {
        dataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = restored.themeMode.name
            prefs[Keys.ACCENT_PALETTE] = restored.accentPalette.name
            prefs[Keys.USE_DYNAMIC_COLOR] = restored.useDynamicColor
            prefs[Keys.HOME_COLUMNS] = restored.homeColumns.coerceIn(3, 5)
            prefs[Keys.DRAWER_COLUMNS] = restored.drawerColumns.coerceIn(3, 5)
            prefs[Keys.DRAWER_LAYOUT] = restored.drawerLayout.name
            prefs[Keys.ICON_SIZE] = restored.iconSize.name
            prefs[Keys.SHOW_ICON_LABELS] = restored.showIconLabels
            prefs[Keys.SHOW_CLOCK] = restored.showClock
            prefs[Keys.SHOW_DATE] = restored.showDate
            prefs[Keys.USE_24_HOUR_CLOCK] = restored.use24HourClock
            prefs[Keys.SHOW_SYSTEM_WALLPAPER] = restored.showSystemWallpaper
            prefs[Keys.MONOCHROME_ICONS] = restored.monochromeIcons
            prefs[Keys.ANIMATION_LEVEL] = restored.animationLevel.name
            prefs[Keys.AUTO_FOCUS_SEARCH] = restored.autoFocusSearch
            prefs[Keys.SWIPE_DOWN_ACTION] = restored.swipeDownGestureAction.toLegacySwipeDownAction().name
            prefs[Keys.SWIPE_UP_ACTION] = restored.swipeUpAction.name
            prefs[Keys.SWIPE_DOWN_GESTURE_ACTION] = restored.swipeDownGestureAction.name
            prefs[Keys.DOUBLE_TAP_ACTION] = restored.doubleTapAction.name

            val swipeUpApp = restored.swipeUpAppComponent?.trim().orEmpty()
            if (swipeUpApp.isEmpty()) prefs.remove(Keys.SWIPE_UP_APP_COMPONENT) else prefs[Keys.SWIPE_UP_APP_COMPONENT] = swipeUpApp
            val swipeDownApp = restored.swipeDownAppComponent?.trim().orEmpty()
            if (swipeDownApp.isEmpty()) prefs.remove(Keys.SWIPE_DOWN_APP_COMPONENT) else prefs[Keys.SWIPE_DOWN_APP_COMPONENT] = swipeDownApp
            val doubleTapApp = restored.doubleTapAppComponent?.trim().orEmpty()
            if (doubleTapApp.isEmpty()) prefs.remove(Keys.DOUBLE_TAP_APP_COMPONENT) else prefs[Keys.DOUBLE_TAP_APP_COMPONENT] = doubleTapApp

            prefs[Keys.DOCK_SLOT_COUNT] = restored.dockSlotCount.coerceIn(
                LauncherUiState.MIN_DOCK_SLOTS,
                LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS
            )
            prefs[Keys.FAVORITE_DRAWER_COMPONENTS] = sanitizeList(
                restored.favoriteDrawerComponents,
                LauncherUiState.MAX_DRAWER_FAVORITES
            ).joinToString(",")

            prefs[Keys.HOME_PINNED_COMPONENTS] = sanitizeList(
                restored.homePinnedComponents,
                LauncherUiState.MAX_HOME_PINNED_APPS
            ).joinToString(",")
            prefs[Keys.DOCK_COMPONENTS] = sanitizeList(
                restored.dockComponents,
                LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS
            ).joinToString(",")
            prefs[Keys.HIDDEN_PACKAGES] = restored.hiddenPackages.filter { it.isNotBlank() }.toSet()
            prefs[Keys.HAS_INITIALIZED_DEFAULTS] = restored.hasInitializedDefaults
            val pack = restored.selectedIconPackPackage?.trim().orEmpty()
            if (pack.isEmpty()) {
                prefs.remove(Keys.SELECTED_ICON_PACK)
            } else {
                prefs[Keys.SELECTED_ICON_PACK] = pack
            }
            prefs[Keys.NOTIFICATION_DOTS_ENABLED] = restored.notificationDotsEnabled
            prefs[Keys.ACTIVE_HOME_PAGE_ID] = firstPageId
            prefs.remove(Keys.PENDING_DOCK_ROOM_CLEANUP_COMPONENTS)
        }
    }

    suspend fun resetAllPreferences() {
        dataStore.edit { it.clear() }
    }

    private fun parseOrderedCsv(raw: String, maxCount: Int): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(maxCount)
    }

    private fun sanitizeList(items: List<String>, maxCount: Int): List<String> {
        return items.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(maxCount)
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T {
        if (raw.isNullOrBlank()) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }
}
