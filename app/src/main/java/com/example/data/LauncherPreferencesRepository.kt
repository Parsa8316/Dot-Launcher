package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.LauncherPreferences
import com.example.model.LauncherUiState
import com.example.model.ShortcutStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.launcherDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "dot_home_prefs"
)

class LauncherPreferencesRepository(private val context: Context) {

    private object Keys {
        val PINNED_PACKAGES = stringPreferencesKey("pinned_packages_csv")
        val HAS_CUSTOMIZED_PINS = booleanPreferencesKey("has_customized_pins")
        val SHORTCUT_STYLE = stringPreferencesKey("shortcut_style")
        val AUTO_FOCUS_SEARCH = booleanPreferencesKey("auto_focus_search")
        val USE_24_HOUR_CLOCK = booleanPreferencesKey("use_24_hour_clock")
        val MONOCHROME_DRAWER_ICONS = booleanPreferencesKey("monochrome_drawer_icons")
    }

    val preferencesFlow: Flow<LauncherPreferences> = context.launcherDataStore.data.map { prefs ->
        val pinnedRaw = prefs[Keys.PINNED_PACKAGES].orEmpty()
        val pinnedList = if (pinnedRaw.isBlank()) {
            emptyList()
        } else {
            pinnedRaw.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(LauncherUiState.MAX_PINNED_APPS)
        }

        val style = when (prefs[Keys.SHORTCUT_STYLE]) {
            ShortcutStyle.MONOCHROME_ICON.name -> ShortcutStyle.MONOCHROME_ICON
            else -> ShortcutStyle.TEXT
        }

        LauncherPreferences(
            pinnedPackages = pinnedList,
            hasCustomizedPins = prefs[Keys.HAS_CUSTOMIZED_PINS] ?: false,
            shortcutStyle = style,
            autoFocusSearch = prefs[Keys.AUTO_FOCUS_SEARCH] ?: false,
            use24HourClock = prefs[Keys.USE_24_HOUR_CLOCK] ?: true,
            monochromeDrawerIcons = prefs[Keys.MONOCHROME_DRAWER_ICONS] ?: true
        )
    }

    suspend fun savePinnedPackages(packages: List<String>, markCustomized: Boolean = true) {
        val sanitized = packages
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(LauncherUiState.MAX_PINNED_APPS)

        context.launcherDataStore.edit { prefs ->
            prefs[Keys.PINNED_PACKAGES] = sanitized.joinToString(",")
            if (markCustomized) {
                prefs[Keys.HAS_CUSTOMIZED_PINS] = true
            }
        }
    }

    suspend fun setShortcutStyle(style: ShortcutStyle) {
        context.launcherDataStore.edit { prefs ->
            prefs[Keys.SHORTCUT_STYLE] = style.name
        }
    }

    suspend fun setAutoFocusSearch(enabled: Boolean) {
        context.launcherDataStore.edit { prefs ->
            prefs[Keys.AUTO_FOCUS_SEARCH] = enabled
        }
    }

    suspend fun setUse24HourClock(enabled: Boolean) {
        context.launcherDataStore.edit { prefs ->
            prefs[Keys.USE_24_HOUR_CLOCK] = enabled
        }
    }

    suspend fun setMonochromeDrawerIcons(enabled: Boolean) {
        context.launcherDataStore.edit { prefs ->
            prefs[Keys.MONOCHROME_DRAWER_ICONS] = enabled
        }
    }
}
