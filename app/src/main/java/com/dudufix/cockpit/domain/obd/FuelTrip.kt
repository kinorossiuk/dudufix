package com.dudufix.cockpit.domain.obd

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Only these totals survive a restart. A previous RPM or rate must never be restored. */
internal data class FuelTripTotals(
    val startedAtMillis: Long = 0L,
    val distanceKm: Double = 0.0,
    val fuelLiters: Double = 0.0,
    val estimated: Boolean = false
) {
    val started: Boolean get() = startedAtMillis > 0
    val averageKmPerLiter: Double?
        get() = if (started && fuelLiters > 0.0) {
            (distanceKm / fuelLiters).takeIf { it.isFinite() }
        } else null

    fun validated(): FuelTripTotals =
        if (started && distanceKm.isFinite() && distanceKm >= 0 && fuelLiters.isFinite() && fuelLiters >= 0) {
            this
        } else FuelTripTotals()
}

internal sealed interface TripReading {
    enum class Pause : TripReading {
        WAITING, ENGINE_OFF, NO_RPM, NO_SPEED, NO_FUEL, NO_AIRFLOW, NO_PRESSURE, INCOMPLETE
    }

    enum class Source { FUEL_RATE, AIR_FLOW, MANIFOLD }

    data class Running(
        val speedKph: Int,
        val litersPerHour: Double,
        val source: Source
    ) : TripReading
}

internal data class FuelTripState(
    val totals: FuelTripTotals = FuelTripTotals(),
    val reading: TripReading = TripReading.Pause.WAITING
)

/**
 * One writer for both Bluetooth transports and the UI. Each command sequence holds a
 * ticket so a late response cannot move an old reading across a reset or ignition cycle.
 */
internal class FuelTripRecorder(private val save: (FuelTripTotals) -> Unit) {
    private val mutableState = MutableStateFlow(FuelTripState())
    val state = mutableState.asStateFlow()
    private var epoch = 0L
    private var previousMillis: Long? = null
    @Volatile var awake = true
        private set

    @Synchronized
    fun restore(totals: FuelTripTotals) {
        epoch++
        previousMillis = null
        mutableState.value = FuelTripState(totals.validated())
    }

    @Synchronized
    fun reset(nowMillis: Long) {
        val totals = FuelTripTotals(startedAtMillis = nowMillis)
        restore(totals)
        save(totals)
    }

    @Synchronized
    fun setVehicleAwake(value: Boolean) {
        if (awake == value) return
        awake = value
        interrupt()
    }

    @Synchronized
    fun interrupt(reason: TripReading.Pause = TripReading.Pause.WAITING) {
        epoch++
        previousMillis = null
        mutableState.value = mutableState.value.copy(reading = reason)
    }

    @Synchronized
    fun ticket(): Long? = epoch.takeIf { awake && mutableState.value.totals.started }

    @Synchronized
    fun record(ticket: Long, elapsedMillis: Long, reading: TripReading) {
        if (ticket != this.ticket()) return
        if (reading is TripReading.Pause) {
            interrupt(reading)
            return
        }
        require(reading is TripReading.Running)
        if (reading.speedKph !in 0..255 || !reading.litersPerHour.isFinite() || reading.litersPerHour < 0) {
            interrupt(TripReading.Pause.INCOMPLETE)
            return
        }

        val old = mutableState.value
        val previous = old.reading as? TripReading.Running
        val dt = previousMillis?.let { elapsedMillis - it }
        previousMillis = elapsedMillis
        // Integrate both rates over exactly the same observed interval. A stopped
        // car still burns fuel at idle, and fuel cut can add distance with zero fuel.
        if (previous == null || dt == null || dt !in 1L..MAX_INTERVAL_MILLIS ||
            previous.source != reading.source
        ) {
            mutableState.value = old.copy(reading = reading)
            return
        }
        val halfHours = dt / (2.0 * 3_600_000.0)
        val km = (previous.speedKph + reading.speedKph) * halfHours
        val liters = (previous.litersPerHour + reading.litersPerHour) * halfHours
        val totals = old.totals.copy(
            distanceKm = old.totals.distanceKm + km,
            fuelLiters = old.totals.fuelLiters + liters,
            estimated = old.totals.estimated || reading.source != TripReading.Source.FUEL_RATE
        )
        mutableState.value = FuelTripState(totals, reading)
        if (totals != old.totals) save(totals)
    }

    companion object {
        // Normal adapter cycles take about 3 seconds. Never extrapolate across sleep,
        // a slow protocol search, or a stalled connection.
        const val MAX_INTERVAL_MILLIS = 8_000L
    }
}
