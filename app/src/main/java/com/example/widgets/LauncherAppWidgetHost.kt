package com.example.widgets

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.compose.runtime.Immutable
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil

/**
 * UI-ready summary of an installed Android App Widget provider.
 */
@Immutable
data class WidgetProviderOption(
    val providerComponent: String,
    val packageName: String,
    val appLabel: String,
    val widgetLabel: String,
    val defaultColSpan: Int,
    val defaultRowSpan: Int,
    val minResizeColSpan: Int,
    val minResizeRowSpan: Int,
    val canResizeHorizontal: Boolean,
    val canResizeVertical: Boolean,
    val hasConfigureActivity: Boolean
)

/**
 * Stage of an in-flight widget bind/configure flow across Activity Result callbacks
 * and Activity recreation.
 */
enum class PendingWidgetStage {
    AWAITING_BIND,
    AWAITING_CONFIGURE
}

/**
 * Pending widget addition/rebind session tracked while waiting for Android's
 * bind permission or provider configuration Activity Result.
 */
data class PendingWidgetBindRequest(
    val appWidgetId: Int,
    val provider: ComponentName,
    val label: String,
    val targetPageId: Long,
    val colSpan: Int,
    val rowSpan: Int,
    val rebindExistingItemId: Long? = null,
    val stage: PendingWidgetStage = PendingWidgetStage.AWAITING_BIND
) {
    fun toBundle(): Bundle = Bundle().apply {
        putInt(KEY_APP_WIDGET_ID, appWidgetId)
        putString(KEY_PROVIDER, provider.flattenToString())
        putString(KEY_LABEL, label)
        putLong(KEY_TARGET_PAGE_ID, targetPageId)
        putInt(KEY_COL_SPAN, colSpan)
        putInt(KEY_ROW_SPAN, rowSpan)
        putString(KEY_STAGE, stage.name)
        if (rebindExistingItemId != null) {
            putLong(KEY_REBIND_ITEM_ID, rebindExistingItemId)
        }
    }

    companion object {
        private const val KEY_APP_WIDGET_ID = "app_widget_id"
        private const val KEY_PROVIDER = "provider"
        private const val KEY_LABEL = "label"
        private const val KEY_TARGET_PAGE_ID = "target_page_id"
        private const val KEY_COL_SPAN = "col_span"
        private const val KEY_ROW_SPAN = "row_span"
        private const val KEY_REBIND_ITEM_ID = "rebind_item_id"
        private const val KEY_STAGE = "stage"

        /**
         * Extracts a positive allocated `appWidgetId` from a possibly malformed Bundle so
         * callers can clean up orphaned widget IDs when restoration fails.
         */
        fun extractOrphanedWidgetId(bundle: Bundle?): Int {
            if (bundle == null || !bundle.containsKey(KEY_APP_WIDGET_ID)) {
                return AppWidgetManager.INVALID_APPWIDGET_ID
            }
            val raw = runCatching {
                bundle.getInt(KEY_APP_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
            return if (raw > 0) raw else AppWidgetManager.INVALID_APPWIDGET_ID
        }

        fun fromBundle(bundle: Bundle?): PendingWidgetBindRequest? {
            if (bundle == null) return null
            if (!bundle.containsKey(KEY_APP_WIDGET_ID) || !bundle.containsKey(KEY_PROVIDER)) {
                return null
            }
            val widgetId = runCatching {
                bundle.getInt(KEY_APP_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            }.getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
            if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID || widgetId <= 0) return null

            val providerRaw = bundle.getString(KEY_PROVIDER)?.trim().orEmpty()
            if (providerRaw.isEmpty()) return null
            val component = ComponentName.unflattenFromString(providerRaw) ?: return null
            if (component.packageName.isBlank() || component.className.isBlank()) return null

            val stageRaw = bundle.getString(KEY_STAGE)
            val stage = if (stageRaw == null) {
                PendingWidgetStage.AWAITING_BIND
            } else {
                runCatching { PendingWidgetStage.valueOf(stageRaw) }.getOrNull() ?: return null
            }

            val label = bundle.getString(KEY_LABEL).orEmpty().trim().ifBlank { providerRaw }
            val targetPageId = bundle.getLong(KEY_TARGET_PAGE_ID, -1L)
            if (targetPageId < -1L || targetPageId == 0L) return null

            val rawColSpan = bundle.getInt(KEY_COL_SPAN, 2)
            val rawRowSpan = bundle.getInt(KEY_ROW_SPAN, 2)
            if (rawColSpan !in 1..5 || rawRowSpan !in 1..5) return null

            val rebindId = if (bundle.containsKey(KEY_REBIND_ITEM_ID)) {
                val parsed = bundle.getLong(KEY_REBIND_ITEM_ID, -1L)
                if (parsed <= 0L) return null
                parsed
            } else {
                null
            }

            return PendingWidgetBindRequest(
                appWidgetId = widgetId,
                provider = component,
                label = label,
                targetPageId = targetPageId,
                colSpan = rawColSpan,
                rowSpan = rawRowSpan,
                rebindExistingItemId = rebindId,
                stage = stage
            )
        }
    }
}

/**
 * Result of initiating or advancing a widget bind/configure request.
 */
sealed interface WidgetBindStartResult {
    data class BoundReadyToPersist(val request: PendingWidgetBindRequest) : WidgetBindStartResult
    data class NeedsBindPermission(
        val request: PendingWidgetBindRequest,
        val bindIntent: Intent
    ) : WidgetBindStartResult

    data class NeedsConfigure(
        val request: PendingWidgetBindRequest,
        val configureIntent: Intent?
    ) : WidgetBindStartResult

    data object AlreadyCompleted : WidgetBindStartResult
    data class Failed(val reason: String) : WidgetBindStartResult
}

/**
 * Abstraction over [AppWidgetManager] and [AppWidgetHost] so all widget binding,
 * configuration, cleanup, and rebind paths are deterministic and unit-testable.
 */
interface WidgetHostBridge {
    fun startListening()
    fun stopListening()
    fun discoverProviders(): List<WidgetProviderOption>
    fun getProviderInfo(providerComponent: String): AppWidgetProviderInfo?
    fun getBoundProviderInfo(appWidgetId: Int): AppWidgetProviderInfo?
    fun allocateAppWidgetId(): Int
    fun bindAppWidgetIdIfAllowed(appWidgetId: Int, provider: ComponentName): Boolean
    fun createBindIntent(appWidgetId: Int, provider: ComponentName): Intent
    fun createConfigureIntent(appWidgetId: Int, configureComponent: ComponentName): Intent {
        return Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).apply {
            component = configureComponent
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }
    }
    fun deleteAppWidgetId(appWidgetId: Int)
    fun createHostView(
        activityContext: Context,
        appWidgetId: Int,
        providerInfo: AppWidgetProviderInfo
    ): AppWidgetHostView?

    fun startConfigureActivity(activity: Activity, appWidgetId: Int, requestCode: Int): Boolean
}

class LauncherAppWidgetHostView(context: Context) : AppWidgetHostView(context) {
    private var lastAppliedWidthDp: Int = -1
    private var lastAppliedHeightDp: Int = -1

    internal fun needsSizeUpdate(widthDp: Int, heightDp: Int): Boolean {
        return lastAppliedWidthDp != widthDp || lastAppliedHeightDp != heightDp
    }

    internal fun recordAppliedSize(widthDp: Int, heightDp: Int) {
        lastAppliedWidthDp = widthDp
        lastAppliedHeightDp = heightDp
    }
}

open class LauncherAppWidgetHost(
    context: Context,
    hostId: Int = APPWIDGET_HOST_ID
) : AppWidgetHost(context.applicationContext, hostId) {

    override fun onCreateView(
        context: Context,
        appWidgetId: Int,
        appWidget: AppWidgetProviderInfo?
    ): AppWidgetHostView {
        return LauncherAppWidgetHostView(context)
    }

    companion object {
        const val APPWIDGET_HOST_ID = 0x444F5431 // "DOT1"
    }
}

/**
 * Singleton-safe Android AppWidgetHost coordinator.
 *
 * Lifecycle guarantees:
 * - One stable [LauncherAppWidgetHost] instance per process (avoids duplicate host IDs
 *   and prevents deleting valid widget IDs on Activity configuration changes).
 * - `startListening()` is called in `MainActivity.onStart()` and `stopListening()` in
 *   `MainActivity.onStop()`, guarded by [AtomicBoolean].
 * - `deleteAppWidgetId()` is called ONLY on explicit widget removal, page deletion,
 *   backup replacement, or aborted/denied/failed bind & configure sessions.
 */
class AndroidWidgetHostBridge internal constructor(
    context: Context,
    private val host: LauncherAppWidgetHost
) : WidgetHostBridge {

    constructor(context: Context) : this(
        context = context,
        host = LauncherAppWidgetHost(context.applicationContext)
    )

    private val appContext = context.applicationContext
    private val appWidgetManager: AppWidgetManager? = runCatching {
        AppWidgetManager.getInstance(appContext)
    }.getOrNull()
    private val packageManager: PackageManager = appContext.packageManager
    private val listening = AtomicBoolean(false)

    internal val isListening: Boolean
        get() = listening.get()

    override fun startListening() {
        if (listening.compareAndSet(false, true)) {
            runCatching { host.startListening() }.onFailure {
                listening.set(false)
            }
        }
    }

    override fun stopListening() {
        if (listening.compareAndSet(true, false)) {
            runCatching { host.stopListening() }
        }
    }

    override fun discoverProviders(): List<WidgetProviderOption> {
        val manager = appWidgetManager ?: return emptyList()
        val providers = runCatching { manager.installedProviders }.getOrDefault(emptyList())
        return providers.mapNotNull { info ->
            val component = info.provider ?: return@mapNotNull null
            val pkg = component.packageName
            if (pkg == appContext.packageName) return@mapNotNull null

            val appLabel = runCatching {
                val appInfo = packageManager.getApplicationInfo(pkg, 0)
                packageManager.getApplicationLabel(appInfo).toString().trim()
            }.getOrNull().takeIf { !it.isNullOrBlank() } ?: pkg

            val widgetLabel = runCatching {
                info.loadLabel(packageManager).trim()
            }.getOrNull().takeIf { !it.isNullOrBlank() } ?: appLabel

            val defaultCols = dpToSpan(info.minWidth, minSpan = 1, maxSpan = 4)
            val defaultRows = dpToSpan(info.minHeight, minSpan = 1, maxSpan = 4)
            val minResizeCols = if (info.minResizeWidth > 0) {
                dpToSpan(info.minResizeWidth, minSpan = 1, maxSpan = defaultCols)
            } else {
                1
            }
            val minResizeRows = if (info.minResizeHeight > 0) {
                dpToSpan(info.minResizeHeight, minSpan = 1, maxSpan = defaultRows)
            } else {
                1
            }

            WidgetProviderOption(
                providerComponent = component.flattenToString(),
                packageName = pkg,
                appLabel = appLabel,
                widgetLabel = widgetLabel,
                defaultColSpan = defaultCols,
                defaultRowSpan = defaultRows,
                minResizeColSpan = minResizeCols,
                minResizeRowSpan = minResizeRows,
                canResizeHorizontal = (info.resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL) != 0,
                canResizeVertical = (info.resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL) != 0,
                hasConfigureActivity = info.configure != null
            )
        }.sortedWith(compareBy({ it.appLabel.lowercase() }, { it.widgetLabel.lowercase() }))
    }

    override fun getProviderInfo(providerComponent: String): AppWidgetProviderInfo? {
        val target = ComponentName.unflattenFromString(providerComponent) ?: return null
        val manager = appWidgetManager ?: return null
        return runCatching {
            manager.installedProviders.firstOrNull { it.provider == target }
        }.getOrNull()
    }

    override fun getBoundProviderInfo(appWidgetId: Int): AppWidgetProviderInfo? {
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return null
        val manager = appWidgetManager ?: return null
        return runCatching { manager.getAppWidgetInfo(appWidgetId) }.getOrNull()
    }

    override fun allocateAppWidgetId(): Int {
        return runCatching { host.allocateAppWidgetId() }
            .getOrDefault(AppWidgetManager.INVALID_APPWIDGET_ID)
    }

    override fun bindAppWidgetIdIfAllowed(appWidgetId: Int, provider: ComponentName): Boolean {
        val manager = appWidgetManager ?: return false
        return runCatching { manager.bindAppWidgetIdIfAllowed(appWidgetId, provider) }
            .getOrDefault(false)
    }

    override fun createBindIntent(appWidgetId: Int, provider: ComponentName): Intent {
        return Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
        }
    }

    override fun deleteAppWidgetId(appWidgetId: Int) {
        if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID && appWidgetId > 0) {
            runCatching { host.deleteAppWidgetId(appWidgetId) }
        }
    }

    override fun createHostView(
        activityContext: Context,
        appWidgetId: Int,
        providerInfo: AppWidgetProviderInfo
    ): AppWidgetHostView? {
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return null
        return runCatching {
            host.createView(activityContext, appWidgetId, providerInfo).apply {
                setAppWidget(appWidgetId, providerInfo)
            }
        }.getOrNull()
    }

    override fun startConfigureActivity(
        activity: Activity,
        appWidgetId: Int,
        requestCode: Int
    ): Boolean {
        return runCatching {
            host.startAppWidgetConfigureActivityForResult(
                activity,
                appWidgetId,
                0,
                requestCode,
                null
            )
            true
        }.getOrDefault(false)
    }

    companion object {
        @Volatile
        private var sharedInstance: AndroidWidgetHostBridge? = null

        fun getShared(context: Context): AndroidWidgetHostBridge {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: AndroidWidgetHostBridge(context.applicationContext).also {
                    sharedInstance = it
                }
            }
        }

        fun dpToSpan(minDp: Int, minSpan: Int = 1, maxSpan: Int = 4): Int {
            if (minDp <= 0) return minSpan
            val cells = ceil((minDp + 30.0) / 70.0).toInt()
            return cells.coerceIn(minSpan, maxSpan)
        }

        /**
         * Dispatches [AppWidgetHostView.updateAppWidgetSize] only when dimensions actually changed
         * on [LauncherAppWidgetHostView], preventing redundant Binder IPCs during Compose
         * recompositions (e.g., minute clock ticks or sibling layout updates).
         *
         * @return `true` if a size update IPC was dispatched, `false` if skipped as unchanged.
         */
        fun updateHostViewSize(hostView: AppWidgetHostView, widthDp: Int, heightDp: Int): Boolean {
            val safeW = widthDp.coerceAtLeast(60)
            val safeH = heightDp.coerceAtLeast(60)
            if (hostView is LauncherAppWidgetHostView && !hostView.needsSizeUpdate(safeW, safeH)) {
                return false
            }
            val succeeded = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    hostView.updateAppWidgetSize(
                        Bundle.EMPTY,
                        listOf(android.util.SizeF(safeW.toFloat(), safeH.toFloat()))
                    )
                } else {
                    @Suppress("DEPRECATION")
                    hostView.updateAppWidgetSize(Bundle.EMPTY, safeW, safeH, safeW, safeH)
                }
            }.isSuccess
            if (succeeded && hostView is LauncherAppWidgetHostView) {
                hostView.recordAppliedSize(safeW, safeH)
            }
            return succeeded
        }
    }
}

/**
 * Coordinates AppWidget ID allocation, bind permission, provider configuration,
 * exactly-once completion, and guaranteed ID cleanup on cancellation or failure.
 */
class WidgetFlowController(
    private val hostBridge: WidgetHostBridge
) {
    private val stateLock = Any()
    private val completedWidgetIds = LinkedHashSet<Int>()
    private val cleanedUpWidgetIds = LinkedHashSet<Int>()

    fun beginAddOrRebindWidget(
        providerComponent: String,
        label: String,
        targetPageId: Long,
        colSpan: Int,
        rowSpan: Int,
        rebindExistingItemId: Long? = null
    ): WidgetBindStartResult {
        val component = ComponentName.unflattenFromString(providerComponent)
            ?: return WidgetBindStartResult.Failed("Invalid widget provider component")

        val providerInfo = hostBridge.getProviderInfo(providerComponent)
            ?: return WidgetBindStartResult.Failed("Widget provider is no longer installed")

        val widgetId = hostBridge.allocateAppWidgetId()
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID || widgetId <= 0) {
            return WidgetBindStartResult.Failed("Unable to allocate AppWidget ID")
        }

        // Clear any historical bookkeeping if the OS AppWidgetHost recycled a previously deleted ID.
        synchronized(stateLock) {
            completedWidgetIds.remove(widgetId)
            cleanedUpWidgetIds.remove(widgetId)
        }

        val request = PendingWidgetBindRequest(
            appWidgetId = widgetId,
            provider = component,
            label = label.ifBlank { providerComponent },
            targetPageId = targetPageId,
            colSpan = colSpan.coerceIn(1, 5),
            rowSpan = rowSpan.coerceIn(1, 5),
            rebindExistingItemId = rebindExistingItemId,
            stage = PendingWidgetStage.AWAITING_BIND
        )

        val boundDirectly = hostBridge.bindAppWidgetIdIfAllowed(widgetId, component)
        if (!boundDirectly) {
            return WidgetBindStartResult.NeedsBindPermission(
                request = request,
                bindIntent = hostBridge.createBindIntent(widgetId, component)
            )
        }

        val configureComponent = providerInfo.configure
        return if (configureComponent != null) {
            val configureRequest = request.copy(stage = PendingWidgetStage.AWAITING_CONFIGURE)
            WidgetBindStartResult.NeedsConfigure(
                request = configureRequest,
                configureIntent = hostBridge.createConfigureIntent(widgetId, configureComponent)
            )
        } else {
            markCompleted(request)
        }
    }

    /**
     * Handles the result of `ACTION_APPWIDGET_BIND`.
     * Immediately deletes the allocated widget ID if the user denied/cancelled binding.
     * Duplicate callbacks for an already-completed or already-cleaned-up ID are strict no-ops.
     */
    fun onBindPermissionResult(
        request: PendingWidgetBindRequest,
        granted: Boolean
    ): WidgetBindStartResult {
        val (alreadyCompleted, alreadyCleaned) = synchronized(stateLock) {
            (request.appWidgetId in completedWidgetIds) to (request.appWidgetId in cleanedUpWidgetIds)
        }
        if (alreadyCompleted) {
            return WidgetBindStartResult.AlreadyCompleted
        }
        if (alreadyCleaned) {
            return WidgetBindStartResult.Failed("Widget bind request already aborted")
        }
        if (!granted) {
            cleanupWidgetIdOnce(request.appWidgetId)
            return WidgetBindStartResult.Failed("Widget bind permission denied")
        }
        val info = hostBridge.getBoundProviderInfo(request.appWidgetId)
            ?: hostBridge.getProviderInfo(request.provider.flattenToString())
        val configureComponent = info?.configure
        return if (configureComponent != null) {
            val configureRequest = request.copy(stage = PendingWidgetStage.AWAITING_CONFIGURE)
            WidgetBindStartResult.NeedsConfigure(
                request = configureRequest,
                configureIntent = hostBridge.createConfigureIntent(
                    request.appWidgetId,
                    configureComponent
                )
            )
        } else {
            markCompleted(request)
        }
    }

    /**
     * Handles the result of a provider's configure activity.
     * Immediately deletes the allocated widget ID if configuration was cancelled or failed.
     * Duplicate callbacks for an already-completed ID are strict no-ops and never delete the widget.
     */
    fun onConfigureActivityResult(
        request: PendingWidgetBindRequest,
        configuredOk: Boolean
    ): WidgetBindStartResult {
        val (alreadyCompleted, alreadyCleaned) = synchronized(stateLock) {
            (request.appWidgetId in completedWidgetIds) to (request.appWidgetId in cleanedUpWidgetIds)
        }
        if (alreadyCompleted) {
            return WidgetBindStartResult.AlreadyCompleted
        }
        if (alreadyCleaned) {
            return WidgetBindStartResult.Failed("Widget configure request already aborted")
        }
        if (!configuredOk) {
            cleanupWidgetIdOnce(request.appWidgetId)
            return WidgetBindStartResult.Failed("Widget configuration cancelled")
        }
        return markCompleted(request)
    }

    /**
     * Aborts an unfinished pending widget request and releases its allocated ID.
     * Never deletes an ID that has already completed successfully.
     */
    fun abortPendingRequest(request: PendingWidgetBindRequest?) {
        if (request == null) return
        val completed = synchronized(stateLock) { request.appWidgetId in completedWidgetIds }
        if (completed) return
        cleanupWidgetIdOnce(request.appWidgetId)
    }

    /**
     * Releases an orphaned widget ID recovered from a corrupted/malformed Bundle,
     * provided it was never completed successfully.
     */
    fun cleanupOrphanedWidgetId(appWidgetId: Int) {
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || appWidgetId <= 0) return
        val completed = synchronized(stateLock) { appWidgetId in completedWidgetIds }
        if (completed) return
        cleanupWidgetIdOnce(appWidgetId)
    }

    fun deleteWidgetIds(ids: Collection<Int>) {
        ids.forEach { id ->
            if (id != AppWidgetManager.INVALID_APPWIDGET_ID && id > 0) {
                synchronized(stateLock) {
                    completedWidgetIds.remove(id)
                    cleanedUpWidgetIds.remove(id)
                }
                hostBridge.deleteAppWidgetId(id)
            }
        }
    }

    internal fun isCompleted(appWidgetId: Int): Boolean = synchronized(stateLock) {
        appWidgetId in completedWidgetIds
    }

    private fun markCompleted(request: PendingWidgetBindRequest): WidgetBindStartResult {
        val added = synchronized(stateLock) {
            if (request.appWidgetId in completedWidgetIds) {
                false
            } else {
                completedWidgetIds.add(request.appWidgetId)
                trimSetIfNeeded(completedWidgetIds)
                true
            }
        }
        return if (added) {
            WidgetBindStartResult.BoundReadyToPersist(request)
        } else {
            WidgetBindStartResult.AlreadyCompleted
        }
    }

    private fun cleanupWidgetIdOnce(appWidgetId: Int) {
        if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID && appWidgetId > 0) {
            val shouldDelete = synchronized(stateLock) {
                if (cleanedUpWidgetIds.add(appWidgetId)) {
                    trimSetIfNeeded(cleanedUpWidgetIds)
                    true
                } else {
                    false
                }
            }
            if (shouldDelete) {
                hostBridge.deleteAppWidgetId(appWidgetId)
            }
        }
    }

    private fun trimSetIfNeeded(set: LinkedHashSet<Int>) {
        while (set.size > MAX_TRACKED_WIDGET_IDS) {
            val oldest = set.iterator().next()
            set.remove(oldest)
        }
    }

    companion object {
        private const val MAX_TRACKED_WIDGET_IDS = 128
    }
}
