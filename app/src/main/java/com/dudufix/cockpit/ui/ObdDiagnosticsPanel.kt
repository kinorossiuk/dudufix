package com.dudufix.cockpit.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dudufix.cockpit.domain.obd.ObdCoolantManager
import com.dudufix.cockpit.domain.obd.ObdDiagnosticState
import com.dudufix.cockpit.ui.theme.LocalDsTokens

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ObdDiagnosticsPanel(canDiagnose: Boolean) {
    val tokens = LocalDsTokens.current
    val state by ObdCoolantManager.diagnosis.collectAsStateWithLifecycle()
    val result = state as? ObdDiagnosticState.Result
    val busy = state == ObdDiagnosticState.Reading || state == ObdDiagnosticState.Clearing
    var confirmClear by remember(result, canDiagnose) { mutableStateOf(false) }

    val status = when (val current = state) {
        ObdDiagnosticState.Idle -> if (canDiagnose) {
            "차량에 저장된 표준 OBD 고장코드를 조회합니다."
        } else {
            "차량 OBD 어댑터에 연결한 뒤 조회하세요."
        }
        ObdDiagnosticState.Reading -> "고장코드 조회 중…"
        ObdDiagnosticState.Clearing -> "고장코드 소거 및 재조회 중…"
        is ObdDiagnosticState.Message -> current.text
        is ObdDiagnosticState.Result -> when {
            current.afterClear && current.codes.isEmpty() -> "소거 후 조회에서 저장된 코드가 없습니다."
            current.afterClear -> "소거 후 재조회된 코드 ${current.codes.size}개"
            current.codes.isEmpty() -> "저장된 고장코드가 없습니다."
            else -> "저장된 고장코드 ${current.codes.size}개"
        }
    }
    Text(
        status,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = if ((state as? ObdDiagnosticState.Message)?.isError == true) tokens.errorText else tokens.textSecondary
    )
    if (!result?.codes.isNullOrEmpty()) {
        SelectionContainer {
            Text(
                result.codes.joinToString(" · "),
                style = MaterialTheme.typography.titleMedium,
                color = tokens.textPrimary
            )
        }
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
        verticalArrangement = Arrangement.spacedBy(tokens.space2)
    ) {
        Button(
            onClick = { ObdCoolantManager.requestDiagnosis() },
            enabled = canDiagnose && !busy,
            modifier = Modifier.heightIn(min = tokens.controlMd),
            colors = ButtonDefaults.buttonColors(containerColor = tokens.actionPrimary, contentColor = tokens.textOnAction)
        ) {
            Text("고장코드 조회")
        }
        Button(
            onClick = { confirmClear = true },
            enabled = canDiagnose && !result?.codes.isNullOrEmpty(),
            modifier = Modifier.heightIn(min = tokens.controlMd),
            colors = ButtonDefaults.buttonColors(
                containerColor = tokens.actionDestructive,
                contentColor = tokens.textOnAction,
                disabledContainerColor = tokens.surfaceDisabled,
                disabledContentColor = tokens.textDisabled
            )
        ) {
            Text("고장코드 소거")
        }
    }
    if (confirmClear && canDiagnose && result != null) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = tokens.surfaceCard,
            titleContentColor = tokens.textPrimary,
            textContentColor = tokens.textSecondary,
            title = { Text("고장코드를 소거할까요?") },
            text = {
                Text("차량을 정차한 상태에서 진행하세요. 소거하면 고장 발생 당시 기록과 배출가스 점검 준비 상태도 초기화될 수 있습니다.")
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { confirmClear = false },
                    border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                ) {
                    Text("취소", color = tokens.textPrimary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClear = false
                        ObdCoolantManager.requestDiagnosis(clearResult = result)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.actionDestructive,
                        contentColor = tokens.textOnAction
                    )
                ) {
                    Text("소거 확인")
                }
            }
        )
    }
}
