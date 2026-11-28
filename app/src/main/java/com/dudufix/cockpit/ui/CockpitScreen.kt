package com.dudufix.cockpit.ui

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import com.dudufix.cockpit.domain.obd.ThermalState
import com.dudufix.cockpit.domain.weather.WeatherCodeMapper
import com.dudufix.cockpit.domain.weather.WeatherUiState
import com.dudufix.cockpit.service.AccessibilitySelfHealer
import com.dudufix.cockpit.service.ActiveMediaInfo
import com.dudufix.cockpit.service.DudufixHudOverlayService
import com.dudufix.cockpit.service.DudufixSplitAccessibilityService
import com.dudufix.cockpit.service.HeadlightNightMonitor
import com.dudufix.cockpit.service.HeadlightState
import com.dudufix.cockpit.service.MediaSessionNotificationService
import com.dudufix.cockpit.service.SplitLaunchResult
import com.dudufix.cockpit.service.SplitScreenOrchestrator
import com.dudufix.cockpit.ui.icons.CockpitVectors
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun CockpitScreen(
    config: CockpitConfig,
    resumeVersion: Int,
    showSettings: Boolean,
    onSettingsChanged: (Boolean) -> Unit,
    onConfigChanged: (CockpitConfig) -> Unit,
    onRequestPermissions: () -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current

    val obdState by ObdCoolantManager.telemetry.collectAsStateWithLifecycle()
    val discoveredDevices by ObdCoolantManager.discoveredDevices.collectAsStateWithLifecycle()
    val weatherState by DudufixHudOverlayService.sharedWeather.collectAsStateWithLifecycle()
    val splitAccessible by DudufixSplitAccessibilityService.isConnected.collectAsStateWithLifecycle()
    val splitResult by SplitScreenOrchestrator.launchResult.collectAsStateWithLifecycle()
    val mediaInfo by MediaSessionNotificationService.mediaInfo.collectAsStateWithLifecycle()
    val mediaListenerEnabled by MediaSessionNotificationService.listenerEnabled.collectAsStateWithLifecycle()
    val headlightState by HeadlightNightMonitor.state.collectAsStateWithLifecycle()

    var showDisconnectDialog by remember { mutableStateOf(false) }

    var nowText by remember { mutableStateOf("") }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(config.use24Hour, lifecycleOwner) {
        val timePattern = if (config.use24Hour) "HH:mm" else "a h:mm"
        val formatter = SimpleDateFormat(timePattern, Locale.KOREA)
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                nowText = formatter.format(Date())
                MediaSessionNotificationService.refreshActiveSessions(context)
                delay(1000L)
            }
        }
    }

    val overlayGranted = remember(resumeVersion) { Settings.canDrawOverlays(context) }
    val btGranted = remember(resumeVersion) { ObdCoolantManager.hasBluetoothPermissions(context) }

    Surface(modifier = Modifier.fillMaxSize(), color = tokens.surfacePage) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val telemetryHeight = maxHeight * 0.05f
            val isWide = maxWidth >= 700.dp
            Column {
                CockpitTopTelemetryBar(
                    height = telemetryHeight,
                    nowText = nowText,
                    weatherState = weatherState,
                    obdState = obdState,
                    onOpenSettings = if (showSettings) null else ({ onSettingsChanged(true) }),
                    onRelayoutPip = if (showSettings) null else ({ SplitScreenOrchestrator.launchDualSplit(context, forceResize = true) })
                )

                if (showSettings) {
                    DiagnosticsAndSettingsPanel(
                        config = config,
                        isWide = isWide,
                        resumeVersion = resumeVersion,
                        obdState = obdState,
                        discoveredDevices = discoveredDevices,
                        weatherState = weatherState,
                        headlightState = headlightState,
                        overlayGranted = overlayGranted,
                        splitAccessible = splitAccessible,
                        mediaListenerEnabled = mediaListenerEnabled,
                        btGranted = btGranted,
                        onClose = { onSettingsChanged(false) },
                        onConfigChanged = onConfigChanged,
                        onRequestPermissions = onRequestPermissions,
                        onRequestDisconnectObd = { showDisconnectDialog = true }
                    )
                } else {
                    val launchLeft = {
                        val packageName = SplitScreenOrchestrator.resolveInstalledLeftPackage(
                            context, config.leftPackage
                        ) ?: config.leftPackage
                        SplitScreenOrchestrator.launchSingleApp(context, packageName)
                        Unit
                    }
                    val launchRight = {
                        val packageName = SplitScreenOrchestrator.resolveInstalledRightPackage(
                            context, config.rightPackage
                        ) ?: config.rightPackage
                        SplitScreenOrchestrator.launchSingleApp(context, packageName)
                        Unit
                    }
                    val launchDual = { SplitScreenOrchestrator.launchDualSplit(context, forceResize = true) }
                    val isLaunching = splitResult is SplitLaunchResult.Launching

                    Column(
                        modifier = Modifier.fillMaxSize().padding(tokens.space4),
                        verticalArrangement = Arrangement.spacedBy(tokens.space3)
                    ) {
                        SplitLaunchFeedbackBanner(
                            result = splitResult,
                            onOpenAccessibility = {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                        )
                        if (isWide) {
                            Row(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(tokens.space3)
                            ) {
                                LeftMediaPipCard(
                                    modifier = Modifier.weight(config.splitRatio.leftWeight).fillMaxHeight(),
                                    packageName = config.leftPackage,
                                    resumeVersion = resumeVersion,
                                    mediaInfo = mediaInfo,
                                    onLaunchApp = launchLeft
                                )
                                RightNavigationPipCard(
                                    modifier = Modifier.weight(1f - config.splitRatio.leftWeight).fillMaxHeight(),
                                    leftPackageName = config.leftPackage,
                                    packageName = config.rightPackage,
                                    pipLaunchMode = config.pipLaunchMode,
                                    ratioLabel = config.splitRatio.label,
                                    resumeVersion = resumeVersion,
                                    isLaunching = isLaunching,
                                    onLaunchDualSplit = launchDual,
                                    onLaunchNavOnly = launchRight
                                )
                            }
                        } else {
                            Column(
                                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(tokens.space3)
                            ) {
                                LeftMediaPipCard(
                                    modifier = Modifier.fillMaxWidth().height(220.dp),
                                    packageName = config.leftPackage,
                                    resumeVersion = resumeVersion,
                                    mediaInfo = mediaInfo,
                                    onLaunchApp = launchLeft
                                )
                                RightNavigationPipCard(
                                    modifier = Modifier.fillMaxWidth().height(300.dp),
                                    leftPackageName = config.leftPackage,
                                    packageName = config.rightPackage,
                                    pipLaunchMode = config.pipLaunchMode,
                                    ratioLabel = config.splitRatio.label,
                                    resumeVersion = resumeVersion,
                                    isLaunching = isLaunching,
                                    onLaunchDualSplit = launchDual,
                                    onLaunchNavOnly = launchRight
                                )
                            }
                        }
                    }
                }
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
                Text("연결을 해제하면 우측 상단 HUD의 실시간 엔진 수온 표시가 중단됩니다.")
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
    onOpenSettings: (() -> Unit)?,
    onRelayoutPip: (() -> Unit)?
) {
    val tokens = LocalDsTokens.current
    val coolantColor = when (obdState.thermalState) {
        ThermalState.OVERHEAT -> tokens.errorText
        ThermalState.NORMAL -> tokens.successText
        ThermalState.COLD -> tokens.infoText
        ThermalState.DISCONNECTED -> tokens.textSecondary
    }
    val weather = weatherState.tempC?.let { "${it.roundToInt()}°C" } ?: "--°C"
    val coolant = obdState.coolantDisplayText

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
        if (onOpenSettings != null) {
            TextButton(onClick = onOpenSettings, contentPadding = PaddingValues(horizontal = tokens.space2)) {
                Text("설정", color = tokens.textPrimary)
            }
            if (onRelayoutPip != null) {
                TextButton(onClick = onRelayoutPip, contentPadding = PaddingValues(horizontal = tokens.space2)) {
                    Text("PIP 재정렬", color = tokens.textPrimary)
                }
            }
            Spacer(modifier = Modifier.weight(1f))
        }
        Text(nowText, style = MaterialTheme.typography.titleSmall, color = tokens.textPrimary)
        Text(
            weather,
            modifier = Modifier.semantics { contentDescription = "외기 온도 $weather" },
            style = MaterialTheme.typography.titleSmall,
            color = tokens.textPrimary
        )
        Text(
            coolant,
            modifier = Modifier.semantics {
                contentDescription = "냉각수 온도 $coolant ${obdState.thermalState.labelKo}"
            },
            style = MaterialTheme.typography.titleSmall,
            color = coolantColor
        )
    }
}

@Composable
private fun LeftMediaPipCard(
    modifier: Modifier,
    packageName: String,
    resumeVersion: Int,
    mediaInfo: ActiveMediaInfo,
    onLaunchApp: () -> Unit
) {
    val tokens = LocalDsTokens.current
    val context = LocalContext.current
    val appLabel = remember(packageName, resumeVersion) {
        SplitScreenOrchestrator.getAppLabel(context, packageName)
    }

    Column(
        modifier = modifier
            .background(tokens.surfaceCard, RoundedCornerShape(tokens.radiusStage))
            .border(tokens.borderThin, tokens.borderDefault, RoundedCornerShape(tokens.radiusStage))
            .padding(tokens.space4),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(tokens.space2)
            ) {
                Icon(
                    imageVector = CockpitVectors.Music,
                    contentDescription = null,
                    tint = tokens.infoIcon,
                    modifier = Modifier.size(tokens.iconMd)
                )
                Text(
                    text = "좌측 PIP · $appLabel",
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onLaunchApp,
                modifier = Modifier.heightIn(min = tokens.controlSm),
                shape = RoundedCornerShape(tokens.radiusButton),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong),
                contentPadding = PaddingValues(horizontal = tokens.space3)
            ) {
                Text("앱 열기", style = MaterialTheme.typography.labelSmall, color = tokens.textPrimary)
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(tokens.space3)
        ) {
            Text(
                text = mediaInfo.title,
                style = MaterialTheme.typography.headlineMedium,
                color = tokens.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = mediaInfo.artist,
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(tokens.space3),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { MediaSessionNotificationService.skipPrevious() },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = tokens.controlLg),
                shape = RoundedCornerShape(tokens.radiusButton),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Icon(
                    imageVector = CockpitVectors.SkipPrev,
                    contentDescription = "이전 곡",
                    tint = tokens.textPrimary
                )
            }
            Button(
                onClick = {
                    if (mediaInfo.hasActiveSession) {
                        MediaSessionNotificationService.togglePlayPause()
                    } else {
                        onLaunchApp()
                    }
                },
                modifier = Modifier
                    .weight(1.4f)
                    .heightIn(min = tokens.controlLg),
                shape = RoundedCornerShape(tokens.radiusButton),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.actionPrimary,
                    contentColor = tokens.textOnAction
                )
            ) {
                Icon(
                    imageVector = if (mediaInfo.isPlaying) CockpitVectors.Pause else CockpitVectors.Play,
                    contentDescription = if (mediaInfo.isPlaying) "일시정지" else "재생"
                )
            }
            OutlinedButton(
                onClick = { MediaSessionNotificationService.skipNext() },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = tokens.controlLg),
                shape = RoundedCornerShape(tokens.radiusButton),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Icon(
                    imageVector = CockpitVectors.SkipNext,
                    contentDescription = "다음 곡",
                    tint = tokens.textPrimary
                )
            }
        }
    }
}

@Composable
private fun RightNavigationPipCard(
    modifier: Modifier,
    leftPackageName: String,
    packageName: String,
    pipLaunchMode: PipLaunchMode,
    ratioLabel: String,
    resumeVersion: Int,
    isLaunching: Boolean,
    onLaunchDualSplit: () -> Unit,
    onLaunchNavOnly: () -> Unit
) {
    val tokens = LocalDsTokens.current
    val context = LocalContext.current
    val leftLabel = remember(leftPackageName, resumeVersion) {
        SplitScreenOrchestrator.getAppLabel(context, leftPackageName)
    }
    val appLabel = remember(packageName, resumeVersion) {
        SplitScreenOrchestrator.getAppLabel(context, packageName)
    }

    Column(
        modifier = modifier
            .background(tokens.surfaceRaised, RoundedCornerShape(tokens.radiusStage))
            .border(tokens.borderThin, tokens.borderDefault, RoundedCornerShape(tokens.radiusStage))
            .padding(tokens.space4),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(tokens.space2)
            ) {
                Icon(
                    imageVector = CockpitVectors.Navigation,
                    contentDescription = null,
                    tint = tokens.infoIcon,
                    modifier = Modifier.size(tokens.iconMd)
                )
                Text(
                    text = "우측 PIP · $appLabel",
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = tokens.space3)
                .background(tokens.surfaceCard, RoundedCornerShape(tokens.radiusCard))
                .border(tokens.borderThin, tokens.borderDefault, RoundedCornerShape(tokens.radiusCard))
                .padding(tokens.space4)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(tokens.space1)
            ) {
                Text(
                    text = if (pipLaunchMode == PipLaunchMode.FREEFORM_PIP) {
                        "DUDU 자유창 PIP ($ratioLabel · 좌: $leftLabel / 우: $appLabel)"
                    } else {
                        "분할 PIP 모드 (좌: $leftLabel / 우: $appLabel)"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (pipLaunchMode == PipLaunchMode.FREEFORM_PIP) {
                        "상단 콕핏 바 아래에 좌/우 앱 창이 $ratioLabel 비율로 나란히 배치됩니다."
                    } else {
                        "아래 '듀얼 PIP 실행'을 누르면 양쪽 앱이 나란히 실행되고 우측 상단 HUD가 유지됩니다."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary
                )
            }

            Spacer(modifier = Modifier.height(tokens.space2))

            val gridColor = tokens.borderDefault
            val routeColor = tokens.actionPrimary
            val markerColor = tokens.successIcon
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val step = size.width / 6f
                for (i in 1..5) {
                    drawLine(
                        color = gridColor,
                        start = Offset(step * i, 0f),
                        end = Offset(step * i, size.height),
                        strokeWidth = 1f
                    )
                }
                val road = Path().apply {
                    moveTo(size.width * 0.14f, size.height * 0.85f)
                    lineTo(size.width * 0.36f, size.height * 0.56f)
                    lineTo(size.width * 0.58f, size.height * 0.44f)
                    lineTo(size.width * 0.82f, size.height * 0.18f)
                }
                drawPath(
                    path = road,
                    color = routeColor,
                    style = Stroke(width = 6f, cap = StrokeCap.Round)
                )
                drawCircle(
                    color = markerColor,
                    radius = 10f,
                    center = Offset(size.width * 0.14f, size.height * 0.85f)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(tokens.space3)
        ) {
            Button(
                onClick = onLaunchDualSplit,
                enabled = !isLaunching,
                modifier = Modifier
                    .weight(1.8f)
                    .heightIn(min = tokens.controlLg)
                    .semantics {
                        if (isLaunching) stateDescription = "듀얼 PIP 실행 중"
                    },
                shape = RoundedCornerShape(tokens.radiusButton),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.actionPrimary,
                    contentColor = tokens.textOnAction,
                    disabledContainerColor = tokens.surfaceDisabled,
                    disabledContentColor = tokens.textDisabled
                )
            ) {
                if (isLaunching) {
                    CircularProgressIndicator(
                        color = tokens.textOnAction,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(tokens.iconSm)
                    )
                    Spacer(modifier = Modifier.width(tokens.space2))
                    Text("듀얼 PIP 배치 중...", style = MaterialTheme.typography.titleMedium)
                } else {
                    Icon(
                        imageVector = CockpitVectors.SplitPane,
                        contentDescription = null,
                        modifier = Modifier.size(tokens.iconMd)
                    )
                    Spacer(modifier = Modifier.width(tokens.space2))
                    Text("듀얼 PIP 실행", style = MaterialTheme.typography.titleMedium)
                }
            }

            OutlinedButton(
                onClick = onLaunchNavOnly,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = tokens.controlLg),
                shape = RoundedCornerShape(tokens.radiusButton),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text("지도 단독 실행", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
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
    resumeVersion: Int,
    obdState: ObdTelemetryState,
    discoveredDevices: List<DiscoveredObdDevice>,
    weatherState: WeatherUiState,
    headlightState: HeadlightState,
    overlayGranted: Boolean,
    splitAccessible: Boolean,
    mediaListenerEnabled: Boolean,
    btGranted: Boolean,
    onClose: () -> Unit,
    onConfigChanged: (CockpitConfig) -> Unit,
    onRequestPermissions: () -> Unit,
    onRequestDisconnectObd: () -> Unit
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
    val nextRatio = if (config.splitRatio == SplitRatioPreset.RATIO_35_65) {
        SplitRatioPreset.RATIO_50_50
    } else {
        SplitRatioPreset.RATIO_35_65
    }
    val packageValidationError = leftPkgInput.isBlank() || rightPkgInput.isBlank() ||
        leftPkgInput.trim() == rightPkgInput.trim()

    val handleCloseSettings = {
        val latest = prefs.load()
        onClose()
        if (latest.pipLaunchMode == PipLaunchMode.FREEFORM_PIP &&
            (layoutChangedInSettings || latest.autoLaunchOnAppOpen)
        ) {
            SplitScreenOrchestrator.launchDualSplit(context, forceResize = true)
        }
    }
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfaceCard, RoundedCornerShape(tokens.radiusStage))
            .border(tokens.borderThin, tokens.borderDefault, RoundedCornerShape(tokens.radiusStage))
            .padding(tokens.space5)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(tokens.space4)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "FYT 7862S · DUDU OBD · 시스템 설정",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.headlineMedium,
                color = tokens.textPrimary
            )
            Spacer(modifier = Modifier.width(tokens.space3))
            Button(
                onClick = handleCloseSettings,
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.actionPrimary,
                    contentColor = tokens.textOnAction
                )
            ) {
                Text("콕핏으로 돌아가기")
            }
        }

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
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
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
            OutlinedButton(
                onClick = { showRatioConfirmDialog = true },
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text("PIP 비율 ${config.splitRatio.label}", color = tokens.textPrimary)
            }
            OutlinedButton(
                onClick = {
                    prefs.swapPackages()
                    SplitScreenOrchestrator.clearStatus()
                    layoutChangedInSettings = true
                    onConfigChanged(prefs.load())
                },
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text("좌우 전환", color = tokens.textPrimary)
            }
            PipLaunchMode.entries.forEach { mode ->
                val selected = config.pipLaunchMode == mode
                OutlinedButton(
                    onClick = {
                        prefs.setPipLaunchMode(mode)
                        SplitScreenOrchestrator.clearStatus()
                        layoutChangedInSettings = true
                        onConfigChanged(prefs.load())
                        if (overlayGranted) {
                            DudufixHudOverlayService.startOrUpdate(context)
                        }
                    },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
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

        // DUDU OS OBD lock guide (full hairline border, icon + text)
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
                text = "DUDU OBD 수온 연동 안내: DUDU OS 기본 설정 > 기기 연결 > OBD에서 기존 연결을 해제해야 Dudufix가 BLE GATT 채널로 수온(PID 0105)을 단독 수신할 수 있습니다.",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.infoText
            )
        }

        VoiceSettingsPanel(prefs)
        OtaSettingsPanel(prefs)

        // Permissions & System Status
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
                    if (btGranted) "BT/위치 권한 확인됨" else "BT/위치 권한 요청",
                    color = tokens.textPrimary
                )
            }
            OutlinedButton(
                onClick = {
                    context.startActivity(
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
                    context.startActivity(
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
                        context.startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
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

        // ADB Accessibility Self-Healing Status Card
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
                    "ADB 접근성 자동복구(WRITE_SECURE_SETTINGS) 활성됨: FYT 절전/재부팅 후 접근성이 꺼져도 자동으로 다시 켭니다."
                } else {
                    "ADB 접근성 자동복구 미부여: PC/무선 ADB에서 'adb shell pm grant com.dudufix.cockpit android.permission.WRITE_SECURE_SETTINGS' 를 1회 실행하면 절전 후 접근성 초기화가 자동 복구됩니다."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (secureSettingsGranted) tokens.successText else tokens.warningText
            )
        }

        Text(
            text = "${config.pipLaunchMode.labelKo} · 오버레이 권한 ${if (overlayGranted) "허용됨" else "미허용"}",
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.textSecondary
        )

        // DUDU OBD Scanner & Controls
        Text(
            text = "DUDU OBD 어댑터 연결 (${obdState.status.labelKo})",
            style = MaterialTheme.typography.titleMedium,
            color = tokens.textPrimary
        )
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
                enabled = obdState.status != ObdConnectionStatus.SCANNING,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.actionPrimary,
                    contentColor = tokens.textOnAction,
                    disabledContainerColor = tokens.surfaceDisabled,
                    disabledContentColor = tokens.textDisabled
                )
            ) {
                Text(
                    if (obdState.status == ObdConnectionStatus.SCANNING) "스캔 중..." else "DUDU OBD 검색"
                )
            }

            OutlinedButton(
                onClick = { ObdCoolantManager.simulateCoolant(48) },
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text("냉간 테스트", color = tokens.textPrimary)
            }
            OutlinedButton(
                onClick = { ObdCoolantManager.simulateCoolant(88) },
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text("정상 테스트", color = tokens.textPrimary)
            }
            OutlinedButton(
                onClick = { ObdCoolantManager.simulateCoolant(108) },
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text("과열 테스트", color = tokens.textPrimary)
            }

            if (obdState.deviceAddress.isNotBlank()) {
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

        if (obdState.isSimulated) {
            TextButton(onClick = { ObdCoolantManager.simulateCoolant(null) }) {
                Text("수온 테스트 종료")
            }
        }

        // Connection Mode Chips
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
                    },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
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

        // Discovered BLE / Bonded OBD devices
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
                        prefs.setObdDevice(dev.address, dev.name)
                        val updated = prefs.load()
                        ObdCoolantManager.updateConfig(updated)
                        onConfigChanged(updated)
                        ObdCoolantManager.connect(context, dev.address, dev.name, config.obdMode)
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

        // Dual App Package Names & Auto-Launch
        Text("좌/우 분할 실행 앱 패키지 및 자동 실행", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
        val savePackages = {
            if (!packageValidationError) {
                prefs.updatePackages(leftPkgInput, rightPkgInput)
                SplitScreenOrchestrator.clearStatus()
                layoutChangedInSettings = true
                onConfigChanged(prefs.load())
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

        // Fallback City & Theme / Clock Toggles
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(tokens.space3),
            verticalArrangement = Arrangement.spacedBy(tokens.space2)
        ) {
            Text(
                "날씨 기준 도시 (GPS 미수신 시 대체) · 현재: ${weatherState.cityLabel}",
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
                    modifier = Modifier.heightIn(min = tokens.controlMd),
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

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(tokens.space4),
            verticalArrangement = Arrangement.spacedBy(tokens.space2)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = config.autoLaunchOnAppOpen,
                    onCheckedChange = { enabled ->
                        prefs.setAutoLaunchOnAppOpen(enabled)
                        onConfigChanged(prefs.load())
                    }
                )
                Spacer(modifier = Modifier.width(tokens.space2))
                Text("앱 실행 시 듀얼 PIP 자동 실행", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = config.autoLaunchOnBoot,
                    onCheckedChange = { boot ->
                        prefs.setAutoLaunch(boot, config.autoLaunchOnWake)
                        onConfigChanged(prefs.load())
                    }
                )
                Spacer(modifier = Modifier.width(tokens.space2))
                Text("안드로이드 부팅 시 자동 실행", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = config.autoLaunchOnWake,
                    onCheckedChange = { wake ->
                        prefs.setAutoLaunch(config.autoLaunchOnBoot, wake)
                        onConfigChanged(prefs.load())
                    }
                )
                Spacer(modifier = Modifier.width(tokens.space2))
                Text("슬립 복귀 시 듀얼 PIP 자동 실행", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            }
        }

        Text(
            "미등(ILL) 연동 자동 야간모드",
            style = MaterialTheme.typography.titleMedium,
            color = tokens.textPrimary
        )
        Text(
            "현재 감지: ${headlightState.source.labelKo} · 화면 밝기 ${headlightState.currentBrightness}/255 (미등 기준 <= ${config.illBrightnessThreshold})",
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.textSecondary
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
                        DudufixHudOverlayService.startOrUpdate(context)
                    },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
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
                    modifier = Modifier.heightIn(min = tokens.controlMd),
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
                        prefs.setHeadlightOptions(
                            config.fytBrightnessDetect,
                            config.illBrightnessThreshold,
                            config.syncSystemNightOnBrightness,
                            dimmer
                        )
                        onConfigChanged(prefs.load())
                        DudufixHudOverlayService.startOrUpdate(context)
                    },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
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
                Spacer(modifier = Modifier.width(tokens.space2))
                Text("FYT 밝기 감쇠로 미등 감지", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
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
                Spacer(modifier = Modifier.width(tokens.space2))
                Text("시스템 야간모드(네이버지도) 동기화", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = config.use24Hour,
                    onCheckedChange = { use24 ->
                        prefs.setUse24Hour(use24)
                        onConfigChanged(prefs.load())
                        DudufixHudOverlayService.startOrUpdate(context)
                    }
                )
                Spacer(modifier = Modifier.width(tokens.space2))
                Text("24시간 시계", style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
            }
        }
    }
}
