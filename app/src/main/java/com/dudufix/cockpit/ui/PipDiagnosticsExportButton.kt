package com.dudufix.cockpit.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dudufix.cockpit.service.PipDiagnostics
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PIP_LOG_FILENAME = "dudufix-pip.txt"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PipDiagnosticsExportButton(failureMessage: String? = null) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<String?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var showDialog by rememberSaveable { mutableStateOf(false) }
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
                status = if (saved) "PIP 진단 로그를 저장했습니다." else "로그 파일을 저장하지 못했습니다."
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(tokens.space2)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(tokens.space2)) {
            Button(onClick = {
                val issueReport = PipDiagnostics.reportForIssue(context, failureScreen = failureMessage != null)
                val issueUrl = buildPipGitHubIssueUrl(issueReport, failureMessage)
                status = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(issueUrl)))
                }.exceptionOrNull()?.let { "GitHub 이슈 작성 화면을 열 수 없습니다." }
            }) {
                Text("GitHub에 보내기")
            }
            OutlinedButton(onClick = {
                report = PipDiagnostics.export(context)
                showDialog = report != null
                status = if (showDialog) null else "아직 기록된 배치나 진단 TC가 없습니다. 듀얼 PIP를 실행한 뒤 다시 열어 주세요."
            }) {
                Text("PIP 진단 로그 내보내기")
            }
        }
        status?.let { Text(it, color = tokens.textSecondary) }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("PIP 진단 로그 내보내기") },
            text = { Text("최근 PIP 실행 요청, 창 배치 결과와 진단 TC 기록을 저장하거나 공유할 수 있습니다.") },
            confirmButton = {
                TextButton(onClick = {
                    showDialog = false
                    val text = report ?: PipDiagnostics.export(context)
                    if (text == null) {
                        status = "보낼 진단 로그가 없습니다."
                    } else {
                        scope.launch {
                            status = shareTextFileOverBluetooth(context, PIP_LOG_FILENAME, text)
                        }
                    }
                }) { Text("블루투스로 보내기") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showDialog = false
                        runCatching { saveDocument.launch(PIP_LOG_FILENAME) }
                            .onFailure { status = "파일 저장 화면을 열 수 없습니다." }
                    }) { Text("파일 저장") }
                    TextButton(onClick = {
                        showDialog = false
                        val text = report ?: PipDiagnostics.export(context)
                        if (text == null) {
                            status = "보낼 진단 로그가 없습니다."
                        } else {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "Dudufix PIP 진단 로그")
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            runCatching { context.startActivity(Intent.createChooser(share, null)) }
                                .onFailure { status = "공유 화면을 열지 못했습니다." }
                        }
                    }) { Text("텍스트 공유") }
                }
            }
        )
    }
}
