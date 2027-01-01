package com.dudufix.cockpit.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.domain.ota.OtaUpdater
import com.dudufix.cockpit.domain.voice.HomeCoordinates
import com.dudufix.cockpit.domain.voice.KoreanVoiceRecognizer
import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.VoiceCommandExecutor
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics
import com.dudufix.cockpit.domain.voice.VoiceHistory
import com.dudufix.cockpit.domain.voice.VoiceMap
import com.dudufix.cockpit.domain.voice.VoiceTestResult
import com.dudufix.cockpit.domain.voice.cueProblem
import com.dudufix.cockpit.service.VoiceWakeService
import com.dudufix.cockpit.service.VoiceAudioWindow
import com.dudufix.cockpit.service.playReadyTone
import com.dudufix.cockpit.service.playVolumePrompt
import com.dudufix.cockpit.ui.icons.CockpitVectors
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LegacyVoiceNotice() {
    val context = LocalContext.current
    val installed = remember(context) {
        OtaUpdater.installedVersionInfo(context, OtaUpdater.LEGACY_VOICE_PACKAGE).first > 0
    }
    if (installed) {
        Text(
            "구형 ‘Dudufix 음성’이 따로 설치돼 있습니다. 중복 실행을 막으려면 구형 앱의 호출 대기와 PIP·HUD를 꺼 주세요. 이전 이력은 구형 앱에 남습니다.",
            style = MaterialTheme.typography.bodyMedium,
            color = LocalDsTokens.current.warningText
        )
    }
}

@Composable
internal fun VoiceSettingsPanel(prefs: CockpitPreferences) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val tokens = LocalDsTokens.current
    val recognizer = remember(context) { KoreanVoiceRecognizer(context.assets) }
    val executor = remember(context, prefs) { VoiceCommandExecutor(context, prefs) }
    var coordinates by remember(prefs) { mutableStateOf("") }
    var homeStatus by remember { mutableStateOf("") }
    var savingHome by remember { mutableStateOf(false) }
    var response by remember { mutableStateOf("마이크를 누르고 말씀한 뒤 ‘말하기 완료’를 누르세요.") }
    var capture by remember { mutableStateOf<Job?>(null) }
    var finishRecording by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    val wake by VoiceWakeService.status.collectAsStateWithLifecycle()
    var enableWakeWhenGranted by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(prefs) {
        coordinates = withContext(Dispatchers.IO) { prefs.loadHomeCoordinates() }
    }

    LaunchedEffect(wake.enabled) {
        if (wake.enabled) capture?.cancel()
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) capture?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    DisposableEffect(recognizer) {
        onDispose {
            CoroutineScope(Dispatchers.IO).launch { recognizer.close() }
        }
    }

    val startListening: () -> Unit = {
        if (capture == null && !wake.enabled) {
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val commandAudio = VoiceAudioWindow(context)
                var cueWarning: String? = null
                suspend fun listen(): VoiceTestResult {
                    val completion = CompletableDeferred<Unit>()
                    return recognizer.listen(
                        isComplete = { completion.isCompleted },
                        onListening = { source ->
                            commandAudio.ensureQuiet()
                            finishRecording = completion
                            response = "지금 말씀하세요. · ${cueWarning ?: "$source 입력 대기"}"
                        },
                        onInputDetected = {
                            response = "마이크 입력이 감지됐습니다. 말한 뒤 ‘말하기 완료’를 누르세요."
                        },
                        onDecoding = {
                            commandAudio.finishInput()
                            finishRecording = null
                            response = "명령을 인식하는 중입니다."
                        }
                    )
                }
                try {
                    response = "마이크를 여는 중입니다."
                    commandAudio.begin()
                    var result = listen()
                    if (result is VoiceTestResult.Recognized && VoiceCommand.parse(result.text) == VoiceCommand.Wake) {
                        response = "네, 말씀하세요."
                        cueWarning = cueProblem(playReadyTone(context, commandAudio.begin()))
                        delay(60L)
                        result = listen()
                    }
                    var command = (result as? VoiceTestResult.Recognized)?.let { VoiceCommand.parse(it.text) }
                    val asking = command == VoiceCommand.AskVolume
                    if (asking) {
                        response = VoiceCommand.VOLUME_PROMPT
                        cueWarning = cueProblem(playVolumePrompt(context, commandAudio.begin())) ?: VoiceCommand.VOLUME_PROMPT
                        result = listen()
                        command = (result as? VoiceTestResult.Recognized)?.let { VoiceCommand.parseVolumeReply(it.text) }
                    }
                    commandAudio.end(command)
                    response = when (result) {
                        VoiceTestResult.InputSilenced -> "Android가 마이크 입력을 차단했습니다. 통화나 다른 음성 앱을 종료한 뒤 다시 시도하세요."
                        VoiceTestResult.NoMicrophoneSignal -> "마이크에서 입력 신호가 들어오지 않았습니다. 헤드유닛의 마이크 연결을 확인해 주세요."
                        VoiceTestResult.TimedOut -> "음성 입력 시간이 끝났습니다. 다시 말한 뒤 ‘말하기 완료’를 눌러 주세요."
                        VoiceTestResult.NoRecognizedSpeech -> "마이크 입력은 들어왔지만 음성을 인식하지 못했습니다. 가까이에서 다시 말해 주세요."
                        is VoiceTestResult.Recognized -> {
                            val feedback = command?.let {
                                withContext(Dispatchers.IO) { executor.execute(it) }
                            } ?: if (asking) "볼륨을 바꾸지 않았어요." else "등록된 명령을 찾지 못했습니다."
                            "‘${result.text.take(60)}’ · $feedback"
                        }
                    }
                } catch (cancelled: CancellationException) {
                    response = "음성 입력을 취소했습니다."
                    throw cancelled
                } catch (_: SecurityException) {
                    response = "마이크 권한을 허용해 주세요."
                } catch (_: LinkageError) {
                    response = "이 기기에서 음성 인식 라이브러리를 열 수 없습니다."
                } catch (_: Exception) {
                    response = "음성 인식을 시작할 수 없습니다. 마이크 연결을 확인해 주세요."
                } finally {
                    commandAudio.end(allowResume = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
                    finishRecording = null
                    capture = null
                }
            }
            capture = job
            job.start()
        }
    }

    val microphonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed && enableWakeWhenGranted) VoiceWakeService.setEnabled(context, true)
        else if (allowed) startListening()
        else {
            if (enableWakeWhenGranted) VoiceDiagnostics.forTrial(context)?.event(VoiceDiagnostics.Event.PERMISSION_DENIED)
            response = "마이크 권한을 허용해 주세요."
        }
        enableWakeWhenGranted = false
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("${VoiceCommand.WAKE_LABEL} 호출 대기", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary,
            modifier = Modifier.clickable(enabled = wake.canTap, onClickLabel = "음성 명령 시작") {
                VoiceWakeService.requestManualWake()
            })
        Switch(
            modifier = Modifier.semantics { contentDescription = "${VoiceCommand.WAKE_LABEL} 호출 대기" },
            checked = wake.enabled,
            enabled = capture == null,
            onCheckedChange = { enabled ->
                if (!enabled || ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    VoiceWakeService.setEnabled(context, enabled)
                } else {
                    enableWakeWhenGranted = true
                    microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        )
    }
    LegacyVoiceNotice()
    VoiceGuideEntry(wake.enabled)
    if (wake.enabled) {
        Text(wake.message, color = tokens.textPrimary, modifier = Modifier
            .clickable(enabled = wake.canTap, onClickLabel = "음성 명령 시작") { VoiceWakeService.requestManualWake() }
            .semantics { liveRegion = LiveRegionMode.Polite })
        Text("상단의 호출어를 눌러도 시작됩니다. 음악이 잠시 멈추고 ‘지금 말씀하세요’가 뜨면 말하세요. 미디어가 음소거된 상태에서는 안내음과 질문이 들리지 않습니다.", color = tokens.textSecondary)
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(tokens.space2)) {
            val completion = finishRecording
            val primaryBtnColors = ButtonDefaults.buttonColors(
                containerColor = tokens.actionPrimary,
                contentColor = tokens.textOnAction
            )
            when {
                completion != null -> Button(
                    onClick = { completion.complete(Unit) },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    colors = primaryBtnColors
                ) { Text("말하기 완료") }
                capture == null -> Button(
                    onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            startListening()
                        } else {
                            enableWakeWhenGranted = false
                            microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    colors = primaryBtnColors
                ) {
                    SettingsActionIcon(CockpitVectors.Microphone)
                    Text("마이크 테스트")
                }
            }
            if (capture != null) {
                OutlinedButton(
                    onClick = { capture?.cancel() },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                ) {
                    Text("취소", color = tokens.textPrimary)
                }
            }
        }
        if (wake.isError) {
            Text(
                wake.message,
                color = tokens.errorText,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        Text(
            response.take(180),
            color = tokens.textSecondary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
    }

    if (BuildConfig.VOICE_TRIAL) VoiceHistoryPanel(prefs)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(tokens.space2),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = coordinates,
            onValueChange = { coordinates = it; homeStatus = "" },
            label = { Text("집 좌표") },
            placeholder = { Text("위도, 경도") },
            modifier = Modifier.weight(1f),
            singleLine = true
        )
        OutlinedButton(
            onClick = {
                if (savingHome) return@OutlinedButton
                val candidate = coordinates
                val home = HomeCoordinates.parse(candidate)
                val map = VoiceMap.from(prefs.load())
                when {
                    candidate.isNotBlank() && home == null ->
                        homeStatus = "위도와 경도를 쉼표로 구분해 입력해 주세요."
                    home != null && map?.supports(home) == false ->
                        homeStatus = "네이버지도가 지원하는 범위의 집 좌표를 저장해 주세요."
                    else -> {
                        savingHome = true
                        scope.launch {
                            try {
                                val saved = withContext(Dispatchers.IO) { prefs.setHomeCoordinates(candidate) }
                                homeStatus = when {
                                    !saved -> "집 좌표를 저장하지 못했습니다. 다시 시도해 주세요."
                                    candidate.isBlank() -> "저장한 집 좌표를 지웠습니다."
                                    else -> "집 좌표를 저장했습니다."
                                }
                            } finally {
                                savingHome = false
                            }
                        }
                    }
                }
            },
            enabled = !savingHome,
            modifier = Modifier.heightIn(min = tokens.controlMd),
            border = BorderStroke(tokens.borderThin, tokens.borderStrong)
        ) {
            Text("저장", color = tokens.textPrimary)
        }
    }
    if (homeStatus.isNotEmpty()) {
        Text(
            homeStatus,
            color = tokens.textSecondary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
}

@Composable
private fun VoiceHistoryPanel(prefs: CockpitPreferences) {
    val tokens = LocalDsTokens.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val writeFailed by VoiceHistory.writeFailed.collectAsStateWithLifecycle()
    var saveText by remember(prefs) { mutableStateOf(prefs.isVoiceTextEnabled()) }
    var confirmClear by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/tab-separated-values")) { uri ->
        if (uri != null) scope.launch {
            status = try {
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                        VoiceHistory.export(context.applicationContext, it)
                    }
                }
                "음성 진단 이력을 저장했습니다."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "이력을 저장하지 못했습니다. 저장 공간을 확인해 주세요."
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text("인식한 문장 저장", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
        Switch(checked = saveText, modifier = Modifier.semantics { contentDescription = "인식한 문장 저장" },
            onCheckedChange = {
                prefs.setVoiceTextEnabled(it)
                VoiceDiagnostics.invalidatePendingText()
                saveText = it
            })
    }
    Text("호출 후보, 명령과 음량 답변을 받아쓴 글자만 이 기기에 최대 512 KiB 보관합니다. 주변 대화가 일부 포함될 수 있습니다. " +
        "녹음 파일을 만들거나 자동 전송하지 않습니다. 승인된 ADB 연결에서 별도로 읽을 수 있습니다.",
        color = tokens.textSecondary)
    OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.heightIn(min = tokens.controlMd)) {
        Text("저장한 문장 지우기")
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("저장한 문장을 지울까요?") },
        text = { Text("호출 점수와 처리 결과는 유지됩니다. 문장 저장을 켜 두면 다음 호출부터 다시 기록합니다.") },
        confirmButton = {
            Button(onClick = {
                confirmClear = false
                scope.launch {
                    status = try {
                        VoiceHistory.clearTranscripts(context.applicationContext)
                        "저장한 문장을 지웠습니다."
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        "저장한 문장을 지우지 못했습니다."
                    }
                }
            }) { Text("지우기") }
        },
        dismissButton = { OutlinedButton(onClick = { confirmClear = false }) { Text("취소") } }
    )
    Text("일반 음성 이력에는 감지 시각과 점수, 명령 종류와 결과가 남습니다. 아래 파일에는 인식한 문장이 포함되지 않습니다.",
        color = tokens.textSecondary)
    if (writeFailed) Text("일부 음성 이력을 저장하지 못했습니다. 기기 저장 공간을 확인해 주세요.", color = tokens.errorText)
    OutlinedButton(onClick = {
        runCatching { save.launch("dudufix-voice.tsv") }
            .onFailure { status = "파일 저장 화면을 열 수 없습니다." }
    }, modifier = Modifier.heightIn(min = tokens.controlMd)) {
        Text("음성 이력 내보내기")
    }
    if (status.isNotEmpty()) Text(status, color = tokens.textSecondary)
}
