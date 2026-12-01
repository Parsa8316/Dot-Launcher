package com.example.viewmodel

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.AndroidAppRepository
import com.example.data.AppRepository
import com.example.data.LauncherPreferencesRepository
import com.example.model.AnimationLevel
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.BatteryState
import com.example.model.ClockState
import com.example.model.DrawerLayoutMode
import com.example.model.IconSizeOption
import com.example.model.LauncherScreen
import com.example.model.LauncherUiState
import com.example.model.SwipeDownAction
import com.example.model.ThemeMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LauncherViewModel(
    private val appRepository: AppRepository,
    private val preferencesRepository: LauncherPreferencesRepository,
    private val timeProvider: () -> Date = { Date() }
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        LauncherUiState(
            clock = buildClockState(timeProvider()),
            isDefaultLauncher = appRepository.isDefaultLauncher()
        )
    )
    val uiState: StateFlow<LauncherUiState> = _uiState.asStateFlow()

    private var unregisterPackageCallback: (() -> Unit)? = null
    private var loadAppsJob: Job? = null
    private var shortcutJob: Job? = null

    init {
        observePreferences()
        refreshInstalledApps()
        unregisterPackageCallback = appRepository.registerPackageChangeCallback {
            refreshInstalledApps()
        }
    }

    private fun observePreferences() {
        viewModelScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                _uiState.update { state ->
                    state.copy(preferences = prefs)
                }
                maybeSeedInitialDefaults()
            }
        }
    }

    fun refreshInstalledApps() {
        loadAppsJob?.cancel()
        loadAppsJob = viewModelScope.launch {
            val apps = appRepository.loadInstalledApps()
            _uiState.update { state ->
                state.copy(
                    allApps = apps,
                    isLoadingApps = false,
                    iconCacheCount = appRepository.cachedIconCount()
                )
            }
            maybeSeedInitialDefaults()
        }
    }

    private fun maybeSeedInitialDefaults() {
        val state = _uiState.value
        if (state.isLoadingApps || state.allApps.isEmpty() || state.preferences.hasInitializedDefaults) {
            return
        }

        // Seed dock and home screen ONLY from actually installed apps on the device (never fake entries)
        val apps = state.allApps
        val dockSeed = pickPreferredApps(
            apps = apps,
            keywords = listOf("dialer", "phone", "messaging", "messages", "sms", "browser", "chrome", "camera"),
            limit = 4
        )
        val dockKeys = dockSeed.map { it.componentKey }.toSet()
        val remaining = apps.filterNot { it.componentKey in dockKeys }
        val homeSeed = pickPreferredApps(
            apps = remaining,
            keywords = listOf("settings", "clock", "deskclock", "calendar", "gallery", "photos", "contacts", "calculator"),
            limit = 4
        )

        viewModelScope.launch {
            preferencesRepository.saveInitialDefaults(
                homeComponents = homeSeed.map { it.componentKey },
                dockComponents = dockSeed.map { it.componentKey }
            )
        }
    }

    private fun pickPreferredApps(
        apps: List<AppInfo>,
        keywords: List<String>,
        limit: Int
    ): List<AppInfo> {
        val chosen = mutableListOf<AppInfo>()
        for (keyword in keywords) {
            if (chosen.size >= limit) break
            val match = apps.firstOrNull { app ->
                app !in chosen && (
                    app.packageName.lowercase(Locale.US).contains(keyword) ||
                        app.normalizedLabel.contains(keyword)
                    )
            }
            if (match != null) chosen.add(match)
        }
        if (chosen.size < limit) {
            for (app in apps) {
                if (chosen.size >= limit) break
                if (app !in chosen) chosen.add(app)
            }
        }
        return chosen
    }

    fun refreshClock() {
        val updated = buildClockState(timeProvider())
        _uiState.update { state ->
            if (state.clock == updated) state else state.copy(clock = updated)
        }
    }

    fun updateBatteryState(percentage: Int, isCharging: Boolean, isFull: Boolean) {
        val updated = BatteryState(
            percentage = percentage.coerceIn(-1, 100),
            isCharging = isCharging,
            isFull = isFull
        )
        _uiState.update { state ->
            if (state.battery == updated) state else state.copy(battery = updated)
        }
    }

    fun refreshDefaultLauncherStatus() {
        val isDefault = appRepository.isDefaultLauncher()
        _uiState.update { state ->
            state.copy(isDefaultLauncher = isDefault)
        }
    }

    fun dismissDefaultLauncherBanner() {
        _uiState.update { it.copy(defaultBannerDismissed = true) }
    }

    // Navigation & Screen Transitions
    fun navigateToHome() {
        _uiState.update {
            it.copy(
                currentScreen = LauncherScreen.HOME,
                searchQuery = "",
                selectedSectionLetter = null,
                activeContextMenuApp = null,
                activeAppShortcuts = emptyList(),
                showHomeCustomizeSheet = false
            )
        }
    }

    fun openDrawer(focusSearch: Boolean = false) {
        _uiState.update {
            it.copy(
                currentScreen = LauncherScreen.DRAWER,
                showHomeCustomizeSheet = false,
                isHomeEditMode = false,
                selectedSectionLetter = null,
                searchQuery = if (focusSearch) it.searchQuery else ""
            )
        }
    }

    fun openSettings() {
        _uiState.update {
            it.copy(
                currentScreen = LauncherScreen.SETTINGS,
                showHomeCustomizeSheet = false,
                isHomeEditMode = false,
                activeContextMenuApp = null
            )
        }
    }

    fun openHiddenApps() {
        _uiState.update {
            it.copy(
                currentScreen = LauncherScreen.HIDDEN_APPS,
                activeContextMenuApp = null
            )
        }
    }

    fun handleBackNavigation(): Boolean {
        val state = _uiState.value
        return when {
            state.activeContextMenuApp != null -> {
                dismissAppContextMenu()
                true
            }
            state.showHomeCustomizeSheet -> {
                dismissHomeCustomizeSheet()
                true
            }
            state.isHomeEditMode -> {
                setHomeEditMode(false)
                true
            }
            state.currentScreen == LauncherScreen.HIDDEN_APPS -> {
                openSettings()
                true
            }
            state.currentScreen == LauncherScreen.SETTINGS -> {
                navigateToHome()
                true
            }
            state.currentScreen == LauncherScreen.DRAWER -> {
                navigateToHome()
                true
            }
            else -> false
        }
    }

    // Drawer search & section filtering
    fun updateSearchQuery(query: String) {
        _uiState.update {
            it.copy(
                searchQuery = query,
                selectedSectionLetter = if (query.isNotBlank()) null else it.selectedSectionLetter
            )
        }
    }

    fun selectSectionLetter(letter: Char?) {
        _uiState.update { it.copy(selectedSectionLetter = letter) }
    }

    // Icon loading (cached & async)
    fun getCachedIcon(componentKey: String): ImageBitmap? = appRepository.getCachedIcon(componentKey)

    suspend fun loadIcon(app: AppInfo): ImageBitmap? {
        val icon = appRepository.loadAppIcon(app)
        val count = appRepository.cachedIconCount()
        if (count != _uiState.value.iconCacheCount) {
            _uiState.update { it.copy(iconCacheCount = count) }
        }
        return icon
    }

    // App Launching & Context Actions
    fun launchApp(app: AppInfo, errorTemplate: (String) -> String) {
        val result = appRepository.launchApp(app)
        if (result.isFailure) {
            showMessage(errorTemplate(app.label))
        } else if (_uiState.value.currentScreen == LauncherScreen.DRAWER) {
            // Reset drawer quietly for next return to Home
            _uiState.update { it.copy(searchQuery = "", selectedSectionLetter = null) }
        }
    }

    fun openAppContextMenu(app: AppInfo) {
        _uiState.update {
            it.copy(
                activeContextMenuApp = app,
                activeAppShortcuts = emptyList()
            )
        }
        shortcutJob?.cancel()
        shortcutJob = viewModelScope.launch {
            val shortcuts = appRepository.loadAppShortcuts(app.packageName)
            _uiState.update { current ->
                if (current.activeContextMenuApp?.componentKey == app.componentKey) {
                    current.copy(activeAppShortcuts = shortcuts)
                } else {
                    current
                }
            }
        }
    }

    fun dismissAppContextMenu() {
        shortcutJob?.cancel()
        _uiState.update {
            it.copy(activeContextMenuApp = null, activeAppShortcuts = emptyList())
        }
    }

    fun launchShortcut(shortcut: AppShortcutItem, errorMessage: String) {
        dismissAppContextMenu()
        if (appRepository.launchShortcut(shortcut).isFailure) {
            showMessage(errorMessage)
        }
    }

    fun openAppInfo(packageName: String, errorMessage: String) {
        dismissAppContextMenu()
        if (appRepository.openAppInfo(packageName).isFailure) {
            showMessage(errorMessage)
        }
    }

    fun requestUninstall(packageName: String, errorMessage: String) {
        dismissAppContextMenu()
        if (appRepository.requestUninstall(packageName).isFailure) {
            showMessage(errorMessage)
        }
    }

    fun openWallpaperPicker(errorMessage: String) {
        dismissHomeCustomizeSheet()
        if (appRepository.openWallpaperPicker().isFailure) {
            showMessage(errorMessage)
        }
    }

    fun openClockApp() {
        appRepository.openClockApp()
    }

    fun createDefaultLauncherIntent(): Intent = appRepository.createDefaultLauncherIntent()

    fun openHomeSettings(errorMessage: String) {
        if (appRepository.openHomeSettings().isFailure) {
            showMessage(errorMessage)
        }
    }

    fun handleSwipeDown(fallbackNotice: String, errorMessage: String): Boolean {
        return when (_uiState.value.preferences.swipeDownAction) {
            SwipeDownAction.QUICK_SEARCH -> {
                openDrawer(focusSearch = true)
                true
            }
            SwipeDownAction.NOTIFICATIONS -> {
                val res = appRepository.openNotificationSettings()
                showMessage(if (res.isSuccess) fallbackNotice else errorMessage)
                false
            }
            SwipeDownAction.OFF -> false
        }
    }

    // Home Customization & Reordering
    fun openHomeCustomizeSheet() {
        _uiState.update { it.copy(showHomeCustomizeSheet = true) }
    }

    fun dismissHomeCustomizeSheet() {
        _uiState.update { it.copy(showHomeCustomizeSheet = false) }
    }

    fun setHomeEditMode(enabled: Boolean) {
        _uiState.update {
            it.copy(
                isHomeEditMode = enabled,
                showHomeCustomizeSheet = false
            )
        }
    }

    fun togglePinToHome(app: AppInfo, fullMessage: String) {
        val current = _uiState.value.preferences.homePinnedComponents
        val key = app.componentKey
        viewModelScope.launch {
            if (key in current) {
                preferencesRepository.saveHomePinnedComponents(current - key)
            } else if (current.size >= LauncherUiState.MAX_HOME_PINNED_APPS) {
                showMessage(fullMessage)
            } else {
                preferencesRepository.saveHomePinnedComponents(current + key)
            }
        }
    }

    fun togglePinToDock(app: AppInfo, fullMessage: String) {
        val current = _uiState.value.preferences.dockComponents
        val key = app.componentKey
        viewModelScope.launch {
            if (key in current) {
                preferencesRepository.saveDockComponents(current - key)
            } else if (current.size >= LauncherUiState.MAX_DOCK_APPS) {
                showMessage(fullMessage)
            } else {
                preferencesRepository.saveDockComponents(current + key)
            }
        }
    }

    fun reorderHomePinned(fromIndex: Int, toIndex: Int) {
        val validKeys = resolveOrderedApps(
            _uiState.value.allApps,
            _uiState.value.preferences.homePinnedComponents
        ).map { it.componentKey }
        if (fromIndex !in validKeys.indices || toIndex !in validKeys.indices || fromIndex == toIndex) {
            return
        }
        val mutable = validKeys.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        viewModelScope.launch {
            preferencesRepository.saveHomePinnedComponents(mutable)
        }
    }

    fun moveHomePinnedByDelta(componentKey: String, delta: Int) {
        val validKeys = resolveOrderedApps(
            _uiState.value.allApps,
            _uiState.value.preferences.homePinnedComponents
        ).map { it.componentKey }
        val index = validKeys.indexOf(componentKey)
        if (index == -1) return
        val target = (index + delta).coerceIn(0, validKeys.lastIndex)
        reorderHomePinned(index, target)
    }

    fun moveDockByDelta(componentKey: String, delta: Int) {
        val validKeys = resolveOrderedApps(
            _uiState.value.allApps,
            _uiState.value.preferences.dockComponents
        ).map { it.componentKey }
        val index = validKeys.indexOf(componentKey)
        if (index == -1) return
        val target = (index + delta).coerceIn(0, validKeys.lastIndex)
        if (target == index) return
        val mutable = validKeys.toMutableList()
        val moved = mutable.removeAt(index)
        mutable.add(target, moved)
        viewModelScope.launch {
            preferencesRepository.saveDockComponents(mutable)
        }
    }

    // Hidden Apps Management
    fun hideApp(app: AppInfo, message: String) {
        dismissAppContextMenu()
        val updatedHidden = _uiState.value.preferences.hiddenPackages + app.packageName
        viewModelScope.launch {
            preferencesRepository.saveHiddenPackages(updatedHidden)
        }
        showMessage(message)
    }

    fun unhideApp(app: AppInfo, message: String) {
        val updatedHidden = _uiState.value.preferences.hiddenPackages - app.packageName
        viewModelScope.launch {
            preferencesRepository.saveHiddenPackages(updatedHidden)
        }
        showMessage(message)
    }

    // Settings Mutations
    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch {
        preferencesRepository.setThemeMode(mode)
    }

    fun setHomeColumns(columns: Int) = viewModelScope.launch {
        preferencesRepository.setHomeColumns(columns)
    }

    fun setDrawerColumns(columns: Int) = viewModelScope.launch {
        preferencesRepository.setDrawerColumns(columns)
    }

    fun setDrawerLayout(layout: DrawerLayoutMode) = viewModelScope.launch {
        preferencesRepository.setDrawerLayout(layout)
    }

    fun setIconSize(size: IconSizeOption) = viewModelScope.launch {
        preferencesRepository.setIconSize(size)
    }

    fun setShowIconLabels(show: Boolean) = viewModelScope.launch {
        preferencesRepository.setShowIconLabels(show)
    }

    fun setShowClock(show: Boolean) = viewModelScope.launch {
        preferencesRepository.setShowClock(show)
    }

    fun setShowDate(show: Boolean) = viewModelScope.launch {
        preferencesRepository.setShowDate(show)
    }

    fun setUse24HourClock(enabled: Boolean) = viewModelScope.launch {
        preferencesRepository.setUse24HourClock(enabled)
    }

    fun setShowSystemWallpaper(enabled: Boolean) = viewModelScope.launch {
        preferencesRepository.setShowSystemWallpaper(enabled)
    }

    fun setMonochromeIcons(enabled: Boolean) = viewModelScope.launch {
        preferencesRepository.setMonochromeIcons(enabled)
    }

    fun setAnimationLevel(level: AnimationLevel) = viewModelScope.launch {
        preferencesRepository.setAnimationLevel(level)
    }

    fun setAutoFocusSearch(enabled: Boolean) = viewModelScope.launch {
        preferencesRepository.setAutoFocusSearch(enabled)
    }

    fun setSwipeDownAction(action: SwipeDownAction) = viewModelScope.launch {
        preferencesRepository.setSwipeDownAction(action)
    }

    fun resetAllSettings(doneMessage: String) {
        viewModelScope.launch {
            preferencesRepository.resetAllPreferences()
            _uiState.update {
                it.copy(
                    isHomeEditMode = false,
                    showHomeCustomizeSheet = false,
                    searchQuery = "",
                    selectedSectionLetter = null
                )
            }
            showMessage(doneMessage)
        }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        unregisterPackageCallback?.invoke()
        unregisterPackageCallback = null
    }

    companion object {
        fun resolveOrderedApps(allApps: List<AppInfo>, orderedKeys: List<String>): List<AppInfo> {
            if (allApps.isEmpty() || orderedKeys.isEmpty()) return emptyList()
            val byComponent = allApps.associateBy { it.componentKey }
            val byPackage = allApps.associateBy { it.packageName }
            return orderedKeys.mapNotNull { key ->
                byComponent[key] ?: byPackage[key]
            }.distinctBy { it.componentKey }
        }

        fun filterDrawerApps(
            allApps: List<AppInfo>,
            hiddenPackages: Set<String>,
            query: String,
            sectionLetter: Char?
        ): List<AppInfo> {
            val trimmed = query.trim().lowercase(Locale.getDefault())
            return allApps.filter { app ->
                if (app.packageName in hiddenPackages) return@filter false
                val matchesQuery = trimmed.isEmpty() ||
                    app.normalizedLabel.contains(trimmed) ||
                    app.packageName.lowercase(Locale.getDefault()).contains(trimmed)
                val matchesLetter = sectionLetter == null || app.sectionLetter == sectionLetter
                matchesQuery && matchesLetter
            }
        }

        fun buildClockState(now: Date): ClockState {
            val locale = Locale.getDefault()
            val hour24 = SimpleDateFormat("HH", locale).format(now)
            val hour12 = SimpleDateFormat("hh", locale).format(now)
            val minute = SimpleDateFormat("mm", locale).format(now)
            val amPm = SimpleDateFormat("a", locale).format(now).uppercase(locale)
            val dayOfWeek = SimpleDateFormat("EEE", locale).format(now).uppercase(locale)
            val datePart = SimpleDateFormat("dd MMM", locale).format(now).uppercase(locale)
            return ClockState(
                hour24 = hour24,
                hour12 = hour12,
                minute = minute,
                amPm = amPm,
                dateLine = "$dayOfWeek // $datePart"
            )
        }
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val appCtx = context.applicationContext
            return LauncherViewModel(
                appRepository = AndroidAppRepository(appCtx),
                preferencesRepository = LauncherPreferencesRepository(appCtx)
            ) as T
        }
    }
}
