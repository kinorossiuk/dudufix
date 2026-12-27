package com.dudufix.cockpit

import com.dudufix.cockpit.domain.obd.FuelCalibration
import com.dudufix.cockpit.domain.obd.FuelMethod
import com.dudufix.cockpit.domain.obd.FuelTripRecorder
import com.dudufix.cockpit.domain.obd.FuelTripTotals
import com.dudufix.cockpit.domain.obd.GpsComparison
import com.dudufix.cockpit.domain.obd.GpsMatcher
import com.dudufix.cockpit.domain.obd.GpsSpeed
import com.dudufix.cockpit.domain.obd.TripReading
import com.dudufix.cockpit.domain.obd.TripReading.Source
import com.dudufix.cockpit.ui.distanceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripGpsTest {
    private var saved = FuelTripTotals()
    private val recorder = FuelTripRecorder { saved = it }.apply { reset(1) }
    private val trip get() = recorder.state.value.totals
    private val steady = TripReading.Running(90, 6.0, Source.FUEL_RATE)
    private fun speed(t: Long, kph: Double = 88.2) = GpsSpeed(t, kph, 3.0, 0.15)
    private fun record(t: Long, fix: GpsSpeed? = speed(t), reading: TripReading = steady) {
        recorder.record(requireNotNull(recorder.ticket()), t, reading, fix)
    }

    @Test fun pairsOnlyAfterWarmupAndCorrectsOnceWithoutChangingFuelOrOriginalDistance() {
        for (i in 0..200) record(i * 1000L)
        assertEquals(197, trip.gps.intervals)
        assertFalse(trip.gps.hasCoverage)
        assertEquals(5.0, trip.shownKm, 1e-9)
        for (i in 201..240) record(i * 1000L)
        assertTrue(trip.gps.stable)
        assertEquals(0.98, trip.distanceFactor, 1e-10)
        assertEquals(6.0, trip.distanceKm, 1e-9)
        assertEquals(5.88, trip.shownKm, 1e-9)
        assertEquals(0.4, trip.shownLiters, 1e-9)
        assertEquals(14.7, trip.averageKmPerLiter!!, 1e-9)
        assertEquals(14.7, recorder.state.value.eco.kmPerLiter!!, 1e-9)
        assertTrue(trip.distanceStatus(true).contains("GPS 보정"))
        assertEquals(trip, saved)
        assertEquals(trip.gps, GpsComparison.decode(trip.gps.encode()))
        val restored = saved
        recorder.restore(restored)
        record(241_000)
        assertEquals(restored, trip)
        record(242_000, null)
        assertEquals(restored.gps, trip.gps)
        assertEquals(6.025 * 0.98, trip.shownKm, 1e-9)
    }

    @Test fun noScalingWithoutDistanceDurationSampleCountAndConsistencyTogether() {
        val good = GpsComparison(5.0, 4.9, 5.0 * 0.98 * 0.98, 150000, 60)
        assertTrue(good.stable)
        assertFalse(good.copy(intervals = 59).hasCoverage)
        assertFalse(good.copy(durationMillis = 119999).hasCoverage)
        assertFalse(good.copy(obdKm = 4.99).hasCoverage)
        assertEquals(1.0, good.copy(weightedSquare = 4.81).factor, 0.0)
        assertEquals(1.0, good.copy(gpsKm = 5.3, weightedSquare = 5 * 1.06 * 1.06).factor, 0.0)
        assertEquals(1.0, good.copy(gpsKm = 5.01, weightedSquare = 5 * 1.002 * 1.002).factor, 0.0)
    }

    @Test fun missingRepeatedOldInaccurateOrImplausibleSpeedsCannotCalibrate() {
        val valid = speed(5_000)
        val invalid = listOf(null, valid.copy(elapsedMillis = 0), valid.copy(elapsedMillis = 4000),
            valid.copy(elapsedMillis = 6000), valid.copy(horizontalAccuracyMeters = 16.0),
            valid.copy(speedAccuracyMps = 0.51), valid.copy(speedAccuracyMps = Double.NaN),
            valid.copy(speedKph = 70.0), valid.copy(speedKph = Double.POSITIVE_INFINITY))
        for (fix in invalid) {
            val matcher = GpsMatcher()
            val zero = GpsComparison()
            for (i in 1..4) assertEquals(zero, matcher.compare(zero, i * 1000L, 90, speed(i * 1000L)))
            assertEquals(zero, matcher.compare(zero, 5000, 90, fix))
            assertEquals(zero, matcher.compare(zero, 6000, 90, speed(6000)))
        }
    }

    @Test fun lowSpeedAccelerationAndConnectionGapsNeverEnterTheComparison() {
        for (i in 0..10) record(i * 1000L, speed(i * 1000L, 29.0), steady.copy(speedKph = 30))
        for (i in 11..40) record(i * 1000L, speed(i * 1000L, 30.0 + i), steady.copy(speedKph = 30 + i))
        assertEquals(GpsComparison(), trip.gps)
        for (i in 41..45) record(i * 1000L)
        val old = trip.gps
        assertEquals(1, old.intervals)
        record(51_000)
        record(52_000)
        assertEquals(old, trip.gps)
        val distance = trip.distanceKm
        record(53_000, reading = TripReading.Pause.NO_FUEL)
        record(54_000)
        assertEquals(distance, trip.distanceKm, 0.0)
        assertEquals(old, trip.gps)
    }

    @Test fun disablingAndNewTripsClearOnlyTheGpsReference() {
        for (i in 0..240) record(i * 1000L)
        val raw = trip.copy(gps = GpsComparison())
        recorder.setGpsAssist(false)
        assertEquals(raw, saved)
        assertEquals(raw.distanceKm, trip.shownKm, 0.0)
        for (i in 241..250) record(i * 1000L)
        assertEquals(GpsComparison(), trip.gps)
        assertTrue(trip.distanceKm > raw.distanceKm)
        recorder.setGpsAssist(true)
        for (i in 251..260) record(i * 1000L)
        assertEquals(6, trip.gps.intervals)
        recorder.reset(2)
        assertEquals(FuelTripTotals(2), trip)
    }

    @Test fun dashboardAndFullTankUseRawTotalsEvenWhenGpsIsAlreadyInEffect() {
        val matched = GpsComparison(5.0, 4.9, 5.0 * 0.98 * 0.98, 150000, 60)
        val raw = FuelTripTotals(1, 300.0, 20.0, gps = matched)
        recorder.restore(raw)
        assertEquals(294.0, trip.shownKm, 1e-9)
        assertTrue(recorder.calibrateAndReset(raw, 22.0, 303.0, 2L))
        assertTrue(trip.distanceStatus(true).contains("계기판"))
        for (i in 0..240) record(i * 1000L)
        assertEquals(GpsComparison(), trip.gps)
        assertEquals(6.0 * 1.01, trip.shownKm, 1e-9)
        assertEquals(0.44, trip.shownLiters, 1e-9)
        val switched = raw.copy(calibration = trip.calibration, method = FuelMethod(Source.AIR_FLOW), estimated = true)
        val next = FuelCalibration.fromFill(switched, 21.0, null)!!
        assertEquals(1, next.fills)
        assertEquals(1.05, next.fuelFactor, 1e-10)
        assertEquals(1.01, next.distanceFactor, 1e-10)
        assertEquals(303.0, switched.shownKm, 1e-9)
    }

    @Test fun invalidComparisonCannotInvalidateAValidFuelTrip() {
        for (text in listOf(null, "", "1|2|3", "NaN|5|5|120000|60", "5|5|1|150000|60",
            "5|6|6|150000|60", "5|5|5|150000|0", "5|5|5|80000|60", "5|5|5|150000|99999")) {
            assertEquals(GpsComparison(), GpsComparison.decode(text))
        }
        val raw = FuelTripTotals(1, 4.0, 1.0)
        val impossible = GpsComparison(5.0, 5.0, 5.0, 180000, 80)
        assertEquals(raw, raw.copy(gps = impossible).validated())
    }
}
