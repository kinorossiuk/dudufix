package com.dudufix.cockpit.domain.obd

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Only persisted totals and user calibration. A previous RPM, rate or ECO state is never restored. */
internal data class FuelTripTotals(
    val startedAtMillis: Long = 0L,
    val distanceKm: Double = 0.0,
    val fuelLiters: Double = 0.0,
    val estimated: Boolean = false,
    // Older releases only tracked whether *any* interval was estimated. Never guess the missing method.
    val method: FuelMethod? = if (!estimated && (distanceKm > 0 || fuelLiters > 0)) FuelMethod.DIRECT else null,
    val calibration: FuelCalibration? = null,
    val coveredLiters: Double = 0.0,
    val gps: GpsComparison = GpsComparison()
) {
    val started: Boolean get() = startedAtMillis > 0
    val hasDashboardDistance: Boolean get() = (calibration?.rawKm ?: 0.0) > 0
    // Speed is always from the same OBD speed PID. Never stack a GPS and a dashboard correction.
    val distanceFactor: Double get() = if (hasDashboardDistance) checkNotNull(calibration).distanceFactor else gps.factor
    val shownKm: Double get() = distanceKm * distanceFactor
    val shownLiters: Double get() = fuelLiters + coveredLiters * ((calibration?.fuelFactor ?: 1.0) - 1.0)
    val averageKmPerLiter: Double?
        get() = if (started && shownLiters > 0.0) {
            (shownKm / shownLiters).takeIf { it.isFinite() }
        } else null

    fun validated(): FuelTripTotals {
        if (!started || !distanceKm.isFinite() || distanceKm < 0 || !fuelLiters.isFinite() || fuelLiters < 0) {
            return FuelTripTotals()
        }
        val verifiedMethod = method?.takeIf { it.valid && (it.source != TripReading.Source.FUEL_RATE) == estimated }
        val validCoverage = calibration != null && coveredLiters in 0.0..fuelLiters
        return copy(
            method = verifiedMethod,
            coveredLiters = if (validCoverage) coveredLiters else 0.0,
            gps = if (hasDashboardDistance || gps.obdKm > distanceKm + 1e-6) GpsComparison() else gps
        )
    }
}

internal sealed interface TripReading {
    enum class Pause : TripReading {
        WAITING, ENGINE_OFF, NO_RPM, NO_SPEED, NO_FUEL, NO_AIRFLOW, NO_PRESSURE, INCOMPLETE
    }

    enum class Source { FUEL_RATE, AIR_FLOW, MANIFOLD }

    data class Running @JvmOverloads constructor(
        val speedKph: Int,
        val litersPerHour: Double,
        val source: Source,
        val engineCc: Int = 0,
        val commandedLambda: Double? = null
    ) : TripReading {
        val method get() = FuelMethod(source, engineCc)
    }
}

internal data class FuelTripState(
    val totals: FuelTripTotals = FuelTripTotals(),
    val reading: TripReading = TripReading.Pause.WAITING,
    val eco: EcoDrive = EcoDrive(),
    val signals: Map<String, FuelSignal> = emptyMap()
) {
    // Speed often arrives even when the ECU omits the fuel PIDs.
    val moving get() = ((reading as? TripReading.Running)?.speedKph ?: 0) > 0 ||
        ((signals["0D"] as? FuelSignal.Value)?.number ?: 0.0) > 0
}

/**
 * One writer for both Bluetooth transports and the UI. Each command sequence holds a
 * ticket so a late response cannot move an old reading across a reset or ignition cycle.
 */
internal class FuelTripRecorder(private val save: (FuelTripTotals) -> Unit) {
    private val mutableState = MutableStateFlow(FuelTripState())
    val state = mutableState.asStateFlow()
    private var epoch = 0L
    private var previousMillis: Long? = null
    private val ecoWindow = EcoWindow()
    private val gpsMatcher = GpsMatcher()
    private var gpsEnabled = true
    private var ecoTarget = EcoDrive.DEFAULT_TARGET
    @Volatile var awake = true
        private set

    @Synchronized
    fun restore(totals: FuelTripTotals) {
        epoch++
        previousMillis = null
        ecoWindow.clear()
        gpsMatcher.clear()
        val restored = totals.validated()
        mutableState.value = FuelTripState(if (gpsEnabled) restored else restored.copy(gps = GpsComparison()))
    }

    @Synchronized
    fun reset(nowMillis: Long) {
        beginTrip(nowMillis, mutableState.value.totals.calibration)
    }

    /** Re-check against the live trip under the same lock used for normal resets and incoming samples. */
    @Synchronized
    fun calibrateAndReset(snapshot: FuelTripTotals, liters: Double, km: Double?, nowMillis: Long): Boolean {
        val state = mutableState.value
        val trip = state.totals
        if (state.moving || trip.startedAtMillis != snapshot.startedAtMillis ||
            trip.method != snapshot.method || trip.calibration != snapshot.calibration ||
            trip.distanceKm != snapshot.distanceKm
        ) return false
        val calibration = FuelCalibration.fromFill(trip, liters, km) ?: return false
        beginTrip(nowMillis, calibration)
        return true
    }

    private fun beginTrip(nowMillis: Long, calibration: FuelCalibration?) {
        val totals = FuelTripTotals(startedAtMillis = nowMillis, calibration = calibration)
        restore(totals)
        save(totals)
    }

    @Synchronized
    fun clearCalibration(expected: FuelCalibration): Boolean {
        val current = mutableState.value
        if (current.moving || current.totals.calibration != expected) return false
        val original = current.totals.copy(calibration = null, coveredLiters = 0.0)
        ecoWindow.clear()
        gpsMatcher.clear()
        mutableState.value = current.copy(totals = original, eco = EcoDrive())
        save(original)
        return true
    }

    @Synchronized
    fun setGpsAssist(enabled: Boolean) {
        if (gpsEnabled == enabled) return
        gpsEnabled = enabled
        gpsMatcher.clear()
        val current = mutableState.value
        if (!enabled && current.totals.gps != GpsComparison()) {
            val raw = current.totals.copy(gps = GpsComparison())
            ecoWindow.clear()
            mutableState.value = current.copy(totals = raw, eco = EcoDrive())
            save(raw)
        }
    }

    @Synchronized
    fun setEcoTarget(target: Int) {
        if (target == ecoTarget) return
        ecoTarget = target
        ecoWindow.clear()
        mutableState.value = mutableState.value.copy(eco = EcoDrive())
    }

    @Synchronized
    fun expire(now: Long) {
        val last = previousMillis ?: return
        if (now - last > MAX_INTERVAL_MILLIS) interrupt(TripReading.Pause.INCOMPLETE)
    }

    @Synchronized
    fun setVehicleAwake(value: Boolean) {
        if (awake == value) return
        awake = value
        interrupt()
    }

    @Synchronized
    fun interrupt(reason: TripReading.Pause = TripReading.Pause.WAITING, signals: Map<String, FuelSignal> = emptyMap()) {
        epoch++
        previousMillis = null
        ecoWindow.clear()
        gpsMatcher.clear()
        mutableState.value = FuelTripState(mutableState.value.totals, reason, signals = signals)
    }

    @Synchronized
    fun ticket(): Long? = epoch.takeIf { awake && mutableState.value.totals.started }

    @Synchronized
    @JvmOverloads
    fun record(
        ticket: Long, elapsedMillis: Long, reading: TripReading,
        gps: GpsSpeed? = null, signals: Map<String, FuelSignal> = emptyMap()
    ) {
        if (ticket != this.ticket()) return
        if (reading is TripReading.Pause) {
            interrupt(reading, signals)
            return
        }
        require(reading is TripReading.Running)
        if (reading.speedKph !in 0..255 || !reading.litersPerHour.isFinite() || reading.litersPerHour < 0 ||
            !reading.method.valid
        ) {
            interrupt(TripReading.Pause.INCOMPLETE)
            return
        }

        val old = mutableState.value
        val previous = old.reading as? TripReading.Running
        val start = previousMillis
        val dt = start?.let { elapsedMillis - it }
        previousMillis = elapsedMillis
        // Integrate both rates over exactly the same observed interval. A stopped
        // car still burns fuel at idle, and fuel cut can add distance with zero fuel.
        val useGps = gpsEnabled && !old.totals.hasDashboardDistance
        if (previous == null || start == null || dt == null || dt !in 1L..MAX_INTERVAL_MILLIS ||
            previous.method != reading.method
        ) {
            gpsMatcher.clear()
            if (useGps) gpsMatcher.compare(old.totals.gps, elapsedMillis, reading.speedKph, gps)
            val eco = if (ecoTarget > 0) ecoWindow.start(reading) else EcoDrive()
            mutableState.value = old.copy(reading = reading, eco = eco, signals = signals)
            return
        }
        val halfHours = dt / (2.0 * 3_600_000.0)
        val km = (previous.speedKph + reading.speedKph) * halfHours
        val liters = (previous.litersPerHour + reading.litersPerHour) * halfHours
        val raw = old.totals
        val match = raw.calibration?.takeIf { it.method == reading.method }
        val singleMethod = raw.distanceKm == 0.0 && raw.fuelLiters == 0.0 || raw.method == reading.method
        val totals = raw.copy(
            distanceKm = raw.distanceKm + km,
            fuelLiters = raw.fuelLiters + liters,
            estimated = raw.estimated || reading.source != TripReading.Source.FUEL_RATE,
            method = if (singleMethod) reading.method else null,
            gps = if (useGps) gpsMatcher.compare(raw.gps, elapsedMillis, reading.speedKph, gps) else raw.gps,
            coveredLiters = if (match != null) raw.coveredLiters + liters else raw.coveredLiters
        )
        val eco = if (ecoTarget > 0) {
            ecoWindow.add(start, elapsedMillis, previous, reading, ecoTarget, totals.distanceFactor, match?.fuelFactor ?: 1.0)
        } else EcoDrive()
        mutableState.value = FuelTripState(totals, reading, eco, signals)
        if (totals != old.totals) save(totals)
    }

    companion object {
        // Normal adapter cycles take about 3 seconds. Never extrapolate across sleep,
        // a slow protocol search, or a stalled connection.
        const val MAX_INTERVAL_MILLIS = 8_000L
    }
}
