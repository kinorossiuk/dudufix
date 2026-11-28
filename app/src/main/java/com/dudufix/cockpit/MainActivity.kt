package com.dudufix.cockpit

import android.Manifest
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.PipLaunchMode
import com.dudufix.cockpit.domain.obd.ObdCoolantManager
import com.dudufix.cockpit.service.AccessibilitySelfHealer
import com.dudufix.cockpit.service.DudufixHudOverlayService
import com.dudufix.cockpit.service.HeadlightNightMonitor
import com.dudufix.cockpit.service.SplitScreenOrchestrator
import com.dudufix.cockpit.service.VoiceWakeService
import com.dudufix.cockpit.service.shouldTriggerAutoLaunchOnOpen
import com.dudufix.cockpit.ui.CockpitScreen
import com.dudufix.cockpit.ui.theme.DudufixTheme

class MainActivity : ComponentActivity() {
    private lateinit var prefs: CockpitPreferences
    private var configState by mutableStateOf(CockpitConfig())
    private var showSettings by mutableStateOf(false)
    private var resumeVersion by mutableIntStateOf(0)
    private var pendingAutoLaunchOnOpen = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        resumeVersion++
        if (Settings.canDrawOverlays(this) &&
            (configState.hudEnabled || configState.nightDimmerPercent > 0 || configState.pipLaunchMode == PipLaunchMode.FREEFORM_PIP)
        ) {
            DudufixHudOverlayService.startOrUpdate(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showSettings = savedInstanceState?.getBoolean(STATE_SHOW_SETTINGS)
            ?: (intent.action == ACTION_OPEN_SETTINGS)
        pendingAutoLaunchOnOpen = shouldTriggerAutoLaunchOnOpen(intent.action, savedInstanceState != null)
        prefs = CockpitPreferences(this)
        configState = prefs.load()
        ObdCoolantManager.updateConfig(configState)
        SplitScreenOrchestrator.setCockpitInMultiWindow(isInMultiWindowMode)
        ObdCoolantManager.init(this)
        AccessibilitySelfHealer.ensureAccessibilityEnabled(this)
        HeadlightNightMonitor.init(this)

        ObdCoolantManager.reconnectIfNeeded(this, configState)

        setContent {
            val headlightState by HeadlightNightMonitor.state.collectAsStateWithLifecycle()
            DudufixTheme(darkTheme = headlightState.isNight) {
                CockpitScreen(
                    config = configState,
                    resumeVersion = resumeVersion,
                    showSettings = showSettings,
                    onSettingsChanged = { showSettings = it },
                    onConfigChanged = { updated ->
                        configState = updated
                        ObdCoolantManager.updateConfig(updated)
                        HeadlightNightMonitor.refreshFromPrefs(this@MainActivity)
                    },
                    onRequestPermissions = { requestCockpitPermissions() }
                )
            }
        }
        if (intent.action == ACTION_OPEN_SETTINGS && isInMultiWindowMode) {
            SplitScreenOrchestrator.exitSplitAndShowCockpit(this, openSettings = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_OPEN_SETTINGS) {
            DudufixHudOverlayService.setCockpitVisible(true)
            pendingAutoLaunchOnOpen = false
            showSettings = true
            if (isInMultiWindowMode) {
                SplitScreenOrchestrator.exitSplitAndShowCockpit(this, openSettings = true)
            }
        } else if (shouldTriggerAutoLaunchOnOpen(intent.action, hasSavedInstanceState = false)) {
            showSettings = false
            pendingAutoLaunchOnOpen = true
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_SHOW_SETTINGS, showSettings)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        DudufixHudOverlayService.setCockpitVisible(true)
        resumeVersion++
        configState = prefs.load()
        ObdCoolantManager.updateConfig(configState)
        ObdCoolantManager.reconnectIfNeeded(this, configState)
        SplitScreenOrchestrator.setCockpitInMultiWindow(isInMultiWindowMode)
        AccessibilitySelfHealer.ensureAccessibilityEnabled(this)
        SplitScreenOrchestrator.clearStatusIfResolved(this)
        HeadlightNightMonitor.refreshFromPrefs(this)
        VoiceWakeService.startIfEnabled(this)
        if (Settings.canDrawOverlays(this) &&
            (configState.hudEnabled || configState.nightDimmerPercent > 0 || configState.pipLaunchMode == PipLaunchMode.FREEFORM_PIP)
        ) {
            DudufixHudOverlayService.startOrUpdate(this)
        }
        val shouldAutoLaunch = pendingAutoLaunchOnOpen
        pendingAutoLaunchOnOpen = false
        if (shouldAutoLaunch && !showSettings && configState.autoLaunchOnAppOpen &&
            SplitScreenOrchestrator.canAutoLaunchOnAppOpen(this, configState)
        ) {
            SplitScreenOrchestrator.launchDualSplit(this, waitForBootBinding = false, automatic = true)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            DudufixHudOverlayService.setCockpitVisible(true)
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        SplitScreenOrchestrator.setCockpitInMultiWindow(isInMultiWindowMode)
    }

    override fun onStop() {
        DudufixHudOverlayService.setCockpitVisible(false)
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        HeadlightNightMonitor.onConfigurationChanged(this, newConfig)
    }

    private fun requestCockpitPermissions() {
        val perms = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    companion object {
        const val ACTION_OPEN_SETTINGS = "com.dudufix.cockpit.OPEN_SETTINGS"
        private const val STATE_SHOW_SETTINGS = "showSettings"
    }
}
