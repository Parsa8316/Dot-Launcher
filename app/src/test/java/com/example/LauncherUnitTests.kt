package com.example

import android.content.Intent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.example.data.AppRepository
import com.example.data.LauncherPreferencesRepository
import com.example.model.AppInfo
import com.example.model.AppShortcutItem
import com.example.model.DrawerLayoutMode
import com.example.model.IconSizeOption
import com.example.model.LauncherScreen
import com.example.model.ThemeMode
import com.example.viewmodel.LauncherViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LauncherUnitTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createTestApps(): List<AppInfo> = listOf(
        AppInfo("com.android.browser", ".BrowserActivity", "Browser", "browser", 'B', isSystemApp = false),
        AppInfo("com.android.camera", ".CameraActivity", "Camera", "camera", 'C', isSystemApp = true),
        AppInfo("com.android.dialer", ".DialerActivity", "Phone", "phone", 'P', isSystemApp = true),
        AppInfo("com.android.settings", ".SettingsActivity", "Settings", "settings", 'S', isSystemApp = true),
        AppInfo("org.example.notes", ".NotesActivity", "Notes", "notes", 'N', isSystemApp = false)
    )

    private class FakeAppRepository(
        private val apps: List<AppInfo>
    ) : AppRepository {
        val launchedPackages = mutableListOf<String>()

        override suspend fun loadInstalledApps(): List<AppInfo> = apps
        override fun getCachedIcon(componentKey: String): ImageBitmap? = null
        override suspend fun loadAppIcon(app: AppInfo): ImageBitmap? = null
        override fun cachedIconCount(): Int = 0
        override fun clearIconCache() = Unit
        override fun launchApp(app: AppInfo): Result<Unit> {
            launchedPackages.add(app.packageName)
            return Result.success(Unit)
        }
        override suspend fun loadAppShortcuts(packageName: String): List<AppShortcutItem> = emptyList()
        override fun launchShortcut(shortcut: AppShortcutItem): Result<Unit> = Result.success(Unit)
        override fun openAppInfo(packageName: String): Result<Unit> = Result.success(Unit)
        override fun requestUninstall(packageName: String): Result<Unit> = Result.success(Unit)
        override fun openWallpaperPicker(): Result<Unit> = Result.success(Unit)
        override fun openClockApp(): Result<Unit> = Result.success(Unit)
        override fun openNotificationSettings(): Result<Unit> = Result.success(Unit)
        override fun createDefaultLauncherIntent(): Intent = Intent()
        override fun openHomeSettings(): Result<Unit> = Result.success(Unit)
        override fun isDefaultLauncher(): Boolean = true
        override fun registerPackageChangeCallback(onPackagesChanged: () -> Unit): () -> Unit = {}
    }

    @Test
    fun `preferences persist and reset via DataStore`() = runTest(testDispatcher) {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("prefs_test.preferences_pb") }
        )
        val repo = LauncherPreferencesRepository(dataStore)

        repo.setThemeMode(ThemeMode.LIGHT)
        repo.setHomeColumns(5)
        repo.setDrawerLayout(DrawerLayoutMode.LIST)
        repo.setIconSize(IconSizeOption.LARGE)
        repo.setShowClock(false)
        repo.saveHiddenPackages(setOf("org.example.notes"))

        val saved = repo.preferencesFlow.first()
        assertEquals(ThemeMode.LIGHT, saved.themeMode)
        assertEquals(5, saved.homeColumns)
        assertEquals(DrawerLayoutMode.LIST, saved.drawerLayout)
        assertEquals(IconSizeOption.LARGE, saved.iconSize)
        assertFalse(saved.showClock)
        assertTrue("org.example.notes" in saved.hiddenPackages)

        repo.resetAllPreferences()
        val reset = repo.preferencesFlow.first()
        assertEquals(ThemeMode.DARK, reset.themeMode)
        assertEquals(4, reset.homeColumns)
        assertEquals(DrawerLayoutMode.GRID, reset.drawerLayout)
        assertTrue(reset.showClock)
        assertTrue(reset.hiddenPackages.isEmpty())
    }

    @Test
    fun `drawer search and hidden app filtering works cleanly`() {
        val apps = createTestApps()
        val filteredSearch = LauncherViewModel.filterDrawerApps(
            allApps = apps,
            hiddenPackages = emptySet(),
            query = "not",
            sectionLetter = null
        )
        assertEquals(listOf("org.example.notes"), filteredSearch.map { it.packageName })

        val filteredHidden = LauncherViewModel.filterDrawerApps(
            allApps = apps,
            hiddenPackages = setOf("org.example.notes"),
            query = "",
            sectionLetter = null
        )
        assertFalse(filteredHidden.any { it.packageName == "org.example.notes" })
        assertEquals(4, filteredHidden.size)
    }

    @Test
    fun `viewModel discovers apps, launches app, reorders home grid, and navigates back`() =
        runTest(testDispatcher) {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("vm_test.preferences_pb") }
            )
            val prefsRepo = LauncherPreferencesRepository(dataStore)
            val apps = createTestApps()
            val fakeRepo = FakeAppRepository(apps)
            val vm = LauncherViewModel(fakeRepo, prefsRepo)

            advanceUntilIdle()

            // Discovered apps populated
            assertEquals(5, vm.uiState.value.allApps.size)
            assertFalse(vm.uiState.value.isLoadingApps)

            // Pin two apps explicitly and reorder them
            val notes = apps.last()
            val browser = apps.first()
            prefsRepo.saveHomePinnedComponents(listOf(browser.componentKey, notes.componentKey))
            vm.uiState.first {
                it.preferences.homePinnedComponents == listOf(browser.componentKey, notes.componentKey)
            }

            vm.reorderHomePinned(0, 1)
            val reorderedState = vm.uiState.first {
                it.preferences.homePinnedComponents == listOf(notes.componentKey, browser.componentKey)
            }
            assertEquals(
                listOf(notes.componentKey, browser.componentKey),
                reorderedState.preferences.homePinnedComponents
            )

            // Launch app
            vm.launchApp(notes) { "Failed $it" }
            assertEquals(listOf("org.example.notes"), fakeRepo.launchedPackages)

            // Navigation backstack behavior
            vm.openSettings()
            assertEquals(LauncherScreen.SETTINGS, vm.uiState.value.currentScreen)
            vm.openHiddenApps()
            assertEquals(LauncherScreen.HIDDEN_APPS, vm.uiState.value.currentScreen)
            assertTrue(vm.handleBackNavigation())
            assertEquals(LauncherScreen.SETTINGS, vm.uiState.value.currentScreen)
            assertTrue(vm.handleBackNavigation())
            assertEquals(LauncherScreen.HOME, vm.uiState.value.currentScreen)
        }
}
