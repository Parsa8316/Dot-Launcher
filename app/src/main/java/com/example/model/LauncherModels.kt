package com.example.model

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap

enum class ShortcutStyle {
    TEXT,
    MONOCHROME_ICON
}

enum class LauncherScreen {
    HOME,
    DRAWER
}

@Immutable
data class AppEntry(
    val packageName: String,
    val activityName: String,
    val label: String,
    val normalizedLabel: String,
    val sectionLetter: Char,
    val icon: ImageBitmap?
) {
    /** Stable, unique Compose LazyColumn key */
    val componentKey: String
        get() = "$packageName/$activityName"
}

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
data class LauncherPreferences(
    val pinnedPackages: List<String> = emptyList(),
    val hasCustomizedPins: Boolean = false,
    val shortcutStyle: ShortcutStyle = ShortcutStyle.TEXT,
    val autoFocusSearch: Boolean = false,
    val use24HourClock: Boolean = true,
    val monochromeDrawerIcons: Boolean = true
)

@Immutable
data class LauncherUiState(
    val allApps: List<AppEntry> = emptyList(),
    val isLoadingApps: Boolean = true,
    val clock: ClockState = ClockState(),
    val battery: BatteryState = BatteryState(),
    val preferences: LauncherPreferences = LauncherPreferences(),
    val currentScreen: LauncherScreen = LauncherScreen.HOME,
    val toastMessage: String? = null
) {
    companion object {
        const val MAX_PINNED_APPS = 6
    }
}
