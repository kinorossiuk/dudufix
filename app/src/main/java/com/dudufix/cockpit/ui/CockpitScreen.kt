package com.dudufix.cockpit.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.ObdConnectionMode
import com.dudufix.cockpit.data.PipLaunchMode
import com.dudufix.cockpit.data.SplitRatioPreset
import com.dudufix.cockpit.data.ThemeMode
import com.dudufix.cockpit.domain.obd.DiscoveredObdDevice
import com.dudufix.cockpit.domain.obd.ObdConnectionStatus
import com.dudufix.cockpit.domain.obd.ObdCoolantManager
import com.dudufix.cockpit.domain.obd.ObdTelemetryState
import com.dudufix.cockpit.domain.weather.WeatherCodeMapper
import com.dudufix.cockpit.domain.weather.WeatherRepository
import com.dudufix.cockpit.domain.weather.WeatherUiState
import com.dudufix.cockpit.service.AccessibilitySelfHealer
import com.dudufix.cockpit.service.DudufixHudOverlayService
import com.dudufix.cockpit.service.DudufixSplitAccessibilityService
import com.dudufix.cockpit.service.HeadlightNightMonitor
import com.dudufix.cockpit.service.HeadlightState
import com.dudufix.cockpit.service.MediaSessionNotificationService
import com.dudufix.cockpit.service.SplitLaunchResult
import com.dudufix.cockpit.service.SplitScreenOrchestrator
import com.dudufix.cockpit.service.VoiceWakeService
import com.dudufix.cockpit.ui.icons.CockpitVectors
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun CockpitScreen(
    config: CockpitConfig,
    resumeVersion: Int,
    showSettings: Boolean,
    openTestSettings: Boolean,
    hasWindowFocus: Boolean,
    onOpenSettings: (Boolean) -> Unit,
    onCloseSettings: (Boolean) -> Unit,
    onLaunchPip: () -> Unit,
    onConfigChanged: (CockpitConfig) -> Unit,
    onRequestPermissions: () -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current

    val obdState by ObdCoolantManager.telemetry.collectAsStateWithLifecycle()
    val obdScanning by ObdCoolantManager.isScanning.collectAsStateWithLifecycle()
    val discoveredDevices by ObdCoolantManager.discoveredDevices.collectAsStateWithLifecycle()
    val weatherState by DudufixHudOverlayService.sharedWeather.collectAsStateWithLifecycle()
    val splitAccessible by DudufixSplitAccessibilityService.isConnected.collectAsStateWithLifecycle()
    val splitResult by SplitScreenOrchestrator.launchResult.collectAsStateWithLifecycle()
    val mediaListenerEnabled by MediaSessionNotificationService.listenerEnabled.collectAsStateWithLifecycle()
    val headlightState by HeadlightNightMonitor.state.collectAsStateWithLifecycle()

    var showDisconnectDialog by remember { mutableStateOf(false) }

    var nowText by remember { mutableStateOf("") }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(showSettings, config.use24Hour, lifecycleOwner) {
        if (!showSettings) return@LaunchedEffect
        val timePattern = if (config.use24Hour) "HH:mm" else "a h:mm"
        val formatter = DateTimeFormatter.ofPattern(timePattern, Locale.KOREA)
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                nowText = ZonedDateTime.now().format(formatter)
                delay(1000L)
            }
        }
    }

    var adbPermissionTick by remember { mutableStateOf(0) }
    val permissionRefreshKey = resumeVersion + adbPermissionTick
    val overlayGranted = remember(permissionRefreshKey) { Settings.canDrawOverlays(context) }
    val btGranted = remember(permissionRefreshKey) { ObdCoolantManager.hasBluetoothPermissions(context) }
    val locationGranted = remember(permissionRefreshKey) { WeatherRepository.hasLocationPermission(context) }

    Surface(modifier = Modifier.fillMaxSize(), color = tokens.surfacePage) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val telemetryHeight = maxHeight * 0.05f
            val isWide = maxWidth >= 700.dp
            if (showSettings) {
                Column {
                    CockpitTopTelemetryBar(
                        height = telemetryHeight,
                        nowText = nowText,
                        weatherState = weatherState,
                        obdState = obdState,
                        gasoline = config.gasolineEstimate
                    )
                    DiagnosticsAndSettingsPanel(
                        config = config,
                        isWide = isWide,
                        openTestSettings = openTestSettings,
                        splitResult = splitResult,
                        resumeVersion = permissionRefreshKey,
                        obdState = obdState,
                        obdScanning = obdScanning,
                        discoveredDevices = discoveredDevices,
                        weatherState = weatherState,
                        headlightState = headlightState,
                        overlayGranted = overlayGranted,
                        splitAccessible = splitAccessible,
                        mediaListenerEnabled = mediaListenerEnabled,
                        btGranted = btGranted,
                        locationGranted = locationGranted,
                        onClose = onCloseSettings,
                        onLaunchPip = onLaunchPip,
                        onConfigChanged = onConfigChanged,
                        onRequestPermissions = onRequestPermissions,
                        onRequestDisconnectObd = { showDisconnectDialog = true },
                        onAdbPermissionsChanged = {
                            adbPermissionTick++
                            val needsOverlay = config.hudEnabled ||
                                config.nightDimmerPercent > 0 ||
                                config.pipLaunchMode == PipLaunchMode.FREEFORM_PIP
                            if (Settings.canDrawOverlays(context) && needsOverlay) {
                                DudufixHudOverlayService.startOrUpdate(context)
                            }
                        }
                    )
                }
            } else if (splitResult !is SplitLaunchResult.Requested || hasWindowFocus) {
                PipLaunchStatus(
                    result = splitResult,
                    onRetry = onLaunchPip,
                    onOpenSettings = onOpenSettings,
                    onOpenAccessibility = {
                        openSystemActivity(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                )
            }
        }
    }

    if (showDisconnectDialog) {
        AlertDialog(
            onDismissRequest = { showDisconnectDialog = false },
            containerColor = tokens.surfaceCard,
            titleContentColor = tokens.textPrimary,
            textContentColor = tokens.textSecondary,
            title = { Text("DUDU OBD 연결을 해제하시겠습니까?") },
            text = {
                Text("수온과 전압 표시, 연비 측정이 중단됩니다. 트립 기록은 유지됩니다.")
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showDisconnectDialog = false },
                    border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                ) {
                    Text("유지하기", color = tokens.textPrimary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val prefs = CockpitPreferences(context)
                        prefs.setObdDevice("", "")
                        val updated = prefs.load()
                        ObdCoolantManager.updateConfig(updated)
                        ObdCoolantManager.disconnect()
                        onConfigChanged(updated)
                        showDisconnectDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.actionDestructive,
                        contentColor = tokens.textOnAction
                    )
                ) {
                    Text("OBD 연결 해제 확인")
                }
            }
        )
    }
}

@Composable
private fun CockpitTopTelemetryBar(
    height: Dp,
    nowText: String,
    weatherState: WeatherUiState,
    obdState: ObdTelemetryState,
    gasoline: Boolean
) {
    val tokens = LocalDsTokens.current
    val coolantColor = if (obdState.coolantTempC == null) tokens.textSecondary else tokens.textPrimary
    val weather = remember(weatherState) { weatherState.toWeatherHud() }
    val coolant = obdState.coolantDisplayText
    val voltage = obdState.voltageDisplayText

    val minTopBarHeight = if (height > tokens.controlMd) height else tokens.controlMd

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minTopBarHeight)
            .background(tokens.surfaceCard)
            .padding(horizontal = tokens.space4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(tokens.space4, Alignment.End)
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { VoiceHeaderBadge() }
        Text(nowText, style = MaterialTheme.typography.titleSmall, color = tokens.textPrimary)
        Row(
            modifier = Modifier.widthIn(max = 174.dp).clearAndSetSemantics {
                contentDescription = weather.description
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (weather.city.isNotEmpty()) {
                Text(
                    weather.city, modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleSmall, color = tokens.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            weather.icon?.let {
                Icon(painterResource(it), contentDescription = null, modifier = Modifier.size(18.dp), tint = tokens.textPrimary)
            }
            Text(weather.temperature, style = MaterialTheme.typography.titleSmall, color = tokens.textPrimary, maxLines = 1)
        }
        Text(
            coolant,
            modifier = Modifier.semantics {
                contentDescription = "냉각수 온도 $coolant"
            },
            style = MaterialTheme.typography.titleSmall,
            color = coolantColor
        )
        Text(
            voltage,
            modifier = Modifier.semantics { contentDescription = "OBD 입력 전압 $voltage" },
            style = MaterialTheme.typography.titleSmall,
            color = tokens.textSecondary
        )
        FuelTripValue(gasoline)
    }
}

@Composable
private fun VoiceHeaderBadge() {
    val status by VoiceWakeService.status.collectAsStateWithLifecycle()
    val level by VoiceWakeService.level.collectAsStateWithLifecycle()
    val night = LocalDsTokens.current.surfaceCard.luminance() < 0.5f
    AndroidView(factory = { VoiceWakeBadge(it) }) {
        it.bind(status, night)
        it.showLevel(level)
    }
}

@Composable
private fun PipLaunchStatus(
    result: SplitLaunchResult,
    onRetry: () -> Unit,
    onOpenSettings: (Boolean) -> Unit,
    onOpenAccessibility: () -> Unit
) {
    val tokens = LocalDsTokens.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(tokens.space4)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(tokens.space3, Alignment.CenterVertically)
    ) {
        VoiceHeaderBadge()
        if (result is SplitLaunchResult.Launching) {
            CircularProgressIndicator()
            Text("듀얼 PIP 배치 중…", color = tokens.textPrimary)
        } else {
            SplitLaunchFeedbackBanner(result = result, onOpenAccessibility = onOpenAccessibility)
            val failureMessage = when (result) {
                is SplitLaunchResult.Error -> result.message
                is SplitLaunchResult.NeedsAccessibilityPermission -> result.message
                else -> null
            }
            val failed = failureMessage != null
            Row(horizontalArrangement = Arrangement.spacedBy(tokens.space2)) {
                Button(onClick = onRetry) {
                    Text(if (failed) "다시 시도" else "듀얼 PIP 실행")
                }
                OutlinedButton(onClick = { onOpenSettings(failed) }) {
                    Text(if (result is SplitLaunchResult.NeedsAccessibilityPermission) "권한 설정" else if (failed) "배치 설정" else "설정")
                }
            }
            if (failed) {
                PipDiagnosticsExportButton(failureMessage = failureMessage)
            }
        }
    }
}

@Composable
private fun SplitLaunchFeedbackBanner(
    result: SplitLaunchResult,
    onOpenAccessibility: () -> Unit
) {
    val tokens = LocalDsTokens.current
    when (result) {
        is SplitLaunchResult.NeedsAccessibilityPermission -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.warningBg, RoundedCornerShape(tokens.radiusCard))
                    .border(tokens.borderThin, tokens.warningBorder, RoundedCornerShape(tokens.radiusCard))
                    .padding(tokens.space3),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(tokens.space2)
                ) {
                    Icon(
                        imageVector = CockpitVectors.AlertTriangle,
                        contentDescription = null,
                        tint = tokens.warningIcon,
                        modifier = Modifier.size(tokens.iconMd)
                    )
                    Text(
                        text = result.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.warningText
                    )
                }
                Spacer(modifier = Modifier.width(tokens.space2))
                Button(
                    onClick = onOpenAccessibility,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.actionPrimary,
                        contentColor = tokens.textOnAction
                    )
                ) {
                    Text("접근성 열기")
                }
            }
        }
        is SplitLaunchResult.Error -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.errorBg, RoundedCornerShape(tokens.radiusCard))
                    .border(tokens.borderThin, tokens.errorBorder, RoundedCornerShape(tokens.radiusCard))
                    .padding(tokens.space3),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(tokens.space2)
            ) {
                Icon(
                    imageVector = CockpitVectors.AlertTriangle,
                    contentDescription = null,
                    tint = tokens.errorIcon,
                    modifier = Modifier.size(tokens.iconMd)
                )
                Text(
                    text = result.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.errorText
                )
            }
        }
        else -> Unit
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiagnosticsAndSettingsPanel(
    config: CockpitConfig,
    isWide: Boolean,
    openTestSettings: Boolean,
    splitResult: SplitLaunchResult,
    resumeVersion: Int,
    obdState: ObdTelemetryState,
    obdScanning: Boolean,
    discoveredDevices: List<DiscoveredObdDevice>,
    weatherState: WeatherUiState,
    headlightState: HeadlightState,
    overlayGranted: Boolean,
    splitAccessible: Boolean,
    mediaListenerEnabled: Boolean,
    btGranted: Boolean,
    locationGranted: Boolean,
    onClose: (Boolean) -> Unit,
    onLaunchPip: () -> Unit,
    onConfigChanged: (CockpitConfig) -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestDisconnectObd: () -> Unit,
    onAdbPermissionsChanged: () -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current
    val prefs = remember { CockpitPreferences(context) }
    val secureSettingsGranted = remember(resumeVersion) {
        AccessibilitySelfHealer.hasWriteSecureSettings(context)
    }
    val powerManager = context.getSystemService(PowerManager::class.java)
    val batteryIgnored = remember(resumeVersion) {
        powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
    }

    var leftPkgInput by remember(config.leftPackage) { mutableStateOf(config.leftPackage) }
    var rightPkgInput by remember(config.rightPackage) { mutableStateOf(config.rightPackage) }
    var showRatioConfirmDialog by remember { mutableStateOf(false) }
    var layoutChangedInSettings by remember { mutableStateOf(false) }
    var category by rememberSaveable(openTestSettings) {
        mutableStateOf(
            if (openTestSettings && splitResult is SplitLaunchResult.NeedsAccessibilityPermission) SettingsCategory.DEVICE
            else SettingsCategory.PIP
        )
    }
    val nextRatio = if (config.splitRatio == SplitRatioPreset.RATIO_35_65) {
        SplitRatioPreset.RATIO_50_50
    } else {
        SplitRatioPreset.RATIO_35_65
    }
    val packageValidationError = leftPkgInput.isBlank() || rightPkgInput.isBlank() ||
        leftPkgInput.trim() == rightPkgInput.trim()

    val handleCloseSettings = { onClose(layoutChangedInSettings) }
    BackHandler(enabled = true) { handleCloseSettings() }

    if (showRatioConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showRatioConfirmDialog = false },
            containerColor = tokens.surfaceCard,
            titleContentColor = tokens.textPrimary,
            textContentColor = tokens.textSecondary,
            title = { Text("PIP 화면 비율 변경") },
            text = {
                Text("화면 비율을 ${config.splitRatio.label}에서 ${nextRatio.label}로 변경할까요? 실수 방지를 위해 확인 후 적용됩니다.")
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showRatioConfirmDialog = false },
                    border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                ) {
                    Text("취소", color = tokens.textPrimary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        prefs.setSplitRatio(nextRatio)
                        onConfigChanged(prefs.load())
                        if (overlayGranted) DudufixHudOverlayService.startOrUpdate(context)
                        layoutChangedInSettings = true
                        showRatioConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.actionPrimary,
                        contentColor = tokens.textOnAction
                    )
                ) {
                    Text("${nextRatio.label}로 변경")
                }
            }
        )
    }

    val pipSettings: @Composable (Modifier) -> Unit = { modifier ->
        SettingsCard(
            title = "PIP 배치",
            subtitle = if (config.pipLaunchMode == PipLaunchMode.FREEFORM_PIP) {
                "자유창 PIP"
            } else {
                "Android 시스템 분할 · 분할선에서 비율 조절"
            },
            modifier = modifier
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                verticalArrangement = Arrangement.spacedBy(tokens.space2)
            ) {
                OutlinedButton(
                    onClick = {
                        if (overlayGranted) {
                            val enabled = !config.hudEnabled
                            prefs.setHudEnabled(enabled)
                            onConfigChanged(prefs.load())
                            DudufixHudOverlayService.startOrUpdate(
                                context,
                                if (enabled) DudufixHudOverlayService.ACTION_SHOW_HUD
                                else DudufixHudOverlayService.ACTION_HIDE_HUD
                            )
                        } else {
                            openSystemActivity(
                                context,
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                            )
                        }
                    },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                ) {
                    Text(
                        if (!overlayGranted) "HUD 권한 허용" else if (config.hudEnabled) "주행 HUD 켜짐" else "주행 HUD 꺼짐",
                        color = tokens.textPrimary
                    )
                }
                if (config.pipLaunchMode == PipLaunchMode.FREEFORM_PIP) {
                    OutlinedButton(
                        onClick = { showRatioConfirmDialog = true },
                        modifier = Modifier.heightIn(min = tokens.controlMd),
                        border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                    ) {
                        Text("비율 ${config.splitRatio.label}", color = tokens.textPrimary)
                    }
                }
                OutlinedButton(
                    onClick = {
                        prefs.swapPackages()
                        SplitScreenOrchestrator.clearStatus(prefs)
                        layoutChangedInSettings = true
                        onConfigChanged(prefs.load())
                        if (overlayGranted) DudufixHudOverlayService.startOrUpdate(context)
                    },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                ) {
                    Text("좌우 전환", color = tokens.textPrimary)
                }
            }
        }
    }
    val obdSettings: @Composable (Modifier) -> Unit = { modifier ->
        val scanning = obdScanning || obdState.status == ObdConnectionStatus.SCANNING
        val connectionStatus = if (obdState.status == ObdConnectionStatus.IDLE) "미연결" else obdState.status.labelKo
        val deviceStatus = listOf(connectionStatus, obdState.deviceName, obdState.transportLabel)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        SettingsCard(title = "OBD 연결", subtitle = deviceStatus, modifier = modifier) {
            if (!obdState.errorMessage.isNullOrBlank()) {
                Text(
                    text = obdState.errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.errorText
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                verticalArrangement = Arrangement.spacedBy(tokens.space2)
            ) {
                Button(
                    onClick = { ObdCoolantManager.startScan(context) },
                    enabled = !scanning,
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.actionPrimary,
                        contentColor = tokens.textOnAction,
                        disabledContainerColor = tokens.surfaceDisabled,
                        disabledContentColor = tokens.textDisabled
                    )
                ) {
                    SettingsActionIcon(CockpitVectors.Bluetooth)
                    Text(if (scanning) "스캔 중..." else "DUDU OBD 검색")
                }

                if (!btGranted) {
                    OutlinedButton(onClick = onRequestPermissions) {
                        Text("BT/위치 권한 요청")
                    }
                }
                if (obdState.deviceAddress.isNotBlank() || config.obdAddress.isNotBlank()) {
                    Button(
                        onClick = onRequestDisconnectObd,
                        modifier = Modifier.heightIn(min = tokens.controlMd),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tokens.actionDestructive,
                            contentColor = tokens.textOnAction
                        )
                    ) {
                        Text("OBD 연결 해제")
                    }
                }
            }
            discoveredDevices.forEach { dev ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(tokens.surfaceRaised, RoundedCornerShape(tokens.radiusCard))
                        .border(tokens.borderThin, tokens.borderDefault, RoundedCornerShape(tokens.radiusCard))
                        .padding(tokens.space3),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(dev.name, style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
                        Text(
                            "${dev.address} · ${if (dev.isBleLikely) "BLE GATT" else "Classic SPP"} · RSSI ${dev.rssi}",
                            style = MaterialTheme.typography.labelSmall,
                            color = tokens.textSecondary
                        )
                    }
                    Button(
                        onClick = {
                            if (config.obdMode == ObdConnectionMode.SIMULATION) {
                                prefs.setObdMode(ObdConnectionMode.AUTO_BLE_THEN_SPP)
                            }
                            prefs.setObdDevice(dev.address, dev.name)
                            val updated = prefs.load()
                            ObdCoolantManager.updateConfig(updated)
                            onConfigChanged(updated)
                            ObdCoolantManager.connect(context, dev.address, dev.name, updated.obdMode)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tokens.actionPrimary,
                            contentColor = tokens.textOnAction
                        )
                    ) {
                        Text("연결")
                    }
                }
            }
        }
    }

    SettingsNavigation(category, isWide, onCategoryChanged = { category = it }, onClose = handleCloseSettings) {
        when (category) {
            SettingsCategory.PIP -> {
                SplitLaunchFeedbackBanner(
                    result = splitResult,
                    onOpenAccessibility = {
                        openSystemActivity(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                )
                SettingsCard(
                    title = "PIP 실행 방식",
                    modifier = Modifier.fillMaxWidth()
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        PipLaunchMode.entries.forEach { mode ->
                            val selected = config.pipLaunchMode == mode
                            OutlinedButton(
                                onClick = {
                                    prefs.setPipLaunchMode(mode)
                                    SplitScreenOrchestrator.clearStatus(prefs)
                                    layoutChangedInSettings = true
                                    onConfigChanged(prefs.load())
                                    if (overlayGranted) {
                                        DudufixHudOverlayService.startOrUpdate(context)
                                    }
                                },
                                modifier = Modifier
                                    .heightIn(min = tokens.controlMd)
                                    .semantics { this.selected = selected },
                                border = BorderStroke(
                                    tokens.borderThin,
                                    if (selected) tokens.selectedBorder else tokens.borderStrong
                                ),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) tokens.selectedBg else Color.Transparent
                                )
                            ) {
                                Text(mode.labelKo, style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        Button(onClick = onLaunchPip, modifier = Modifier.heightIn(min = tokens.controlLg)) {
                        SettingsActionIcon(CockpitVectors.SplitPane)
                            Text("듀얼 PIP 실행")
                        }
                        if (!splitAccessible || !overlayGranted || !secureSettingsGranted) {
                            OutlinedButton(onClick = { category = SettingsCategory.DEVICE }, modifier = Modifier.heightIn(min = tokens.controlLg)) {
                            SettingsActionIcon(CockpitVectors.Shield)
                                Text("권한 설정")
                            }
                        }
                        PipDiagnosticsExportButton()
                    }
                }
                pipSettings(Modifier.fillMaxWidth())
                SettingsCard(title = "자동 실행", modifier = Modifier.fillMaxWidth()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space4),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        LabeledSwitchRow(
                            label = "앱을 열 때",
                            checked = config.autoLaunchOnAppOpen,
                            onCheckedChange = { enabled ->
                                prefs.setAutoLaunchOnAppOpen(enabled)
                                onConfigChanged(prefs.load())
                            }
                        )
                        LabeledSwitchRow(
                            label = "기기 부팅 후",
                            checked = config.autoLaunchOnBoot,
                            onCheckedChange = { boot ->
                                prefs.setAutoLaunch(boot, config.autoLaunchOnWake)
                                onConfigChanged(prefs.load())
                            }
                        )
                        LabeledSwitchRow(
                            label = "절전 복귀 후",
                            checked = config.autoLaunchOnWake,
                            onCheckedChange = { wake ->
                                prefs.setAutoLaunch(config.autoLaunchOnBoot, wake)
                                onConfigChanged(prefs.load())
                            }
                        )
                    }

                }
                SettingsDisclosure("좌우 앱 패키지") {
                    val savePackages = {
                        if (!packageValidationError) {
                            prefs.updatePackages(leftPkgInput, rightPkgInput)
                            SplitScreenOrchestrator.clearStatus(prefs)
                            layoutChangedInSettings = true
                            onConfigChanged(prefs.load())
                            if (overlayGranted) DudufixHudOverlayService.startOrUpdate(context)
                        }
                    }
                    val saveBtnColors = ButtonDefaults.buttonColors(
                        containerColor = tokens.actionPrimary,
                        contentColor = tokens.textOnAction,
                        disabledContainerColor = tokens.surfaceDisabled,
                        disabledContentColor = tokens.textDisabled
                    )
                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(tokens.space3)
                        ) {
                            OutlinedTextField(
                                value = leftPkgInput,
                                onValueChange = { leftPkgInput = it },
                                label = { Text("좌측 앱 패키지 (유튜브 뮤직)") },
                                isError = leftPkgInput.isBlank(),
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = rightPkgInput,
                                onValueChange = { rightPkgInput = it },
                                label = { Text("우측 앱 패키지 (네이버지도)") },
                                isError = rightPkgInput.isBlank(),
                                modifier = Modifier.weight(1f),
                                singleLine = true
                            )
                            Button(
                                onClick = savePackages,
                                enabled = !packageValidationError,
                                modifier = Modifier
                                    .align(Alignment.CenterVertically)
                                    .heightIn(min = tokens.controlMd),
                                colors = saveBtnColors
                            ) {
                                Text("저장")
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(tokens.space2)
                        ) {
                            OutlinedTextField(
                                value = leftPkgInput,
                                onValueChange = { leftPkgInput = it },
                                label = { Text("좌측 앱 패키지 (유튜브 뮤직)") },
                                isError = leftPkgInput.isBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = rightPkgInput,
                                onValueChange = { rightPkgInput = it },
                                label = { Text("우측 앱 패키지 (네이버지도)") },
                                isError = rightPkgInput.isBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            Button(
                                onClick = savePackages,
                                enabled = !packageValidationError,
                                modifier = Modifier.heightIn(min = tokens.controlMd),
                                colors = saveBtnColors
                            ) {
                                Text("저장")
                            }
                        }
                    }
                }
            }
            SettingsCategory.OBD -> {
                obdSettings(Modifier.fillMaxWidth())
                fun reloadTripSettings() {
                    val updated = prefs.load()
                    ObdCoolantManager.updateConfig(updated)
                    onConfigChanged(updated)
                }
                FuelTripPanel(config, saveEco = { enabled, target ->
                    prefs.setEcoDisplay(enabled, target)
                    reloadTripSettings()
                }, saveGps = { enabled ->
                    prefs.setGpsDistanceAssist(enabled)
                    reloadTripSettings()
                }) { gasoline, cc ->
                    prefs.setTripCalculation(gasoline, cc)
                    reloadTripSettings()
                }
                SettingsDisclosure("OBD 연결·수온 테스트") {
                    Text("OBD 연결 모드", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        ObdConnectionMode.entries.forEach { mode ->
                            val selected = config.obdMode == mode
                            OutlinedButton(
                                onClick = {
                                    prefs.setObdMode(mode)
                                    val updated = prefs.load()
                                    ObdCoolantManager.updateConfig(updated)
                                    onConfigChanged(updated)
                                    if (mode != ObdConnectionMode.SIMULATION && updated.obdAddress.isNotBlank()) {
                                        ObdCoolantManager.connect(context, updated.obdAddress, updated.obdName, mode)
                                    }
                                },
                                modifier = Modifier
                                    .heightIn(min = tokens.controlMd)
                                    .semantics { this.selected = selected },
                                border = BorderStroke(
                                    tokens.borderThin,
                                    if (selected) tokens.selectedBorder else tokens.borderStrong
                                ),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) tokens.selectedBg else Color.Transparent
                                )
                            ) {
                                Text(mode.labelKo, style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(tokens.infoBg, RoundedCornerShape(tokens.radiusCard))
                            .border(tokens.borderThin, tokens.infoBorder, RoundedCornerShape(tokens.radiusCard))
                            .padding(tokens.space3),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = CockpitVectors.Bluetooth,
                            contentDescription = null,
                            tint = tokens.infoIcon,
                            modifier = Modifier.size(tokens.iconMd)
                        )
                        Text(
                            text = "DUDU 기본 OBD에 연결되어 있다면 DUDU OS의 기기 연결 설정에서 먼저 연결을 해제하세요.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.infoText
                        )
                    }
                    Text("OBD 수온 테스트", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        OutlinedButton(
                            onClick = { ObdCoolantManager.simulateCoolant(48) },
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text("48°C 테스트", color = tokens.textPrimary)
                        }
                        OutlinedButton(
                            onClick = { ObdCoolantManager.simulateCoolant(88) },
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text("88°C 테스트", color = tokens.textPrimary)
                        }
                        OutlinedButton(
                            onClick = { ObdCoolantManager.simulateCoolant(108) },
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text("108°C 테스트", color = tokens.textPrimary)
                        }

                    }
                    if (obdState.isSimulated) {
                        TextButton(onClick = { ObdCoolantManager.simulateCoolant(null) }) {
                            Text("수온 테스트 종료")
                        }
                    }
                }
                SettingsDisclosure("OBD 고장코드 진단") {
                    ObdDiagnosticsPanel(
                        canDiagnose = obdState.supportsDiagnosis && config.obdMode != ObdConnectionMode.SIMULATION
                    )
                }
            }
            SettingsCategory.DISPLAY -> {
                SettingsCard(title = "날씨·야간 모드", modifier = Modifier.fillMaxWidth()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space3),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        Text(
                            when {
                                weatherState.tempC == null -> "날씨 미수신"
                                weatherState.isCached -> "마지막 수신 · ${weatherState.cityLabel}*"
                                else -> "날씨 지역 · ${weatherState.cityLabel}"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = tokens.textPrimary
                        )
                        OutlinedButton(
                            onClick = {
                                DudufixHudOverlayService.startOrUpdate(
                                    context,
                                    DudufixHudOverlayService.ACTION_REFRESH_WEATHER
                                )
                            },
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text("날씨 새로고침", color = tokens.textPrimary)
                        }
                    }
                    Text(
                        "위치를 확인할 수 없을 때 사용할 도시",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        WeatherCodeMapper.KOREAN_CITIES.forEach { city ->
                            val selected = config.fallbackCityKey == city.key
                            OutlinedButton(
                                onClick = {
                                    prefs.setFallbackCityKey(city.key)
                                    onConfigChanged(prefs.load())
                                    DudufixHudOverlayService.startOrUpdate(
                                        context,
                                        DudufixHudOverlayService.ACTION_REFRESH_WEATHER
                                    )
                                },
                                modifier = Modifier
                                    .heightIn(min = tokens.controlMd)
                                    .semantics { this.selected = selected },
                                border = BorderStroke(
                                    tokens.borderThin,
                                    if (selected) tokens.selectedBorder else tokens.borderStrong
                                ),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) tokens.selectedBg else Color.Transparent
                                )
                            ) {
                                Text(city.nameKo, style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
                            }
                        }
                    }
                    Text(
                        "화면 테마",
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.textPrimary
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        ThemeMode.entries.forEach { mode ->
                            val selected = config.themeMode == mode
                            OutlinedButton(
                                onClick = {
                                    prefs.setThemeMode(mode)
                                    val updated = prefs.load()
                                    onConfigChanged(updated)
                                    HeadlightNightMonitor.refreshFromPrefs(context)
                                    if (overlayGranted && (updated.hudEnabled || updated.nightDimmerPercent > 0 || updated.pipLaunchMode == PipLaunchMode.FREEFORM_PIP)) {
                                        DudufixHudOverlayService.startOrUpdate(context)
                                    }
                                },
                                modifier = Modifier
                                    .heightIn(min = tokens.controlMd)
                                    .semantics { this.selected = selected },
                                border = BorderStroke(
                                    tokens.borderThin,
                                    if (selected) tokens.selectedBorder else tokens.borderStrong
                                ),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) tokens.selectedBg else Color.Transparent
                                )
                            ) {
                                Text(mode.labelKo, style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
                            }
                        }
                    }
                    LabeledSwitchRow(
                        label = "네이버지도 야간모드 연동",
                        checked = config.syncSystemNightOnBrightness,
                        onCheckedChange = { syncSys ->
                            prefs.setHeadlightOptions(
                                config.fytBrightnessDetect,
                                config.illBrightnessThreshold,
                                syncSys,
                                config.nightDimmerPercent
                            )
                            onConfigChanged(prefs.load())
                            HeadlightNightMonitor.refreshFromPrefs(context)
                        }
                    )
                    Text(
                        "미등에 맞춰 Android 테마를 바꿉니다. 네이버지도 화면 테마는 기기 설정을 따르도록 선택하세요.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary
                    )
                }
                SettingsDisclosure("미등·야간 테스트") {
                    Text(
                        "현재 감지: ${headlightState.source.labelKo} · 화면 밝기 ${headlightState.currentBrightness}/255 (미등 기준 <= ${config.illBrightnessThreshold})",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary
                    )
                    Text(
                        "Android 테마: ${if (headlightState.isSystemNight) "야간" else "주간"} · ${headlightState.systemNightSyncStatus.labelKo}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        OutlinedButton(
                            onClick = { HeadlightNightMonitor.setSimulatedHeadlights(context, true) },
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text("미등 켜짐 테스트", style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
                        }
                        OutlinedButton(
                            onClick = { HeadlightNightMonitor.setSimulatedHeadlights(context, false) },
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text("미등 꺼짐 테스트", style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
                        }
                        OutlinedButton(
                            onClick = { HeadlightNightMonitor.setSimulatedHeadlights(context, null) },
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text("실차 센서 복귀", style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        listOf(90, 115, 140).forEach { threshold ->
                            val selected = config.illBrightnessThreshold == threshold
                            OutlinedButton(
                                onClick = {
                                    prefs.setHeadlightOptions(
                                        config.fytBrightnessDetect,
                                        threshold,
                                        config.syncSystemNightOnBrightness,
                                        config.nightDimmerPercent
                                    )
                                    onConfigChanged(prefs.load())
                                    HeadlightNightMonitor.refreshFromPrefs(context)
                                },
                                modifier = Modifier
                                    .heightIn(min = tokens.controlMd)
                                    .semantics { this.selected = selected },
                                border = BorderStroke(
                                    tokens.borderThin,
                                    if (selected) tokens.selectedBorder else tokens.borderStrong
                                ),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) tokens.selectedBg else Color.Transparent
                                )
                            ) {
                                Text("밝기 기준 <= $threshold", style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
                            }
                        }
                        listOf(0, 15, 30).forEach { dimmer ->
                            val selected = config.nightDimmerPercent == dimmer
                            OutlinedButton(
                                onClick = {
                                    val hadDimmer = config.nightDimmerPercent > 0
                                    prefs.setHeadlightOptions(
                                        config.fytBrightnessDetect,
                                        config.illBrightnessThreshold,
                                        config.syncSystemNightOnBrightness,
                                        dimmer
                                    )
                                    val updated = prefs.load()
                                    onConfigChanged(updated)
                                    if (overlayGranted && (hadDimmer || updated.hudEnabled || updated.nightDimmerPercent > 0 || updated.pipLaunchMode == PipLaunchMode.FREEFORM_PIP)) {
                                        DudufixHudOverlayService.startOrUpdate(context)
                                    }
                                },
                                modifier = Modifier
                                    .heightIn(min = tokens.controlMd)
                                    .semantics { this.selected = selected },
                                border = BorderStroke(
                                    tokens.borderThin,
                                    if (selected) tokens.selectedBorder else tokens.borderStrong
                                ),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) tokens.selectedBg else Color.Transparent
                                )
                            ) {
                                Text(
                                    if (dimmer == 0) "야간 디머 꺼짐" else "야간 디머 $dimmer%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tokens.textPrimary
                                )
                            }
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space4),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        LabeledSwitchRow(
                            label = "FYT 밝기 감쇠로 미등 감지",
                            checked = config.fytBrightnessDetect,
                            onCheckedChange = { detect ->
                                prefs.setHeadlightOptions(
                                    detect,
                                    config.illBrightnessThreshold,
                                    config.syncSystemNightOnBrightness,
                                    config.nightDimmerPercent
                                )
                                onConfigChanged(prefs.load())
                                HeadlightNightMonitor.refreshFromPrefs(context)
                            }
                        )
                        LabeledSwitchRow(
                            label = "24시간 시계",
                            checked = config.use24Hour,
                            onCheckedChange = { use24 ->
                                prefs.setUse24Hour(use24)
                                val updated = prefs.load()
                                onConfigChanged(updated)
                                if (overlayGranted && (updated.hudEnabled || updated.nightDimmerPercent > 0 || updated.pipLaunchMode == PipLaunchMode.FREEFORM_PIP)) {
                                    DudufixHudOverlayService.startOrUpdate(context)
                                }
                            }
                        )
                    }
                }
            }
            SettingsCategory.VOICE -> {
                SettingsCard(title = "음성 제어", modifier = Modifier.fillMaxWidth()) {
                    VoiceSettingsPanel(prefs)
                }
            }
            SettingsCategory.DEVICE -> {
                SettingsCard(title = "기기 권한·복구", modifier = Modifier.fillMaxWidth()) {
                    val adbCommand = "adb shell pm grant ${context.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}"
                    val shareScope = rememberCoroutineScope()
                    var adbShareStatus by remember { mutableStateOf<String?>(null) }
                    var showAdbQrDialog by rememberSaveable { mutableStateOf(false) }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        OutlinedButton(
                            onClick = onRequestPermissions,
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text(
                                if (btGranted && locationGranted) "BT/위치 권한 확인됨" else "BT/위치 권한 요청",
                                color = tokens.textPrimary
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                openSystemActivity(
                                    context,
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            },
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text(
                                if (splitAccessible) "접근성 분할 서비스 활성" else "접근성 분할 서비스 켜기",
                                color = tokens.textPrimary
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                openSystemActivity(
                                    context,
                                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            },
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text(
                                if (mediaListenerEnabled) "미디어 알림 권한 활성" else "유튜브 뮤직 제어 권한",
                                color = tokens.textPrimary
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                if (!batteryIgnored) {
                                    openSystemActivity(
                                        context,
                                        Intent(
                                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                            Uri.parse("package:${context.packageName}")
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            },
                            modifier = Modifier.heightIn(min = tokens.controlMd),
                            border = BorderStroke(
                                tokens.borderThin,
                                if (batteryIgnored) tokens.successBorder else tokens.borderStrong
                            )
                        ) {
                            Text(
                                if (batteryIgnored) "배터리 최적화 제외됨" else "배터리 최적화 제외",
                                color = tokens.textPrimary
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (secureSettingsGranted) tokens.successBg else tokens.warningBg,
                                RoundedCornerShape(tokens.radiusCard)
                            )
                            .border(
                                tokens.borderThin,
                                if (secureSettingsGranted) tokens.successBorder else tokens.warningBorder,
                                RoundedCornerShape(tokens.radiusCard)
                            )
                            .padding(tokens.space3),
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = CockpitVectors.SplitPane,
                            contentDescription = null,
                            tint = if (secureSettingsGranted) tokens.successIcon else tokens.warningIcon,
                            modifier = Modifier.size(tokens.iconMd)
                        )
                        Text(
                            text = if (secureSettingsGranted) {
                                "접근성 자동복구 권한이 등록되어 있습니다."
                            } else {
                                "접근성 자동복구 권한을 등록하려면 QR 코드를 스캔하거나 명령을 복사해 무선 ADB·PC 터미널에서 실행하세요."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (secureSettingsGranted) tokens.successText else tokens.warningText
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalArrangement = Arrangement.spacedBy(tokens.space2)
                    ) {
                        OutlinedButton(
                            onClick = { showAdbQrDialog = true },
                            modifier = Modifier.heightIn(min = tokens.controlLg),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            SettingsActionIcon(CockpitVectors.QrCode)
                            Text("ADB 명령 QR 보기", color = tokens.textPrimary)
                        }
                        OutlinedButton(
                            onClick = {
                                val copied = runCatching {
                                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                                        ?: return@runCatching false
                                    clipboard.setPrimaryClip(ClipData.newPlainText("ADB 등록 명령", adbCommand))
                                    true
                                }.getOrDefault(false)
                                adbShareStatus = if (copied) "ADB 명령을 복사했습니다." else "ADB 명령을 복사하지 못했습니다."
                            },
                            modifier = Modifier.heightIn(min = tokens.controlLg),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            Text("ADB 명령 복사", color = tokens.textPrimary)
                        }
                        OutlinedButton(
                            onClick = {
                                shareScope.launch {
                                    adbShareStatus = shareTextFileOverBluetooth(
                                        context, "dudufix-adb-accessibility.txt", "$adbCommand\n"
                                    )
                                }
                            },
                            modifier = Modifier.heightIn(min = tokens.controlLg),
                            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                        ) {
                            SettingsActionIcon(CockpitVectors.Bluetooth)
                            Text("ADB 명령 보내기", color = tokens.textPrimary)
                        }
                    }
                    if (showAdbQrDialog) {
                        AdbCommandQrDialog(
                            initialPreset = AdbQrPreset.ACCESSIBILITY_SELF_HEAL,
                            onDismiss = { showAdbQrDialog = false },
                            onCommandCopied = { adbShareStatus = it },
                            onPermissionsChanged = onAdbPermissionsChanged
                        )
                    }
                    adbShareStatus?.let { Text(it, color = tokens.textSecondary) }
                    Text(
                        text = "${config.pipLaunchMode.labelKo} · 오버레이 권한 ${if (overlayGranted) "허용됨" else "미허용"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary
                    )
                }
                SettingsCard(title = "로그 바로 전송 (GitHub)", modifier = Modifier.fillMaxWidth()) {
                    GitHubReportTokenPanel(prefs)
                }
                SettingsDisclosure("고급 설정 · 진단 TC") {
                    Text("실제 음악 재생과 길안내가 실행될 수 있습니다. 정차 중에만 사용하세요.", color = tokens.textSecondary)
                    DiagnosticTestPanel(prefs)
                }
                OtaSettingsPanel(prefs)
            }
        }
    }
}

@Composable
internal fun SettingsCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier,
    content: @Composable () -> Unit
) {
    val tokens = LocalDsTokens.current
    Column(
        modifier = modifier
            .background(tokens.surfaceRaised, RoundedCornerShape(tokens.radiusCard))
            .border(tokens.borderThin, tokens.borderDefault, RoundedCornerShape(tokens.radiusCard))
            .padding(tokens.space4),
        verticalArrangement = Arrangement.spacedBy(tokens.space2)
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = tokens.textPrimary)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary) }
        content()
    }
}

@Composable
internal fun SettingsDisclosure(title: String, content: @Composable () -> Unit) {
    val tokens = LocalDsTokens.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(tokens.borderThin, tokens.borderDefault, RoundedCornerShape(tokens.radiusCard)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = tokens.controlLg)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = if (expanded) "펼쳐짐" else "접힘" }
                .padding(horizontal = tokens.space4),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
            Text(
                if (expanded) "접기" else "펼치기",
                style = MaterialTheme.typography.labelMedium,
                color = tokens.textSecondary
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(tokens.space4),
                verticalArrangement = Arrangement.spacedBy(tokens.space3)
            ) {
                content()
            }
        }
    }
}

/**
 * A switch row that exposes one toggle target to TalkBack: the whole row is the
 * clickable target with the Switch role, and the inner Switch is decorative so
 * the screen reader does not announce two separate controls.
 */
@Composable
internal fun LabeledSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val tokens = LocalDsTokens.current
    Row(
        modifier = Modifier
            .heightIn(min = tokens.controlMd)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Switch(checked = checked, onCheckedChange = null)
        Spacer(modifier = Modifier.width(tokens.space2))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
    }
}

private fun openSystemActivity(context: Context, intent: Intent, fallback: Intent? = null): Boolean {
    if (runCatching { context.startActivity(intent) }.isSuccess) return true
    if (fallback != null && runCatching { context.startActivity(fallback) }.isSuccess) return true
    return runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.isSuccess
}
