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
import com.example.model.AccentPalette
import com.example.model.AnimationLevel
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.BatteryState
import com.example.model.ClockState
import com.example.model.DrawerLayoutMode
import com.example.model.IconSizeOption
import com.example.model.LauncherScreen
import com.example.model.LauncherTelemetry
import com.example.model.LauncherUiState
import com.example.model.SwipeDownAction
import com.example.model.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    private val timeProvider: () -> Date = { Date() },
    private val packageRefreshDebounceMs: Long = DEFAULT_PACKAGE_REFRESH_DEBOUNCE_MS
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        LauncherUiState(
            clock = buildClockState(timeProvider()),
            isDefaultLauncher = appRepository.isDefaultLauncher()
        )
    )
    val uiState: StateFlow<LauncherUiState> = _uiState.asStateFlow()

    // Separated telemetry state so icon cache updates never trigger Home or Drawer recompositions
    private val _telemetry = MutableStateFlow(
        LauncherTelemetry(
            iconCacheBudgetBytes = appRepository.iconCacheBudgetBytes()
        )
    )
    val telemetry: StateFlow<LauncherTelemetry> = _telemetry.asStateFlow()

    private var unregisterPackageCallback: (() -> Unit)? = null
    private var loadAppsJob: Job? = null
    private var packageRefreshDebounceJob: Job? = null
    private var shortcutJob: Job? = null
    private var wasHiddenSinceLastVisible: Boolean = false

    init {
        observePreferences()
        refreshInstalledApps(showLoadingIfEmpty = true)
    }

    private fun observePreferences() {
        viewModelScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                _uiState.update { state ->
                    if (state.preferences == prefs) state else state.copy(preferences = prefs)
                }
                maybeSeedInitialDefaults()
            }
        }
    }

    /**
     * Lifecycle-aware callback registration called from [MainActivity.onStart].
     * Ensures zero background LauncherApps.Callback wakeups while hidden, while checking for
     * any package installs/updates/removals that occurred while the user was in another app.
     */
    fun onLauncherVisible() {
        if (unregisterPackageCallback == null) {
            unregisterPackageCallback = appRepository.registerPackageChangeCallback {
                schedulePackageRefresh()
            }
        }
        if (wasHiddenSinceLastVisible) {
            wasHiddenSinceLastVisible = false
            refreshInstalledApps(showLoadingIfEmpty = false)
        }
    }

    /**
     * Called from [MainActivity.onStop] to detach package callbacks and pending debounces
     * when the launcher is no longer visible.
     */
    fun onLauncherHidden() {
        wasHiddenSinceLastVisible = true
        packageRefreshDebounceJob?.cancel()
        packageRefreshDebounceJob = null
        unregisterPackageCallback?.invoke()
        unregisterPackageCallback = null
    }

    fun onTrimMemory(trimFraction: Float) {
        appRepository.trimIconCache(trimFraction)
    }

    /**
     * Debounces rapid bursts of package-change events (such as bulk Play Store updates)
     * into a single app discovery refresh.
     */
    fun schedulePackageRefresh() {
        packageRefreshDebounceJob?.cancel()
        packageRefreshDebounceJob = viewModelScope.launch {
            if (packageRefreshDebounceMs > 0L) {
                delay(packageRefreshDebounceMs)
            }
            refreshInstalledApps(showLoadingIfEmpty = false)
        }
    }

    fun retryAppDiscovery() {
        refreshInstalledApps(showLoadingIfEmpty = true)
    }

    fun refreshInstalledApps(showLoadingIfEmpty: Boolean = true) {
        loadAppsJob?.cancel()
        loadAppsJob = viewModelScope.launch {
            val hadExistingApps = _uiState.value.allApps.isNotEmpty()
            if (showLoadingIfEmpty && !hadExistingApps) {
                _uiState.update { state ->
                    if (state.isLoadingApps && state.appDiscoveryError == null) {
                        state
                    } else {
                        state.copy(isLoadingApps = true, appDiscoveryError = null)
                    }
                }
            }

            try {
                val apps = appRepository.loadInstalledApps()
                _uiState.update { state ->
                    if (state.allApps == apps && !state.isLoadingApps && state.appDiscoveryError == null) {
                        state
                    } else {
                        state.copy(
                            allApps = apps,
                            isLoadingApps = false,
                            appDiscoveryError = null
                        )
                    }
                }
                maybeSeedInitialDefaults()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val errorDetail = t.message?.trim().orEmpty().ifEmpty { DEFAULT_DISCOVERY_ERROR }
                _uiState.update { state ->
                    // Preserve last successfully loaded app list while exposing retryable error state
                    state.copy(
                        isLoadingApps = false,
                        appDiscoveryError = errorDetail
                    )
                }
            }
        }
    }

    /**
     * Refreshes cache and app telemetry only on demand (e.g., when entering Settings).
     */
    fun refreshTelemetry() {
        val updated = LauncherTelemetry(
            installedAppCount = _uiState.value.allApps.size,
            cachedIconCount = appRepository.cachedIconCount(),
            iconCacheBytes = appRepository.iconCacheBytes(),
            iconCacheBudgetBytes = appRepository.iconCacheBudgetBytes()
        )
        _telemetry.update { current ->
            if (current == updated) current else updated
        }
    }

    private fun maybeSeedInitialDefaults() {
        val state = _uiState.value
        if (state.isLoadingApps || state.allApps.isEmpty() || state.preferences.hasInitializedDefaults) {
            return
        }

        // Seed dock and home screen ONLY from actually installed apps on the device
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
            if (state.isDefaultLauncher == isDefault) state else state.copy(isDefaultLauncher = isDefault)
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
        refreshTelemetry()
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

    // Icon loading (pure repository delegation — zero LauncherUiState mutations)
    fun getCachedIcon(componentKey: String): ImageBitmap? = appRepository.getCachedIcon(componentKey)

    suspend fun loadIcon(app: AppInfo): ImageBitmap? = appRepository.loadAppIcon(app)

    // App Launching & Context Actions
    fun launchApp(app: AppInfo, errorTemplate: (String) -> String) {
        val result = appRepository.launchApp(app)
        if (result.isFailure) {
            showMessage(errorTemplate(app.label))
        } else if (_uiState.value.currentScreen == LauncherScreen.DRAWER) {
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
            val shortcuts = try {
                appRepository.loadAppShortcuts(app.packageName)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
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

    fun setAccentPalette(palette: AccentPalette) = viewModelScope.launch {
        preferencesRepository.setAccentPalette(palette)
    }

    fun setUseDynamicColor(enabled: Boolean) = viewModelScope.launch {
        preferencesRepository.setUseDynamicColor(enabled)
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
        packageRefreshDebounceJob?.cancel()
        unregisterPackageCallback?.invoke()
        unregisterPackageCallback = null
        appRepository.release()
    }

    companion object {
        private const val DEFAULT_PACKAGE_REFRESH_DEBOUNCE_MS = 250L
        private const val DEFAULT_DISCOVERY_ERROR = "Unable to query installed applications"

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
            val normalizedQuery = AndroidAppRepository.normalizeSearchText(query)
            return allApps.filter { app ->
                if (app.packageName in hiddenPackages) return@filter false
                val matchesQuery = normalizedQuery.isEmpty() ||
                    app.normalizedLabel.contains(normalizedQuery) ||
                    app.packageName.lowercase(Locale.ROOT).contains(normalizedQuery)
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
