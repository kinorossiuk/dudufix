package com.dudufix.cockpit.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.receiver.AdbConfigReceiver
import com.dudufix.cockpit.service.PipDiagnostics
import com.dudufix.cockpit.ui.icons.CockpitVectors
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PIP_LOG_FILENAME = "dudufix-pip.txt"

private enum class UploadBannerTone {
    INFO,
    SUCCESS,
    ERROR
}

private data class UploadBannerState(
    val message: String,
    val tone: UploadBannerTone
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PipDiagnosticsExportButton(failureMessage: String? = null) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { CockpitPreferences(context.applicationContext) }
    val tokenVersion by CockpitPreferences.githubTokenVersion.collectAsStateWithLifecycle()
    val savedToken = remember(tokenVersion) { prefs.loadGitHubReportToken() }
    val hasSavedToken = savedToken.isNotEmpty()

    var report by remember { mutableStateOf<String?>(null) }
    var banner by remember { mutableStateOf<UploadBannerState?>(null) }
    var isUploading by remember { mutableStateOf(false) }
    var showExportDialog by rememberSaveable { mutableStateOf(false) }
    var showTokenDialog by rememberSaveable { mutableStateOf(false) }
    var showTokenQrDialog by rememberSaveable { mutableStateOf(false) }
    var sendAfterTokenSave by remember { mutableStateOf(false) }

    val saveDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            val text = report ?: PipDiagnostics.export(context)
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        if (text == null) return@runCatching false
                        context.contentResolver.openOutputStream(uri, "wt")?.use {
                            it.write(text.toByteArray(Charsets.UTF_8))
                            true
                        } ?: false
                    }.getOrDefault(false)
                }
                banner = if (saved) {
                    UploadBannerState("PIP 진단 로그를 저장했습니다.", UploadBannerTone.SUCCESS)
                } else {
                    UploadBannerState("로그 파일을 저장하지 못했습니다.", UploadBannerTone.ERROR)
                }
            }
        }
    }

    fun startUpload(token: String) {
        if (isUploading) return
        isUploading = true
        banner = UploadBannerState("GitHub 이슈로 로그를 전송하는 중입니다...", UploadBannerTone.INFO)
        scope.launch {
            try {
                val result = uploadPipDiagnosticIssue(context, token, failureMessage)
                banner = when (result) {
                    is GitHubIssueUploadResult.Success -> UploadBannerState(
                        "GitHub 이슈 #${result.issue.number}로 전송했습니다.",
                        UploadBannerTone.SUCCESS
                    )
                    is GitHubIssueUploadResult.Error -> UploadBannerState(
                        result.message,
                        UploadBannerTone.ERROR
                    )
                }
            } catch (cancelled: CancellationException) {
                banner = null
                throw cancelled
            } catch (_: Exception) {
                banner = UploadBannerState("GitHub 전송에 실패했습니다.", UploadBannerTone.ERROR)
            } finally {
                isUploading = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(tokens.space2)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(tokens.space2),
            verticalArrangement = Arrangement.spacedBy(tokens.space2)
        ) {
            Button(
                onClick = {
                    val token = prefs.loadGitHubReportToken()
                    if (token.isEmpty()) {
                        sendAfterTokenSave = true
                        showTokenDialog = true
                    } else {
                        startUpload(token)
                    }
                },
                enabled = !isUploading,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.actionPrimary,
                    contentColor = tokens.textOnAction,
                    disabledContainerColor = tokens.surfaceDisabled,
                    disabledContentColor = tokens.textDisabled
                )
            ) {
                if (isUploading) {
                    CircularProgressIndicator(
                        color = tokens.textOnAction,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(tokens.iconSm)
                    )
                    Spacer(modifier = Modifier.width(tokens.space2))
                    Text("전송 중...")
                } else {
                    Text("앱에서 바로 전송")
                }
            }
            OutlinedButton(
                onClick = {
                    report = PipDiagnostics.export(context)
                    if (report != null || failureMessage != null) {
                        showExportDialog = true
                    } else {
                        banner = UploadBannerState(
                            "아직 기록된 배치나 진단 TC가 없습니다. 듀얼 PIP를 실행한 뒤 다시 열어 주세요.",
                            UploadBannerTone.INFO
                        )
                    }
                },
                enabled = !isUploading,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text("로그 내보내기", color = tokens.textPrimary)
            }
            OutlinedButton(
                onClick = {
                    sendAfterTokenSave = false
                    showTokenDialog = true
                },
                enabled = !isUploading,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text(if (hasSavedToken) "토큰 관리" else "토큰 설정", color = tokens.textPrimary)
            }
        }
        banner?.let { UploadStatusCard(it) }
    }

    if (showTokenDialog) {
        GitHubTokenDialog(
            hasExistingToken = hasSavedToken,
            existingMasked = if (hasSavedToken) maskGitHubToken(savedToken) else null,
            confirmLabel = if (sendAfterTokenSave) "저장 후 전송" else "토큰 저장",
            onDismiss = { showTokenDialog = false },
            onSaveToken = { normalized ->
                prefs.setGitHubReportToken(normalized)
                showTokenDialog = false
                if (sendAfterTokenSave) {
                    sendAfterTokenSave = false
                    startUpload(normalized)
                } else {
                    banner = UploadBannerState(
                        "GitHub 토큰을 저장했습니다 (${maskGitHubToken(normalized)}).",
                        UploadBannerTone.SUCCESS
                    )
                }
            },
            onDeleteToken = {
                prefs.setGitHubReportToken("")
                showTokenDialog = false
                sendAfterTokenSave = false
                banner = UploadBannerState("저장된 GitHub 토큰을 삭제했습니다.", UploadBannerTone.INFO)
            },
            onStatusMessage = { msg, isError ->
                banner = UploadBannerState(
                    msg,
                    if (isError) UploadBannerTone.ERROR else UploadBannerTone.INFO
                )
            },
            onOpenAdbQr = {
                showTokenDialog = false
                sendAfterTokenSave = false
                showTokenQrDialog = true
            }
        )
    }

    if (showTokenQrDialog) {
        AdbCommandQrDialog(
            initialPreset = AdbQrPreset.GITHUB_REPORT_TOKEN,
            onDismiss = { showTokenQrDialog = false },
            onCommandCopied = { banner = UploadBannerState(it, UploadBannerTone.INFO) }
        )
    }

    if (showExportDialog) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            containerColor = tokens.surfaceCard,
            titleContentColor = tokens.textPrimary,
            textContentColor = tokens.textSecondary,
            title = { Text("PIP 진단 로그 내보내기") },
            text = { Text("최근 PIP 실행 요청, 창 배치 결과와 기기 권한 상태를 저장하거나 공유할 수 있습니다.") },
            confirmButton = {
                TextButton(onClick = {
                    showExportDialog = false
                    val text = report ?: PipDiagnostics.export(context)
                    if (text == null) {
                        banner = UploadBannerState("보낼 진단 로그가 없습니다.", UploadBannerTone.INFO)
                    } else {
                        scope.launch {
                            val msg = shareTextFileOverBluetooth(context, PIP_LOG_FILENAME, text)
                            if (msg != null) {
                                banner = UploadBannerState(msg, UploadBannerTone.INFO)
                            }
                        }
                    }
                }) { Text("블루투스로 보내기") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showExportDialog = false
                        runCatching { saveDocument.launch(PIP_LOG_FILENAME) }
                            .onFailure {
                                banner = UploadBannerState("파일 저장 화면을 열 수 없습니다.", UploadBannerTone.ERROR)
                            }
                    }) { Text("파일 저장") }
                    TextButton(onClick = {
                        showExportDialog = false
                        val text = report ?: PipDiagnostics.export(context)
                        if (text == null) {
                            banner = UploadBannerState("보낼 진단 로그가 없습니다.", UploadBannerTone.INFO)
                        } else {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "Dudufix PIP 진단 로그")
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            runCatching { context.startActivity(Intent.createChooser(share, null)) }
                                .onFailure {
                                    banner = UploadBannerState("공유 화면을 열지 못했습니다.", UploadBannerTone.ERROR)
                                }
                        }
                    }) { Text("텍스트 공유") }
                    TextButton(onClick = {
                        showExportDialog = false
                        val issueReport = PipDiagnostics.reportForIssue(context, failureScreen = failureMessage != null)
                        val issueUrl = buildPipGitHubIssueUrl(issueReport, failureMessage)
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(issueUrl))) }
                            .onFailure {
                                banner = UploadBannerState("GitHub 이슈 작성 화면을 열 수 없습니다.", UploadBannerTone.ERROR)
                            }
                    }) { Text("브라우저로 열기") }
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GitHubReportTokenPanel(prefs: CockpitPreferences) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current
    val scope = rememberCoroutineScope()
    val tokenVersion by CockpitPreferences.githubTokenVersion.collectAsStateWithLifecycle()
    val savedToken = remember(tokenVersion) { prefs.loadGitHubReportToken() }
    val hasSavedToken = savedToken.isNotEmpty()

    var tokenInput by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf<String?>(null) }
    var isUploading by remember { mutableStateOf(false) }
    var showAdbQrDialog by rememberSaveable { mutableStateOf(false) }
    var banner by remember { mutableStateOf<UploadBannerState?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(tokens.space3)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (hasSavedToken) tokens.successBg else tokens.infoBg,
                    RoundedCornerShape(tokens.radiusCard)
                )
                .border(
                    tokens.borderThin,
                    if (hasSavedToken) tokens.successBorder else tokens.infoBorder,
                    RoundedCornerShape(tokens.radiusCard)
                )
                .padding(tokens.space3),
            horizontalArrangement = Arrangement.spacedBy(tokens.space2),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (hasSavedToken) CockpitVectors.Shield else CockpitVectors.Refresh,
                contentDescription = null,
                tint = if (hasSavedToken) tokens.successIcon else tokens.infoIcon,
                modifier = Modifier.size(tokens.iconMd)
            )
            Text(
                text = if (hasSavedToken) {
                    "GitHub 토큰 등록됨 (${maskGitHubToken(savedToken)}) · PIP 실패 화면과 설정에서 원터치로 이슈를 전송할 수 있습니다."
                } else {
                    "GitHub Fine-Grained PAT를 한 번 등록하면 브라우저 로그인 없이 앱에서 바로 로그를 전송합니다."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (hasSavedToken) tokens.successText else tokens.infoText
            )
        }

        OutlinedTextField(
            value = tokenInput,
            onValueChange = {
                tokenInput = it
                inputError = null
            },
            label = { Text("GitHub Fine-Grained PAT") },
            supportingText = {
                Text(
                    inputError
                        ?: "대상 저장소: kinorossiuk/dudufix · 권한: Issues (Read and write) · 위치/OBD 주소/토큰은 전송되지 않습니다.",
                    color = if (inputError != null) tokens.errorText else tokens.textSecondary
                )
            },
            isError = inputError != null,
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(tokens.space2),
            verticalArrangement = Arrangement.spacedBy(tokens.space2)
        ) {
            Button(
                onClick = {
                    val normalized = normalizeGitHubToken(tokenInput)
                    if (normalized == null) {
                        inputError = "유효한 GitHub 토큰(공백 없이 20자 이상)을 입력해 주세요."
                    } else {
                        prefs.setGitHubReportToken(normalized)
                        tokenInput = ""
                        inputError = null
                        banner = UploadBannerState(
                            "GitHub 토큰을 저장했습니다 (${maskGitHubToken(normalized)}).",
                            UploadBannerTone.SUCCESS
                        )
                    }
                },
                enabled = !isUploading,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.actionPrimary,
                    contentColor = tokens.textOnAction,
                    disabledContainerColor = tokens.surfaceDisabled,
                    disabledContentColor = tokens.textDisabled
                )
            ) {
                Text("토큰 저장")
            }
            OutlinedButton(
                onClick = {
                    val clipText = readClipboardText(context)
                    if (clipText.isNullOrBlank()) {
                        banner = UploadBannerState("클립보드가 비어 있습니다.", UploadBannerTone.ERROR)
                    } else {
                        tokenInput = clipText.trim()
                        inputError = null
                        banner = UploadBannerState(
                            "클립보드 내용을 입력란에 채웠습니다. '토큰 저장'을 누르세요.",
                            UploadBannerTone.INFO
                        )
                    }
                },
                enabled = !isUploading,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text("클립보드 붙여넣기", color = tokens.textPrimary)
            }
            OutlinedButton(
                onClick = {
                    val copied = copyPlainText(context, "ADB GitHub 토큰 등록 명령", AdbConfigReceiver.ADB_SET_TOKEN_COMMAND_TEMPLATE)
                    banner = if (copied) {
                        UploadBannerState("ADB 토큰 등록 명령을 복사했습니다.", UploadBannerTone.INFO)
                    } else {
                        UploadBannerState("ADB 명령을 복사하지 못했습니다.", UploadBannerTone.ERROR)
                    }
                },
                enabled = !isUploading,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                Text("ADB 등록 명령 복사", color = tokens.textPrimary)
            }
            OutlinedButton(
                onClick = { showAdbQrDialog = true },
                enabled = !isUploading,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                SettingsActionIcon(CockpitVectors.QrCode)
                Text("ADB 등록 QR 보기", color = tokens.textPrimary)
            }
            if (hasSavedToken) {
                OutlinedButton(
                    onClick = {
                        if (isUploading) return@OutlinedButton
                        isUploading = true
                        banner = UploadBannerState("현재 기기 상태와 PIP 로그를 GitHub로 전송 중입니다...", UploadBannerTone.INFO)
                        scope.launch {
                            try {
                                val result = uploadPipDiagnosticIssue(context, savedToken, failureMessage = null)
                                banner = when (result) {
                                    is GitHubIssueUploadResult.Success -> UploadBannerState(
                                        "GitHub 이슈 #${result.issue.number}로 전송했습니다.",
                                        UploadBannerTone.SUCCESS
                                    )
                                    is GitHubIssueUploadResult.Error -> UploadBannerState(
                                        result.message,
                                        UploadBannerTone.ERROR
                                    )
                                }
                            } catch (cancelled: CancellationException) {
                                banner = null
                                throw cancelled
                            } catch (_: Exception) {
                                banner = UploadBannerState("GitHub 전송에 실패했습니다.", UploadBannerTone.ERROR)
                            } finally {
                                isUploading = false
                            }
                        }
                    },
                    enabled = !isUploading,
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                ) {
                    if (isUploading) {
                        CircularProgressIndicator(
                            color = tokens.textPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(tokens.iconSm)
                        )
                        Spacer(modifier = Modifier.width(tokens.space2))
                        Text("전송 중...", color = tokens.textPrimary)
                    } else {
                        Text("지금 상태 로그 바로 전송", color = tokens.textPrimary)
                    }
                }
                Button(
                    onClick = {
                        prefs.setGitHubReportToken("")
                        tokenInput = ""
                        inputError = null
                        banner = UploadBannerState("저장된 GitHub 토큰을 삭제했습니다.", UploadBannerTone.INFO)
                    },
                    enabled = !isUploading,
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.actionDestructive,
                        contentColor = tokens.textOnAction,
                        disabledContainerColor = tokens.surfaceDisabled,
                        disabledContentColor = tokens.textDisabled
                    )
                ) {
                    Text("토큰 삭제")
                }
            }
        }
        banner?.let { UploadStatusCard(it) }
        if (showAdbQrDialog) {
            AdbCommandQrDialog(
                initialPreset = AdbQrPreset.GITHUB_REPORT_TOKEN,
                onDismiss = { showAdbQrDialog = false },
                onCommandCopied = { banner = UploadBannerState(it, UploadBannerTone.INFO) }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GitHubTokenDialog(
    hasExistingToken: Boolean,
    existingMasked: String?,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onSaveToken: (String) -> Unit,
    onDeleteToken: () -> Unit,
    onStatusMessage: (String, Boolean) -> Unit,
    onOpenAdbQr: () -> Unit
) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current
    var tokenInput by remember { mutableStateOf("") }
    var inputError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = tokens.surfaceCard,
        titleContentColor = tokens.textPrimary,
        textContentColor = tokens.textSecondary,
        title = { Text("GitHub 바로 전송 토큰 설정") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(tokens.space2)) {
                Text(
                    text = if (hasExistingToken && existingMasked != null) {
                        "현재 등록된 토큰: $existingMasked"
                    } else {
                        "kinorossiuk/dudufix 저장소에 Issues (Read and write) 권한을 가진 Fine-Grained PAT를 입력하세요."
                    },
                    color = tokens.textSecondary
                )
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = {
                        tokenInput = it
                        inputError = null
                    },
                    label = { Text("GitHub Fine-Grained PAT") },
                    supportingText = {
                        Text(
                            inputError ?: "위치, OBD 주소, 토큰 원문은 전송되지 않습니다.",
                            color = if (inputError != null) tokens.errorText else tokens.textSecondary
                        )
                    },
                    isError = inputError != null,
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                    verticalArrangement = Arrangement.spacedBy(tokens.space2)
                ) {
                    OutlinedButton(onClick = {
                        val clipText = readClipboardText(context)
                        if (clipText.isNullOrBlank()) {
                            inputError = "클립보드가 비어 있습니다."
                        } else {
                            tokenInput = clipText.trim()
                            inputError = null
                        }
                    }) {
                        Text("클립보드 붙여넣기")
                    }
                    OutlinedButton(onClick = {
                        val copied = copyPlainText(context, "ADB GitHub 토큰 등록 명령", AdbConfigReceiver.ADB_SET_TOKEN_COMMAND_TEMPLATE)
                        onStatusMessage(
                            if (copied) "ADB 토큰 등록 명령을 복사했습니다." else "ADB 명령을 복사하지 못했습니다.",
                            !copied
                        )
                    }) {
                        Text("ADB 명령 복사")
                    }
                    OutlinedButton(
                        onClick = onOpenAdbQr,
                        modifier = Modifier.heightIn(min = tokens.controlMd)
                    ) {
                        SettingsActionIcon(CockpitVectors.QrCode)
                        Text("ADB 명령 QR")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normalized = normalizeGitHubToken(tokenInput)
                    if (normalized == null) {
                        inputError = "유효한 GitHub 토큰(공백 없이 20자 이상)을 입력해 주세요."
                    } else {
                        onSaveToken(normalized)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.actionPrimary,
                    contentColor = tokens.textOnAction
                )
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(tokens.space2)) {
                if (hasExistingToken) {
                    Button(
                        onClick = onDeleteToken,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tokens.actionDestructive,
                            contentColor = tokens.textOnAction
                        )
                    ) {
                        Text("토큰 삭제")
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("닫기")
                }
            }
        }
    )
}

@Composable
private fun UploadStatusCard(state: UploadBannerState) {
    val tokens = LocalDsTokens.current
    val (bg, border, iconTint, textColor) = when (state.tone) {
        UploadBannerTone.INFO -> listOf(tokens.infoBg, tokens.infoBorder, tokens.infoIcon, tokens.infoText)
        UploadBannerTone.SUCCESS -> listOf(tokens.successBg, tokens.successBorder, tokens.successIcon, tokens.successText)
        UploadBannerTone.ERROR -> listOf(tokens.errorBg, tokens.errorBorder, tokens.errorIcon, tokens.errorText)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg, RoundedCornerShape(tokens.radiusCard))
            .border(tokens.borderThin, border, RoundedCornerShape(tokens.radiusCard))
            .padding(tokens.space3)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (state.tone == UploadBannerTone.ERROR) {
                CockpitVectors.AlertTriangle
            } else {
                CockpitVectors.Refresh
            },
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(tokens.iconMd)
        )
        Text(
            text = state.message,
            style = MaterialTheme.typography.bodyMedium,
            color = textColor
        )
    }
}

private fun readClipboardText(context: Context): String? = runCatching {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching null
    val clip = clipboard.primaryClip ?: return@runCatching null
    if (clip.itemCount <= 0) return@runCatching null
    clip.getItemAt(0).coerceToText(context)?.toString()
}.getOrNull()

private fun copyPlainText(context: Context, label: String, text: String): Boolean = runCatching {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    true
}.getOrDefault(false)
