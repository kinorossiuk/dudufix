package com.dudufix.cockpit.domain.obd

import java.util.Locale

enum class ThermalState(val labelKo: String) {
    DISCONNECTED("미연결"),
    COLD("냉간"),
    NORMAL("정상"),
    OVERHEAT("과열")
}

/**
 * Pure ELM327 / OBD-II response parser for Mode 01 PID 05 (coolant temperature) and ATRV.
 */
object Elm327Parser {
    private val COOLANT_SPACED_REGEX = Regex("41\\s*05\\s*([0-9A-Fa-f]{2})")
    private val VOLTAGE_REGEX = Regex("(\\d{1,2}(?:\\.\\d{1,2})?)\\s*V", RegexOption.IGNORE_CASE)

    /**
     * Parses raw ELM327 response frames such as:
     * - "41 05 7B\r\r>"
     * - "41057B>"
     * - "0105\r41 05 80\r>"
     * - "7E8 03 41 05 7A\r>"
     * Formula: A - 40 (range -40..215 C).
     */
    fun parseCoolantTempCelsius(raw: String): Int? {
        if (raw.isBlank()) return null
        val normalized = raw
            .uppercase(Locale.US)
            .replace("\r", "\n")

        for (line in normalized.split('\n')) {
            val cleaned = line.trim().trimEnd('>')
            if (cleaned.isEmpty() || cleaned == "0105" || cleaned == "01 05") continue
            if (cleaned.contains("NO DATA") || cleaned.contains("UNABLE TO CONNECT") || cleaned.contains("ERROR")) {
                continue
            }
            val match = COOLANT_SPACED_REGEX.find(cleaned)
            if (match != null) {
                val byteVal = match.groupValues[1].toIntOrNull(16) ?: continue
                return byteVal - 40
            }
        }
        return null
    }

    fun parseBatteryVoltage(raw: String): Double? {
        if (raw.isBlank()) return null
        val match = VOLTAGE_REGEX.find(raw) ?: return null
        return match.groupValues[1].toDoubleOrNull()
    }

    fun classifyThermalState(tempC: Int?): ThermalState {
        if (tempC == null) return ThermalState.DISCONNECTED
        return when {
            tempC < 60 -> ThermalState.COLD
            tempC >= 105 -> ThermalState.OVERHEAT
            else -> ThermalState.NORMAL
        }
    }
}
