package com.example

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertiesAndroid
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppRepository
import com.example.data.LauncherPreferencesRepository
import com.example.data.backup.RecoveryFailureReason
import com.example.data.backup.StartupRecoveryState
import com.example.data.workspace.HomePageModel
import com.example.data.workspace.RoomWorkspaceRepository
import com.example.data.workspace.WorkspaceDatabase
import com.example.data.workspace.WorkspaceItemModel
import com.example.data.workspace.WorkspaceSnapshot
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.ClockState
import com.example.model.LauncherPreferences
import com.example.model.LauncherUiState
import com.example.notifications.NotificationDotStore
import com.example.ui.LauncherRoot
import com.example.ui.components.StartupRecoveryOverlay
import com.example.ui.components.WidgetHostCard
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.DotHomeTheme
import com.example.viewmodel.LauncherViewModel
import com.example.widgets.WidgetHostBridge
import com.example.widgets.WidgetProviderOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Verifies the exact UI semantics contract relied upon by `:benchmark` (UiAutomator
 * `testTagsAsResourceId = true` and fail-fast resource IDs across Home, App Drawer,
 * Settings, and Startup Recovery), plus widget unavailable-provider fallback UI and
 * RTL multi-page navigation.
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BenchmarkContractAndWidgetUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val viewModelStore = ViewModelStore()
    private val dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var openDb: WorkspaceDatabase? = null

    @After
    fun tearDown() {
        viewModelStore.clear()
        dataStoreScope.cancel()
        openDb?.close()
        openDb = null
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun launcherRoot_exposesTestTagsAsResourceIdAndSatisfiesBenchmarkNavigationContract() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = WorkspaceDatabase.createInMemory(context).also { openDb = it }
        val workspaceRepo = RoomWorkspaceRepository(db)
        val dsFile = File(tempFolder.newFolder(), "benchmark_contract.preferences_pb")
        val prefsRepo = LauncherPreferencesRepository(
            PreferenceDataStoreFactory.create(scope = dataStoreScope, produceFile = { dsFile })
        )
        val fakeRepo = SimpleFakeAppRepo(
            listOf(
                AppInfo("com.alpha", ".Main", "Alpha", "alpha", 'A'),
                AppInfo("com.beta", ".Main", "Beta", "beta", 'B'),
                AppInfo("com.camera", ".Main", "Camera", "camera", 'C')
            )
        )
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return LauncherViewModel(
                    appRepository = fakeRepo,
                    preferencesRepository = prefsRepo,
                    workspaceRepository = workspaceRepo,
                    notificationDotStore = NotificationDotStore(initialEnabled = false),
                    packageRefreshDebounceMs = 0L,
                    ioDispatcher = Dispatchers.Unconfined
                ) as T
            }
        }
        val vm = ViewModelProvider(viewModelStore, factory)["root_vm", LauncherViewModel::class.java]

        composeRule.setContent {
            DotHomeTheme {
                LauncherRoot(
                    viewModel = vm,
                    onRequestDefaultLauncher = {}
                )
            }
        }

        // Wait until startup recovery completes and Home screen renders
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            vm.startupRecoveryState.value is StartupRecoveryState.Ready &&
                composeRule.onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsPropertiesAndroid.TestTagsAsResourceId),
                    useUnmergedTree = true
                ).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // 1. Verify testTagsAsResourceId == true is active at root
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsPropertiesAndroid.TestTagsAsResourceId, true),
            useUnmergedTree = true
        ).assertExists()

        // 2. Verify every Home resource ID targeted by :benchmark exists and is displayed
        composeRule.onNodeWithTag("home_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("home_gesture_surface").assertIsDisplayed()
        composeRule.onNodeWithTag("open_drawer_button").assertIsDisplayed()
        composeRule.onNodeWithTag("home_settings_button").assertIsDisplayed()

        // 3. Navigate Home -> App Drawer -> Home via exact benchmark targets
        composeRule.onNodeWithTag("open_drawer_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_drawer_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("drawer_apps_grid").assertIsDisplayed()

        composeRule.onNodeWithTag("drawer_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_screen").assertIsDisplayed()

        // 4. Navigate Home -> Settings -> Home via exact benchmark targets
        composeRule.onNodeWithTag("home_settings_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list").assertIsDisplayed()

        composeRule.onNodeWithTag("settings_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_screen").assertIsDisplayed()

        // 5. Verify horizontalHomePageSwipe benchmark setup flow:
        //    Home Customize -> Manage Pages -> Create Page 2 -> Page indicator & pager exposed
        composeRule.onNodeWithTag("home_customize_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("customize_manage_pages_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("page_manager_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("page_create_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Dismiss Page Manager and confirm >= 2 page indicator dots with deterministic selection semantics
        vm.dismissPageManager()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("home_workspace_pager").assertIsDisplayed()
        composeRule.onNodeWithTag("home_page_indicator").assertIsDisplayed()
        composeRule.onNodeWithTag("home_page_dot_0").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("home_page_dot_1").assertIsDisplayed().assertIsNotSelected()
        composeRule.onNodeWithTag("home_page_dot_0").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        )

        // Switching to Page 1 updates selection state cleanly and switching back restores Page 0
        composeRule.onNodeWithTag("home_page_dot_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_page_dot_1").assertIsSelected()
        composeRule.onNodeWithTag("home_page_dot_0").assertIsNotSelected()

        composeRule.onNodeWithTag("home_page_dot_0").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_page_dot_0").assertIsSelected()
        composeRule.onNodeWithTag("home_page_dot_1").assertIsNotSelected()
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun startupRecoveryOverlay_exposesTestTagsAsResourceIdOnBlockedState() {
        var retried = false
        composeRule.setContent {
            DotHomeTheme {
                StartupRecoveryOverlay(
                    recoveryState = StartupRecoveryState.Failed(
                        reason = RecoveryFailureReason.CORRUPTED_JOURNAL,
                        isRetrying = false
                    ),
                    onRetryRecovery = { retried = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsPropertiesAndroid.TestTagsAsResourceId, true),
            useUnmergedTree = true
        ).assertExists()
        composeRule.onNodeWithTag("startup_recovery_blocked_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("startup_recovery_retry_button").performClick()
        assertTrue(retried)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun widgetHostCard_uninstalledProvider_rendersFallbackPlaceholderAndRemovesCleanly() {
        var removed = false
        val widget = WorkspaceItemModel.WidgetItem(
            id = 91L,
            pageId = 1L,
            sortOrder = 0,
            appWidgetId = 505,
            providerComponent = "com.uninstalled.pkg/.WidgetProvider",
            label = "Weather Widget",
            colSpan = 4,
            rowSpan = 2,
            needsRebind = false
        )
        val unavailableBridge = object : WidgetHostBridge {
            override fun startListening() = Unit
            override fun stopListening() = Unit
            override fun discoverProviders(): List<WidgetProviderOption> = emptyList()
            override fun getProviderInfo(providerComponent: String): AppWidgetProviderInfo? = null
            override fun getBoundProviderInfo(appWidgetId: Int): AppWidgetProviderInfo? = null
            override fun allocateAppWidgetId(): Int = AppWidgetManager.INVALID_APPWIDGET_ID
            override fun bindAppWidgetIdIfAllowed(appWidgetId: Int, provider: ComponentName): Boolean = false
            override fun createBindIntent(appWidgetId: Int, provider: ComponentName): Intent = Intent()
            override fun deleteAppWidgetId(appWidgetId: Int) = Unit
            override fun createHostView(
                activityContext: Context,
                appWidgetId: Int,
                providerInfo: AppWidgetProviderInfo
            ): AppWidgetHostView? = null

            override fun startConfigureActivity(activity: Activity, appWidgetId: Int, requestCode: Int): Boolean = false
        }

        composeRule.setContent {
            DotHomeTheme {
                WidgetHostCard(
                    widget = widget,
                    maxColumns = 4,
                    widgetHostBridge = unavailableBridge,
                    isEditMode = false,
                    canMoveEarlier = false,
                    canMoveLater = false,
                    onResize = { _, _ -> },
                    onMoveEarlier = {},
                    onMoveLater = {},
                    onRebindWidget = {},
                    onRemoveWidget = { removed = true }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("widget_card_91").assertIsDisplayed()
        composeRule.onNodeWithTag("widget_placeholder_91").assertIsDisplayed()
        composeRule.onNodeWithTag("widget_placeholder_remove_91").performClick()
        assertTrue(removed)
    }

    @Test
    @Config(qualifiers = "fa-ldrtl-w411dp-h891dp")
    fun multiPageHomeWorkspace_rtlPageIndicatorSelection_updatesActivePage() {
        var selectedPageId: Long? = null
        val apps = listOf(
            AppInfo("com.alpha", ".Main", "Alpha", "alpha", 'A'),
            AppInfo("com.beta", ".Main", "Beta", "beta", 'B')
        )
        val workspace = WorkspaceSnapshot(
            isLoaded = true,
            pages = listOf(
                HomePageModel(
                    id = 10L,
                    title = "خانه",
                    sortOrder = 0,
                    items = listOf(WorkspaceItemModel.AppItem(1L, 10L, 0, "com.alpha/.Main"))
                ),
                HomePageModel(
                    id = 20L,
                    title = "کار",
                    sortOrder = 1,
                    items = listOf(WorkspaceItemModel.AppItem(2L, 20L, 0, "com.beta/.Main"))
                )
            )
        )

        composeRule.setContent {
            DotHomeTheme {
                HomeScreen(
                    uiState = LauncherUiState(
                        allApps = apps,
                        isLoadingApps = false,
                        clock = ClockState("10", "10", "30", "AM", "TUE // 12 MAY"),
                        preferences = LauncherPreferences(activeHomePageId = 10L)
                    ),
                    homeApps = emptyList(),
                    dockApps = emptyList(),
                    workspace = workspace,
                    getCachedIcon = { null },
                    loadIcon = { null },
                    onAppTap = {},
                    onAppLongPress = {},
                    onClockTap = {},
                    onSwipeUp = {},
                    onSwipeDown = {},
                    onOpenDrawer = {},
                    onOpenSettings = {},
                    onOpenCustomize = {},
                    onDismissCustomize = {},
                    onSetEditMode = {},
                    onReorderHomeApps = { _, _ -> },
                    onRemoveFromHome = {},
                    onRequestDefaultLauncher = {},
                    onDismissDefaultBanner = {},
                    onSetHomeColumns = {},
                    onSetShowClock = {},
                    onSetShowDate = {},
                    onSetShowWallpaper = {},
                    onSetMonochromeIcons = {},
                    onOpenWallpaperPicker = {},
                    onActivePageChanged = { selectedPageId = it }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("home_page_indicator").assertIsDisplayed()
        composeRule.onNodeWithTag("home_page_dot_0").assertIsDisplayed()
        composeRule.onNodeWithTag("home_page_dot_1").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(20L, selectedPageId)
    }

    private class SimpleFakeAppRepo(
        private val apps: List<AppInfo>
    ) : AppRepository {
        override suspend fun loadInstalledApps(): List<AppInfo> = apps
        override fun getCachedIcon(componentKey: String): ImageBitmap? = null
        override suspend fun loadAppIcon(app: AppInfo): ImageBitmap? = null
        override fun cachedIconCount(): Int = 0
        override fun iconCacheBytes(): Long = 0L
        override fun iconCacheBudgetBytes(): Long = 8L * 1024L * 1024L
        override fun trimIconCache(fraction: Float) = Unit
        override fun clearIconCache() = Unit
        override fun invalidatePackageIcon(packageName: String) = Unit
        override fun launchApp(app: AppInfo): Result<Unit> = Result.success(Unit)
        override suspend fun loadAppShortcuts(packageName: String): List<AppShortcutItem> = emptyList()
        override fun launchShortcut(shortcut: AppShortcutItem): Result<Unit> = Result.success(Unit)
        override fun openAppInfo(packageName: String): Result<Unit> = Result.success(Unit)
        override fun requestUninstall(packageName: String): Result<Unit> = Result.success(Unit)
        override fun openWallpaperPicker(): Result<Unit> = Result.success(Unit)
        override fun openClockApp(): Result<Unit> = Result.success(Unit)
        override fun openNotificationSettings(): Result<Unit> = Result.success(Unit)
        override fun createDefaultLauncherIntent(): Intent = Intent(Intent.ACTION_MAIN)
        override fun openHomeSettings(): Result<Unit> = Result.success(Unit)
        override fun isDefaultLauncher(): Boolean = true
        override fun registerPackageChangeCallback(onPackagesChanged: () -> Unit): () -> Unit = {}
        override fun release() = Unit
    }
}
