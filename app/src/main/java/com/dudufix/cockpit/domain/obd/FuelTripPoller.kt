package com.dudufix.cockpit.domain.obd

import com.dudufix.cockpit.domain.obd.TripReading.Pause
import com.dudufix.cockpit.domain.obd.TripReading.Running
import com.dudufix.cockpit.domain.obd.TripReading.Source
import java.util.Locale

/** A snapshot of this poll only. No raw frames, addresses or extra diagnostic queries. */
internal sealed interface FuelSignal {
    data class Value(val number: Double) : FuelSignal
    enum class Missing : FuelSignal { NO_DATA, INVALID, TIMEOUT, RETRY }
}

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
internal class FuelTripPoller(private val elapsed: (() -> Long)? = null) {
    private val observations = mutableMapOf<String, FuelSignal>()
    val signals: Map<String, FuelSignal> get() = observations.toMap()
    private var retryFuelAt = 0L
    private var retryAirAt = 0L
    private var retryLambdaAt = 0L
    private var zeroAtIdle = false
    private var optionalStartedAt: Long? = null
    var sampledAt = 0L
        private set
    var promptLost = false
        private set

    // A timeout on the optional mixture PID may return a little beyond the deadline.
    // Retain the complete base measurement only while the sample itself is still fresh.
    fun withinBudget(start: Long, end: Long, budget: Long): Boolean =
        (optionalStartedAt ?: end) - start in 0L..budget && end - sampledAt in 0L..budget

    suspend fun read(
        now: Long,
        gasoline: Boolean,
        engineCc: Int,
        send: suspend (String) -> String?
    ): TripReading {
        sampledAt = now
        optionalStartedAt = null
        promptLost = false
        observations.clear()
        var speedAt = now
        suspend fun query(pid: String, bytes: Int, convert: (Int) -> Double?): Double? {
            val requested = elapsed?.invoke() ?: now
            val raw = send("01$pid\r")?.takeIf { it.trimEnd().endsWith('>') }
            if (raw == null) promptLost = true
            val midpoint = requested + ((elapsed?.invoke() ?: now) - requested) / 2
            // Approximate a common observation time for speed and fuel. Slow optional
            // temperature / mixture replies should never extend the preceding interval.
            when (pid) {
                "0D" -> speedAt = midpoint
                "5E", "10", "0B" -> sampledAt = speedAt + (midpoint - speedAt) / 2
            }
            val value = raw?.let { TripPid.value(it, pid, bytes) }
            val unavailable = value == if (bytes == 1) 0xFF else 0xFFFF
            val converted = value?.takeUnless { unavailable }?.let(convert)
            observations[pid] = when {
                converted != null -> FuelSignal.Value(converted)
                raw == null -> FuelSignal.Missing.TIMEOUT
                unavailable || TripPid.unsupported(raw) -> FuelSignal.Missing.NO_DATA
                else -> FuelSignal.Missing.INVALID
            }
            return converted
        }

        suspend fun estimate(speed: Int, airGrams: Double, source: Source, cc: Int = 0): Running {
            // PID 44 is the commanded air/fuel ratio relative to stoichiometric.
            // Ask last so an unsupported optional value never costs a good airflow sample.
            val lambda = if (now < retryLambdaAt) {
                observations["44"] = FuelSignal.Missing.RETRY
                null
            } else {
                optionalStartedAt = elapsed?.invoke() ?: now
                query("44", 2) { (it / 32768.0).takeIf { ratio -> ratio in 0.70..1.30 } }
                    .also { if (it == null) retryLambdaAt = now + RETRY_UNSUPPORTED_MILLIS }
            }
            return Running(speed, gasolineLitersPerHour(airGrams) / (lambda ?: 1.0), source, cc, lambda)
        }

        val rpm = query("0C", 2) { it / 4.0 } ?: return if (promptLost) Pause.INCOMPLETE else Pause.NO_RPM
        // An adapter can stay powered after key-off. Battery voltage and coolant
        // availability do not establish that the engine is running.
        if (rpm == 0.0) return Pause.ENGINE_OFF

        val speed = query("0D", 1) { it.toDouble() }?.toInt()
            ?: return if (promptLost) Pause.INCOMPLETE else Pause.NO_SPEED
        if (!gasoline || now >= retryFuelAt) {
            val rate = query("5E", 2) { it / 20.0 }
            if (promptLost) return Pause.INCOMPLETE
            // A real zero during overrun is valid. An ECU stuck at zero even at idle
            // must report a positive rate before another zero can be trusted.
            if (rate == 0.0 && speed == 0) zeroAtIdle = true
            if (rate != null && rate > 0) zeroAtIdle = false
            if (rate != null && !zeroAtIdle) return Running(speed, rate, Source.FUEL_RATE)
            if (rate == 0.0) observations["5E"] = FuelSignal.Missing.INVALID
            if (!gasoline || (rate == null && observations["5E"] != FuelSignal.Missing.NO_DATA)) return Pause.NO_FUEL
            retryFuelAt = now + RETRY_UNSUPPORTED_MILLIS
        } else observations["5E"] = FuelSignal.Missing.RETRY

        if (now >= retryAirAt) {
            val maf = query("10", 2) { it / 100.0 }
            if (promptLost) return Pause.INCOMPLETE
            if (maf != null && maf > 0) return estimate(speed, maf, Source.AIR_FLOW)
            if (maf == 0.0) observations["10"] = FuelSignal.Missing.INVALID
            if (maf == null && observations["10"] != FuelSignal.Missing.NO_DATA) return Pause.NO_AIRFLOW
            retryAirAt = now + RETRY_UNSUPPORTED_MILLIS
        } else observations["10"] = FuelSignal.Missing.RETRY

        // A cleared displacement explicitly disables speed-density estimation.
        if (engineCc !in ENGINE_CC_RANGE) return Pause.NO_AIRFLOW
        val kPa = query("0B", 1) { it.toDouble().takeIf { pressure -> pressure > 0 } }
            ?: return if (promptLost) Pause.INCOMPLETE else Pause.NO_PRESSURE
        val intakeC = query("0F", 1) { it - 40.0 }
            ?: return if (promptLost) Pause.INCOMPLETE else Pause.NO_PRESSURE
        val gramsPerSecond = kPa * (engineCc / 1000.0) * rpm * VOLUMETRIC_EFFICIENCY /
            (120.0 * AIR_GAS_CONSTANT * (intakeC + 273.15))
        return estimate(speed, gramsPerSecond, Source.MANIFOLD, engineCc)
    }

    companion object {
        const val DEFAULT_ENGINE_CC = 1249
        val ENGINE_CC_RANGE = 300..10_000
        private const val RETRY_UNSUPPORTED_MILLIS = 60_000L
        const val IDLE_DELAY = 2500L

        // Fast adapters can capture short acceleration events. Keep a rest period
        // at least as long as the last busy period, up to the original backoff.
        fun nextDelay(cycleMillis: Long, active: Boolean): Long =
            if (!active || cycleMillis < 0) IDLE_DELAY
            else maxOf(1250L - cycleMillis, cycleMillis).coerceIn(500L, IDLE_DELAY)
        private const val VOLUMETRIC_EFFICIENCY = 0.85
        private const val AIR_GAS_CONSTANT = 0.287 // J/(g·K)
        private const val GASOLINE_GRAMS_PER_LITER = 745.0
        private const val AIR_FUEL_RATIO = 14.7

        private fun gasolineLitersPerHour(airGramsPerSecond: Double): Double =
            airGramsPerSecond * 3600.0 / (AIR_FUEL_RATIO * GASOLINE_GRAMS_PER_LITER)
    }
}
