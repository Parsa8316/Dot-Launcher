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
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.LauncherBackupManager
import com.example.data.iconpack.IconPackInfo
import com.example.data.workspace.RoomWorkspaceRepository
import com.example.data.workspace.WorkspaceDatabase
import com.example.data.workspace.WorkspaceRepository
import com.example.data.workspace.WorkspaceResult
import com.example.data.workspace.WorkspaceSnapshot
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
import com.example.notifications.NotificationAccessHelper
import com.example.notifications.NotificationDotStore
import com.example.widgets.AndroidWidgetHostBridge
import com.example.widgets.PendingWidgetBindRequest
import com.example.widgets.WidgetHostBridge
import com.example.widgets.WidgetProviderOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LauncherViewModel(
    private val appRepository: AppRepository,
    private val preferencesRepository: LauncherPreferencesRepository,
    private val workspaceRepository: WorkspaceRepository? = null,
    private val widgetHostBridge: WidgetHostBridge? = null,
    private val notificationDotStore: NotificationDotStore = NotificationDotStore.shared,
    private val notificationAccessChecker: () -> Boolean = { false },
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

    // Separated persistent Room workspace state (multi-page Home, folders, widgets)
    private val _workspace = MutableStateFlow(WorkspaceSnapshot())
    val workspace: StateFlow<WorkspaceSnapshot> = _workspace.asStateFlow()

    // Separated notification-dot state (strictly in-memory, metadata-only, disabled by default)
    val notificationDotCounts: StateFlow<Map<String, Int>> = notificationDotStore.activeCounts

    private val _notificationAccessGranted = MutableStateFlow(false)
    val notificationAccessGranted: StateFlow<Boolean> = _notificationAccessGranted.asStateFlow()

    private val _installedIconPacks = MutableStateFlow<List<IconPackInfo>>(emptyList())
    val installedIconPacks: StateFlow<List<IconPackInfo>> = _installedIconPacks.asStateFlow()

    private val _installedWidgetProviders = MutableStateFlow<List<WidgetProviderOption>>(emptyList())
    val installedWidgetProviders: StateFlow<List<WidgetProviderOption>> =
        _installedWidgetProviders.asStateFlow()

    private val _openFolderId = MutableStateFlow<Long?>(null)
    val openFolderId: StateFlow<Long?> = _openFolderId.asStateFlow()

    private val _folderActionError = MutableStateFlow<String?>(null)
    val folderActionError: StateFlow<String?> = _folderActionError.asStateFlow()

    private val _showPageManagerSheet = MutableStateFlow(false)
    val showPageManagerSheet: StateFlow<Boolean> = _showPageManagerSheet.asStateFlow()

    private val _showIconPackDialog = MutableStateFlow(false)
    val showIconPackDialog: StateFlow<Boolean> = _showIconPackDialog.asStateFlow()

    private var unregisterPackageCallback: (() -> Unit)? = null
    private var loadAppsJob: Job? = null
    private var packageRefreshDebounceJob: Job? = null
    private var shortcutJob: Job? = null
    private var wasHiddenSinceLastVisible: Boolean = false
    private var hasAttemptedLegacyMigration: Boolean = false
    @Volatile
    private var startupRecoveryCompleted: Boolean = workspaceRepository == null

    init {
        refreshNotificationAccessStatus()
        runStartupRestoreRecovery()
        observePreferences()
        observeWorkspace()
        refreshInstalledApps(showLoadingIfEmpty = true)
    }

    private fun runStartupRestoreRecovery() {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
                workspaceRepository = repo,
                preferencesRepository = preferencesRepository
            )
            startupRecoveryCompleted = true
            maybeMigrateLegacyWorkspace()
        }
    }

    private fun observePreferences() {
        viewModelScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                _uiState.update { state ->
                    if (state.preferences == prefs) state else state.copy(preferences = prefs)
                }

                // Sync active icon pack safely (fallback cleanly if pack was uninstalled)
                val requestedPack = prefs.selectedIconPackPackage
                if (requestedPack != null && !appRepository.isIconPackInstalled(requestedPack)) {
                    appRepository.setSelectedIconPack(null)
                    preferencesRepository.setSelectedIconPack(null)
                } else {
                    appRepository.setSelectedIconPack(requestedPack)
                }

                // Sync optional notification dots preference only when Notification Access is granted
                syncNotificationDotStoreState(prefs.notificationDotsEnabled)

                maybeSeedInitialDefaults()
                maybeMigrateLegacyWorkspace()
            }
        }
    }

    private fun observeWorkspace() {
        val repo = workspaceRepository ?: return
        viewModelScope.launch {
            repo.workspace.collect { snapshot ->
                _workspace.value = snapshot
                val openId = _openFolderId.value
                if (openId != null && snapshot.findFolder(openId) == null) {
                    _openFolderId.value = null
                    _folderActionError.value = null
                }
            }
        }
    }

    private fun maybeMigrateLegacyWorkspace() {
        val repo = workspaceRepository ?: return
        val prefs = _uiState.value.preferences
        if (!startupRecoveryCompleted || hasAttemptedLegacyMigration || !prefs.hasInitializedDefaults) return
        hasAttemptedLegacyMigration = true
        viewModelScope.launch(Dispatchers.IO) {
            val firstPageId = repo.migrateLegacyHomeIfNeeded(
                legacyHomeComponents = prefs.homePinnedComponents,
                dockComponents = prefs.dockComponents,
                defaultPageTitle = "Home"
            )
            if (prefs.activeHomePageId <= 0L && firstPageId > 0L) {
                preferencesRepository.setActiveHomePageId(firstPageId)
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
            unregisterPackageCallback = appRepository.registerPackageEventCallback(
                onPackageRemoved = { removedPkg ->
                    handlePackageUninstalled(removedPkg)
                },
                onPackagesChanged = {
                    schedulePackageRefresh()
                }
            )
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

    private fun handlePackageUninstalled(packageName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val orphanedWidgetIds = workspaceRepository?.handlePackageRemoved(packageName).orEmpty()
            orphanedWidgetIds.forEach { widgetId ->
                widgetHostBridge?.deleteAppWidgetId(widgetId)
            }
            if (_uiState.value.preferences.selectedIconPackPackage == packageName) {
                preferencesRepository.setSelectedIconPack(null)
            }
        }
    }

    fun onTrimMemory(trimFraction: Float) {
        appRepository.trimIconCache(trimFraction)
    }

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
                maybeMigrateLegacyWorkspace()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val errorDetail = t.message?.trim().orEmpty().ifEmpty { DEFAULT_DISCOVERY_ERROR }
                _uiState.update { state ->
                    state.copy(
                        isLoadingApps = false,
                        appDiscoveryError = errorDetail
                    )
                }
            }
        }
    }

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

    fun refreshNotificationAccessStatus() {
        val granted = runCatching { notificationAccessChecker() }.getOrDefault(false)
        _notificationAccessGranted.value = granted
        if (!granted) {
            notificationDotStore.onPermissionRevoked()
        } else {
            syncNotificationDotStoreState(_uiState.value.preferences.notificationDotsEnabled)
        }
    }

    private fun syncNotificationDotStoreState(preferenceEnabled: Boolean) {
        val accessGranted = _notificationAccessGranted.value
        val shouldTrack = preferenceEnabled && accessGranted
        notificationDotStore.setEnabled(shouldTrack)
    }

    private fun maybeSeedInitialDefaults() {
        val state = _uiState.value
        if (state.isLoadingApps || state.allApps.isEmpty() || state.preferences.hasInitializedDefaults) {
            return
        }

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
            val homeKeys = homeSeed.map { it.componentKey }
            val dockList = dockSeed.map { it.componentKey }
            preferencesRepository.saveInitialDefaults(
                homeComponents = homeKeys,
                dockComponents = dockList
            )
            workspaceRepository?.let { repo ->
                hasAttemptedLegacyMigration = true
                val firstPageId = withContext(Dispatchers.IO) {
                    repo.migrateLegacyHomeIfNeeded(
                        legacyHomeComponents = homeKeys,
                        dockComponents = dockList,
                        defaultPageTitle = "Home"
                    )
                }
                if (firstPageId > 0L) {
                    preferencesRepository.setActiveHomePageId(firstPageId)
                }
            }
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
        _openFolderId.value = null
        _folderActionError.value = null
        _showPageManagerSheet.value = false
        _showIconPackDialog.value = false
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
        _openFolderId.value = null
        _showPageManagerSheet.value = false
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
        refreshNotificationAccessStatus()
        refreshIconPacks()
        _openFolderId.value = null
        _showPageManagerSheet.value = false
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

    fun openWidgetPicker() {
        _openFolderId.value = null
        _showPageManagerSheet.value = false
        _uiState.update {
            it.copy(
                currentScreen = LauncherScreen.WIDGET_PICKER,
                showHomeCustomizeSheet = false,
                activeContextMenuApp = null
            )
        }
        refreshWidgetProviders()
    }

    fun handleBackNavigation(): Boolean {
        val state = _uiState.value
        return when {
            _showIconPackDialog.value -> {
                _showIconPackDialog.value = false
                true
            }
            _showPageManagerSheet.value -> {
                _showPageManagerSheet.value = false
                true
            }
            _openFolderId.value != null -> {
                _openFolderId.value = null
                _folderActionError.value = null
                true
            }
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
            state.currentScreen == LauncherScreen.WIDGET_PICKER -> {
                navigateToHome()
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

    // Icon loading
    fun getCachedIcon(componentKey: String): ImageBitmap? = appRepository.getCachedIcon(componentKey)

    suspend fun loadIcon(app: AppInfo): ImageBitmap? = appRepository.loadAppIcon(app)

    // App Launching & Context Actions
    fun launchApp(app: AppInfo, errorTemplate: (String) -> String) {
        val result = appRepository.launchApp(app)
        if (result.isFailure) {
            showMessage(errorTemplate(app.label))
        } else {
            _openFolderId.value = null
            if (_uiState.value.currentScreen == LauncherScreen.DRAWER) {
                _uiState.update { it.copy(searchQuery = "", selectedSectionLetter = null) }
            }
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

    // Home Customization, Multi-Page Workspace & Folders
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

    fun openPageManager() {
        _uiState.update { it.copy(showHomeCustomizeSheet = false) }
        _showPageManagerSheet.value = true
    }

    fun dismissPageManager() {
        _showPageManagerSheet.value = false
    }

    fun openFolder(folderId: Long) {
        _folderActionError.value = null
        _openFolderId.value = folderId
    }

    fun closeFolder() {
        _folderActionError.value = null
        _openFolderId.value = null
    }

    fun activePageId(): Long {
        val pages = _workspace.value.pages
        if (pages.isEmpty()) return -1L
        val prefId = _uiState.value.preferences.activeHomePageId
        return pages.firstOrNull { it.id == prefId }?.id ?: pages.first().id
    }

    fun selectActiveHomePage(pageId: Long) {
        if (_uiState.value.preferences.activeHomePageId == pageId) return
        viewModelScope.launch {
            preferencesRepository.setActiveHomePageId(pageId)
        }
    }

    fun createHomePage(title: String, limitReachedMsg: String) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val createdId = repo.createPage(title)
            if (createdId == null) {
                showMessage(limitReachedMsg)
            } else {
                preferencesRepository.setActiveHomePageId(createdId)
            }
        }
    }

    fun renameHomePage(pageId: Long, newTitle: String) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.renamePage(pageId, newTitle)
        }
    }

    fun deleteHomePage(pageId: Long, cannotDeleteLastMsg: String) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = repo.deletePage(pageId)) {
                WorkspaceResult.CannotDeleteLastPage -> showMessage(cannotDeleteLastMsg)
                is WorkspaceResult.WidgetRemoved -> {
                    res.removedWidgetIds.forEach { widgetHostBridge?.deleteAppWidgetId(it) }
                    val remainingFirst = repo.getSnapshot().pages.firstOrNull()?.id ?: -1L
                    if (_uiState.value.preferences.activeHomePageId == pageId) {
                        preferencesRepository.setActiveHomePageId(remainingFirst)
                    }
                }
                else -> {
                    val remainingFirst = repo.getSnapshot().pages.firstOrNull()?.id ?: -1L
                    if (_uiState.value.preferences.activeHomePageId == pageId) {
                        preferencesRepository.setActiveHomePageId(remainingFirst)
                    }
                }
            }
        }
    }

    fun moveHomePageByDelta(pageId: Long, delta: Int) {
        val repo = workspaceRepository ?: return
        val pages = _workspace.value.pages.map { it.id }
        val idx = pages.indexOf(pageId)
        if (idx == -1) return
        val target = (idx + delta).coerceIn(0, pages.lastIndex)
        if (target == idx) return
        val mutable = pages.toMutableList()
        val moved = mutable.removeAt(idx)
        mutable.add(target, moved)
        viewModelScope.launch(Dispatchers.IO) {
            repo.reorderPages(mutable)
        }
    }

    fun reorderWorkspacePageItems(pageId: Long, fromIndex: Int, toIndex: Int) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.reorderPageItems(pageId, fromIndex, toIndex)
        }
    }

    fun moveWorkspaceItemByDelta(pageId: Long, itemId: Long, delta: Int) {
        val page = _workspace.value.pages.firstOrNull { it.id == pageId } ?: return
        val index = page.items.indexOfFirst { it.id == itemId }
        if (index == -1) return
        val target = (index + delta).coerceIn(0, page.items.lastIndex)
        if (target != index) {
            reorderWorkspacePageItems(pageId, index, target)
        }
    }

    fun moveWorkspaceItemToPage(itemId: Long, targetPageId: Long, fullMessage: String) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (repo.moveItemToPage(itemId, targetPageId) == WorkspaceResult.LimitReached) {
                showMessage(fullMessage)
            }
        }
    }

    fun removeWorkspaceItem(itemId: Long) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = repo.removeItem(itemId)) {
                is WorkspaceResult.WidgetRemoved -> {
                    res.removedWidgetIds.forEach { widgetHostBridge?.deleteAppWidgetId(it) }
                }
                else -> Unit
            }
        }
    }

    fun createFolderOnPage(
        pageId: Long,
        name: String,
        componentKeys: List<String>,
        fullMessage: String
    ) {
        val repo = workspaceRepository ?: return
        val dockSet = _uiState.value.preferences.dockComponents.toSet()
        viewModelScope.launch(Dispatchers.IO) {
            val id = repo.createFolder(pageId, name, componentKeys, dockSet)
            if (id == null) {
                showMessage(fullMessage)
            }
        }
    }

    fun mergeAppsIntoFolder(
        pageId: Long,
        draggedItemId: Long,
        targetItemId: Long,
        defaultFolderName: String
    ) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.mergeAppsIntoFolder(pageId, draggedItemId, targetItemId, defaultFolderName)
        }
    }

    fun renameFolder(folderId: Long, newName: String) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.renameFolder(folderId, newName)
        }
    }

    fun addAppToFolder(
        folderId: Long,
        app: AppInfo,
        alreadyPlacedMessage: String,
        fullMessage: String
    ) {
        val repo = workspaceRepository ?: return
        val dockSet = _uiState.value.preferences.dockComponents.toSet()
        _folderActionError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            when (repo.addAppToFolder(folderId, app.componentKey, dockSet)) {
                WorkspaceResult.AlreadyPlaced -> showMessage(alreadyPlacedMessage)
                WorkspaceResult.LimitReached -> showMessage(fullMessage)
                else -> Unit
            }
        }
    }

    fun removeAppFromFolder(folderId: Long, componentKey: String) {
        val repo = workspaceRepository ?: return
        _folderActionError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            repo.removeAppFromFolder(folderId, componentKey)
        }
    }

    fun moveAppFromFolderToPage(
        folderId: Long,
        componentKey: String,
        targetPageId: Long,
        fullMessage: String
    ) {
        val repo = workspaceRepository ?: return
        _folderActionError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            if (repo.moveAppFromFolderToPage(folderId, componentKey, targetPageId) ==
                WorkspaceResult.LimitReached
            ) {
                _folderActionError.value = fullMessage
                showMessage(fullMessage)
            }
        }
    }

    fun reorderFolderApps(folderId: Long, fromIndex: Int, toIndex: Int) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.reorderFolderApps(folderId, fromIndex, toIndex)
        }
    }

    fun deleteFolder(
        folderId: Long,
        releaseAppsToPage: Boolean,
        insufficientSpaceMessage: String = ""
    ) {
        val repo = workspaceRepository ?: return
        val dockSet = _uiState.value.preferences.dockComponents.toSet()
        viewModelScope.launch(Dispatchers.IO) {
            when (repo.deleteFolder(folderId, releaseAppsToPage, dockSet)) {
                WorkspaceResult.Success -> {
                    _folderActionError.value = null
                    if (_openFolderId.value == folderId) {
                        _openFolderId.value = null
                    }
                }

                WorkspaceResult.LimitReached -> {
                    // Keep the folder open & accessible so the user can move or remove apps first.
                    if (insufficientSpaceMessage.isNotBlank()) {
                        _folderActionError.value = insufficientSpaceMessage
                        showMessage(insufficientSpaceMessage)
                    }
                }

                WorkspaceResult.NotFound -> {
                    _folderActionError.value = null
                    if (_openFolderId.value == folderId) {
                        _openFolderId.value = null
                    }
                }

                else -> Unit
            }
        }
    }

    // Native App Widgets
    fun refreshWidgetProviders() {
        val bridge = widgetHostBridge ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _installedWidgetProviders.value = bridge.discoverProviders()
        }
    }

    fun persistBoundWidget(
        request: PendingWidgetBindRequest,
        successMessage: String,
        errorMessage: String
    ) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val providerStr = request.provider.flattenToString()
            val ok = if (request.rebindExistingItemId != null) {
                repo.rebindWidget(
                    itemId = request.rebindExistingItemId,
                    newAppWidgetId = request.appWidgetId,
                    providerComponent = providerStr,
                    label = request.label
                ) == WorkspaceResult.Success
            } else {
                val targetPage = if (request.targetPageId > 0L) {
                    request.targetPageId
                } else {
                    repo.getSnapshot().pages.firstOrNull()?.id ?: -1L
                }
                repo.addWidget(
                    pageId = targetPage,
                    appWidgetId = request.appWidgetId,
                    providerComponent = providerStr,
                    label = request.label,
                    colSpan = request.colSpan,
                    rowSpan = request.rowSpan,
                    needsRebind = false
                ) != null
            }
            if (!ok) {
                widgetHostBridge?.deleteAppWidgetId(request.appWidgetId)
                showMessage(errorMessage)
            } else {
                navigateToHome()
                showMessage(successMessage)
            }
        }
    }

    fun updateWidgetSpan(itemId: Long, colSpan: Int, rowSpan: Int) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateWidgetSpan(itemId, colSpan, rowSpan)
        }
    }

    // Icon Packs
    fun refreshIconPacks() {
        viewModelScope.launch(Dispatchers.IO) {
            _installedIconPacks.value = appRepository.discoverIconPacks()
        }
    }

    fun openIconPackDialog() {
        refreshIconPacks()
        _showIconPackDialog.value = true
    }

    fun dismissIconPackDialog() {
        _showIconPackDialog.value = false
    }

    fun selectIconPack(packageName: String?, appliedMessage: String) {
        _showIconPackDialog.value = false
        viewModelScope.launch {
            appRepository.setSelectedIconPack(packageName)
            preferencesRepository.setSelectedIconPack(packageName)
            refreshTelemetry()
            showMessage(appliedMessage)
        }
    }

    // Notification Dots
    fun setNotificationDotsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            if (enabled) {
                val granted = runCatching { notificationAccessChecker() }.getOrDefault(false)
                _notificationAccessGranted.value = granted
                notificationDotStore.setEnabled(granted)
            } else {
                notificationDotStore.setEnabled(false)
            }
            preferencesRepository.setNotificationDotsEnabled(enabled)
        }
    }

    // Backup & Restore (SAF)
    suspend fun buildBackupJson(appVersion: String = "1.5.1"): String {
        val snapshot = workspaceRepository?.getSnapshot() ?: _workspace.value
        return LauncherBackupManager.exportToJson(
            preferences = _uiState.value.preferences,
            workspace = snapshot,
            appVersion = appVersion
        )
    }

    suspend fun restoreFromBackupJson(rawJson: String): BackupRestoreResult {
        val repo = workspaceRepository
            ?: return BackupRestoreResult.Failure(
                com.example.data.backup.BackupErrorType.IO_ERROR,
                "Workspace storage is unavailable."
            )
        val installedKeys = _uiState.value.allApps.map { it.componentKey }.toSet()
        return withContext(Dispatchers.IO) {
            val result = LauncherBackupManager.restoreFromJson(
                rawJson = rawJson,
                installedComponentKeys = installedKeys,
                isIconPackInstalled = { pkg -> appRepository.isIconPackInstalled(pkg) },
                workspaceRepository = repo,
                preferencesRepository = preferencesRepository
            )
            if (result is BackupRestoreResult.Success) {
                result.previousWidgetIdsToRelease.forEach { oldId ->
                    widgetHostBridge?.deleteAppWidgetId(oldId)
                }
                refreshTelemetry()
            }
            result
        }
    }

    fun togglePinToHome(app: AppInfo, fullMessage: String) {
        val repo = workspaceRepository
        if (repo != null) {
            val key = app.componentKey
            val placed = _workspace.value.allPlacedComponentKeys()
            val dockSet = _uiState.value.preferences.dockComponents.toSet()
            viewModelScope.launch(Dispatchers.IO) {
                if (key in placed) {
                    repo.removeAppByComponent(key)
                } else {
                    val targetPageId = activePageId().takeIf { it > 0L }
                        ?: repo.getSnapshot().pages.firstOrNull()?.id
                        ?: repo.migrateLegacyHomeIfNeeded(emptyList(), dockSet.toList(), "Home")
                    when (repo.addAppToPage(targetPageId, key, dockSet)) {
                        WorkspaceResult.LimitReached -> showMessage(fullMessage)
                        else -> Unit
                    }
                }
            }
            return
        }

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
                // Prevent duplicates between Home/Folders and global Dock
                workspaceRepository?.let { repo ->
                    withContext(Dispatchers.IO) {
                        repo.removeAppByComponent(key)
                    }
                }
                preferencesRepository.saveDockComponents(current + key)
            }
        }
    }

    fun reorderHomePinned(fromIndex: Int, toIndex: Int) {
        val repo = workspaceRepository
        if (repo != null) {
            val pageId = activePageId()
            if (pageId > 0L) {
                reorderWorkspacePageItems(pageId, fromIndex, toIndex)
                return
            }
        }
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
            appRepository.setSelectedIconPack(null)
            notificationDotStore.setEnabled(false)
            preferencesRepository.resetAllPreferences()
            _openFolderId.value = null
            _showPageManagerSheet.value = false
            _showIconPackDialog.value = false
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
            val workspaceDb = WorkspaceDatabase.getInstance(appCtx)
            return LauncherViewModel(
                appRepository = AndroidAppRepository(appCtx),
                preferencesRepository = LauncherPreferencesRepository(appCtx),
                workspaceRepository = RoomWorkspaceRepository(workspaceDb),
                widgetHostBridge = AndroidWidgetHostBridge.getShared(appCtx),
                notificationDotStore = NotificationDotStore.shared,
                notificationAccessChecker = {
                    NotificationAccessHelper.isNotificationAccessGranted(appCtx)
                }
            ) as T
        }
    }
}
