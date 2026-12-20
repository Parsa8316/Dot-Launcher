package com.example

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.graphics.ImageBitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppRepository
import com.example.data.LauncherPreferencesRepository
import com.example.data.backup.BackupParseResult
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.LauncherBackupManager
import com.example.data.workspace.RoomWorkspaceRepository
import com.example.data.workspace.WorkspaceDatabase
import com.example.data.workspace.WorkspaceRepository
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.HomeGestureAction
import com.example.model.HomeGestureSlot
import com.example.model.LauncherScreen
import com.example.model.LauncherUiState
import com.example.model.SwipeDownAction
import com.example.viewmodel.LauncherViewModel
import com.example.widgets.PendingWidgetBindRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherV20FeaturesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: WorkspaceDatabase
    private lateinit var workspaceRepo: WorkspaceRepository
    private lateinit var prefsRepo: LauncherPreferencesRepository
    private lateinit var viewModelStore: ViewModelStore

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, WorkspaceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        workspaceRepo = RoomWorkspaceRepository(db)
        val dsFile = File(tempFolder.newFolder(), "v20_prefs.preferences_pb")
        prefsRepo = LauncherPreferencesRepository(
            PreferenceDataStoreFactory.create(produceFile = { dsFile })
        )
        viewModelStore = ViewModelStore()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        db.close()
        Dispatchers.resetMain()
    }

    private class FakeV20AppRepository(
        var apps: List<AppInfo>
    ) : AppRepository {
        val launchedKeys = mutableListOf<String>()
        private var packageRemovedCallback: ((String) -> Unit)? = null
        private var packagesChangedCallback: (() -> Unit)? = null

        fun simulateUninstall(packageName: String) {
            apps = apps.filterNot { it.packageName == packageName }
            packageRemovedCallback?.invoke(packageName)
            packagesChangedCallback?.invoke()
        }

        override suspend fun loadInstalledApps(): List<AppInfo> = apps
        override fun getCachedIcon(componentKey: String): ImageBitmap? = null
        override suspend fun loadAppIcon(app: AppInfo): ImageBitmap? = null
        override fun cachedIconCount(): Int = 0
        override fun iconCacheBytes(): Long = 0L
        override fun iconCacheBudgetBytes(): Long = 8L * 1024L * 1024L
        override fun trimIconCache(fraction: Float) {}
        override fun clearIconCache() {}
        override fun invalidatePackageIcon(packageName: String) {}
        override fun launchApp(app: AppInfo): Result<Unit> {
            launchedKeys.add(app.componentKey)
            return Result.success(Unit)
        }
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
        override fun registerPackageChangeCallback(onPackagesChanged: () -> Unit): () -> Unit {
            packagesChangedCallback = onPackagesChanged
            return { packagesChangedCallback = null }
        }
        override fun registerPackageEventCallback(
            onPackageRemoved: (String) -> Unit,
            onPackagesChanged: () -> Unit
        ): () -> Unit {
            packageRemovedCallback = onPackageRemoved
            packagesChangedCallback = onPackagesChanged
            return {
                packageRemovedCallback = null
                packagesChangedCallback = null
            }
        }
        override fun release() {}
    }

    private fun sampleApps(count: Int = 15): List<AppInfo> = (1..count).map { i ->
        val letter = ('A' + ((i - 1) % 26))
        AppInfo(
            packageName = "com.test.app$i",
            activityName = ".Main$i",
            label = "${letter}pp $i",
            normalizedLabel = "${letter.lowercaseChar()}pp $i",
            sectionLetter = letter,
            isSystemApp = false
        )
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(15)
        }
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", predicate())
    }

    @Test
    fun gestureCustomization_persistsAllSlotsAndDispatchesActions() = runBlocking {
        val apps = sampleApps(6)
        val fakeRepo = FakeV20AppRepository(apps)
        val vm = LauncherViewModel(
            appRepository = fakeRepo,
            preferencesRepository = prefsRepo,
            workspaceRepository = workspaceRepo,
            ioDispatcher = Dispatchers.IO
        )
        viewModelStore.put("vm", vm)
        vm.onLauncherVisible()

        awaitCondition { vm.uiState.value.allApps.size == 6 && vm.workspace.value.isLoaded }

        // Configure Swipe Up -> OPEN_SETTINGS, Double Tap -> LAUNCH_APP(app2), Swipe Down -> OPEN_PAGE_MANAGER
        vm.setGestureAction(HomeGestureSlot.SWIPE_UP, HomeGestureAction.OPEN_SETTINGS)
        vm.setGestureAction(HomeGestureSlot.SWIPE_DOWN, HomeGestureAction.OPEN_PAGE_MANAGER)
        vm.setGestureAction(HomeGestureSlot.DOUBLE_TAP, HomeGestureAction.LAUNCH_APP)
        vm.setGestureAppComponent(HomeGestureSlot.DOUBLE_TAP, apps[1].componentKey)

        awaitCondition {
            val p = vm.uiState.value.preferences
            p.swipeUpAction == HomeGestureAction.OPEN_SETTINGS &&
                p.swipeDownGestureAction == HomeGestureAction.OPEN_PAGE_MANAGER &&
                p.doubleTapAction == HomeGestureAction.LAUNCH_APP &&
                p.doubleTapAppComponent == apps[1].componentKey
        }

        // Dispatch Swipe Up -> opens Settings
        vm.handleHomeGesture(
            slot = HomeGestureSlot.SWIPE_UP,
            fallbackNotice = "fallback",
            errorMessage = "err",
            launchErrorTemplate = { "fail $it" },
            missingAppMessage = "missing"
        )
        assertEquals(LauncherScreen.SETTINGS, vm.uiState.value.currentScreen)
        vm.navigateToHome()

        // Dispatch Swipe Down -> opens Page Manager sheet
        vm.handleHomeGesture(
            slot = HomeGestureSlot.SWIPE_DOWN,
            fallbackNotice = "fallback",
            errorMessage = "err",
            launchErrorTemplate = { "fail $it" },
            missingAppMessage = "missing"
        )
        assertTrue(vm.showPageManagerSheet.value)
        vm.dismissPageManager()

        // Dispatch Double Tap -> launches apps[1]
        vm.handleHomeGesture(
            slot = HomeGestureSlot.DOUBLE_TAP,
            fallbackNotice = "fallback",
            errorMessage = "err",
            launchErrorTemplate = { "fail $it" },
            missingAppMessage = "missing"
        )
        assertEquals(listOf(apps[1].componentKey), fakeRepo.launchedKeys)

        // Simulate uninstalling target app -> gesture target cleaned up via real callback, dispatch shows missingAppMessage
        fakeRepo.simulateUninstall(apps[1].packageName)
        awaitCondition { vm.uiState.value.preferences.doubleTapAppComponent == null }

        vm.handleHomeGesture(
            slot = HomeGestureSlot.DOUBLE_TAP,
            fallbackNotice = "fallback",
            errorMessage = "err",
            launchErrorTemplate = { "fail $it" },
            missingAppMessage = "missing"
        )
        assertEquals("missing", vm.uiState.value.snackbarMessage)
    }

    @Test
    fun appDrawer_backClearsSearchAndSectionBeforeLeavingDrawer() = runBlocking {
        val apps = sampleApps(5)
        val fakeRepo = FakeV20AppRepository(apps)
        val vm = LauncherViewModel(
            appRepository = fakeRepo,
            preferencesRepository = prefsRepo,
            workspaceRepository = workspaceRepo,
            ioDispatcher = Dispatchers.IO
        )
        viewModelStore.put("vm", vm)
        awaitCondition { vm.uiState.value.allApps.size == 5 }

        vm.openDrawer()
        vm.updateSearchQuery("app3")
        assertEquals(LauncherScreen.DRAWER, vm.uiState.value.currentScreen)
        assertEquals("app3", vm.uiState.value.searchQuery)

        // First Back clears active search without leaving Drawer
        assertTrue(vm.handleBackNavigation())
        assertEquals(LauncherScreen.DRAWER, vm.uiState.value.currentScreen)
        assertEquals("", vm.uiState.value.searchQuery)

        // Second Back navigates to Home
        assertTrue(vm.handleBackNavigation())
        assertEquals(LauncherScreen.HOME, vm.uiState.value.currentScreen)
    }

    @Test
    fun appDrawer_searchUsesNormalizedPackageNameAndFavoritesEnforceLimit() = runBlocking {
        val apps = sampleApps(14)
        val filtered = LauncherViewModel.filterDrawerApps(
            allApps = apps,
            hiddenPackages = emptySet(),
            query = "COM.TEST.APP12",
            sectionLetter = null
        )
        assertEquals(listOf(apps[11]), filtered)

        val fakeRepo = FakeV20AppRepository(apps)
        val vm = LauncherViewModel(
            appRepository = fakeRepo,
            preferencesRepository = prefsRepo,
            workspaceRepository = workspaceRepo,
            ioDispatcher = Dispatchers.IO
        )
        viewModelStore.put("vm", vm)
        awaitCondition { vm.uiState.value.allApps.size == 14 && vm.workspace.value.isLoaded }

        // Add 12 favorites (the configured maximum)
        for (i in 0 until LauncherUiState.MAX_DRAWER_FAVORITES) {
            vm.toggleDrawerFavorite(apps[i], "favorites full")
            awaitCondition { vm.uiState.value.preferences.favoriteDrawerComponents.size == i + 1 }
        }

        // Adding 13th shows full message and keeps size at 12
        vm.toggleDrawerFavorite(apps[12], "favorites full")
        awaitCondition { vm.uiState.value.snackbarMessage == "favorites full" }
        assertEquals(LauncherUiState.MAX_DRAWER_FAVORITES, vm.uiState.value.preferences.favoriteDrawerComponents.size)

        // Removing one succeeds
        vm.toggleDrawerFavorite(apps[0], "favorites full")
        awaitCondition { apps[0].componentKey !in vm.uiState.value.preferences.favoriteDrawerComponents }
    }

    @Test
    fun dockCustomization_supportsThreeToSixSlotsAndReordering() = runBlocking {
        val apps = sampleApps(8)
        val fakeRepo = FakeV20AppRepository(apps)
        val vm = LauncherViewModel(
            appRepository = fakeRepo,
            preferencesRepository = prefsRepo,
            workspaceRepository = workspaceRepo,
            ioDispatcher = Dispatchers.IO
        )
        viewModelStore.put("vm", vm)
        awaitCondition {
            vm.uiState.value.allApps.size == 8 &&
                vm.workspace.value.isLoaded &&
                vm.uiState.value.preferences.hasInitializedDefaults
        }

        // Clear initial dock and set slot count to 6
        prefsRepo.saveDockComponents(emptyList())
        vm.setDockSlotCount(6)
        awaitCondition {
            vm.uiState.value.preferences.dockSlotCount == 6 &&
                vm.uiState.value.preferences.dockComponents.isEmpty()
        }

        // Pin 6 apps to dock
        for (i in 0 until 6) {
            vm.togglePinToDock(apps[i], "dock full")
            awaitCondition { vm.uiState.value.preferences.dockComponents.size == i + 1 }
        }

        // 7th app is rejected
        vm.togglePinToDock(apps[6], "dock full")
        awaitCondition { vm.uiState.value.snackbarMessage == "dock full" }
        assertEquals(6, vm.uiState.value.preferences.dockComponents.size)

        // Reorder dock: move index 0 -> 2
        val firstKey = apps[0].componentKey
        vm.reorderDockApps(0, 2)
        awaitCondition { vm.uiState.value.preferences.dockComponents.getOrNull(2) == firstKey }

        // Clamping dock slot count below min or above max stays within 3..6
        vm.setDockSlotCount(99)
        awaitCondition { vm.uiState.value.preferences.dockSlotCount == 6 }
        vm.setDockSlotCount(1)
        awaitCondition { vm.uiState.value.preferences.dockSlotCount == 3 }
    }

    @Test
    fun backupRestore_v2RoundTripAndV1BackwardCompatibilityAndValidation() = runBlocking {
        val apps = sampleApps(6)
        val installedKeys = apps.map { it.componentKey }.toSet()

        // Configure v2.0 preferences
        prefsRepo.setDockSlotCount(6)
        prefsRepo.saveDockComponents(apps.take(6).map { it.componentKey })
        prefsRepo.setGestureAction(HomeGestureSlot.SWIPE_UP, HomeGestureAction.OPEN_SETTINGS)
        prefsRepo.setGestureAction(HomeGestureSlot.SWIPE_DOWN, HomeGestureAction.LAUNCH_APP)
        prefsRepo.setGestureAppComponent(HomeGestureSlot.SWIPE_DOWN, apps[2].componentKey)
        prefsRepo.setGestureAction(HomeGestureSlot.DOUBLE_TAP, HomeGestureAction.OPEN_CUSTOMIZE)
        prefsRepo.saveFavoriteDrawerComponents(listOf(apps[0].componentKey, apps[3].componentKey))
        workspaceRepo.migrateLegacyHomeIfNeeded(emptyList(), emptyList(), "Home")

        val exportedJson = LauncherBackupManager.exportToJson(
            preferences = prefsRepo.preferencesFlow.first(),
            workspace = workspaceRepo.getSnapshot(),
            appVersion = "2.0.0"
        )

        // Reset preferences to defaults, then restore v2 backup
        prefsRepo.resetAllPreferences()
        val restoreResult = LauncherBackupManager.restoreFromJson(
            rawJson = exportedJson,
            installedComponentKeys = installedKeys,
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertTrue("Expected BackupRestoreResult.Success, got $restoreResult", restoreResult is BackupRestoreResult.Success)

        val restored = prefsRepo.preferencesFlow.first()
        assertEquals(6, restored.dockSlotCount)
        assertEquals(HomeGestureAction.OPEN_SETTINGS, restored.swipeUpAction)
        assertEquals(HomeGestureAction.LAUNCH_APP, restored.swipeDownGestureAction)
        assertEquals(apps[2].componentKey, restored.swipeDownAppComponent)
        assertEquals(HomeGestureAction.OPEN_CUSTOMIZE, restored.doubleTapAction)
        assertEquals(listOf(apps[0].componentKey, apps[3].componentKey), restored.favoriteDrawerComponents)

        // Verify v1.5.x (schemaVersion = 1) backup still restores cleanly with safe v2.0 defaults
        val v1Json = """
            {
              "schemaVersion": 1,
              "appVersion": "1.5.2",
              "exportedAtEpochMs": 1700000000000,
              "preferences": {
                "themeMode": "DARK",
                "accentPalette": "NOTHING_RED",
                "useDynamicColor": false,
                "homeColumns": 4,
                "drawerColumns": 4,
                "drawerLayout": "GRID",
                "iconSize": "MEDIUM",
                "showClock": true,
                "use24HourClock": true,
                "showDate": true,
                "showIconLabels": true,
                "monochromeIcons": false,
                "showSystemWallpaper": false,
                "autoFocusSearch": false,
                "swipeDownAction": "NOTIFICATIONS",
                "animationLevel": "STANDARD",
                "notificationDotsEnabled": false,
                "dockComponents": ["${apps[0].componentKey}"],
                "hiddenPackages": []
              },
              "pages": [
                {
                  "title": "Home",
                  "sortOrder": 0,
                  "items": [
                    { "type": "APP", "sortOrder": 0, "componentKey": "${apps[1].componentKey}" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val v1Result = LauncherBackupManager.restoreFromJson(
            rawJson = v1Json,
            installedComponentKeys = installedKeys,
            isIconPackInstalled = { false },
            workspaceRepository = workspaceRepo,
            preferencesRepository = prefsRepo
        )
        assertTrue("Expected v1 backup compatibility Success, got $v1Result", v1Result is BackupRestoreResult.Success)
        val afterV1 = prefsRepo.preferencesFlow.first()
        assertEquals(SwipeDownAction.NOTIFICATIONS, afterV1.swipeDownAction)
        assertEquals(HomeGestureAction.OPEN_NOTIFICATIONS, afterV1.swipeDownGestureAction)
        assertEquals(HomeGestureAction.OPEN_APP_DRAWER, afterV1.swipeUpAction)
        assertEquals(HomeGestureAction.NONE, afterV1.doubleTapAction)
        assertEquals(LauncherUiState.DEFAULT_DOCK_SLOTS, afterV1.dockSlotCount)
        assertTrue(afterV1.favoriteDrawerComponents.isEmpty())

        // Verify invalid v2.0 dockSlotCount is rejected before mutating state
        val badDockJson = exportedJson.replace(Regex("\"dockSlotCount\"\\s*:\\s*6"), "\"dockSlotCount\": 9")
        assertTrue("Expected test fixture JSON to contain invalid dockSlotCount", badDockJson.contains("\"dockSlotCount\": 9"))
        val badResult = LauncherBackupManager.parseAndValidate(badDockJson)
        assertTrue("Expected BackupParseResult.Invalid, got $badResult", badResult is BackupParseResult.Invalid)

        // Verify unknown/unsupported gesture enum is rejected cleanly before mutating state
        val badGestureJson = exportedJson.replace(
            "\"swipeDownGestureAction\": \"LAUNCH_APP\"",
            "\"swipeDownGestureAction\": \"OPEN_NOTIFICATION_SHADE\""
        )
        assertTrue(badGestureJson.contains("\"OPEN_NOTIFICATION_SHADE\""))
        val badGestureResult = LauncherBackupManager.parseAndValidate(badGestureJson)
        assertTrue(
            "Expected unknown gesture action to fail validation, got $badGestureResult",
            badGestureResult is BackupParseResult.Invalid
        )
    }

    @Test
    fun pendingWidgetBindRequest_bundleRoundTripAndMalformedSafety() {
        val original = PendingWidgetBindRequest(
            appWidgetId = 42,
            provider = ComponentName("com.weather", "com.weather.WidgetProvider"),
            label = "Weather",
            targetPageId = 7L,
            colSpan = 4,
            rowSpan = 2,
            rebindExistingItemId = 99L
        )
        val bundle = original.toBundle()
        val restored = PendingWidgetBindRequest.fromBundle(bundle)
        assertEquals(original, restored)

        // Malformed or empty bundle returns null safely
        assertNull(PendingWidgetBindRequest.fromBundle(null))
        assertNull(PendingWidgetBindRequest.fromBundle(Bundle()))
        val badBundle = Bundle().apply {
            putInt("app_widget_id", AppWidgetManager.INVALID_APPWIDGET_ID)
            putString("provider", "")
        }
        assertNull(PendingWidgetBindRequest.fromBundle(badBundle))
    }

    @Test
    fun localization_englishAndPersianStringKeysHaveExactParity() {
        val enFile = File("src/main/res/values/strings.xml")
        val faFile = File("src/main/res/values-fa/strings.xml")
        assertTrue("Missing values/strings.xml at ${enFile.absolutePath}", enFile.exists())
        assertTrue("Missing values-fa/strings.xml at ${faFile.absolutePath}", faFile.exists())

        val enKeys = parseStringResourceKeys(enFile)
        val faKeys = parseStringResourceKeys(faFile)

        val missingInFa = enKeys - faKeys
        val extraInFa = faKeys - enKeys
        assertTrue("Keys missing in values-fa/strings.xml: $missingInFa", missingInFa.isEmpty())
        assertTrue("Extra keys in values-fa/strings.xml: $extraInFa", extraInFa.isEmpty())
        assertNotNull(enKeys.firstOrNull { it == "settings_gesture_double_tap_title" })
    }

    private fun parseStringResourceKeys(xmlFile: File): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
        val nodes = doc.getElementsByTagName("string")
        val keys = linkedSetOf<String>()
        for (i in 0 until nodes.length) {
            val name = nodes.item(i).attributes?.getNamedItem("name")?.nodeValue
            if (!name.isNullOrBlank()) {
                keys.add(name)
            }
        }
        return keys
    }
}
