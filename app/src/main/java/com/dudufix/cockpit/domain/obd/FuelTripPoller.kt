package com.dudufix.cockpit.domain.obd

import com.dudufix.cockpit.domain.obd.TripReading.Pause
import com.dudufix.cockpit.domain.obd.TripReading.Running
import com.dudufix.cockpit.domain.obd.TripReading.Source
import java.util.Locale

/** A single Mode 01 value, with optional echo and CAN ID/length. Ignore other PIDs. */
internal object TripPid {
    private val header = Regex("^([0-9A-F]{3}|[0-9A-F]{8})\\s+(.*)$")
    private val hex = Regex("[0-9A-F]+")
    private val spaces = Regex("\\s+")

    fun value(raw: String, pid: String, bytes: Int): Int? {
        val length = 4 + 2 * bytes
        for (line in raw.uppercase(Locale.US).lineSequence()) {
            val cleaned = line.trim().removeSuffix(">").trim()
            val can = header.matchEntire(cleaned)
            var data = (can?.groupValues?.get(2) ?: cleaned).replace(spaces, "")
            if (!hex.matches(data) || data.length % 2 != 0) continue
            if (can != null && data.startsWith("0${bytes + 2}")) data = data.drop(2)
            if (!data.startsWith("41$pid") || data.length < length) continue
            if (data.length != length && (can == null || data.length > 16)) continue
            return data.substring(4, length).toIntOrNull(16)
        }
        return null
    }

    fun unsupported(raw: String): Boolean = raw.uppercase(Locale.US).lineSequence().any {
        val line = it.trim().removeSuffix(">").trim()
        val can = header.matchEntire(line)
        val data = (can?.groupValues?.get(2) ?: line).replace(spaces, "")
        val code = if (can != null && data.startsWith("03")) data.drop(2).take(6) else data
        code == "NODATA" || code == "?" || code == "7F0112" || code == "7F0131"
    }
}

/**
 * Owned by one connected ELM327 command loop. Never start a second command
 * without the preceding '>' prompt, even when probing an optional PID.
 */
internal class FuelTripPoller {
    private var retryFuelAt = 0L
    private var retryAirAt = 0L

    suspend fun read(
        now: Long,
        gasoline: Boolean,
        engineCc: Int,
        send: suspend (String) -> String?
    ): TripReading {
        suspend fun query(pid: String): String? =
            send("01$pid\r")?.takeIf { it.trimEnd().endsWith('>') }

        val rpmRaw = query("0C") ?: return Pause.INCOMPLETE
        val rpm = TripPid.value(rpmRaw, "0C", 2)?.takeUnless { it == 0xFFFF }?.div(4.0)
            ?: return Pause.NO_RPM
        // An adapter can stay powered after key-off. Battery voltage and coolant
        // availability do not establish that the engine is running.
        if (rpm == 0.0) return Pause.ENGINE_OFF

        val speedRaw = query("0D") ?: return Pause.INCOMPLETE
        val speed = TripPid.value(speedRaw, "0D", 1) ?: return Pause.NO_SPEED
        if (!gasoline || now >= retryFuelAt) {
            val raw = query("5E") ?: return Pause.INCOMPLETE
            val rate = TripPid.value(raw, "5E", 2)
            if (rate != null && rate != 0xFFFF) return Running(speed, rate / 20.0, Source.FUEL_RATE)
            if (!gasoline || (rate != 0xFFFF && !TripPid.unsupported(raw))) return Pause.NO_FUEL
            retryFuelAt = now + RETRY_UNSUPPORTED_MILLIS
        }

        if (now >= retryAirAt) {
            val raw = query("10") ?: return Pause.INCOMPLETE
            val maf = TripPid.value(raw, "10", 2)
            if (maf != null && maf in 1 until 0xFFFF) {
                return Running(speed, gasolineLitersPerHour(maf / 100.0), Source.AIR_FLOW)
            }
            if (maf != 0xFFFF && !TripPid.unsupported(raw)) return Pause.NO_AIRFLOW
            retryAirAt = now + RETRY_UNSUPPORTED_MILLIS
        }

        // Only use speed-density if the user supplied this engine's displacement.
        if (engineCc !in ENGINE_CC_RANGE) return Pause.NO_AIRFLOW
        val mapRaw = query("0B") ?: return Pause.INCOMPLETE
        val kPa = TripPid.value(mapRaw, "0B", 1)?.takeIf { it > 0 } ?: return Pause.NO_PRESSURE
        val iatRaw = query("0F") ?: return Pause.INCOMPLETE
        val intakeC = TripPid.value(iatRaw, "0F", 1)?.minus(40) ?: return Pause.NO_PRESSURE
        val gramsPerSecond = kPa * (engineCc / 1000.0) * rpm * VOLUMETRIC_EFFICIENCY /
            (120.0 * AIR_GAS_CONSTANT * (intakeC + 273.15))
        return Running(speed, gasolineLitersPerHour(gramsPerSecond), Source.MANIFOLD)
    }

    companion object {
        val ENGINE_CC_RANGE = 300..10_000
        private const val RETRY_UNSUPPORTED_MILLIS = 60_000L
        private const val VOLUMETRIC_EFFICIENCY = 0.85
        private const val AIR_GAS_CONSTANT = 0.287 // J/(g·K)
        private const val GASOLINE_GRAMS_PER_LITER = 745.0
        private const val AIR_FUEL_RATIO = 14.7

        private fun gasolineLitersPerHour(airGramsPerSecond: Double): Double =
            airGramsPerSecond * 3600.0 / (AIR_FUEL_RATIO * GASOLINE_GRAMS_PER_LITER)
    }
}
