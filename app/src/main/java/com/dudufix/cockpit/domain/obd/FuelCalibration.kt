package com.dudufix.cockpit.domain.obd

import com.dudufix.cockpit.domain.obd.TripReading.Source

/** Speed-density corrections are specific to the displacement used to calculate airflow. */
internal data class FuelMethod(val source: Source, val engineCc: Int = 0) {
    val valid: Boolean get() = if (source == Source.MANIFOLD) engineCc in FuelTripPoller.ENGINE_CC_RANGE
        else engineCc == 0

    fun encode() = "${source.name}/$engineCc"

    companion object {
        val DIRECT = FuelMethod(Source.FUEL_RATE)

        fun decode(value: String?): FuelMethod? {
            if (value == null) return null
            val source = Source.entries.firstOrNull { it.name == value.substringBefore('/') } ?: return null
            val cc = value.substringAfter('/').toIntOrNull() ?: return null
            return FuelMethod(source, cc).takeIf { it.valid }
        }
    }
}

/**
 * A ratio of sums weights each full tank by its size. References always use the
 * original integrals, even on a trip already displaying corrected consumption.
 * The optional dashboard distance is tracked only for fills that supplied it.
 */
internal data class FuelCalibration(
    val method: FuelMethod,
    val fills: Int,
    val rawLiters: Double,
    val actualLiters: Double,
    val rawKm: Double,
    val actualKm: Double
) {
    val fuelFactor: Double get() = actualLiters / rawLiters
    val distanceFactor: Double get() = if (rawKm == 0.0) 1.0 else actualKm / rawKm

    private fun valid() = method.valid && fills > 0 && rawLiters >= MIN_LITERS &&
        actualLiters >= MIN_LITERS && fuelFactor in FUEL_RANGE &&
        (rawKm == 0.0 && actualKm == 0.0 || rawKm >= MIN_KM && distanceFactor in DISTANCE_RANGE)

    fun encode() = listOf(method.encode(), fills, rawLiters, actualLiters, rawKm, actualKm).joinToString("|")

    companion object {
        // Guardrails for a mistaken partial fill, a total odometer reading, or a large OBD outage.
        const val MIN_KM = 50.0
        const val MIN_LITERS = 5.0
        val FUEL_RANGE = 0.70..1.30
        val DISTANCE_RANGE = 0.95..1.05

        fun decode(value: String?): FuelCalibration? {
            val parts = value?.split('|') ?: return null
            if (parts.size != 6) return null
            return FuelCalibration(
                FuelMethod.decode(parts[0]) ?: return null,
                parts[1].toIntOrNull() ?: return null,
                parts[2].toDoubleOrNull() ?: return null,
                parts[3].toDoubleOrNull() ?: return null,
                parts[4].toDoubleOrNull() ?: return null,
                parts[5].toDoubleOrNull() ?: return null
            ).takeIf { it.valid() }
        }

        fun fromFill(trip: FuelTripTotals, liters: Double, km: Double?): FuelCalibration? {
            val method = trip.method ?: return null
            if (!trip.started || trip.distanceKm < MIN_KM || trip.fuelLiters < MIN_LITERS ||
                liters < MIN_LITERS || liters / trip.fuelLiters !in FUEL_RANGE ||
                km != null && km / trip.distanceKm !in DISTANCE_RANGE
            ) return null
            val last = trip.calibration?.takeIf { it.method == method }
            return FuelCalibration(
                method, (last?.fills ?: 0) + 1,
                (last?.rawLiters ?: 0.0) + trip.fuelLiters,
                (last?.actualLiters ?: 0.0) + liters,
                (trip.calibration?.rawKm ?: 0.0) + if (km == null) 0.0 else trip.distanceKm,
                (trip.calibration?.actualKm ?: 0.0) + (km ?: 0.0)
            ).takeIf { it.valid() }
        }
    }
}
