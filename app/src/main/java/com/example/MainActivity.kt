package com.example

import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.BatteryManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.ThemeMode
import com.example.ui.LauncherRoot
import com.example.ui.theme.DotHomeTheme
import com.example.ui.theme.readDynamicColorSignature
import com.example.viewmodel.LauncherViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: LauncherViewModel by viewModels {
        LauncherViewModel.Factory(applicationContext)
    }

    private var receiversRegistered = false
    private val dynamicColorSignature = mutableIntStateOf(0)

    private val defaultLauncherRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshDefaultLauncherStatus()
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
                    onRequestDefaultLauncher = {
                        requestDefaultLauncherRole()
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        registerPassiveReceivers()
        viewModel.onLauncherVisible()
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshClock()
        viewModel.refreshDefaultLauncherStatus()
        readStickyBatteryState()
        val updatedSignature = readDynamicColorSignature(this)
        if (dynamicColorSignature.intValue != updatedSignature) {
            dynamicColorSignature.intValue = updatedSignature
        }
    }

    override fun onStop() {
        unregisterPassiveReceivers()
        viewModel.onLauncherHidden()
        super.onStop()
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
        // Pressing system Home button while already in Dot Launcher returns cleanly to Home
        if (intent.hasCategory(Intent.CATEGORY_HOME) || intent.action == Intent.ACTION_MAIN) {
            viewModel.navigateToHome()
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
}
