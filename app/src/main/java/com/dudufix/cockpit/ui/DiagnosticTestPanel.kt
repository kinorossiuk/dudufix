package com.dudufix.cockpit.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.VoiceCommandExecutor
import com.dudufix.cockpit.service.PipDiagnostics
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private class DiagnosticCase(val id: String, val title: String, val command: VoiceCommand)

private val diagnosticCases = listOf(
    DiagnosticCase("TC1", "음악 재생 (유튜브 뮤직)", VoiceCommand.Music.PLAY),
    DiagnosticCase("TC2", "집으로 길안내", VoiceCommand.NavigateHome),
    DiagnosticCase("TC3", "음악 일시정지", VoiceCommand.Music.PAUSE),
    DiagnosticCase("TC4", "볼륨 조회", VoiceCommand.GetVolume)
)

private const val DELAY_SECONDS = 5L

/** Runs voice commands directly so launch placement can be checked from a hidden or foreground state. */
@Composable
internal fun DiagnosticTestPanel(prefs: CockpitPreferences) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current
    val scope = rememberCoroutineScope()
    val executor = remember(context, prefs) { VoiceCommandExecutor(context, prefs) }
    val results = remember { mutableStateMapOf<String, String>() }

    fun record(case: DiagnosticCase, text: String) {
        results[case.id] = text
        PipDiagnostics.start(false)?.apply {
            record("TC ${case.id} ${case.title}: $text")
            save(context)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(tokens.space3)) {
        Text("자유창 PIP를 실행한 뒤 ‘${DELAY_SECONDS}초 뒤 실행’을 누르고 다른 앱으로 이동하면 백그라운드 상태를 시험할 수 있습니다. 실행 후 통과/실패를 눌러 기록하세요.")
        for (case in diagnosticCases) {
            Column(verticalArrangement = Arrangement.spacedBy(tokens.space2)) {
                Text("${case.id}. ${case.title}")
                Row(horizontalArrangement = Arrangement.spacedBy(tokens.space2)) {
                    Button(onClick = { record(case, "실행 → ${executor.execute(case.command)}") }) { Text("실행") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            delay(DELAY_SECONDS * 1000)
                            record(case, "${DELAY_SECONDS}초 뒤 실행 → ${executor.execute(case.command)}")
                        }
                    }) { Text("${DELAY_SECONDS}초 뒤 실행") }
                    OutlinedButton(onClick = { record(case, "통과") }) { Text("통과") }
                    OutlinedButton(onClick = { record(case, "실패") }) { Text("실패") }
                }
                results[case.id]?.let { Text(it) }
            }
        }
        PipDiagnosticsExportButton()
    }
}
