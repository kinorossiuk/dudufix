package com.dudufix.cockpit.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dudufix.cockpit.data.CockpitConfig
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
    Locale.US, "주행거리 %.1f km  ·  사용 연료 %.2f L", distanceKm, fuelLiters
)

internal fun FuelTripTotals.resetMessage(gasoline: Boolean): String = buildString {
    if (started) {
        append("평균연비 ${averageText()}\n${summary()}\n\n")
        append("기존 트립 기록을 지웁니다. ")
    }
    append("확인을 누른 시점부터 거리와 연료 사용량을 새로 누적합니다.")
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
            TripReading.Source.MANIFOLD -> "측정 중 · 흡기압과 배기량 기반 추정(≈)"
        }
    }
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
internal fun FuelTripPanel(config: CockpitConfig, save: (Boolean, Int) -> Unit) {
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
    }
    SettingsDisclosure("연비 계산 설정") {
        LabeledSwitchRow("휘발유 기준 추정 허용", config.gasolineEstimate) { save(it, config.engineCc) }
        Text(
            if (config.gasolineEstimate) {
                "차량 연료 유량을 우선 사용합니다. 유량이 없으면 흡입 공기량으로 추정합니다. 두 값 모두 없을 때만 실제 배기량을 입력하세요."
            } else "차량이 연료 유량을 제공할 때만 측정합니다.",
            color = tokens.textSecondary, style = MaterialTheme.typography.bodyMedium
        )
        if (config.gasolineEstimate) {
            var input by remember(config.engineCc) {
                mutableStateOf(config.engineCc.takeIf { it > 0 }?.toString().orEmpty())
            }
            val cc = input.toIntOrNull() ?: 0
            val valid = input.isEmpty() || cc in FuelTripPoller.ENGINE_CC_RANGE
            FlowRow(horizontalArrangement = Arrangement.spacedBy(tokens.space3)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { value -> if (value.length <= 5 && value.all { it in '0'..'9' }) input = value },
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
                if (valid) "흡기압 추정은 오차가 클 수 있습니다. 입력값을 비우고 저장하면 해제됩니다."
                else "300~10,000 cc 범위로 입력하세요.",
                style = MaterialTheme.typography.bodyMedium, color = if (valid) tokens.textSecondary else tokens.errorText
            )
        }
    }
}
