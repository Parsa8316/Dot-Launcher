package com.example

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.data.workspace.RoomWorkspaceRepository
import com.example.data.workspace.WorkspaceDatabase
import com.example.data.workspace.WorkspaceItemModel
import com.example.data.workspace.WorkspaceResult
import com.example.widgets.AndroidWidgetHostBridge
import com.example.widgets.WidgetBindStartResult
import com.example.widgets.WidgetFlowController
import com.example.widgets.WidgetHostBridge
import com.example.widgets.WidgetProviderOption
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetFlowControllerTest {

    private lateinit var db: WorkspaceDatabase
    private lateinit var repo: RoomWorkspaceRepository
    private lateinit var fakeHost: FakeWidgetHostBridge
    private lateinit var controller: WidgetFlowController

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = WorkspaceDatabase.createInMemory(ctx)
        repo = RoomWorkspaceRepository(db)
        fakeHost = FakeWidgetHostBridge()
        controller = WidgetFlowController(fakeHost)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun directBindSuccess_allocatesId_andPersistsWidgetInWorkspace() = runTest {
        val pageId = repo.migrateLegacyHomeIfNeeded(emptyList(), emptyList(), "Home")
        fakeHost.registerProvider("com.weather/ClockWidget", hasConfigure = false, allowDirectBind = true)

        val result = controller.beginAddOrRebindWidget(
            providerComponent = "com.weather/ClockWidget",
            label = "Weather Clock",
            targetPageId = pageId,
            colSpan = 4,
            rowSpan = 2
        )
        assertTrue(result is WidgetBindStartResult.BoundReadyToPersist)
        val req = (result as WidgetBindStartResult.BoundReadyToPersist).request

        val itemId = repo.addWidget(
            pageId = req.targetPageId,
            appWidgetId = req.appWidgetId,
            providerComponent = req.provider.flattenToString(),
            label = req.label,
            colSpan = req.colSpan,
            rowSpan = req.rowSpan
        )!!

        val stored = repo.getSnapshot().pages.first().items
            .filterIsInstance<WorkspaceItemModel.WidgetItem>()
            .first { it.id == itemId }
        assertEquals(req.appWidgetId, stored.appWidgetId)
        assertFalse(stored.needsRebind)
        assertTrue(fakeHost.deletedIds.isEmpty())

        // Removing widget returns its widget ID so host releases it cleanly
        val removeResult = repo.removeItem(itemId)
        assertTrue(removeResult is WorkspaceResult.WidgetRemoved)
        val removedIds = (removeResult as WorkspaceResult.WidgetRemoved).removedWidgetIds
        controller.deleteWidgetIds(removedIds)
        assertEquals(listOf(req.appWidgetId), fakeHost.deletedIds)
    }

    @Test
    fun bindPermissionDenied_deletesAllocatedWidgetIdImmediately() {
        fakeHost.registerProvider("com.notes/NoteWidget", hasConfigure = false, allowDirectBind = false)

        val start = controller.beginAddOrRebindWidget(
            providerComponent = "com.notes/NoteWidget",
            label = "Quick Note",
            targetPageId = 1L,
            colSpan = 2,
            rowSpan = 2
        )
        assertTrue(start is WidgetBindStartResult.NeedsBindPermission)
        val req = (start as WidgetBindStartResult.NeedsBindPermission).request

        val afterDenied = controller.onBindPermissionResult(req, granted = false)
        assertTrue(afterDenied is WidgetBindStartResult.Failed)
        assertEquals(listOf(req.appWidgetId), fakeHost.deletedIds)
    }

    @Test
    fun configureActivityCancelled_deletesAllocatedWidgetIdImmediately() {
        fakeHost.registerProvider("com.cal/AgendaWidget", hasConfigure = true, allowDirectBind = true)

        val start = controller.beginAddOrRebindWidget(
            providerComponent = "com.cal/AgendaWidget",
            label = "Agenda",
            targetPageId = 1L,
            colSpan = 4,
            rowSpan = 2
        )
        assertTrue(start is WidgetBindStartResult.NeedsConfigure)
        val req = (start as WidgetBindStartResult.NeedsConfigure).request

        val afterCancel = controller.onConfigureActivityResult(req, configuredOk = false)
        assertTrue(afterCancel is WidgetBindStartResult.Failed)
        assertEquals(listOf(req.appWidgetId), fakeHost.deletedIds)
    }

    @Test
    fun missingProvider_failsWithoutAllocatingWidgetId() {
        val result = controller.beginAddOrRebindWidget(
            providerComponent = "com.missing/Widget",
            label = "Missing",
            targetPageId = 1L,
            colSpan = 2,
            rowSpan = 2
        )
        assertTrue(result is WidgetBindStartResult.Failed)
        assertEquals(0, fakeHost.allocatedCount)
        assertTrue(fakeHost.deletedIds.isEmpty())
    }

    @Test
    fun rebindRestoredPlaceholder_updatesExistingItemWithNewWidgetId() = runTest {
        val pageId = repo.migrateLegacyHomeIfNeeded(emptyList(), emptyList(), "Home")
        val placeholderId = repo.addWidget(
            pageId = pageId,
            appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID,
            providerComponent = "com.clock/Widget",
            label = "Analog Clock",
            colSpan = 2,
            rowSpan = 2,
            needsRebind = true
        )!!
        fakeHost.registerProvider("com.clock/Widget", hasConfigure = false, allowDirectBind = true)

        val start = controller.beginAddOrRebindWidget(
            providerComponent = "com.clock/Widget",
            label = "Analog Clock",
            targetPageId = pageId,
            colSpan = 2,
            rowSpan = 2,
            rebindExistingItemId = placeholderId
        )
        assertTrue(start is WidgetBindStartResult.BoundReadyToPersist)
        val req = (start as WidgetBindStartResult.BoundReadyToPersist).request
        assertEquals(placeholderId, req.rebindExistingItemId)

        assertEquals(
            WorkspaceResult.Success,
            repo.rebindWidget(placeholderId, req.appWidgetId, req.provider.flattenToString(), req.label)
        )
        val rebound = repo.getSnapshot().pages.first().items
            .filterIsInstance<WorkspaceItemModel.WidgetItem>()
            .first { it.id == placeholderId }
        assertEquals(req.appWidgetId, rebound.appWidgetId)
        assertFalse(rebound.needsRebind)
    }

    @Test
    fun dpToSpan_mapsStandardWidgetSizesAccurately() {
        assertEquals(1, AndroidWidgetHostBridge.dpToSpan(40))
        assertEquals(2, AndroidWidgetHostBridge.dpToSpan(110))
        assertEquals(4, AndroidWidgetHostBridge.dpToSpan(250))
        assertEquals(4, AndroidWidgetHostBridge.dpToSpan(500, maxSpan = 4))
    }

    private class FakeWidgetHostBridge : WidgetHostBridge {
        private var nextId = 100
        var allocatedCount = 0
        val deletedIds = mutableListOf<Int>()
        private val providers = LinkedHashMap<String, Pair<AppWidgetProviderInfo, Boolean>>()

        fun registerProvider(componentFlat: String, hasConfigure: Boolean, allowDirectBind: Boolean) {
            val comp = ComponentName.unflattenFromString(componentFlat)!!
            val info = AppWidgetProviderInfo().apply {
                provider = comp
                configure = if (hasConfigure) ComponentName(comp.packageName, "${comp.className}Config") else null
                minWidth = 250
                minHeight = 110
                resizeMode = AppWidgetProviderInfo.RESIZE_BOTH
            }
            providers[comp.flattenToString()] = info to allowDirectBind
            providers[componentFlat] = info to allowDirectBind
        }

        override fun startListening() = Unit
        override fun stopListening() = Unit
        override fun discoverProviders(): List<WidgetProviderOption> = emptyList()
        override fun getProviderInfo(providerComponent: String): AppWidgetProviderInfo? =
            providers[providerComponent]?.first

        override fun getBoundProviderInfo(appWidgetId: Int): AppWidgetProviderInfo? = null

        override fun allocateAppWidgetId(): Int {
            allocatedCount++
            return nextId++
        }

        override fun bindAppWidgetIdIfAllowed(appWidgetId: Int, provider: ComponentName): Boolean {
            return providers[provider.flattenToString()]?.second ?: false
        }

        override fun createBindIntent(appWidgetId: Int, provider: ComponentName): Intent {
            return Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
            }
        }

        override fun deleteAppWidgetId(appWidgetId: Int) {
            deletedIds += appWidgetId
        }

        override fun createHostView(
            activityContext: Context,
            appWidgetId: Int,
            providerInfo: AppWidgetProviderInfo
        ): AppWidgetHostView? = null

        override fun startConfigureActivity(activity: Activity, appWidgetId: Int, requestCode: Int): Boolean = true
    }
}
