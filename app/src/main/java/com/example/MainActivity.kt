package com.example

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.data.backup.BackupErrorType
import com.example.data.backup.BackupRestoreResult
import com.example.data.backup.MAX_BACKUP_SIZE_BYTES
import com.example.data.workspace.WorkspaceItemModel
import com.example.model.ThemeMode
import com.example.notifications.NotificationAccessHelper
import com.example.ui.LauncherRoot
import com.example.ui.theme.DotHomeTheme
import com.example.ui.theme.readDynamicColorSignature
import com.example.viewmodel.LauncherViewModel
import com.example.widgets.AndroidWidgetHostBridge
import com.example.widgets.PendingWidgetBindRequest
import com.example.widgets.PendingWidgetStage
import com.example.widgets.WidgetBindStartResult
import com.example.widgets.WidgetFlowController
import com.example.widgets.WidgetHostBridge
import com.example.widgets.WidgetProviderOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val viewModel: LauncherViewModel by viewModels {
        LauncherViewModel.Factory(applicationContext)
    }

    private val widgetHostBridge: WidgetHostBridge by lazy {
        testWidgetHostBridgeProvider?.invoke(applicationContext)
            ?: AndroidWidgetHostBridge.getShared(applicationContext)
    }
    private val widgetFlowController: WidgetFlowController by lazy {
        testWidgetFlowControllerProvider?.invoke(widgetHostBridge)
            ?: WidgetFlowController(widgetHostBridge)
    }

    @VisibleForTesting
    internal var pendingWidgetBind: PendingWidgetBindRequest? = null

    private var receiversRegistered = false
    private val dynamicColorSignature = mutableIntStateOf(0)

    private val defaultLauncherRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshDefaultLauncherStatus()
    }

    private val widgetBindPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        onWidgetBindPermissionActivityResult(result.resultCode)
    }

    private val widgetConfigureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        onWidgetConfigureActivityResult(result.resultCode)
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            exportBackupToUri(uri)
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importBackupFromUri(uri)
        }
    }

    // Passive lifecycle-bound receiver: only active while launcher is visible (zero background work)
    private val clockAndBatteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> viewModel.refreshClock()

                Intent.ACTION_BATTERY_CHANGED -> applyBatteryIntent(intent)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restorePendingWidgetRequest(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDarkBars = when (uiState.preferences.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> systemDark
            }

            LaunchedEffect(useDarkBars) {
                val style = if (useDarkBars) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }

            DotHomeTheme(
                themeMode = uiState.preferences.themeMode,
                accentPalette = uiState.preferences.accentPalette,
                useDynamicColor = uiState.preferences.useDynamicColor,
                dynamicColorSignature = dynamicColorSignature.intValue
            ) {
                LauncherRoot(
                    viewModel = viewModel,
                    widgetHostBridge = widgetHostBridge,
                    onRequestDefaultLauncher = { requestDefaultLauncherRole() },
                    onRequestAddWidget = { option -> startAddWidgetFlow(option) },
                    onRequestRebindWidget = { widget -> startRebindWidgetFlow(widget) },
                    onRequestExportBackup = { launchExportBackupPicker() },
                    onRequestImportBackup = { launchImportBackupPicker() },
                    onOpenNotificationAccessSettings = { openNotificationAccessSettings() }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        widgetHostBridge.startListening()
        registerPassiveReceivers()
        viewModel.onLauncherVisible()
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshClock()
        viewModel.refreshDefaultLauncherStatus()
        viewModel.refreshNotificationAccessStatus()
        readStickyBatteryState()
        val updatedSignature = readDynamicColorSignature(this)
        if (dynamicColorSignature.intValue != updatedSignature) {
            dynamicColorSignature.intValue = updatedSignature
        }
    }

    override fun onStop() {
        widgetHostBridge.stopListening()
        unregisterPassiveReceivers()
        viewModel.onLauncherHidden()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingWidgetBind?.let { pending ->
            outState.putBundle(STATE_PENDING_WIDGET_BIND, pending.toBundle())
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> viewModel.onTrimMemory(0f)
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> viewModel.onTrimMemory(0.5f)
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> viewModel.onTrimMemory(0.5f)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME) || intent.action == Intent.ACTION_MAIN) {
            viewModel.navigateToHome()
        }
    }

    private fun restorePendingWidgetRequest(savedInstanceState: Bundle?) {
        if (savedInstanceState == null || !savedInstanceState.containsKey(STATE_PENDING_WIDGET_BIND)) {
            pendingWidgetBind = null
            return
        }
        val rawBundle = savedInstanceState.getBundle(STATE_PENDING_WIDGET_BIND)
        val restored = PendingWidgetBindRequest.fromBundle(rawBundle)
        if (restored != null) {
            pendingWidgetBind = restored
        } else {
            // Restoration failed on malformed Bundle: release any orphaned widget ID safely.
            val orphanedId = PendingWidgetBindRequest.extractOrphanedWidgetId(rawBundle)
            widgetFlowController.cleanupOrphanedWidgetId(orphanedId)
            pendingWidgetBind = null
        }
    }

    @VisibleForTesting
    internal fun onWidgetBindPermissionActivityResult(resultCode: Int) {
        val pending = pendingWidgetBind ?: return
        if (pending.stage != PendingWidgetStage.AWAITING_BIND) return
        pendingWidgetBind = null
        handleWidgetBindFlowResult(
            widgetFlowController.onBindPermissionResult(
                request = pending,
                granted = resultCode == Activity.RESULT_OK
            )
        )
    }

    @VisibleForTesting
    internal fun onWidgetConfigureActivityResult(resultCode: Int) {
        val pending = pendingWidgetBind ?: return
        if (pending.stage != PendingWidgetStage.AWAITING_CONFIGURE) return
        pendingWidgetBind = null
        handleWidgetBindFlowResult(
            widgetFlowController.onConfigureActivityResult(
                request = pending,
                configuredOk = resultCode == Activity.RESULT_OK
            )
        )
    }

    @VisibleForTesting
    internal fun startAddWidgetFlow(option: WidgetProviderOption) {
        widgetFlowController.abortPendingRequest(pendingWidgetBind)
        pendingWidgetBind = null
        val targetPageId = viewModel.activePageId()
        val startResult = widgetFlowController.beginAddOrRebindWidget(
            providerComponent = option.providerComponent,
            label = option.widgetLabel,
            targetPageId = targetPageId,
            colSpan = option.defaultColSpan,
            rowSpan = option.defaultRowSpan,
            rebindExistingItemId = null
        )
        handleWidgetBindFlowResult(startResult)
    }

    @VisibleForTesting
    internal fun startRebindWidgetFlow(widget: WorkspaceItemModel.WidgetItem) {
        widgetFlowController.abortPendingRequest(pendingWidgetBind)
        pendingWidgetBind = null
        val startResult = widgetFlowController.beginAddOrRebindWidget(
            providerComponent = widget.providerComponent,
            label = widget.label,
            targetPageId = widget.pageId,
            colSpan = widget.colSpan,
            rowSpan = widget.rowSpan,
            rebindExistingItemId = widget.id
        )
        handleWidgetBindFlowResult(startResult)
    }

    private fun handleWidgetBindFlowResult(result: WidgetBindStartResult) {
        when (result) {
            is WidgetBindStartResult.BoundReadyToPersist -> {
                pendingWidgetBind = null
                viewModel.persistBoundWidget(
                    request = result.request,
                    successMessage = getString(R.string.widget_added_notice),
                    errorMessage = getString(R.string.widget_add_failed)
                )
            }

            is WidgetBindStartResult.AlreadyCompleted -> {
                // Exactly-once guard: duplicate callback for an already-persisted widget is a no-op.
                pendingWidgetBind = null
            }

            is WidgetBindStartResult.NeedsBindPermission -> {
                val bindPending = result.request.copy(stage = PendingWidgetStage.AWAITING_BIND)
                pendingWidgetBind = bindPending
                runCatching {
                    widgetBindPermissionLauncher.launch(result.bindIntent)
                }.onFailure {
                    widgetFlowController.abortPendingRequest(pendingWidgetBind)
                    pendingWidgetBind = null
                    viewModel.showMessage(getString(R.string.widget_bind_denied))
                }
            }

            is WidgetBindStartResult.NeedsConfigure -> {
                val configurePending = result.request.copy(stage = PendingWidgetStage.AWAITING_CONFIGURE)
                val configureIntent = result.configureIntent
                if (configureIntent == null) {
                    widgetFlowController.abortPendingRequest(configurePending)
                    pendingWidgetBind = null
                    viewModel.showMessage(getString(R.string.widget_configure_failed))
                    return
                }
                pendingWidgetBind = configurePending
                runCatching {
                    widgetConfigureLauncher.launch(configureIntent)
                }.onFailure {
                    widgetFlowController.abortPendingRequest(pendingWidgetBind)
                    pendingWidgetBind = null
                    viewModel.showMessage(getString(R.string.widget_configure_failed))
                }
            }

            is WidgetBindStartResult.Failed -> {
                pendingWidgetBind = null
                viewModel.showMessage(getString(R.string.widget_add_failed))
            }
        }
    }

    private fun launchExportBackupPicker() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        runCatching {
            exportBackupLauncher.launch("dot-launcher-backup-$stamp.json")
        }.onFailure {
            viewModel.showMessage(getString(R.string.backup_export_failed))
        }
    }

    private fun launchImportBackupPicker() {
        runCatching {
            importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }.onFailure {
            viewModel.showMessage(getString(R.string.backup_import_failed))
        }
    }

    private fun exportBackupToUri(uri: Uri) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val json = viewModel.buildBackupJson(BuildConfig.VERSION_NAME)
                    contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(json.toByteArray(Charsets.UTF_8))
                        stream.flush()
                    } ?: error("Output stream unavailable")
                }.isSuccess
            }
            viewModel.showMessage(
                getString(if (ok) R.string.backup_export_success else R.string.backup_export_failed)
            )
        }
    }

    private fun importBackupFromUri(uri: Uri) {
        lifecycleScope.launch {
            val readResult = withContext(Dispatchers.IO) {
                readBoundedUtf8(uri, MAX_BACKUP_SIZE_BYTES)
            }
            if (readResult == null) {
                viewModel.showMessage(getString(R.string.backup_import_too_large))
                return@launch
            }
            when (val res = viewModel.restoreFromBackupJson(readResult)) {
                is BackupRestoreResult.Success -> {
                    val summary = res.summary
                    val msg = if (summary.widgetPlaceholderCount > 0) {
                        getString(
                            R.string.backup_import_success_with_widgets,
                            summary.pageCount,
                            summary.widgetPlaceholderCount
                        )
                    } else {
                        getString(R.string.backup_import_success, summary.pageCount)
                    }
                    viewModel.showMessage(msg)
                }

                is BackupRestoreResult.Failure -> {
                    val msgRes = if (res.recoveryPending) {
                        R.string.backup_import_recovery_pending
                    } else {
                        when (res.errorType) {
                            BackupErrorType.FILE_TOO_LARGE -> R.string.backup_import_too_large
                            BackupErrorType.UNSUPPORTED_SCHEMA_VERSION -> R.string.backup_import_unsupported_version
                            BackupErrorType.INVALID_JSON,
                            BackupErrorType.VALIDATION_FAILED -> R.string.backup_import_invalid
                            BackupErrorType.PERSISTENCE_ERROR -> R.string.backup_import_restore_failed
                            BackupErrorType.IO_ERROR -> R.string.backup_import_failed
                        }
                    }
                    viewModel.showMessage(getString(msgRes))
                }
            }
        }
    }

    private fun readBoundedUtf8(uri: Uri, maxBytes: Int): String? {
        return runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(8 * 1024)
                val out = ByteArrayOutputStream()
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) return null
                    out.write(buffer, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
        }.getOrNull()
    }

    private fun openNotificationAccessSettings() {
        val opened = NotificationAccessHelper.openNotificationListenerSettings(this)
        if (!opened) {
            viewModel.showMessage(getString(R.string.notification_access_open_failed))
        }
    }

    private fun requestDefaultLauncherRole() {
        runCatching {
            val intent = viewModel.createDefaultLauncherIntent()
            defaultLauncherRoleLauncher.launch(intent)
        }.onFailure {
            viewModel.openHomeSettings(getString(R.string.error_home_settings_failed))
        }
    }

    private fun registerPassiveReceivers() {
        if (receiversRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        val stickyBattery = ContextCompat.registerReceiver(
            this,
            clockAndBatteryReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiversRegistered = true
        stickyBattery?.let { applyBatteryIntent(it) }
    }

    private fun unregisterPassiveReceivers() {
        if (!receiversRegistered) return
        runCatching { unregisterReceiver(clockAndBatteryReceiver) }
        receiversRegistered = false
    }

    private fun readStickyBatteryState() {
        val sticky = ContextCompat.registerReceiver(
            this,
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        sticky?.let { applyBatteryIntent(it) }
    }

    private fun applyBatteryIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percentage = if (level >= 0 && scale > 0) {
            ((level * 100f) / scale).toInt().coerceIn(0, 100)
        } else {
            -1
        }
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING
        val isFull = status == BatteryManager.BATTERY_STATUS_FULL
        viewModel.updateBatteryState(percentage, isCharging, isFull)
    }

    companion object {
        internal const val STATE_PENDING_WIDGET_BIND = "state_pending_widget_bind"

        @VisibleForTesting
        @Volatile
        internal var testWidgetHostBridgeProvider: ((Context) -> WidgetHostBridge)? = null

        @VisibleForTesting
        @Volatile
        internal var testWidgetFlowControllerProvider: ((WidgetHostBridge) -> WidgetFlowController)? = null
    }
}
