package com.dudufix.cockpit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.VoiceExample
import com.dudufix.cockpit.domain.voice.VoiceGuide
import com.dudufix.cockpit.domain.voice.VoiceGuideIndex
import com.dudufix.cockpit.domain.voice.VoiceHistory
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val wakeTime = DateTimeFormatter.ofPattern("MM.dd HH:mm:ss", Locale.KOREA)
    .withZone(ZoneId.of("Asia/Seoul"))

@Composable
internal fun VoiceGuideEntry(wakeEnabled: Boolean, modifier: Modifier = Modifier) {
    val tokens = LocalDsTokens.current
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val guide by VoiceHistory.guide.collectAsStateWithLifecycle()
    LaunchedEffect(context) { VoiceHistory.loadGuide(context) }
    Row(
        modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(tokens.space4)
    ) {
        Button(onClick = { expanded = true }, modifier = Modifier.heightIn(min = tokens.controlMd)) {
            Text("명령어 가이드")
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (BuildConfig.VOICE_TRIAL) {
                val last = guide.recent
                val recent = if (last == null) "아직 감지된 자동 호출이 없습니다." else {
                    listOfNotNull(
                        "마지막 호출  ${wakeTime.format(last.at)} KST",
                        last.cue, last.command?.usageLabel, last.result
                    ).joinToString("  ·  ")
                }
                Text(recent, style = MaterialTheme.typography.bodyMedium, color = tokens.textPrimary)
                if (guide.frequent.isNotEmpty()) FrequentCommands(guide)
            }
            if (guide.frequent.isEmpty()) {
                val hint = if (wakeEnabled) "“${VoiceCommand.WAKE_WORD}” → 안내음 두 번 → “미디어 볼륨”"
                    else "자동으로 부르려면 위의 ‘${VoiceCommand.WAKE_WORD} 호출 대기’를 켜세요."
                Text(hint,
                    style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
            }
        }
    }
    if (expanded) CommandGuideDialog(guide) { expanded = false }
}

@Composable
private fun FrequentCommands(guide: VoiceGuide) {
    val items = guide.frequent.joinToString("   ·   ") { "${it.example.usageLabel} ${it.count}회" }
    Text("자주 쓰는 명령어    $items", color = LocalDsTokens.current.successText,
        style = MaterialTheme.typography.titleSmall)
}

private data class CommandGroup(val title: String, val examples: List<VoiceExample>, val tip: String)

private val groups = listOf(
    CommandGroup("음량", listOf(VoiceExample.VOLUME, VoiceExample.LEVEL, VoiceExample.UP, VoiceExample.DOWN),
        "‘미디어 볼륨’은 조회만 합니다. 0~100 사이 숫자로 바꾼 뒤 표시된 음량을 확인하세요."),
    CommandGroup("유튜브 뮤직", listOf(VoiceExample.PLAY, VoiceExample.PAUSE, VoiceExample.NEXT, VoiceExample.PREVIOUS),
        "앱·권한에서 유튜브 뮤직 제어 권한을 허용하세요. ‘음악 멈춰’로도 일시정지할 수 있습니다."),
    CommandGroup("길안내", listOf(VoiceExample.HOME),
        "목적지는 집만 지원합니다. 음성 설정에 집 좌표를 저장하고 좌우 앱에 네이버지도나 Google 지도를 지정하세요.")
)

@Composable
private fun CommandGuideDialog(guide: VoiceGuide, dismiss: () -> Unit) {
    val tokens = LocalDsTokens.current
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(16.dp).widthIn(max = 940.dp).fillMaxWidth(),
            color = tokens.surfaceCard, shape = RoundedCornerShape(20.dp)
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("음성 명령어 가이드", modifier = Modifier.weight(1f), color = tokens.textPrimary,
                        style = MaterialTheme.typography.headlineSmall)
                    Button(onClick = dismiss, modifier = Modifier.widthIn(min = 92.dp).heightIn(min = 48.dp)) {
                        Text("닫기")
                    }
                }
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text("“${VoiceCommand.WAKE_WORD}”라고 부르세요. 안내음이 두 번 울리고 초록색 ‘지금 말씀하세요’가 뜨면 명령 한 가지를 말하세요.",
                        style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
                    if (guide.frequent.isNotEmpty()) FrequentCommands(guide)
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        if (maxWidth >= 680.dp) {
                            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                groups.forEach { CommandCard(it, Modifier.weight(1f).fillMaxHeight()) }
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                groups.forEach { CommandCard(it, Modifier.fillMaxWidth()) }
                            }
                        }
                    }
                    if (BuildConfig.VOICE_TRIAL) {
                        Text("최근 자동 호출로 처리하거나 앱에 전달한 명령 ${VoiceGuideIndex.WINDOW}건 중 두 번 이상 사용한 명령을 최대 3개까지 보여줍니다.",
                            color = tokens.textSecondary, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandCard(group: CommandGroup, modifier: Modifier) {
    val tokens = LocalDsTokens.current
    Column(
        modifier.background(tokens.surfaceRaised, RoundedCornerShape(14.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        Text(group.title, color = tokens.textLink, style = MaterialTheme.typography.titleMedium)
        group.examples.forEach {
            Text("“${it.phrase}”", style = MaterialTheme.typography.titleMedium, color = tokens.textPrimary)
        }
        Text(group.tip, style = MaterialTheme.typography.bodyMedium, color = tokens.textSecondary)
    }
}
