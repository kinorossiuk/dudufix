package com.dudufix.cockpit.domain.obd

import kotlin.math.abs

/** A single speed observation, with no coordinates, route, bearing or wall-clock time. */
internal data class GpsSpeed(
    val elapsedMillis: Long,
    val speedKph: Double,
    val horizontalAccuracyMeters: Double,
    val speedAccuracyMps: Double
)

/** Only aggregate, matched distances survive a restart. Unpaired GPS cannot add to either trip total. */
internal data class GpsComparison(
    val obdKm: Double = 0.0,
    val gpsKm: Double = 0.0,
    val weightedSquare: Double = 0.0,
    val durationMillis: Long = 0L,
    val intervals: Int = 0
) {
    val hasCoverage get() = obdKm >= 5.0 && durationMillis >= 120_000L && intervals >= 60
    val ratio get() = if (obdKm > 0) gpsKm / obdKm else 1.0
    val stable: Boolean get() = hasCoverage && ratio in 0.95..1.05 &&
        weightedSquare / obdKm - ratio * ratio in -1e-8..(0.015 * 0.015)
    val factor: Double get() = if (stable && abs(ratio - 1.0) >= 0.005) ratio else 1.0

    fun encode() = listOf(obdKm, gpsKm, weightedSquare, durationMillis, intervals).joinToString("|")

    companion object {
        fun decode(value: String?): GpsComparison {
            val p = value?.split('|')
            if (p == null || p.size != 5) return GpsComparison()
            val parsed = GpsComparison(
                p[0].toDoubleOrNull() ?: return GpsComparison(),
                p[1].toDoubleOrNull() ?: return GpsComparison(),
                p[2].toDoubleOrNull() ?: return GpsComparison(),
                p[3].toLongOrNull() ?: return GpsComparison(),
                p[4].toIntOrNull() ?: return GpsComparison()
            )
            return parsed.takeIf {
                it.obdKm.isFinite() && it.obdKm > 0 && it.ratio in 0.91..1.09 &&
                    it.weightedSquare / it.obdKm in (it.ratio * it.ratio - 1e-8)..1.19 &&
                    it.intervals > 0 && it.durationMillis in 500L * it.intervals..5000L * it.intervals &&
                    it.obdKm * 3_600_000 / it.durationMillis in 34.99..130.01
            } ?: GpsComparison()
        }
    }
}

/**
 * Estimate a small speed scale error only during steady driving. Integrate both
 * speeds on the same OBD time base. Never sum distances between GPS positions.
 */
internal class GpsMatcher {
    companion object {
        val SPEED_RANGE = 35..130
    }

    private data class Pairing(val time: Long, val obd: Int, val fix: GpsSpeed)
    private var last: Pairing? = null
    private var steadyStart: Pairing? = null

    fun clear() {
        last = null
        steadyStart = null
    }

    fun compare(totals: GpsComparison, now: Long, speed: Int, gps: GpsSpeed?): GpsComparison {
        if (gps == null || speed !in SPEED_RANGE || gps.elapsedMillis < 0 ||
            now - gps.elapsedMillis !in -500L..1800L ||
            gps.horizontalAccuracyMeters !in 0.1..15.0 || gps.speedAccuracyMps !in 0.0..0.5 ||
            gps.speedKph / speed !in 0.92..1.08
        ) {
            clear()
            return totals
        }
        val previous = last
        val baseline = steadyStart
        last = Pairing(now, speed, gps)
        val elapsed = now - (previous?.time ?: now)
        if (previous == null || baseline == null || elapsed !in 500L..5000L ||
            gps.elapsedMillis - previous.fix.elapsedMillis !in 250L..5000L ||
            abs(previous.obd - speed) > 2 || abs(previous.fix.speedKph - gps.speedKph) > 2.0 ||
            abs(baseline.obd - speed) > 2 || abs(baseline.fix.speedKph - gps.speedKph) > 2.0
        ) {
            steadyStart = last
            return totals
        }
        if (previous.time - baseline.time < 3000L) return totals
        val distance = (speed + previous.obd) * (elapsed / 7_200_000.0)
        val measured = (gps.speedKph + previous.fix.speedKph) * (elapsed / 7_200_000.0)
        return GpsComparison(
            totals.obdKm + distance, totals.gpsKm + measured,
            totals.weightedSquare + measured * measured / distance,
            totals.durationMillis + elapsed, totals.intervals + 1
        )
    }
}
