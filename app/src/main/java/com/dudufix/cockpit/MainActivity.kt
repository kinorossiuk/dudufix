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
import androidx.lifecycle.lifecycleScope
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.PipLaunchMode
import com.dudufix.cockpit.domain.obd.ObdCoolantManager
import com.dudufix.cockpit.service.AccessibilitySelfHealer
import com.dudufix.cockpit.service.DudufixHudOverlayService
import com.dudufix.cockpit.service.HeadlightNightMonitor
import com.dudufix.cockpit.service.SplitLaunchResult
import com.dudufix.cockpit.service.SplitScreenOrchestrator
import com.dudufix.cockpit.service.VoiceWakeService
import com.dudufix.cockpit.ui.CockpitScreen
import com.dudufix.cockpit.ui.theme.DudufixTheme
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

private val CockpitConfig.needsHudOverlay: Boolean
    get() = hudEnabled || nightDimmerPercent > 0 || pipLaunchMode == PipLaunchMode.FREEFORM_PIP

internal suspend fun installCockpitContentWhenReady(
    sdkInt: Int,
    overlayAllowed: Boolean,
    needsOverlay: Boolean,
    foregroundReady: StateFlow<Boolean>,
    timeoutMillis: Long = 2500L,
    install: () -> Unit
) {
    if (sdkInt == Build.VERSION_CODES.Q && overlayAllowed &&
        needsOverlay && !foregroundReady.value
    ) {
        withTimeoutOrNull(timeoutMillis) { foregroundReady.first { it } }
        // Let the service finish its current main-thread callback before composing.
        yield()
    }
    install()
}

class MainActivity : ComponentActivity() {
    private lateinit var prefs: CockpitPreferences
    private var configState by mutableStateOf(CockpitConfig())
    private var showSettings by mutableStateOf(false)
    private var openTestSettings by mutableStateOf(false)
    private var hasWindowFocus by mutableStateOf(false)
    private var resumeVersion by mutableIntStateOf(0)
    private var pendingAutoLaunchOnOpen = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        resumeVersion++
        DudufixHudOverlayService.setSystemDialogObscureBlocked(false, this)
        ObdCoolantManager.reconnectIfNeeded(this, configState)
        val locationNewlyGranted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (Settings.canDrawOverlays(this) && configState.needsHudOverlay) {
            DudufixHudOverlayService.startOrUpdate(
                this,
                if (locationNewlyGranted) DudufixHudOverlayService.ACTION_REFRESH_WEATHER
                else DudufixHudOverlayService.ACTION_SHOW_HUD
            )
        } else if (locationNewlyGranted) {
            DudufixHudOverlayService.startOrUpdate(this, DudufixHudOverlayService.ACTION_REFRESH_WEATHER)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = CockpitPreferences(this)
        configState = prefs.load()
        if (savedInstanceState == null) {
            applyEntryIntent(intent)
        } else {
            showSettings = savedInstanceState.getBoolean(STATE_SHOW_SETTINGS)
            openTestSettings = savedInstanceState.getBoolean(STATE_OPEN_TEST_SETTINGS)
        }
        ObdCoolantManager.updateConfig(configState)
        SplitScreenOrchestrator.setCockpitInMultiWindow(isInMultiWindowMode)
        ObdCoolantManager.init(this)
        AccessibilitySelfHealer.ensureAccessibilityEnabled(this)
        HeadlightNightMonitor.init(this)

        ObdCoolantManager.reconnectIfNeeded(this, configState)

        lifecycleScope.launch {
            installCockpitContentWhenReady(
                sdkInt = Build.VERSION.SDK_INT,
                overlayAllowed = Build.VERSION.SDK_INT == Build.VERSION_CODES.Q &&
                    configState.needsHudOverlay && Settings.canDrawOverlays(this@MainActivity),
                needsOverlay = configState.needsHudOverlay,
                foregroundReady = DudufixHudOverlayService.foregroundReady,
                install = ::installCockpitContent
            )
        }
        expandSettingsOrPipStatusIfNeeded()
        lifecycleScope.launch {
            var previousResult: SplitLaunchResult = SplitScreenOrchestrator.launchResult.value
            SplitScreenOrchestrator.launchResult.collect { current ->
                if (previousResult is SplitLaunchResult.Launching &&
                    current is SplitLaunchResult.Requested &&
                    !showSettings &&
                    !isInMultiWindowMode
                ) {
                    runCatching { moveTaskToBack(true) }
                }
                previousResult = current
            }
        }
    }

    private fun installCockpitContent() {
        setContent {
            val headlightState by HeadlightNightMonitor.state.collectAsStateWithLifecycle()
            DudufixTheme(darkTheme = headlightState.isNight) {
                CockpitScreen(
                    config = configState,
                    resumeVersion = resumeVersion,
                    showSettings = showSettings,
                    openTestSettings = openTestSettings,
                    hasWindowFocus = hasWindowFocus,
                    onOpenSettings = { testMode ->
                        openTestSettings = testMode
                        showSettings = true
                    },
                    onCloseSettings = { layoutChanged ->
                        if (layoutChanged || prefs.load().autoLaunchOnAppOpen) {
                            launchPip(if (layoutChanged) CockpitPipRequest.EXPLICIT else CockpitPipRequest.SETTINGS_RETURN)
                        } else {
                            finish()
                        }
                    },
                    onLaunchPip = { launchPip() },
                    onConfigChanged = { updated ->
                        configState = updated
                        ObdCoolantManager.updateConfig(updated)
                        HeadlightNightMonitor.refreshFromPrefs(this@MainActivity)
                    },
                    onRequestPermissions = { requestCockpitPermissions() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        configState = prefs.load()
        applyEntryIntent(intent)
        expandSettingsOrPipStatusIfNeeded()
    }

    private fun applyEntryIntent(intent: Intent) {
        val entry = resolveCockpitEntry(
            action = intent.action,
            openedSettingsAlias = intent.component?.className == "$packageName.SettingsActivity",
            autoLaunchPip = configState.autoLaunchOnAppOpen
        )
        pendingAutoLaunchOnOpen = entry == CockpitEntry.PIP
        showSettings = entry == CockpitEntry.SETTINGS
        openTestSettings = false
    }

    private fun expandSettingsOrPipStatusIfNeeded() {
        if (isInMultiWindowMode && !pendingAutoLaunchOnOpen) {
            SplitScreenOrchestrator.exitSplitAndShowCockpit(this, openSettings = showSettings)
        }
    }

    private fun launchPip(request: CockpitPipRequest = CockpitPipRequest.EXPLICIT) {
        showSettings = false
        if (request.preferExistingFreeform &&
            configState.pipLaunchMode == PipLaunchMode.FREEFORM_PIP &&
            !isInMultiWindowMode &&
            SplitScreenOrchestrator.canMoveCockpitForExistingFreeform(this, configState)
        ) {
            if (moveTaskToBack(true)) DudufixHudOverlayService.setCockpitVisible(false)
        }
        SplitScreenOrchestrator.launchDualSplit(
            this,
            forceResize = true,
            preferExistingFreeform = request.preferExistingFreeform
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_SHOW_SETTINGS, showSettings)
        outState.putBoolean(STATE_OPEN_TEST_SETTINGS, openTestSettings)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        DudufixHudOverlayService.setSystemDialogObscureBlocked(false, this)
        DudufixHudOverlayService.setCockpitVisible(true)
        resumeVersion++
        configState = prefs.load()
        ObdCoolantManager.updateConfig(configState)
        ObdCoolantManager.reconnectIfNeeded(this, configState)
        SplitScreenOrchestrator.setCockpitInMultiWindow(isInMultiWindowMode)
        AccessibilitySelfHealer.ensureAccessibilityEnabled(this)
        SplitScreenOrchestrator.clearStatusIfAccessibilityConnected()
        HeadlightNightMonitor.refreshFromPrefs(this)
        VoiceWakeService.startIfEnabled(this)
        if (Settings.canDrawOverlays(this) && configState.needsHudOverlay) {
            DudufixHudOverlayService.startOrUpdate(this)
        } else {
            DudufixHudOverlayService.stopIfIdle()
        }
        if (pendingAutoLaunchOnOpen) {
            pendingAutoLaunchOnOpen = false
            launchPip(CockpitPipRequest.AUTO_ENTRY)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        hasWindowFocus = hasFocus
        if (hasFocus && (showSettings || SplitScreenOrchestrator.launchResult.value !is SplitLaunchResult.Launching)) {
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
        DudufixHudOverlayService.setSystemDialogObscureBlocked(true)
        permissionLauncher.launch(perms.toTypedArray())
    }

    companion object {
        const val ACTION_OPEN_SETTINGS = "com.dudufix.cockpit.OPEN_SETTINGS"
        internal const val ACTION_SHOW_PIP_STATUS = "com.dudufix.cockpit.SHOW_PIP_STATUS"
        private const val STATE_SHOW_SETTINGS = "showSettings"
        private const val STATE_OPEN_TEST_SETTINGS = "openTestSettings"
    }
}

internal enum class CockpitEntry { PIP, SETTINGS, PIP_STATUS }

internal enum class CockpitPipRequest(val preferExistingFreeform: Boolean) {
    AUTO_ENTRY(true), SETTINGS_RETURN(true), EXPLICIT(false)
}

internal fun resolveCockpitEntry(action: String?, openedSettingsAlias: Boolean, autoLaunchPip: Boolean): CockpitEntry =
    when {
        openedSettingsAlias || action == MainActivity.ACTION_OPEN_SETTINGS -> CockpitEntry.SETTINGS
        action == MainActivity.ACTION_SHOW_PIP_STATUS -> CockpitEntry.PIP_STATUS
        autoLaunchPip && (action == null || action == Intent.ACTION_MAIN) -> CockpitEntry.PIP
        else -> CockpitEntry.SETTINGS
    }
