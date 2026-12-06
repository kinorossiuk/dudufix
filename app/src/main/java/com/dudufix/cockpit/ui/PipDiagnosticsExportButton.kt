package com.dudufix.cockpit.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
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
import androidx.core.content.FileProvider
import com.dudufix.cockpit.service.PipDiagnostics
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val PIP_LOG_FILENAME = "dudufix-pip.txt"
private const val EXPORTED_LOG_RETENTION_MILLIS = 24 * 60 * 60 * 1000L
private const val ANDROID_BLUETOOTH_PACKAGE = "com.android.bluetooth"

@Composable
internal fun PipDiagnosticsExportButton() {
    val context = LocalContext.current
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

    Column {
        OutlinedButton(onClick = {
            report = PipDiagnostics.export(context)
            showDialog = report != null
            status = if (showDialog) null else "아직 기록된 배치가 없습니다. 듀얼 PIP를 실행한 뒤 다시 열어 주세요."
        }) {
            Text("PIP 진단 로그 내보내기")
        }
        status?.let { Text(it, color = LocalDsTokens.current.textSecondary) }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("PIP 진단 로그 내보내기") },
            text = { Text("최근 PIP 실행 요청과 창 배치 결과를 저장하거나 공유할 수 있습니다.") },
            confirmButton = {
                TextButton(onClick = {
                    showDialog = false
                    val text = report ?: PipDiagnostics.export(context)
                    if (text == null) {
                        status = "보낼 진단 로그가 없습니다."
                    } else {
                        scope.launch {
                            val sendFile = withContext(Dispatchers.IO) {
                                runCatching { createLogFileShareIntent(context, text) }.getOrNull()
                            }
                            if (sendFile == null) {
                                status = "보낼 로그 파일을 만들지 못했습니다."
                            } else if (runCatching {
                                    context.startActivity(Intent(sendFile).setPackage(ANDROID_BLUETOOTH_PACKAGE))
                                }.isSuccess
                            ) {
                                status = null
                            } else {
                                status = runCatching {
                                    context.startActivity(Intent.createChooser(sendFile, "진단 로그 파일 공유"))
                                    "파일 공유 화면에서 블루투스를 선택해 주세요."
                                }.getOrElse { "파일 공유 화면을 열지 못했습니다." }
                            }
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
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Dudufix PIP 진단 로그")
                            putExtra(Intent.EXTRA_TEXT, report ?: PipDiagnostics.export(context))
                        }
                        runCatching { context.startActivity(Intent.createChooser(share, null)) }
                            .onFailure { status = "공유 화면을 열지 못했습니다." }
                    }) { Text("텍스트 공유") }
                }
            }
        )
    }
}

private fun createLogFileShareIntent(context: Context, text: String): Intent {
    val folder = File(context.cacheDir, "pip-diagnostic-exports").apply { mkdirs() }
    val cutoff = System.currentTimeMillis() - EXPORTED_LOG_RETENTION_MILLIS
    folder.listFiles { file -> file.isFile && file.lastModified() < cutoff }
        ?.forEach { it.delete() }
    val file = File.createTempFile("dudufix-pip-", ".txt", folder)
    file.writeText(text, Charsets.UTF_8)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file, PIP_LOG_FILENAME)
    return Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(PIP_LOG_FILENAME, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
