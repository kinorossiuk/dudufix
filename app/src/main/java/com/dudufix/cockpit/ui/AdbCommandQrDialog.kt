package com.dudufix.cockpit.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.service.AccessibilitySelfHealer
import com.dudufix.cockpit.service.SplitScreenOrchestrator
import com.dudufix.cockpit.ui.icons.CockpitVectors
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor

@Composable
internal fun QrCodeCanvas(
    matrix: QrBitMatrix,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val tokens = LocalDsTokens.current
    Box(
        modifier = modifier
            .size(tokens.qrBoxSize)
            .background(tokens.qrSurface, RoundedCornerShape(tokens.radiusCard))
            .border(tokens.borderThin, tokens.borderStrong, RoundedCornerShape(tokens.radiusCard))
            .padding(tokens.space2)
            .semantics {
                this.contentDescription = contentDescription
                this.role = Role.Image
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(color = tokens.qrSurface)
            val cell = size.minDimension / matrix.size.toFloat()
            val originX = (size.width - cell * matrix.size) / 2f
            val originY = (size.height - cell * matrix.size) / 2f
            for (y in 0 until matrix.size) {
                val top = floor(originY + y * cell)
                val bottom = ceil(originY + (y + 1) * cell)
                val height = (bottom - top).coerceAtLeast(1f)
                for (x in 0 until matrix.size) {
                    if (!matrix.isDark(x, y)) continue
                    val left = floor(originX + x * cell)
                    val right = ceil(originX + (x + 1) * cell)
                    val width = (right - left).coerceAtLeast(1f)
                    drawRect(
                        color = tokens.qrModule,
                        topLeft = Offset(left, top),
                        size = Size(width, height)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdbCommandQrDialog(
    initialPreset: AdbQrPreset,
    onDismiss: () -> Unit,
    onCommandCopied: ((String) -> Unit)? = null,
    onPermissionsChanged: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current
    val prefs = remember(context) { CockpitPreferences(context.applicationContext) }
    val powerManager = remember(context) { context.getSystemService(PowerManager::class.java) }

    var selectedPreset by rememberSaveable(initialPreset) { mutableStateOf(initialPreset) }
    var selectedFormat by rememberSaveable { mutableStateOf(AdbCommandFormat.ADB_SHELL) }
    var dialogFeedback by remember { mutableStateOf<String?>(null) }
    var lanIp by remember { mutableStateOf<String?>(null) }
    var secureGranted by remember {
        mutableStateOf(AccessibilitySelfHealer.hasWriteSecureSettings(context))
    }
    var overlayGranted by remember {
        mutableStateOf(Settings.canDrawOverlays(context))
    }
    var batteryIgnored by remember {
        mutableStateOf(powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true)
    }
    val tokenVersion by CockpitPreferences.githubTokenVersion.collectAsStateWithLifecycle()
    val savedToken = remember(tokenVersion) { prefs.loadGitHubReportToken() }

    LaunchedEffect(Unit) {
        lanIp = withContext(Dispatchers.IO) { detectDeviceLanIpv4() }
        while (true) {
            delay(1500L)
            lanIp = withContext(Dispatchers.IO) { detectDeviceLanIpv4() }
            val nowSecure = AccessibilitySelfHealer.hasWriteSecureSettings(context)
            val nowOverlay = Settings.canDrawOverlays(context)
            val nowBattery = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
            val secureNewlyGranted = nowSecure && !secureGranted
            val otherNewlyGranted = (nowOverlay && !overlayGranted) || (nowBattery && !batteryIgnored)
            if (secureNewlyGranted) {
                AccessibilitySelfHealer.ensureAccessibilityEnabled(context)
                SplitScreenOrchestrator.clearStatusIfAccessibilityConnected()
            }
            if (nowSecure != secureGranted || nowOverlay != overlayGranted || nowBattery != batteryIgnored) {
                secureGranted = nowSecure
                overlayGranted = nowOverlay
                batteryIgnored = nowBattery
                if (secureNewlyGranted) {
                    dialogFeedback = "접근성 자동복구 권한이 등록되었습니다."
                } else if (otherNewlyGranted) {
                    dialogFeedback = "기기 권한 상태가 갱신되었습니다."
                }
                onPermissionsChanged?.invoke()
            }
        }
    }

    val command = remember(context.packageName, selectedPreset, selectedFormat) {
        buildAdbSetupCommand(context.packageName, selectedPreset, selectedFormat)
    }
    val qrMatrix = remember(command) { encodeQrBitMatrix(command) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = tokens.surfaceCard,
        titleContentColor = tokens.textPrimary,
        textContentColor = tokens.textSecondary,
        title = { Text("ADB 설정 명령 QR 코드") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(tokens.space2)
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                    verticalArrangement = Arrangement.spacedBy(tokens.space2)
                ) {
                    AdbQrPreset.entries.forEach { preset ->
                        val isSelected = selectedPreset == preset
                        OutlinedButton(
                            onClick = {
                                selectedPreset = preset
                                dialogFeedback = null
                            },
                            modifier = Modifier
                                .heightIn(min = tokens.controlMd)
                                .semantics { this.selected = isSelected },
                            border = BorderStroke(
                                if (isSelected) tokens.borderMedium else tokens.borderThin,
                                if (isSelected) tokens.selectedBorder else tokens.borderStrong
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isSelected) tokens.selectedBg else Color.Transparent
                            )
                        ) {
                            Text(
                                preset.labelKo,
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.textPrimary
                            )
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                    verticalArrangement = Arrangement.spacedBy(tokens.space2)
                ) {
                    AdbCommandFormat.entries.forEach { format ->
                        val isSelected = selectedFormat == format
                        OutlinedButton(
                            onClick = {
                                selectedFormat = format
                                dialogFeedback = null
                            },
                            modifier = Modifier
                                .heightIn(min = tokens.controlMd)
                                .semantics { this.selected = isSelected },
                            border = BorderStroke(
                                if (isSelected) tokens.borderMedium else tokens.borderThin,
                                if (isSelected) tokens.selectedBorder else tokens.borderStrong
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (isSelected) tokens.selectedBg else Color.Transparent
                            )
                        ) {
                            Text(
                                format.labelKo,
                                style = MaterialTheme.typography.labelSmall,
                                color = tokens.textPrimary
                            )
                        }
                    }
                }

                Text(
                    text = selectedPreset.descriptionKo,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary
                )

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    QrCodeCanvas(
                        matrix = qrMatrix,
                        contentDescription = "${selectedPreset.labelKo} ADB 명령 QR 코드"
                    )
                }

                if (lanIp != null) {
                    Text(
                        text = "무선 ADB 연결 주소: adb connect $lanIp:5555",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textSecondary
                    )
                }

                val liveSuccessText = when {
                    selectedPreset == AdbQrPreset.GITHUB_REPORT_TOKEN && savedToken.isNotEmpty() ->
                        "GitHub 토큰 등록됨 (${maskGitHubToken(savedToken)})"
                    selectedPreset == AdbQrPreset.FULL_FYT_SETUP &&
                        secureGranted && overlayGranted && batteryIgnored ->
                        "접근성 자동복구 · 오버레이 · 배터리 예외 권한이 모두 등록되어 있습니다."
                    selectedPreset != AdbQrPreset.GITHUB_REPORT_TOKEN && secureGranted ->
                        "접근성 자동복구 권한이 등록되어 있습니다."
                    else -> null
                }
                if (liveSuccessText != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(tokens.successBg, RoundedCornerShape(tokens.radiusCard))
                            .border(tokens.borderThin, tokens.successBorder, RoundedCornerShape(tokens.radiusCard))
                            .padding(tokens.space2)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = CockpitVectors.Shield,
                            contentDescription = null,
                            tint = tokens.successIcon,
                            modifier = Modifier.size(tokens.iconSm)
                        )
                        Text(
                            text = liveSuccessText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.successText
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(tokens.surfaceRaised, RoundedCornerShape(tokens.radiusCard))
                        .border(tokens.borderThin, tokens.borderDefault, RoundedCornerShape(tokens.radiusCard))
                        .padding(tokens.space2)
                ) {
                    Text(
                        text = command,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = tokens.textPrimary
                    )
                }

                dialogFeedback?.let { feedback ->
                    Text(
                        text = feedback,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.infoText,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val copied = copyAdbCommand(context, "${selectedPreset.labelKo} ADB 명령", command)
                    val message = if (copied) "현재 표시된 ADB 명령을 복사했습니다." else "ADB 명령을 복사하지 못했습니다."
                    dialogFeedback = message
                    if (copied) onCommandCopied?.invoke("ADB 명령을 복사했습니다.")
                },
                modifier = Modifier.heightIn(min = tokens.controlMd),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.actionPrimary,
                    contentColor = tokens.textOnAction
                )
            ) {
                Text("명령 복사")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text("닫기", color = tokens.textPrimary)
            }
        }
    )
}

private fun copyAdbCommand(context: Context, label: String, text: String): Boolean = runCatching {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    true
}.getOrDefault(false)
