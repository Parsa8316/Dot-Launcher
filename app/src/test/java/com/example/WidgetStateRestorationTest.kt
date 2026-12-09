package com.example

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.example.widgets.PendingWidgetBindRequest
import com.example.widgets.PendingWidgetStage
import com.example.widgets.WidgetBindStartResult
import com.example.widgets.WidgetFlowController
import com.example.widgets.WidgetHostBridge
import com.example.widgets.WidgetProviderOption
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetStateRestorationTest {

    private lateinit var fakeHost: FakeWidgetHostBridge
    private lateinit var controller: WidgetFlowController

    @Before
    fun setUp() {
        fakeHost = FakeWidgetHostBridge()
        controller = WidgetFlowController(fakeHost)
        MainActivity.testWidgetHostBridgeProvider = { fakeHost }
        MainActivity.testWidgetFlowControllerProvider = { controller }
    }

    @After
    fun tearDown() {
        MainActivity.testWidgetHostBridgeProvider = null
        MainActivity.testWidgetFlowControllerProvider = null
    }

    @Test
    fun mainActivityManifest_doesNotDeclareStateNotNeeded() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val component = ComponentName(context, MainActivity::class.java)
        val info = context.packageManager.getActivityInfo(component, 0)
        val hasStateNotNeeded = (info.flags and ActivityInfo.FLAG_STATE_NOT_NEEDED) != 0
        assertFalse(
            "MainActivity must not set android:stateNotNeeded=\"true\" so Activity state restoration works reliably",
            hasStateNotNeeded
        )
    }

    @Test
    fun pendingWidgetBindRequest_roundTripsAllFieldsIncludingStageAndRebindId() {
        val original = PendingWidgetBindRequest(
            appWidgetId = 42,
            provider = ComponentName("com.weather.app", "com.weather.app.ClockWidgetProvider"),
            label = "Weather Clock",
            targetPageId = 7L,
            colSpan = 4,
            rowSpan = 2,
            rebindExistingItemId = 99L,
            stage = PendingWidgetStage.AWAITING_CONFIGURE
        )

        val bundle = original.toBundle()
        val restored = PendingWidgetBindRequest.fromBundle(bundle)

        assertEquals(original, restored)
    }

    @Test
    fun pendingWidgetBindRequest_rejectsMissingOrMalformedBundlesAndExtractsOrphanId() {
        assertNull(PendingWidgetBindRequest.fromBundle(null))
        assertNull(PendingWidgetBindRequest.fromBundle(Bundle()))

        // Invalid appWidgetId
        val badId = Bundle().apply {
            putInt("app_widget_id", AppWidgetManager.INVALID_APPWIDGET_ID)
            putString("provider", "com.test/Widget")
        }
        assertNull(PendingWidgetBindRequest.fromBundle(badId))
        assertEquals(
            AppWidgetManager.INVALID_APPWIDGET_ID,
            PendingWidgetBindRequest.extractOrphanedWidgetId(badId)
        )

        // Valid appWidgetId but malformed provider -> rejected AND orphaned ID extracted for cleanup
        val badProvider = Bundle().apply {
            putInt("app_widget_id", 77)
            putString("provider", "not_a_component_name")
        }
        assertNull(PendingWidgetBindRequest.fromBundle(badProvider))
        assertEquals(77, PendingWidgetBindRequest.extractOrphanedWidgetId(badProvider))

        // Invalid stage
        val badStage = PendingWidgetBindRequest(
            appWidgetId = 78,
            provider = ComponentName("com.test", "com.test.Widget"),
            label = "Test",
            targetPageId = 1L,
            colSpan = 2,
            rowSpan = 2
        ).toBundle().apply {
            putString("stage", "UNKNOWN_STAGE")
        }
        assertNull(PendingWidgetBindRequest.fromBundle(badStage))
        assertEquals(78, PendingWidgetBindRequest.extractOrphanedWidgetId(badStage))

        // Out-of-range span
        val badSpan = PendingWidgetBindRequest(
            appWidgetId = 79,
            provider = ComponentName("com.test", "com.test.Widget"),
            label = "Test",
            targetPageId = 1L,
            colSpan = 2,
            rowSpan = 2
        ).toBundle().apply {
            putInt("col_span", 99)
        }
        assertNull(PendingWidgetBindRequest.fromBundle(badSpan))

        // Invalid rebind ID (<= 0)
        val badRebind = PendingWidgetBindRequest(
            appWidgetId = 80,
            provider = ComponentName("com.test", "com.test.Widget"),
            label = "Test",
            targetPageId = 1L,
            colSpan = 2,
            rowSpan = 2
        ).toBundle().apply {
            putLong("rebind_item_id", 0L)
        }
        assertNull(PendingWidgetBindRequest.fromBundle(badRebind))
    }

    @Test
    fun mainActivityRecreation_whileAwaitingBindPermission_restoresAndCompletesOnce() {
        fakeHost.registerProvider("com.notes/NoteWidget", hasConfigure = false, allowDirectBind = false)

        val firstController = Robolectric.buildActivity(MainActivity::class.java).setup()
        val firstActivity = firstController.get()

        firstActivity.startAddWidgetFlow(
            WidgetProviderOption(
                providerComponent = "com.notes/NoteWidget",
                packageName = "com.notes",
                appLabel = "Notes",
                widgetLabel = "Quick Note",
                defaultColSpan = 3,
                defaultRowSpan = 2,
                minResizeColSpan = 1,
                minResizeRowSpan = 1,
                canResizeHorizontal = true,
                canResizeVertical = true,
                hasConfigureActivity = false
            )
        )

        val originalPending = firstActivity.pendingWidgetBind
        assertNotNull("Expected pending widget bind request", originalPending)
        assertEquals(PendingWidgetStage.AWAITING_BIND, originalPending!!.stage)
        val allocatedId = originalPending.appWidgetId

        // Simulate Activity recreation while system bind permission dialog is open
        val savedState = Bundle()
        firstController.saveInstanceState(savedState).pause().stop().destroy()

        val recreatedController = Robolectric.buildActivity(MainActivity::class.java)
            .create(savedState)
            .start()
            .resume()
        val recreatedActivity = recreatedController.get()

        assertEquals(originalPending, recreatedActivity.pendingWidgetBind)

        // Deliver RESULT_OK via Activity Result callback
        recreatedActivity.onWidgetBindPermissionActivityResult(Activity.RESULT_OK)
        assertNull(recreatedActivity.pendingWidgetBind)
        assertTrue(controller.isCompleted(allocatedId))
        assertFalse("Completed widget ID must never be deleted", allocatedId in fakeHost.deletedIds)

        // Duplicate delivery or abort must be strict no-ops and never delete the completed ID
        recreatedActivity.onWidgetBindPermissionActivityResult(Activity.RESULT_OK)
        recreatedActivity.onWidgetBindPermissionActivityResult(Activity.RESULT_CANCELED)
        controller.abortPendingRequest(originalPending)
        controller.cleanupOrphanedWidgetId(allocatedId)
        assertFalse("Completed widget ID must remain protected from cleanup", allocatedId in fakeHost.deletedIds)

        recreatedController.pause().stop().destroy()
    }

    @Test
    fun mainActivityRecreation_whileAwaitingConfigure_restoresAndHandlesSuccessAndCancel() {
        fakeHost.registerProvider("com.cal/AgendaWidget", hasConfigure = true, allowDirectBind = true)

        val firstController = Robolectric.buildActivity(MainActivity::class.java).setup()
        val firstActivity = firstController.get()

        firstActivity.startAddWidgetFlow(
            WidgetProviderOption(
                providerComponent = "com.cal/AgendaWidget",
                packageName = "com.cal",
                appLabel = "Calendar",
                widgetLabel = "Agenda",
                defaultColSpan = 4,
                defaultRowSpan = 2,
                minResizeColSpan = 1,
                minResizeRowSpan = 1,
                canResizeHorizontal = true,
                canResizeVertical = true,
                hasConfigureActivity = true
            )
        )

        val pending = firstActivity.pendingWidgetBind
        assertNotNull(pending)
        assertEquals(PendingWidgetStage.AWAITING_CONFIGURE, pending!!.stage)
        val widgetId = pending.appWidgetId

        // Verify Activity Result launcher dispatched ACTION_APPWIDGET_CONFIGURE
        val launchedIntent = Shadows.shadowOf(firstActivity).nextStartedActivityForResult?.intent
        assertNotNull("Expected configure Activity intent via Activity Result API", launchedIntent)
        assertEquals(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE, launchedIntent!!.action)
        assertEquals(widgetId, launchedIntent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1))

        // Recreate Activity while configure screen is open
        val savedState = Bundle()
        firstController.saveInstanceState(savedState).pause().stop().destroy()

        val recreatedController = Robolectric.buildActivity(MainActivity::class.java)
            .create(savedState)
            .start()
            .resume()
        val recreatedActivity = recreatedController.get()
        assertEquals(pending, recreatedActivity.pendingWidgetBind)

        // User cancels configuration -> allocated ID cleaned up exactly once
        recreatedActivity.onWidgetConfigureActivityResult(Activity.RESULT_CANCELED)
        assertNull(recreatedActivity.pendingWidgetBind)
        assertEquals(listOf(widgetId), fakeHost.deletedIds)

        // Duplicate cancel does not double-delete
        recreatedActivity.onWidgetConfigureActivityResult(Activity.RESULT_CANCELED)
        assertEquals(listOf(widgetId), fakeHost.deletedIds)

        recreatedController.pause().stop().destroy()
    }

    @Test
    fun mainActivityRecreation_withMalformedSavedBundle_cleansUpOrphanedWidgetId() {
        val corruptedState = Bundle().apply {
            putBundle(
                MainActivity.STATE_PENDING_WIDGET_BIND,
                Bundle().apply {
                    putInt("app_widget_id", 555)
                    putString("provider", "invalid_provider")
                }
            )
        }

        val controllerAct = Robolectric.buildActivity(MainActivity::class.java)
            .create(corruptedState)
            .start()
            .resume()
        val activity = controllerAct.get()

        assertNull(activity.pendingWidgetBind)
        assertEquals(listOf(555), fakeHost.deletedIds)

        controllerAct.pause().stop().destroy()
    }

    @Test
    fun widgetFlowController_preventsDuplicateCallbacksAndProtectsCompletedWidgetIds() {
        fakeHost.registerProvider("com.clock/Widget", hasConfigure = true, allowDirectBind = false)

        val start = controller.beginAddOrRebindWidget(
            providerComponent = "com.clock/Widget",
            label = "Clock",
            targetPageId = 1L,
            colSpan = 2,
            rowSpan = 2
        )
        assertTrue(start is WidgetBindStartResult.NeedsBindPermission)
        val bindReq = (start as WidgetBindStartResult.NeedsBindPermission).request

        val afterBind = controller.onBindPermissionResult(bindReq, granted = true)
        assertTrue(afterBind is WidgetBindStartResult.NeedsConfigure)
        val configReq = (afterBind as WidgetBindStartResult.NeedsConfigure).request
        assertEquals(PendingWidgetStage.AWAITING_CONFIGURE, configReq.stage)
        assertNotNull(afterBind.configureIntent)

        val completed = controller.onConfigureActivityResult(configReq, configuredOk = true)
        assertTrue(completed is WidgetBindStartResult.BoundReadyToPersist)
        assertTrue(controller.isCompleted(configReq.appWidgetId))

        // Duplicate completion returns AlreadyCompleted
        val duplicate = controller.onConfigureActivityResult(configReq, configuredOk = true)
        assertTrue(duplicate is WidgetBindStartResult.AlreadyCompleted)

        // Late failure callback for same ID cannot delete completed widget ID
        val lateCancel = controller.onConfigureActivityResult(configReq, configuredOk = false)
        assertTrue(lateCancel is WidgetBindStartResult.AlreadyCompleted)
        assertTrue(fakeHost.deletedIds.isEmpty())
    }

    private class FakeWidgetHostBridge : WidgetHostBridge {
        private var nextId = 200
        val deletedIds = mutableListOf<Int>()
        private val providers = LinkedHashMap<String, Pair<AppWidgetProviderInfo, Boolean>>()

        fun registerProvider(componentFlat: String, hasConfigure: Boolean, allowDirectBind: Boolean) {
            val comp = ComponentName.unflattenFromString(componentFlat)!!
            val info = AppWidgetProviderInfo().apply {
                provider = comp
                configure = if (hasConfigure) ComponentName(comp.packageName, "${comp.className}Config") else null
                minWidth = 200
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
        override fun allocateAppWidgetId(): Int = nextId++
        override fun bindAppWidgetIdIfAllowed(appWidgetId: Int, provider: ComponentName): Boolean =
            providers[provider.flattenToString()]?.second ?: false

        override fun createBindIntent(appWidgetId: Int, provider: ComponentName): Intent =
            Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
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
