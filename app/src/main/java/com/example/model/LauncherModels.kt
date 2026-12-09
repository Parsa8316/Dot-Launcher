package com.example.model

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap

enum class ThemeMode {
    DARK,
    LIGHT,
    SYSTEM
}

enum class AccentPalette {
    NOTHING_RED,
    ELECTRIC_BLUE,
    SOFT_AMBER
}

enum class DrawerLayoutMode {
    GRID,
    LIST
}

enum class IconSizeOption {
    SMALL,
    MEDIUM,
    LARGE
}

enum class AnimationLevel {
    STANDARD,
    REDUCED,
    OFF
}

enum class SwipeDownAction {
    QUICK_SEARCH,
    NOTIFICATIONS,
    OFF
}

enum class HomeGestureAction {
    NONE,
    OPEN_APP_DRAWER,
    QUICK_SEARCH,
    OPEN_NOTIFICATIONS,
    RETURN_HOME,
    OPEN_SETTINGS,
    OPEN_CUSTOMIZE,
    OPEN_PAGE_MANAGER,
    LAUNCH_APP
}

enum class HomeGestureSlot {
    SWIPE_UP,
    SWIPE_DOWN,
    DOUBLE_TAP
}

fun SwipeDownAction.toHomeGestureAction(): HomeGestureAction = when (this) {
    SwipeDownAction.QUICK_SEARCH -> HomeGestureAction.QUICK_SEARCH
    SwipeDownAction.NOTIFICATIONS -> HomeGestureAction.OPEN_NOTIFICATIONS
    SwipeDownAction.OFF -> HomeGestureAction.NONE
}

fun HomeGestureAction.toLegacySwipeDownAction(): SwipeDownAction = when (this) {
    HomeGestureAction.QUICK_SEARCH -> SwipeDownAction.QUICK_SEARCH
    HomeGestureAction.OPEN_NOTIFICATIONS -> SwipeDownAction.NOTIFICATIONS
    else -> SwipeDownAction.OFF
}

enum class LauncherScreen {
    HOME,
    DRAWER,
    SETTINGS,
    HIDDEN_APPS,
    WIDGET_PICKER
}

@Immutable
data class AppInfo(
    val packageName: String,
    val activityName: String,
    val label: String,
    val normalizedLabel: String,
    val sectionLetter: Char,
    val isSystemApp: Boolean = false,
    val iconRevision: Int = 0,
    val normalizedPackageName: String = packageName.lowercase(java.util.Locale.ROOT)
) {
    /** Stable, unique Compose LazyGrid/LazyColumn key */
    val componentKey: String
        get() = "$packageName/$activityName"
}

@Immutable
data class AppShortcutItem(
    val id: String,
    val packageName: String,
    val shortLabel: String,
    val longLabel: String?,
    val icon: ImageBitmap? = null
)

@Immutable
data class ClockState(
    val hour24: String = "00",
    val hour12: String = "12",
    val minute: String = "00",
    val amPm: String = "AM",
    val dateLine: String = "MON // 01 JAN"
)

@Immutable
data class BatteryState(
    val percentage: Int = -1,
    val isCharging: Boolean = false,
    val isFull: Boolean = false
)

@Immutable
data class LauncherTelemetry(
    val installedAppCount: Int = 0,
    val cachedIconCount: Int = 0,
    val iconCacheBytes: Long = 0L,
    val iconCacheBudgetBytes: Long = DEFAULT_ICON_CACHE_BUDGET_BYTES
) {
    companion object {
        const val DEFAULT_ICON_CACHE_BUDGET_BYTES: Long = 8L * 1024L * 1024L
    }
}

@Immutable
data class LauncherPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val accentPalette: AccentPalette = AccentPalette.NOTHING_RED,
    val useDynamicColor: Boolean = false,
    val homeColumns: Int = 4,
    val drawerColumns: Int = 4,
    val drawerLayout: DrawerLayoutMode = DrawerLayoutMode.GRID,
    val iconSize: IconSizeOption = IconSizeOption.MEDIUM,
    val showIconLabels: Boolean = true,
    val showClock: Boolean = true,
    val showDate: Boolean = true,
    val use24HourClock: Boolean = true,
    val showSystemWallpaper: Boolean = false,
    val monochromeIcons: Boolean = false,
    val animationLevel: AnimationLevel = AnimationLevel.STANDARD,
    val autoFocusSearch: Boolean = false,
    val swipeDownAction: SwipeDownAction = SwipeDownAction.QUICK_SEARCH,
    val swipeUpAction: HomeGestureAction = HomeGestureAction.OPEN_APP_DRAWER,
    val swipeDownGestureAction: HomeGestureAction = HomeGestureAction.QUICK_SEARCH,
    val doubleTapAction: HomeGestureAction = HomeGestureAction.NONE,
    val swipeUpAppComponent: String? = null,
    val swipeDownAppComponent: String? = null,
    val doubleTapAppComponent: String? = null,
    val dockSlotCount: Int = LauncherUiState.DEFAULT_DOCK_SLOTS,
    val favoriteDrawerComponents: List<String> = emptyList(),
    val homePinnedComponents: List<String> = emptyList(),
    val dockComponents: List<String> = emptyList(),
    val hiddenPackages: Set<String> = emptySet(),
    val hasInitializedDefaults: Boolean = false,
    val selectedIconPackPackage: String? = null,
    val notificationDotsEnabled: Boolean = false,
    val activeHomePageId: Long = -1L
)

@Immutable
data class LauncherUiState(
    val allApps: List<AppInfo> = emptyList(),
    val isLoadingApps: Boolean = true,
    val appDiscoveryError: String? = null,
    val clock: ClockState = ClockState(),
    val battery: BatteryState = BatteryState(),
    val preferences: LauncherPreferences = LauncherPreferences(),
    val currentScreen: LauncherScreen = LauncherScreen.HOME,
    val searchQuery: String = "",
    val selectedSectionLetter: Char? = null,
    val isDefaultLauncher: Boolean = false,
    val defaultBannerDismissed: Boolean = false,
    val activeContextMenuApp: AppInfo? = null,
    val activeAppShortcuts: List<AppShortcutItem> = emptyList(),
    val showHomeCustomizeSheet: Boolean = false,
    val isHomeEditMode: Boolean = false,
    val snackbarMessage: String? = null
) {
    companion object {
        const val MAX_HOME_PINNED_APPS = 16
        const val MAX_DOCK_APPS = 5
        const val MIN_DOCK_SLOTS = 3
        const val DEFAULT_DOCK_SLOTS = 5
        const val MAX_CONFIGURABLE_DOCK_SLOTS = 6
        const val MAX_DRAWER_FAVORITES = 12
        val SUPPORTED_COLUMNS = listOf(3, 4, 5)
        val SUPPORTED_DOCK_SLOTS = listOf(3, 4, 5, 6)
    }
}
