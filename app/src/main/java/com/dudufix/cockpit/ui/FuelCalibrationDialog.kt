package com.dudufix.cockpit.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.dudufix.cockpit.domain.obd.FuelCalibration
import com.dudufix.cockpit.domain.obd.FuelMethod
import com.dudufix.cockpit.domain.obd.FuelTripState
import com.dudufix.cockpit.domain.obd.FuelTripTotals
import com.dudufix.cockpit.domain.obd.ObdCoolantManager
import com.dudufix.cockpit.domain.obd.TripReading
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import java.util.Locale

private fun FuelMethod.nameKo() = when (source) {
    TripReading.Source.FUEL_RATE -> "차량 유량"
    TripReading.Source.AIR_FLOW -> "흡입 공기량"
    TripReading.Source.MANIFOLD -> "흡기압 $engineCc cc"
}

private fun FuelCalibration.description() = String.format(
    Locale.US, "%s %d회 보정  ·  연료 ×%.3f", method.nameKo(), fills, fuelFactor
) + if (rawKm > 0) String.format(Locale.US, "  ·  계기판 거리 ×%.3f", distanceFactor) else ""

private fun FuelTripTotals.original() = String.format(Locale.US, "보정 전 %.1f km  ·  %.3f L", distanceKm, fuelLiters)

internal fun FuelTripTotals.calibrationBlock(): String? = when {
    !started -> "먼저 가득 주유한 뒤 연비 수치를 눌러 트립을 시작하세요."
    distanceKm < FuelCalibration.MIN_KM || fuelLiters < FuelCalibration.MIN_LITERS ->
        "보정 전 주행거리 50 km, 연료 사용량 5 L 이상부터 보정할 수 있습니다."
    method == null -> "여러 계산 방식이 섞였거나 이전 버전의 추정 기록입니다. 다음 가득 주유부터 같은 방식으로 한 트립을 측정하세요."
    else -> null
}

private val decimal = Regex("[0-9]{0,5}([.,][0-9]{0,3})?")
internal fun parseFill(value: String) =
    value.takeIf { decimal.matches(it) }?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it > 0 }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FuelCalibrationControls(state: FuelTripState) {
    val context = LocalContext.current
    val tokens = LocalDsTokens.current
    val trip = state.totals
    var reference by remember { mutableStateOf<FuelTripTotals?>(null) }
    var removing by remember { mutableStateOf<FuelCalibration?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { reference = null; removing = null }
    val saved = trip.calibration
    if (saved != null) {
        Text(saved.description(), color = tokens.textPrimary, style = MaterialTheme.typography.bodyMedium)
        val detail = when {
            trip.coveredLiters > 0 && trip.method == null -> "${trip.original()}  ·  연료는 같은 방식인 구간만 보정했습니다."
            trip.coveredLiters > 0 -> trip.original()
            else -> "연료 보정값은 ${saved.method.nameKo()} 구간에만 적용합니다."
        }
        Text(detail, color = tokens.textSecondary, style = MaterialTheme.typography.bodyMedium)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(tokens.space2)) {
        OutlinedButton(onClick = { reference = trip }, enabled = !state.moving,
            modifier = Modifier.heightIn(min = tokens.controlMd)) { Text("가득 주유 보정") }
        if (saved != null) {
            OutlinedButton(onClick = { removing = saved }, enabled = !state.moving,
                modifier = Modifier.heightIn(min = tokens.controlMd)) { Text("보정 해제") }
        }
    }
    fun result(success: Boolean, message: String) {
        reference = null
        removing = null
        Toast.makeText(context, if (success) message else "트립 상태가 바뀌었습니다. 정차 후 다시 확인하세요.",
            Toast.LENGTH_SHORT).show()
    }
    reference?.let { snapshot ->
        CalibrationDialog(snapshot, state.moving, onClose = { reference = null }) { fuel, distance ->
            result(ObdCoolantManager.calibrateTrip(snapshot, fuel, distance), "보정값을 저장하고 새 트립을 시작했습니다.")
        }
    }
    removing?.let { correction ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("보정을 해제할까요?") },
            text = { Text("저장한 주유량과 계기판 거리 보정값을 지웁니다. 현재 트립 기록과 GPS 거리 보조 설정은 유지합니다.") },
            dismissButton = { OutlinedButton(onClick = { removing = null }) { Text("취소") } },
            confirmButton = {
                Button(enabled = !state.moving, onClick = {
                    result(ObdCoolantManager.clearFuelCalibration(correction), "주유 보정을 해제했습니다.")
                }) { Text("보정 해제") }
            }
        )
    }
}

@Composable
private fun CalibrationDialog(
    trip: FuelTripTotals,
    moving: Boolean,
    onClose: () -> Unit,
    onApply: (Double, Double?) -> Unit
) {
    val tokens = LocalDsTokens.current
    var litersText by remember { mutableStateOf("") }
    var kmText by remember { mutableStateOf("") }
    var review by remember { mutableStateOf(false) }
    val liters = parseFill(litersText)
    val km = parseFill(kmText)
    val badFuel = litersText.isNotEmpty() && (liters == null || liters < FuelCalibration.MIN_LITERS ||
        liters / trip.fuelLiters !in FuelCalibration.FUEL_RANGE)
    val badDistance = kmText.isNotEmpty() && (km == null || km / trip.distanceKm !in FuelCalibration.DISTANCE_RANGE)
    val next = if (liters != null && !badDistance) FuelCalibration.fromFill(trip, liters, km) else null
    val block = trip.calibrationBlock()
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = tokens.surfaceCard,
        titleContentColor = tokens.textPrimary,
        textContentColor = tokens.textSecondary,
        title = { Text(if (review) "보정 후 새 트립을 시작할까요?" else "가득 주유 보정") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(tokens.space3)) {
                Text(trip.original(), color = tokens.textPrimary, style = MaterialTheme.typography.titleMedium)
                if (block != null) {
                    Text(block)
                } else if (review && next != null) {
                    Text("실제 주유량 $litersText L" + if (km == null) "" else "  ·  계기판 거리 $kmText km")
                    Text(next.description(), color = tokens.textPrimary, style = MaterialTheme.typography.titleMedium)
                    if (trip.calibration != null && trip.calibration.method != next.method) {
                        Text("기존 ${trip.calibration.method.nameKo()} 보정값을 대체합니다.", color = tokens.errorText)
                    }
                    Text("두 번 모두 가득 주유했고 빠진 구간이 없는지 확인하세요. 현재 트립은 초기화되고 다음 트립부터 보정합니다.")
                } else {
                    Text("가득 채우고 트립을 시작한 뒤, 다음에 가득 채운 양을 입력하세요. 중간에 일부만 넣었거나 OBD 기록이 빠졌다면 건너뛰세요.")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(tokens.space2)) {
                        OutlinedTextField(
                            value = litersText, onValueChange = { litersText = it },
                            label = { Text("실제 주유량 (L)") }, modifier = Modifier.weight(1f),
                            singleLine = true, isError = badFuel, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                        )
                        OutlinedTextField(
                            value = kmText, onValueChange = { kmText = it },
                            label = { Text("주행거리 (km) · 선택") }, modifier = Modifier.weight(1f),
                            singleLine = true, isError = badDistance, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                        )
                    }
                    Text(when {
                        litersText.isNotEmpty() && liters == null || kmText.isNotEmpty() && km == null ->
                            "0보다 큰 숫자를 소수점 셋째 자리까지 입력하세요."
                        badFuel -> "주유량은 5 L 이상이고 보정 전 사용량과 차이가 30% 이내여야 합니다."
                        badDistance -> "같은 구간의 주행거리를 넣으세요. 보정 전 거리와 5% 넘게 차이 나면 기록 누락을 확인하세요."
                        else -> "계기판의 이번 트립 거리만 입력하세요. 비워 두면 기존 거리 보정값을 유지합니다."
                    }, color = if (badFuel || badDistance) tokens.errorText else tokens.textSecondary)
                }
                if (moving) Text("정차 후 보정할 수 있습니다.", color = tokens.errorText)
            }
        },
        dismissButton = {
            if (block == null) OutlinedButton(onClick = { if (review) review = false else onClose() }) {
                Text(if (review) "수정" else "취소")
            }
        },
        confirmButton = {
            if (block != null) Button(onClick = onClose) { Text("닫기") }
            else Button(enabled = next != null && !moving, onClick = {
                if (!review) review = true else if (liters != null && next != null) onApply(liters, km)
            }) { Text(if (review) "보정하고 새 트립 시작" else "보정값 확인") }
        }
    )
}
