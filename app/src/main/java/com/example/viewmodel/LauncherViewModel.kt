package com.example.viewmodel

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.AndroidAppRepository
import com.example.data.AppRepository
import com.example.data.LauncherPreferencesRepository
import com.example.data.PreferencesBackupStore
import com.example.data.backup.BackupErrorType
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.LauncherBackupManager
import com.example.data.backup.RecoveryFailureReason
import com.example.data.backup.RestoreRecoveryResult
import com.example.data.backup.StartupRecoveryState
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
import com.example.model.HomeGestureAction
import com.example.model.HomeGestureSlot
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class LauncherViewModel(
    private val appRepository: AppRepository,
    private val preferencesRepository: LauncherPreferencesRepository,
    private val workspaceRepository: WorkspaceRepository? = null,
    private val widgetHostBridge: WidgetHostBridge? = null,
    private val notificationDotStore: NotificationDotStore = NotificationDotStore.shared,
    private val notificationAccessChecker: () -> Boolean = { false },
    private val timeProvider: () -> Date = { Date() },
    private val packageRefreshDebounceMs: Long = DEFAULT_PACKAGE_REFRESH_DEBOUNCE_MS,
    private val preferencesBackupStore: PreferencesBackupStore = preferencesRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val notificationDotsSupported: Boolean = BuildConfig.NOTIFICATION_DOTS_SUPPORTED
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

    private val _showDockOverflowDialog = MutableStateFlow(false)
    val showDockOverflowDialog: StateFlow<Boolean> = _showDockOverflowDialog.asStateFlow()

    private val _pendingDockCleanupComponents = MutableStateFlow<Set<String>>(emptySet())
    val pendingDockCleanupComponents: StateFlow<Set<String>> =
        _pendingDockCleanupComponents.asStateFlow()

    private val _dockReconciliationError = MutableStateFlow(false)
    val dockReconciliationError: StateFlow<Boolean> = _dockReconciliationError.asStateFlow()

    private val _startupRecoveryState = MutableStateFlow<StartupRecoveryState>(
        if (workspaceRepository == null) StartupRecoveryState.Ready else StartupRecoveryState.Checking
    )
    val startupRecoveryState: StateFlow<StartupRecoveryState> = _startupRecoveryState.asStateFlow()

    private val recoveryMutex = Mutex()
    private val startupInitMutex = Mutex()
    private val dockTransferMutex = Mutex()
    private var unregisterPackageCallback: (() -> Unit)? = null
    private var loadAppsJob: Job? = null
    private var packageRefreshDebounceJob: Job? = null
    private var shortcutJob: Job? = null
    private var wasHiddenSinceLastVisible: Boolean = false
    private var hasAttemptedLegacyMigration: Boolean = false
    @Volatile
    private var startupRecoveryCompleted: Boolean = workspaceRepository == null

    val isStartupRecoveryCompleted: Boolean
        get() = startupRecoveryCompleted && _startupRecoveryState.value is StartupRecoveryState.Ready

    init {
        refreshNotificationAccessStatus()
        runStartupRestoreRecovery(isRetry = false)
        observePreferences()
        observePendingDockCleanups()
        observeWorkspace()
        refreshInstalledApps(showLoadingIfEmpty = true)
    }

    private fun observePendingDockCleanups() {
        viewModelScope.launch {
            preferencesRepository.pendingDockCleanupFlow.collect { pending ->
                _pendingDockCleanupComponents.value = pending
                if (pending.isEmpty()) {
                    _dockReconciliationError.value = false
                }
            }
        }
    }

    /**
     * Safe, single-flight retry for failed startup backup recovery.
     * Preserves any existing restore journal if recovery still cannot complete.
     */
    fun retryStartupRecovery() {
        if (workspaceRepository == null) return
        val current = _startupRecoveryState.value
        if (current !is StartupRecoveryState.Failed || current.isRetrying) return
        runStartupRestoreRecovery(isRetry = true)
    }

    private fun runStartupRestoreRecovery(isRetry: Boolean) {
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            var transitionedToReady = false
            recoveryMutex.withLock {
                if (isStartupRecoveryCompleted) return@withLock

                if (isRetry) {
                    val current = _startupRecoveryState.value
                    if (current is StartupRecoveryState.Failed) {
                        _startupRecoveryState.value = current.copy(isRetrying = true)
                    }
                } else {
                    _startupRecoveryState.value = StartupRecoveryState.Checking
                }

                val recoveryResult = try {
                    LauncherBackupManager.recoverInterruptedRestoreIfNeeded(
                        workspaceRepository = repo,
                        preferencesRepository = preferencesBackupStore
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    RestoreRecoveryResult.RecoveryFailed(
                        detail = "Startup recovery error: ${t::class.java.simpleName}",
                        reason = RecoveryFailureReason.UNEXPECTED_ERROR,
                        journalPreserved = true
                    )
                }

                when (recoveryResult) {
                    RestoreRecoveryResult.NoPendingRecovery,
                    RestoreRecoveryResult.RolledBackInterruptedRestore -> {
                        startupRecoveryCompleted = true
                        _startupRecoveryState.value = StartupRecoveryState.Ready
                        transitionedToReady = true
                    }

                    is RestoreRecoveryResult.RecoveryFailed -> {
                        startupRecoveryCompleted = false
                        _startupRecoveryState.value = StartupRecoveryState.Failed(
                            reason = recoveryResult.reason,
                            isRetrying = false
                        )
                    }
                }
            }

            if (transitionedToReady) {
                onStartupRecoveryReady()
            }
        }
    }

    private suspend fun onStartupRecoveryReady() {
        val currentPrefs = try {
            preferencesBackupStore.readCurrentPreferences()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            _uiState.value.preferences
        }
        _uiState.update { state ->
            if (state.preferences == currentPrefs) state else state.copy(preferences = currentPrefs)
        }
        syncIconPackAndNotifications(currentPrefs)
        runStartupInitializationIfReady()
    }

    private fun observePreferences() {
        viewModelScope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                _uiState.update { state ->
                    if (state.preferences == prefs) state else state.copy(preferences = prefs)
                }

                // Never mutate DataStore or Room (icon pack fallback, seeding, migration)
                // until startup restore recovery reaches a verified Ready state.
                if (!isStartupRecoveryCompleted) return@collect

                syncIconPackAndNotifications(prefs)
                runStartupInitializationIfReady()
            }
        }
    }

    private suspend fun syncIconPackAndNotifications(prefs: com.example.model.LauncherPreferences) {
        if (!isStartupRecoveryCompleted) return
        val requestedPack = prefs.selectedIconPackPackage
        if (requestedPack != null && !appRepository.isIconPackInstalled(requestedPack)) {
            appRepository.setSelectedIconPack(null)
            preferencesRepository.setSelectedIconPack(null)
        } else {
            appRepository.setSelectedIconPack(requestedPack)
        }
        syncNotificationDotStoreState(prefs.notificationDotsEnabled)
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

    private fun runStartupInitializationIfReady() {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            startupInitMutex.withLock {
                if (!isStartupRecoveryCompleted) return@withLock

                val currentPrefs = if (workspaceRepository != null) {
                    try {
                        withContext(ioDispatcher) {
                            preferencesBackupStore.readCurrentPreferences()
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        _uiState.value.preferences
                    }
                } else {
                    _uiState.value.preferences
                }

                val state = _uiState.value
                if (!currentPrefs.hasInitializedDefaults) {
                    if (state.isLoadingApps || state.allApps.isEmpty()) return@withLock
                    seedInitialDefaultsLocked(state.allApps)
                    return@withLock
                }

                val repo = workspaceRepository ?: return@withLock
                if (!hasAttemptedLegacyMigration) {
                    hasAttemptedLegacyMigration = true
                    val firstPageId = withContext(ioDispatcher) {
                        repo.migrateLegacyHomeIfNeeded(
                            legacyHomeComponents = currentPrefs.homePinnedComponents,
                            dockComponents = currentPrefs.dockComponents,
                            defaultPageTitle = "Home"
                        )
                    }
                    if (currentPrefs.activeHomePageId <= 0L && firstPageId > 0L) {
                        preferencesRepository.setActiveHomePageId(firstPageId)
                    }
                }
                reconcilePendingDockCleanupsLocked(showErrorOnFailure = false, errorMessage = "")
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

    internal fun handlePackageUninstalled(packageName: String) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            val orphanedWidgetIds = workspaceRepository?.handlePackageRemoved(packageName).orEmpty()
            orphanedWidgetIds.forEach { widgetId ->
                widgetHostBridge?.deleteAppWidgetId(widgetId)
            }
            val currentPrefs = _uiState.value.preferences
            if (currentPrefs.selectedIconPackPackage == packageName) {
                preferencesRepository.setSelectedIconPack(null)
            }
            val prefix = "$packageName/"
            val filteredFavorites = currentPrefs.favoriteDrawerComponents.filterNot {
                it.startsWith(prefix) || it == packageName
            }
            if (filteredFavorites.size != currentPrefs.favoriteDrawerComponents.size) {
                preferencesRepository.saveFavoriteDrawerComponents(filteredFavorites)
            }
            dockTransferMutex.withLock {
                val latestPrefs = try {
                    preferencesRepository.readCurrentPreferences()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    currentPrefs
                }
                val filteredDock = latestPrefs.dockComponents.filterNot {
                    it.startsWith(prefix) || it == packageName
                }
                if (filteredDock.size != latestPrefs.dockComponents.size) {
                    runCatching { preferencesRepository.saveDockComponents(filteredDock) }
                }
                val pending = runCatching {
                    preferencesRepository.readPendingDockCleanupComponents()
                }.getOrDefault(emptySet())
                val matchingPending = pending.filter {
                    it.startsWith(prefix) || it == packageName
                }.toSet()
                if (matchingPending.isNotEmpty()) {
                    runCatching {
                        preferencesRepository.clearPendingDockCleanupComponents(matchingPending)
                    }
                }
            }
            if (currentPrefs.swipeUpAppComponent?.startsWith(prefix) == true) {
                preferencesRepository.setGestureAppComponent(HomeGestureSlot.SWIPE_UP, null)
            }
            if (currentPrefs.swipeDownAppComponent?.startsWith(prefix) == true) {
                preferencesRepository.setGestureAppComponent(HomeGestureSlot.SWIPE_DOWN, null)
            }
            if (currentPrefs.doubleTapAppComponent?.startsWith(prefix) == true) {
                preferencesRepository.setGestureAppComponent(HomeGestureSlot.DOUBLE_TAP, null)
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
                runStartupInitializationIfReady()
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
        if (!notificationDotsSupported) {
            _notificationAccessGranted.value = false
            notificationDotStore.onPermissionRevoked()
            return
        }
        val granted = runCatching { notificationAccessChecker() }.getOrDefault(false)
        _notificationAccessGranted.value = granted
        if (!granted) {
            notificationDotStore.onPermissionRevoked()
        } else {
            syncNotificationDotStoreState(_uiState.value.preferences.notificationDotsEnabled)
        }
    }

    private fun syncNotificationDotStoreState(preferenceEnabled: Boolean) {
        if (!notificationDotsSupported) {
            notificationDotStore.setEnabled(false)
            return
        }
        val accessGranted = _notificationAccessGranted.value
        val shouldTrack = preferenceEnabled && accessGranted
        notificationDotStore.setEnabled(shouldTrack)
    }

    private suspend fun seedInitialDefaultsLocked(apps: List<AppInfo>) {
        if (!isStartupRecoveryCompleted) return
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

        val homeKeys = homeSeed.map { it.componentKey }
        val dockList = dockSeed.map { it.componentKey }
        preferencesRepository.saveInitialDefaults(
            homeComponents = homeKeys,
            dockComponents = dockList
        )
        workspaceRepository?.let { repo ->
            hasAttemptedLegacyMigration = true
            val firstPageId = withContext(ioDispatcher) {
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
        _showDockOverflowDialog.value = false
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
        _showDockOverflowDialog.value = false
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
        _showDockOverflowDialog.value = false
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
            _showDockOverflowDialog.value -> {
                _showDockOverflowDialog.value = false
                true
            }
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
                if (state.searchQuery.isNotBlank() || state.selectedSectionLetter != null) {
                    _uiState.update { it.copy(searchQuery = "", selectedSectionLetter = null) }
                } else {
                    navigateToHome()
                }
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
        return handleHomeGesture(
            slot = HomeGestureSlot.SWIPE_DOWN,
            fallbackNotice = fallbackNotice,
            errorMessage = errorMessage,
            launchErrorTemplate = { errorMessage },
            missingAppMessage = errorMessage
        )
    }

    /**
     * Dispatches any configurable Home screen gesture (`SWIPE_UP`, `SWIPE_DOWN`, `DOUBLE_TAP`)
     * using only supported Android launcher APIs.
     *
     * @return `true` when the Drawer was opened with quick-search auto-focus requested.
     */
    fun handleHomeGesture(
        slot: HomeGestureSlot,
        fallbackNotice: String,
        errorMessage: String,
        launchErrorTemplate: (String) -> String,
        missingAppMessage: String
    ): Boolean {
        val prefs = _uiState.value.preferences
        val action = when (slot) {
            HomeGestureSlot.SWIPE_UP -> prefs.swipeUpAction
            HomeGestureSlot.SWIPE_DOWN -> prefs.swipeDownGestureAction
            HomeGestureSlot.DOUBLE_TAP -> prefs.doubleTapAction
        }
        val targetComponent = when (slot) {
            HomeGestureSlot.SWIPE_UP -> prefs.swipeUpAppComponent
            HomeGestureSlot.SWIPE_DOWN -> prefs.swipeDownAppComponent
            HomeGestureSlot.DOUBLE_TAP -> prefs.doubleTapAppComponent
        }

        return when (action) {
            HomeGestureAction.NONE -> false
            HomeGestureAction.OPEN_APP_DRAWER -> {
                openDrawer(focusSearch = false)
                false
            }
            HomeGestureAction.QUICK_SEARCH -> {
                openDrawer(focusSearch = true)
                true
            }
            HomeGestureAction.OPEN_NOTIFICATIONS -> {
                val res = appRepository.openNotificationSettings()
                showMessage(if (res.isSuccess) fallbackNotice else errorMessage)
                false
            }
            HomeGestureAction.RETURN_HOME -> {
                navigateToHome()
                val firstPageId = _workspace.value.pages.firstOrNull()?.id ?: -1L
                if (firstPageId > 0L) {
                    selectActiveHomePage(firstPageId)
                }
                false
            }
            HomeGestureAction.OPEN_SETTINGS -> {
                openSettings()
                false
            }
            HomeGestureAction.OPEN_CUSTOMIZE -> {
                openHomeCustomizeSheet()
                false
            }
            HomeGestureAction.OPEN_PAGE_MANAGER -> {
                openPageManager()
                false
            }
            HomeGestureAction.LAUNCH_APP -> {
                val targetApp = targetComponent?.let { key ->
                    _uiState.value.allApps.firstOrNull { it.componentKey == key }
                }
                if (targetApp != null) {
                    launchApp(targetApp, launchErrorTemplate)
                } else {
                    showMessage(missingAppMessage)
                }
                false
            }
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

    fun openDockOverflowDialog() {
        _uiState.update { it.copy(showHomeCustomizeSheet = false) }
        _showDockOverflowDialog.value = true
    }

    fun dismissDockOverflowDialog() {
        _showDockOverflowDialog.value = false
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
        if (!isStartupRecoveryCompleted) return
        if (_uiState.value.preferences.activeHomePageId == pageId) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setActiveHomePageId(pageId)
        }
    }

    fun createHomePage(title: String, limitReachedMsg: String) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            val createdId = repo.createPage(title)
            if (createdId == null) {
                showMessage(limitReachedMsg)
            } else {
                preferencesRepository.setActiveHomePageId(createdId)
            }
        }
    }

    fun renameHomePage(pageId: Long, newTitle: String) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            repo.renamePage(pageId, newTitle)
        }
    }

    fun deleteHomePage(pageId: Long, cannotDeleteLastMsg: String) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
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
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        val pages = _workspace.value.pages.map { it.id }
        val idx = pages.indexOf(pageId)
        if (idx == -1) return
        val target = (idx + delta).coerceIn(0, pages.lastIndex)
        if (target == idx) return
        val mutable = pages.toMutableList()
        val moved = mutable.removeAt(idx)
        mutable.add(target, moved)
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            repo.reorderPages(mutable)
        }
    }

    fun reorderWorkspacePageItems(pageId: Long, fromIndex: Int, toIndex: Int) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            repo.reorderPageItems(pageId, fromIndex, toIndex)
        }
    }

    fun moveWorkspaceItemByDelta(pageId: Long, itemId: Long, delta: Int) {
        if (!isStartupRecoveryCompleted) return
        val page = _workspace.value.pages.firstOrNull { it.id == pageId } ?: return
        val index = page.items.indexOfFirst { it.id == itemId }
        if (index == -1) return
        val target = (index + delta).coerceIn(0, page.items.lastIndex)
        if (target != index) {
            reorderWorkspacePageItems(pageId, index, target)
        }
    }

    fun moveWorkspaceItemToPage(itemId: Long, targetPageId: Long, fullMessage: String) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            if (repo.moveItemToPage(itemId, targetPageId) == WorkspaceResult.LimitReached) {
                showMessage(fullMessage)
            }
        }
    }

    fun removeWorkspaceItem(itemId: Long) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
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
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        val dockSet = _uiState.value.preferences.dockComponents.toSet()
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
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
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            repo.mergeAppsIntoFolder(pageId, draggedItemId, targetItemId, defaultFolderName)
        }
    }

    fun renameFolder(folderId: Long, newName: String) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            repo.renameFolder(folderId, newName)
        }
    }

    fun addAppToFolder(
        folderId: Long,
        app: AppInfo,
        alreadyPlacedMessage: String,
        fullMessage: String
    ) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        val dockSet = _uiState.value.preferences.dockComponents.toSet()
        _folderActionError.value = null
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            when (repo.addAppToFolder(folderId, app.componentKey, dockSet)) {
                WorkspaceResult.AlreadyPlaced -> showMessage(alreadyPlacedMessage)
                WorkspaceResult.LimitReached -> showMessage(fullMessage)
                else -> Unit
            }
        }
    }

    fun removeAppFromFolder(folderId: Long, componentKey: String) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        _folderActionError.value = null
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            repo.removeAppFromFolder(folderId, componentKey)
        }
    }

    fun moveAppFromFolderToPage(
        folderId: Long,
        componentKey: String,
        targetPageId: Long,
        fullMessage: String
    ) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        _folderActionError.value = null
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            if (repo.moveAppFromFolderToPage(folderId, componentKey, targetPageId) ==
                WorkspaceResult.LimitReached
            ) {
                _folderActionError.value = fullMessage
                showMessage(fullMessage)
            }
        }
    }

    fun reorderFolderApps(folderId: Long, fromIndex: Int, toIndex: Int) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            repo.reorderFolderApps(folderId, fromIndex, toIndex)
        }
    }

    fun deleteFolder(
        folderId: Long,
        releaseAppsToPage: Boolean,
        insufficientSpaceMessage: String = ""
    ) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        val dockSet = _uiState.value.preferences.dockComponents.toSet()
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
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
        viewModelScope.launch(ioDispatcher) {
            _installedWidgetProviders.value = bridge.discoverProviders()
        }
    }

    fun persistBoundWidget(
        request: PendingWidgetBindRequest,
        successMessage: String,
        errorMessage: String
    ) {
        if (!isStartupRecoveryCompleted) {
            widgetHostBridge?.deleteAppWidgetId(request.appWidgetId)
            showMessage(errorMessage)
            return
        }
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) {
                widgetHostBridge?.deleteAppWidgetId(request.appWidgetId)
                showMessage(errorMessage)
                return@launch
            }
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
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        viewModelScope.launch(ioDispatcher) {
            if (!isStartupRecoveryCompleted) return@launch
            repo.updateWidgetSpan(itemId, colSpan, rowSpan)
        }
    }

    // Icon Packs
    fun refreshIconPacks() {
        viewModelScope.launch(ioDispatcher) {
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
        if (!isStartupRecoveryCompleted) return
        _showIconPackDialog.value = false
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            appRepository.setSelectedIconPack(packageName)
            preferencesRepository.setSelectedIconPack(packageName)
            refreshTelemetry()
            showMessage(appliedMessage)
        }
    }

    // Notification Dots
    fun setNotificationDotsEnabled(enabled: Boolean) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            if (!notificationDotsSupported) {
                _notificationAccessGranted.value = false
                notificationDotStore.setEnabled(false)
                preferencesRepository.setNotificationDotsEnabled(false)
                return@launch
            }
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
    suspend fun buildBackupJson(appVersion: String = "2.0.2"): String {
        val snapshot = workspaceRepository?.getSnapshot() ?: _workspace.value
        return LauncherBackupManager.exportToJson(
            preferences = _uiState.value.preferences,
            workspace = snapshot,
            appVersion = appVersion
        )
    }

    suspend fun restoreFromBackupJson(rawJson: String): BackupRestoreResult {
        if (!isStartupRecoveryCompleted) {
            val reason = (_startupRecoveryState.value as? StartupRecoveryState.Failed)?.reason
                ?: RecoveryFailureReason.UNEXPECTED_ERROR
            return BackupRestoreResult.Failure(
                errorType = BackupErrorType.PERSISTENCE_ERROR,
                detail = "Startup recovery must complete before restoring a backup.",
                rollbackSucceeded = false,
                recoveryPending = true,
                failureReason = reason
            )
        }
        val repo = workspaceRepository
            ?: return BackupRestoreResult.Failure(
                BackupErrorType.IO_ERROR,
                "Workspace storage is unavailable."
            )
        val installedKeys = _uiState.value.allApps.map { it.componentKey }.toSet()
        return withContext(ioDispatcher) {
            val result = LauncherBackupManager.restoreFromJson(
                rawJson = rawJson,
                installedComponentKeys = installedKeys,
                isIconPackInstalled = { pkg -> appRepository.isIconPackInstalled(pkg) },
                workspaceRepository = repo,
                preferencesRepository = preferencesBackupStore
            )
            when (result) {
                is BackupRestoreResult.Success -> {
                    result.previousWidgetIdsToRelease.forEach { oldId ->
                        widgetHostBridge?.deleteAppWidgetId(oldId)
                    }
                    refreshTelemetry()
                }

                is BackupRestoreResult.Failure -> {
                    if (result.recoveryPending) {
                        startupRecoveryCompleted = false
                        _startupRecoveryState.value = StartupRecoveryState.Failed(
                            reason = result.failureReason ?: RecoveryFailureReason.UNEXPECTED_ERROR,
                            isRetrying = false
                        )
                    }
                }
            }
            result
        }
    }

    fun togglePinToHome(app: AppInfo, fullMessage: String) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository
        if (repo != null) {
            val key = app.componentKey
            val placed = _workspace.value.allPlacedComponentKeys()
            val dockSet = _uiState.value.preferences.dockComponents.toSet()
            viewModelScope.launch(ioDispatcher) {
                if (!isStartupRecoveryCompleted) return@launch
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
            if (!isStartupRecoveryCompleted) return@launch
            if (key in current) {
                preferencesRepository.saveHomePinnedComponents(current - key)
            } else if (current.size >= LauncherUiState.MAX_HOME_PINNED_APPS) {
                showMessage(fullMessage)
            } else {
                preferencesRepository.saveHomePinnedComponents(current + key)
            }
        }
    }

    fun togglePinToDock(
        app: AppInfo,
        fullMessage: String,
        transferErrorMessage: String = ""
    ) {
        if (!isStartupRecoveryCompleted) return
        val key = app.componentKey
        viewModelScope.launch {
            dockTransferMutex.withLock {
                if (!isStartupRecoveryCompleted) return@withLock
                val latestPrefs = try {
                    preferencesRepository.readCurrentPreferences()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    _uiState.value.preferences
                }
                val current = latestPrefs.dockComponents
                val maxSlots = latestPrefs.dockSlotCount.coerceIn(
                    LauncherUiState.MIN_DOCK_SLOTS,
                    LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS
                )

                if (key in current) {
                    try {
                        preferencesRepository.removeDockComponentAndPendingCleanup(
                            updatedDockComponents = current - key,
                            removedComponentKey = key
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        if (transferErrorMessage.isNotBlank()) showMessage(transferErrorMessage)
                    }
                    return@withLock
                }

                if (current.size >= maxSlots) {
                    showMessage(fullMessage)
                    return@withLock
                }

                val updatedDock = current + key
                if (workspaceRepository == null) {
                    // Legacy installation without Room workspace
                    try {
                        preferencesRepository.saveDockComponents(updatedDock)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        if (transferErrorMessage.isNotBlank()) showMessage(transferErrorMessage)
                    }
                    return@withLock
                }

                // Crash-safe two-phase Home-to-Dock transfer:
                // Phase 1: Atomically commit Dock addition + durable pending Room-cleanup marker
                // in DataStore BEFORE modifying Room. If DataStore fails, Room stays 100% intact.
                try {
                    preferencesRepository.commitDockAdditionWithPendingCleanup(
                        dockComponents = updatedDock,
                        componentKeyToCleanFromRoom = key
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    if (transferErrorMessage.isNotBlank()) showMessage(transferErrorMessage)
                    return@withLock
                }

                // Phase 2: Reconcile pending Room cleanup idempotently and clear marker only
                // after Room removal is verified.
                reconcilePendingDockCleanupsLocked(
                    showErrorOnFailure = true,
                    errorMessage = transferErrorMessage
                )
            }
        }
    }

    /**
     * Retries any pending Home-to-Dock Room workspace cleanup markers recorded in DataStore.
     * Strictly obeys the startup backup recovery gate and is safe to invoke repeatedly.
     */
    fun retryPendingDockReconciliation(errorMessage: String = "") {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            dockTransferMutex.withLock {
                reconcilePendingDockCleanupsLocked(
                    showErrorOnFailure = true,
                    errorMessage = errorMessage
                )
            }
        }
    }

    private suspend fun reconcilePendingDockCleanupsLocked(
        showErrorOnFailure: Boolean,
        errorMessage: String
    ) {
        if (!isStartupRecoveryCompleted) return
        val repo = workspaceRepository ?: return
        val pendingKeys = try {
            preferencesRepository.readPendingDockCleanupComponents()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            _dockReconciliationError.value = true
            return
        }
        if (pendingKeys.isEmpty()) {
            _dockReconciliationError.value = false
            return
        }

        val verifiedCleared = mutableSetOf<String>()
        var anyFailed = false
        for (componentKey in pendingKeys) {
            val cleanedAndVerified = try {
                withContext(ioDispatcher) {
                    repo.removeAppByComponent(componentKey)
                    val remainingPlaced = repo.getSnapshot().allPlacedComponentKeys()
                    componentKey !in remainingPlaced
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }

            if (cleanedAndVerified) {
                verifiedCleared.add(componentKey)
            } else {
                anyFailed = true
            }
        }

        if (verifiedCleared.isNotEmpty()) {
            try {
                preferencesRepository.clearPendingDockCleanupComponents(verifiedCleared)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                anyFailed = true
            }
        }

        _dockReconciliationError.value = anyFailed
        if (anyFailed && showErrorOnFailure && errorMessage.isNotBlank()) {
            showMessage(errorMessage)
        }
    }

    /**
     * Safely moves a pinned Dock app (including Dock overflow apps) back to the active Home page.
     * Writes to Room FIRST and removes from Dock ONLY after Room confirms success so the app is
     * never lost if the Home page is full or storage fails.
     */
    fun moveDockAppToHome(
        app: AppInfo,
        homeFullMessage: String,
        movedMessage: String = ""
    ) {
        if (!isStartupRecoveryCompleted) return
        val key = app.componentKey
        viewModelScope.launch {
            dockTransferMutex.withLock {
                if (!isStartupRecoveryCompleted) return@withLock
                val latestPrefs = try {
                    preferencesRepository.readCurrentPreferences()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    _uiState.value.preferences
                }
                val currentDock = latestPrefs.dockComponents
                if (key !in currentDock) return@withLock
                val updatedDock = currentDock - key

                val repo = workspaceRepository
                if (repo != null) {
                    val result = try {
                        withContext(ioDispatcher) {
                            val targetPageId = activePageId().takeIf { it > 0L }
                                ?: repo.getSnapshot().pages.firstOrNull()?.id
                                ?: repo.migrateLegacyHomeIfNeeded(emptyList(), updatedDock, "Home")
                            repo.addAppToPage(
                                pageId = targetPageId,
                                componentKey = key,
                                dockComponents = updatedDock.toSet()
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        return@withLock
                    }

                    when (result) {
                        WorkspaceResult.LimitReached -> {
                            showMessage(homeFullMessage)
                            return@withLock
                        }
                        WorkspaceResult.Success,
                        WorkspaceResult.AlreadyPlaced -> {
                            preferencesRepository.removeDockComponentAndPendingCleanup(
                                updatedDockComponents = updatedDock,
                                removedComponentKey = key
                            )
                            if (movedMessage.isNotBlank()) showMessage(movedMessage)
                        }
                        else -> Unit
                    }
                } else {
                    val currentHome = latestPrefs.homePinnedComponents
                    if (key !in currentHome && currentHome.size >= LauncherUiState.MAX_HOME_PINNED_APPS) {
                        showMessage(homeFullMessage)
                        return@withLock
                    }
                    if (key !in currentHome) {
                        preferencesRepository.saveHomePinnedComponents(currentHome + key)
                    }
                    preferencesRepository.removeDockComponentAndPendingCleanup(
                        updatedDockComponents = updatedDock,
                        removedComponentKey = key
                    )
                    if (movedMessage.isNotBlank()) showMessage(movedMessage)
                }
            }
        }
    }

    fun setDockSlotCount(
        count: Int,
        overflowNoticeTemplate: ((overflowCount: Int, visibleSlots: Int) -> String)? = null
    ) {
        if (!isStartupRecoveryCompleted) return
        val clamped = count.coerceIn(
            LauncherUiState.MIN_DOCK_SLOTS,
            LauncherUiState.MAX_CONFIGURABLE_DOCK_SLOTS
        )
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setDockSlotCount(clamped)
            val pinnedCount = resolveOrderedApps(
                _uiState.value.allApps,
                _uiState.value.preferences.dockComponents
            ).size.coerceAtLeast(_uiState.value.preferences.dockComponents.size)
            val overflowCount = (pinnedCount - clamped).coerceAtLeast(0)
            if (overflowCount > 0 && overflowNoticeTemplate != null) {
                showMessage(overflowNoticeTemplate(overflowCount, clamped))
            }
        }
    }

    fun reorderDockApps(fromIndex: Int, toIndex: Int) {
        if (!isStartupRecoveryCompleted) return
        val validKeys = resolveOrderedApps(
            _uiState.value.allApps,
            _uiState.value.preferences.dockComponents
        ).map { it.componentKey }
        if (fromIndex !in validKeys.indices || toIndex !in validKeys.indices || fromIndex == toIndex) {
            return
        }
        val mutable = validKeys.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.saveDockComponents(mutable)
        }
    }

    fun toggleDrawerFavorite(app: AppInfo, fullMessage: String) {
        if (!isStartupRecoveryCompleted) return
        val current = _uiState.value.preferences.favoriteDrawerComponents
        val key = app.componentKey
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            if (key in current) {
                preferencesRepository.saveFavoriteDrawerComponents(current - key)
            } else if (current.size >= LauncherUiState.MAX_DRAWER_FAVORITES) {
                showMessage(fullMessage)
            } else {
                preferencesRepository.saveFavoriteDrawerComponents(current + key)
            }
        }
    }

    fun reorderHomePinned(fromIndex: Int, toIndex: Int) {
        if (!isStartupRecoveryCompleted) return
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
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.saveHomePinnedComponents(mutable)
        }
    }

    fun moveHomePinnedByDelta(componentKey: String, delta: Int) {
        if (!isStartupRecoveryCompleted) return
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
        if (!isStartupRecoveryCompleted) return
        val validKeys = resolveOrderedApps(
            _uiState.value.allApps,
            _uiState.value.preferences.dockComponents
        ).map { it.componentKey }
        val index = validKeys.indexOf(componentKey)
        if (index == -1) return
        val target = (index + delta).coerceIn(0, validKeys.lastIndex)
        if (target == index) return
        reorderDockApps(index, target)
    }

    // Hidden Apps Management
    fun hideApp(app: AppInfo, message: String) {
        if (!isStartupRecoveryCompleted) return
        dismissAppContextMenu()
        val updatedHidden = _uiState.value.preferences.hiddenPackages + app.packageName
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.saveHiddenPackages(updatedHidden)
        }
        showMessage(message)
    }

    fun unhideApp(app: AppInfo, message: String) {
        if (!isStartupRecoveryCompleted) return
        val updatedHidden = _uiState.value.preferences.hiddenPackages - app.packageName
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.saveHiddenPackages(updatedHidden)
        }
        showMessage(message)
    }

    // Settings Mutations
    fun setThemeMode(mode: ThemeMode) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setThemeMode(mode)
        }
    }

    fun setAccentPalette(palette: AccentPalette) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setAccentPalette(palette)
        }
    }

    fun setUseDynamicColor(enabled: Boolean) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setUseDynamicColor(enabled)
        }
    }

    fun setHomeColumns(columns: Int) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setHomeColumns(columns)
        }
    }

    fun setDrawerColumns(columns: Int) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setDrawerColumns(columns)
        }
    }

    fun setDrawerLayout(layout: DrawerLayoutMode) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setDrawerLayout(layout)
        }
    }

    fun setIconSize(size: IconSizeOption) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setIconSize(size)
        }
    }

    fun setShowIconLabels(show: Boolean) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setShowIconLabels(show)
        }
    }

    fun setShowClock(show: Boolean) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setShowClock(show)
        }
    }

    fun setShowDate(show: Boolean) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setShowDate(show)
        }
    }

    fun setUse24HourClock(enabled: Boolean) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setUse24HourClock(enabled)
        }
    }

    fun setShowSystemWallpaper(enabled: Boolean) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setShowSystemWallpaper(enabled)
        }
    }

    fun setMonochromeIcons(enabled: Boolean) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setMonochromeIcons(enabled)
        }
    }

    fun setAnimationLevel(level: AnimationLevel) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setAnimationLevel(level)
        }
    }

    fun setAutoFocusSearch(enabled: Boolean) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setAutoFocusSearch(enabled)
        }
    }

    fun setSwipeDownAction(action: SwipeDownAction) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setSwipeDownAction(action)
        }
    }

    fun setGestureAction(slot: HomeGestureSlot, action: HomeGestureAction) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setGestureAction(slot, action)
        }
    }

    fun setGestureAppComponent(slot: HomeGestureSlot, componentKey: String?) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            preferencesRepository.setGestureAppComponent(slot, componentKey)
        }
    }

    fun resetAllSettings(doneMessage: String) {
        if (!isStartupRecoveryCompleted) return
        viewModelScope.launch {
            if (!isStartupRecoveryCompleted) return@launch
            appRepository.setSelectedIconPack(null)
            notificationDotStore.setEnabled(false)
            preferencesRepository.resetAllPreferences()
            _openFolderId.value = null
            _showPageManagerSheet.value = false
            _showIconPackDialog.value = false
            _showDockOverflowDialog.value = false
            _dockReconciliationError.value = false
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
                    app.normalizedPackageName.contains(normalizedQuery)
                val matchesLetter = sectionLetter == null || app.sectionLetter == sectionLetter
                matchesQuery && matchesLetter
            }
        }

        private class CachedClockFormatters(
            val localeTag: String,
            val timeZoneId: String,
            locale: Locale,
            timeZone: TimeZone
        ) {
            val hour24 = SimpleDateFormat("HH", locale).apply { this.timeZone = timeZone }
            val hour12 = SimpleDateFormat("hh", locale).apply { this.timeZone = timeZone }
            val minute = SimpleDateFormat("mm", locale).apply { this.timeZone = timeZone }
            val amPm = SimpleDateFormat("a", locale).apply { this.timeZone = timeZone }
            val dayOfWeek = SimpleDateFormat("EEE", locale).apply { this.timeZone = timeZone }
            val datePart = SimpleDateFormat("dd MMM", locale).apply { this.timeZone = timeZone }
        }

        private val clockFormatters = ThreadLocal<CachedClockFormatters>()

        fun buildClockState(now: Date): ClockState {
            val locale = Locale.getDefault()
            val timeZone = TimeZone.getDefault()
            val localeTag = locale.toLanguageTag()
            val timeZoneId = timeZone.id
            val cached = clockFormatters.get()
            val formatters = if (
                cached != null &&
                cached.localeTag == localeTag &&
                cached.timeZoneId == timeZoneId
            ) {
                cached
            } else {
                CachedClockFormatters(localeTag, timeZoneId, locale, timeZone).also {
                    clockFormatters.set(it)
                }
            }
            val hour24 = formatters.hour24.format(now)
            val hour12 = formatters.hour12.format(now)
            val minute = formatters.minute.format(now)
            val amPm = formatters.amPm.format(now).uppercase(locale)
            val dayOfWeek = formatters.dayOfWeek.format(now).uppercase(locale)
            val datePart = formatters.datePart.format(now).uppercase(locale)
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
