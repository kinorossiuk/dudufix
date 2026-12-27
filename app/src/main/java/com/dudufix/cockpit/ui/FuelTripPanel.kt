package com.dudufix.cockpit.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.domain.obd.EcoDrive
import com.dudufix.cockpit.domain.obd.FuelCalibration
import com.dudufix.cockpit.domain.obd.FuelSignal
import com.dudufix.cockpit.domain.obd.FuelTripPoller
import com.dudufix.cockpit.domain.obd.FuelTripState
import com.dudufix.cockpit.domain.obd.FuelTripTotals
import com.dudufix.cockpit.domain.obd.ObdCoolantManager
import com.dudufix.cockpit.domain.obd.TripReading
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val TRIP_RESET_TITLE = "트립을 초기화할까요?"
internal const val TRIP_RESET_DONE = "새 트립을 시작했습니다."
private val startFormat = DateTimeFormatter.ofPattern("MM.dd HH:mm", Locale.KOREA)
    .withZone(ZoneId.of("Asia/Seoul"))

internal fun FuelTripTotals.averageText(): String {
    val value = averageKmPerLiter ?: return "-- km/L"
    return (if (estimated) "≈" else "") + String.format(Locale.US, "%.1f km/L", value)
}

internal fun FuelTripTotals.summary(): String = String.format(
    Locale.US, "주행거리 %.1f km  ·  사용 연료 %.2f L", shownKm, shownLiters
)

internal fun FuelTripTotals.resetMessage(gasoline: Boolean): String = buildString {
    if (started) {
        append("평균연비 ${averageText()}\n${summary()}\n\n")
        append("기존 트립 기록을 지웁니다. ")
    }
    append("확인을 누른 시점부터 거리와 연료 사용량을 새로 누적합니다.")
    if (calibration != null) append(" 저장된 보정값은 유지합니다.")
    if (method != null && distanceKm >= FuelCalibration.MIN_KM && fuelLiters >= FuelCalibration.MIN_LITERS) {
        append("\n\n가득 주유량으로 보정하려면 취소 후 설정 → OBD → 가득 주유 보정을 선택하세요.")
    }
    if (gasoline) append("\n\n연료 유량이 없으면 휘발유 기준으로 추정합니다(≈).")
}

internal fun FuelTripState.statusText(engineCc: Int): String {
    if (!totals.started) return "주유 후 연비 수치를 눌러 트립을 시작하세요."
    return when (val last = reading) {
        TripReading.Pause.WAITING -> "OBD 연결을 기다리고 있습니다."
        TripReading.Pause.ENGINE_OFF -> "엔진 정지 · 시동이 걸리면 이어서 측정합니다."
        TripReading.Pause.NO_RPM -> "엔진 회전수 응답 대기 중 · 측정 일시 정지"
        TripReading.Pause.NO_SPEED -> "차속 응답 대기 중 · 측정 일시 정지"
        TripReading.Pause.NO_FUEL -> "연료 유량을 받지 못해 측정을 멈췄습니다."
        TripReading.Pause.NO_AIRFLOW -> if (engineCc == 0) {
            "연료 유량과 흡입 공기량을 받지 못했습니다. 연비 계산 설정에서 배기량을 입력하면 흡기압으로 추정합니다."
        } else "흡입 공기량 응답 대기 중 · 측정 일시 정지"
        TripReading.Pause.NO_PRESSURE -> "흡기압 또는 흡기 온도 응답 대기 중 · 측정 일시 정지"
        TripReading.Pause.INCOMPLETE -> "OBD 응답 대기 중 · 누락된 구간은 합산하지 않습니다."
        is TripReading.Running -> when (last.source) {
            TripReading.Source.FUEL_RATE -> "측정 중 · 차량 연료 유량"
            TripReading.Source.AIR_FLOW -> "측정 중 · 흡입 공기량으로 추정(≈)"
            TripReading.Source.MANIFOLD -> "측정 중 · 흡기압과 ${last.engineCc} cc 기반 추정(≈)"
        } + (last.commandedLambda?.let { String.format(Locale.US, " · 목표 람다 %.2f 반영", it) } ?: "")
    }
}

internal fun EcoDrive.description(target: Int): String {
    val message = when (phase) {
        EcoDrive.Phase.WAITING -> "주행 데이터 대기 중"
        EcoDrive.Phase.STOPPED -> "정차 중 · 공회전 연료 포함"
        EcoDrive.Phase.SLOW -> "저속 주행 · ${EcoDrive.MIN_SPEED_KPH} km/h부터 판정"
        EcoDrive.Phase.SAMPLING -> "최근 주행 계산 중"
        EcoDrive.Phase.NO_FLOW -> "최근 연료 유량 0 · 판정 보류"
        EcoDrive.Phase.NORMAL, EcoDrive.Phase.ECO -> String.format(Locale.US, "최근 %.1f km/L", kmPerLiter)
    }
    return "$message  ·  ECO 목표 $target km/L"
}

@Composable
private fun RecentDriveBadge(eco: EcoDrive) {
    val night = LocalDsTokens.current.surfaceCard.luminance() < 0.5f
    if (eco.badge != null) AndroidView(factory = { EcoBadge(it) }) { it.bind(eco, night) }
}

@Composable
internal fun FuelTripValue(gasoline: Boolean, prominent: Boolean = false) {
    val tokens = LocalDsTokens.current
    val context = LocalContext.current
    val state by ObdCoolantManager.fuelTrip.collectAsStateWithLifecycle()
    val average = state.totals.averageText()
    var confirmation by remember { mutableStateOf<FuelTripTotals?>(null) }
    val appearance = if (prominent) {
        Modifier.background(tokens.selectedBg, RoundedCornerShape(10.dp)).padding(horizontal = 16.dp)
    } else Modifier
    Row(
        horizontalArrangement = Arrangement.spacedBy(tokens.space2, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!prominent) RecentDriveBadge(state.eco)
        Box(
            modifier = Modifier
                .heightIn(min = if (prominent) 56.dp else tokens.controlMd)
                .widthIn(min = 72.dp)
                .clickable(role = Role.Button, onClickLabel = "트립 초기화") { confirmation = state.totals }
                .semantics { contentDescription = "평균연비 $average" }
                .then(appearance),
            contentAlignment = Alignment.Center
        ) {
            Text(
                average, maxLines = 1,
                style = if (prominent) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleSmall,
                color = tokens.textPrimary
            )
        }
    }
    confirmation?.let { before ->
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { confirmation = null }
        AlertDialog(
            onDismissRequest = { confirmation = null },
            containerColor = tokens.surfaceCard,
            titleContentColor = tokens.textPrimary,
            textContentColor = tokens.textSecondary,
            title = { Text(TRIP_RESET_TITLE) },
            text = { Text(before.resetMessage(gasoline)) },
            dismissButton = {
                OutlinedButton(
                    onClick = { confirmation = null },
                    modifier = Modifier.widthIn(min = 96.dp).heightIn(min = 48.dp)
                ) { Text("취소") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmation = null
                        ObdCoolantManager.resetFuelTrip()
                        Toast.makeText(context, TRIP_RESET_DONE, Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.widthIn(min = 96.dp).heightIn(min = 48.dp)
                ) { Text("확인") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FuelTripPanel(
    config: CockpitConfig,
    saveEco: (Boolean, Int) -> Unit,
    saveGps: (Boolean) -> Unit,
    save: (Boolean, Int) -> Unit
) {
    val tokens = LocalDsTokens.current
    val state by ObdCoolantManager.fuelTrip.collectAsStateWithLifecycle()
    val trip = state.totals
    SettingsCard(title = "주유 후 평균연비", modifier = Modifier.fillMaxWidth()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(tokens.space4),
            verticalArrangement = Arrangement.spacedBy(tokens.space2)
        ) {
            FuelTripValue(config.gasolineEstimate, prominent = true)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(trip.summary(), color = tokens.textPrimary, style = MaterialTheme.typography.titleMedium)
                if (trip.started) {
                    val start = startFormat.format(Instant.ofEpochMilli(trip.startedAtMillis))
                    Text("시작 $start KST  ·  연비 수치를 눌러 초기화 확인", color = tokens.textSecondary,
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Text(state.statusText(config.engineCc), color = tokens.textSecondary, style = MaterialTheme.typography.bodyMedium)
        if (trip.started) {
            Text(trip.distanceStatus(config.gpsDistanceAssist), color = tokens.textSecondary,
                style = MaterialTheme.typography.bodyMedium)
        }
        if (config.ecoEnabled) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(tokens.space2)) {
                RecentDriveBadge(state.eco)
                Text(state.eco.description(config.ecoTarget), color = tokens.textPrimary, style = MaterialTheme.typography.bodyLarge)
            }
        }
        FuelCalibrationControls(state)
    }
    SettingsDisclosure("ECO 주행 표시") {
        LabeledSwitchRow("주행 HUD에 표시", config.ecoEnabled) { saveEco(it, config.ecoTarget) }
        if (config.ecoEnabled) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(tokens.space3)) {
                OutlinedButton(
                    enabled = config.ecoTarget > EcoDrive.TARGET_RANGE.first,
                    onClick = { saveEco(true, config.ecoTarget - 1) },
                    modifier = Modifier.heightIn(min = tokens.controlMd)
                ) { Text("목표 낮추기") }
                Text("${config.ecoTarget} km/L", color = tokens.textPrimary, style = MaterialTheme.typography.titleLarge)
                OutlinedButton(
                    enabled = config.ecoTarget < EcoDrive.TARGET_RANGE.last,
                    onClick = { saveEco(true, config.ecoTarget + 1) },
                    modifier = Modifier.heightIn(min = tokens.controlMd)
                ) { Text("목표 높이기") }
            }
            Text(
                "10 km/h 이상으로 6초 이상 달리면 최근 최대 12초의 연비를 계산합니다. 목표를 달성하면 초록색 ECO, 급가속하거나 목표에 못 미치면 일반으로 표시합니다. 정차·저속·응답 중단 시 표시를 숨깁니다.",
                color = tokens.textSecondary, style = MaterialTheme.typography.bodyMedium
            )
        }
    }
    SettingsDisclosure("연비 계산 설정") {
        LabeledSwitchRow("GPS 거리 보조", config.gpsDistanceAssist, saveGps)
        Text(
            "계기판으로 보정한 거리를 우선합니다. 그 외에는 정밀 위치 권한이 있고 내비가 GPS를 사용할 때 35~130 km/h 정속 구간에서 차속을 비교합니다. 좌표를 저장하지 않으며 끄면 이번 트립의 GPS 비교 기록이 지워집니다.",
            color = tokens.textSecondary, style = MaterialTheme.typography.bodyMedium
        )
        LabeledSwitchRow("휘발유 기준 추정 허용", config.gasolineEstimate) { save(it, config.engineCc) }
        Text(
            if (config.gasolineEstimate) {
                "차량 연료 유량을 우선 사용합니다. 유량이 없으면 흡입 공기량으로 추정합니다. 두 값이 모두 없을 때만 아래 배기량을 사용합니다. 실제 차량과 같은지 확인하세요."
            } else "차량이 연료 유량을 제공할 때만 측정합니다.",
            color = tokens.textSecondary, style = MaterialTheme.typography.bodyMedium
        )
        if (config.gasolineEstimate) {
            var input by remember(config.engineCc) {
                mutableStateOf(config.engineCc.takeIf { it > 0 }?.toString().orEmpty())
            }
            val cc = input.toIntOrNull() ?: 0
            val valid = input.isEmpty() || (input.length <= 5 && input.all { it in '0'..'9' } &&
                cc in FuelTripPoller.ENGINE_CC_RANGE)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(tokens.space3)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("배기량 (cc)") }, placeholder = { Text("미사용") },
                    singleLine = true, isError = !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                Button(
                    onClick = { save(true, cc) },
                    enabled = valid && cc != config.engineCc,
                    modifier = Modifier.padding(top = 8.dp).heightIn(min = tokens.controlMd)
                ) { Text("저장") }
            }
            Text(
                when {
                    !valid -> "300~10,000 cc 범위로 입력하세요."
                    cc != config.engineCc -> "저장 버튼을 누르면 변경한 값이 적용됩니다."
                    cc == 0 -> "현재 배기량 미설정 · 흡기압 추정 꺼짐"
                    else -> "현재 ${config.engineCc} cc · 흡기압 추정은 오차가 클 수 있습니다. 입력값을 비우고 저장하면 해제됩니다."
                },
                style = MaterialTheme.typography.bodyMedium, color = if (valid) tokens.textSecondary else tokens.errorText
            )
        }
    }
    SettingsDisclosure("연비 신호 확인") {
        Text("트립을 시작하면 OBD에서 받은 최근 응답을 보여줍니다. 연료 잔량과 연료 유량은 별개입니다.",
            color = tokens.textSecondary, style = MaterialTheme.typography.bodyMedium)
        for ((pid, name, format) in signalRows) {
            val value = when (val signal = state.signals[pid]) {
                is FuelSignal.Value -> String.format(Locale.US, format, signal.number)
                FuelSignal.Missing.NO_DATA -> "데이터 없음"
                FuelSignal.Missing.INVALID -> "값 확인 필요"
                FuelSignal.Missing.TIMEOUT -> "응답 시간 초과"
                FuelSignal.Missing.RETRY -> "재조회 대기"
                null -> "미조회"
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("01$pid  ·  $name", color = tokens.textSecondary)
                Text(value, color = tokens.textPrimary)
            }
        }
        Text("필요한 신호만 조회합니다. 유량·공기량·목표 람다를 받지 못하면 최대 1분 후 다시 시도합니다.",
            color = tokens.textSecondary, style = MaterialTheme.typography.bodyMedium)
    }
}

private val signalRows = listOf(
    Triple("0C", "엔진 회전수", "%.0f rpm"), Triple("0D", "차속", "%.0f km/h"),
    Triple("5E", "연료 유량", "%.2f L/h"), Triple("10", "흡입 공기량", "%.2f g/s"),
    Triple("0B", "흡기압", "%.0f kPa"), Triple("0F", "흡기 온도", "%.0f °C"), Triple("44", "목표 람다", "%.3f")
)

internal fun FuelTripTotals.distanceStatus(enabled: Boolean): String = when {
    hasDashboardDistance -> String.format(Locale.US, "계기판 거리 우선  ·  OBD 거리 ×%.3f", distanceFactor)
    !enabled -> "OBD 거리 사용  ·  GPS 거리 보조 꺼짐"
    !gps.hasCoverage -> String.format(Locale.US, "OBD 거리 사용  ·  GPS 정속 비교 %.1f km (최소 5 km, 2분, 60구간)", gps.obdKm)
    !gps.stable -> "OBD 거리 사용  ·  GPS 편차가 커서 보정 보류"
    gps.factor == 1.0 -> "OBD 거리 사용  ·  GPS와 차이 0.5% 미만"
    else -> String.format(Locale.US, "GPS 보정  ·  OBD 거리 %.1f km ×%.3f", distanceKm, distanceFactor)
}
