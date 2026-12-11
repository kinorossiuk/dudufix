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
import com.dudufix.cockpit.service.SplitScreenOrchestrator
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

/**
 * A diagnostic verdict is meaningful only when the command ran while the
 * freeform session was active and the command's own preconditions were met.
 */
internal fun canJudgeDiagnosticResult(
    inFreeformSession: Boolean,
    preconditionMissing: Boolean
): Boolean = inFreeformSession && !preconditionMissing

/** Runs voice commands directly so launch placement can be checked from a hidden or foreground state. */
@Composable
internal fun DiagnosticTestPanel(prefs: CockpitPreferences) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current
    val scope = rememberCoroutineScope()
    // Use the application context, not the Activity: the real voice command runs
    // from VoiceWakeService and must go through the background-launch check.
    val appContext = context.applicationContext
    val executor = remember(appContext, prefs) { VoiceCommandExecutor(appContext, prefs) }
    val results = remember { mutableStateMapOf<String, String>() }
    val validTests = remember { mutableStateMapOf<String, Boolean>() }

    fun record(case: DiagnosticCase, text: String) {
        results[case.id] = text
        PipDiagnostics.start(false)?.apply {
            record("TC ${case.id} ${case.title}: $text")
            appendToTestReport(context)
        }
    }

    fun sessionText(active: Boolean): String =
        if (active) "자유창 세션 유지" else "자유창 세션 없음"

    Column(verticalArrangement = Arrangement.spacedBy(tokens.space3)) {
        Text("자유창 PIP를 실행한 뒤 검증할 앱을 전체화면으로 열거나 닫습니다.")
        Text("‘${DELAY_SECONDS}초 뒤 실행’을 누르고 알림창을 내리세요. PIP에 속하지 않은 다른 앱으로 이동하면 자유창 세션이 종료되어 이 검증을 할 수 없습니다.")
        Text("자유창 세션이 유지되고 설정이 완료된 실행에서만 통과/실패를 기록할 수 있습니다.")
        for (case in diagnosticCases) {
            Column(verticalArrangement = Arrangement.spacedBy(tokens.space2)) {
                Text("${case.id}. ${case.title}")
                Row(horizontalArrangement = Arrangement.spacedBy(tokens.space2)) {
                    Button(onClick = {
                        val inSession = SplitScreenOrchestrator.isFreeformPipSessionActive()
                        val outcome = executor.executeWithOutcome(case.command)
                        validTests[case.id] = canJudgeDiagnosticResult(inSession, outcome.preconditionMissing)
                        record(
                            case,
                            "실행 → ${outcome.message} (${sessionText(inSession)})" +
                                (if (outcome.preconditionMissing) " · 설정 필요" else "")
                        )
                    }) { Text("실행") }
                    OutlinedButton(onClick = {
                        val sessionAtSchedule = SplitScreenOrchestrator.isFreeformPipSessionActive()
                        validTests[case.id] = false
                        if (!sessionAtSchedule) {
                            record(case, "자유창 PIP 세션이 없어 예약하지 않았습니다. PIP를 먼저 실행하세요.")
                        } else {
                            scope.launch {
                                delay(DELAY_SECONDS * 1000)
                                val sessionAtRun = SplitScreenOrchestrator.isFreeformPipSessionActive()
                                if (!sessionAtRun) {
                                    record(case, "세션이 종료되어 검증하지 않았습니다. 알림창을 내린 상태에서 다시 시도하세요.")
                                    return@launch
                                }
                                val outcome = executor.executeWithOutcome(case.command)
                                validTests[case.id] = canJudgeDiagnosticResult(sessionAtRun, outcome.preconditionMissing)
                                record(
                                    case,
                                    "${DELAY_SECONDS}초 뒤 실행 → ${outcome.message} " +
                                        "(${sessionText(sessionAtRun)})" +
                                        (if (outcome.preconditionMissing) " · 설정 필요" else "")
                                )
                            }
                        }
                    }) { Text("${DELAY_SECONDS}초 뒤 실행") }
                    OutlinedButton(
                        onClick = { record(case, "통과") },
                        enabled = validTests[case.id] == true
                    ) { Text("통과") }
                    OutlinedButton(
                        onClick = { record(case, "실패") },
                        enabled = validTests[case.id] == true
                    ) { Text("실패") }
                }
                if (validTests[case.id] != true) {
                    Text(
                        "자유창 세션이 유지되고 설정이 완료된 실행 후에만 판정할 수 있습니다.",
                        color = tokens.textSecondary
                    )
                }
                results[case.id]?.let { Text(it) }
            }
        }
        PipDiagnosticsExportButton()
    }
}
