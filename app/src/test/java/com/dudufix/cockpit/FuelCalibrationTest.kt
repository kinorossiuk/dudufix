package com.dudufix.cockpit

import com.dudufix.cockpit.domain.obd.FuelCalibration
import com.dudufix.cockpit.domain.obd.FuelMethod
import com.dudufix.cockpit.domain.obd.FuelSignal
import com.dudufix.cockpit.domain.obd.FuelTripRecorder
import com.dudufix.cockpit.domain.obd.FuelTripTotals
import com.dudufix.cockpit.domain.obd.TripReading
import com.dudufix.cockpit.domain.obd.TripReading.Source
import com.dudufix.cockpit.ui.averageText
import com.dudufix.cockpit.ui.calibrationBlock
import com.dudufix.cockpit.ui.parseFill
import com.dudufix.cockpit.ui.resetMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuelCalibrationTest {
    private val full = FuelTripTotals(123, 300.0, 20.0)
    private val reference = FuelCalibration.fromFill(full, 22.0, 303.0)!!
    private var saved = FuelTripTotals()
    private val recorder = FuelTripRecorder { saved = it }
    private val current get() = recorder.state.value.totals
    private fun sample(time: Long, source: Source = Source.FUEL_RATE, cc: Int = 0) {
        recorder.record(requireNotNull(recorder.ticket()), time, TripReading.Running(60, 5.0, source, cc))
    }

    @Test fun fullToFullUsesTheSumOfRawTanksNotEarlierCorrectedDisplays() {
        assertEquals(1.1, reference.fuelFactor, 1e-9)
        assertEquals(1.01, reference.distanceFactor, 1e-9)
        val second = FuelTripTotals(456, 150.0, 10.0, calibration = reference,
            coveredLiters = 10.0)
        assertEquals(151.5, second.shownKm, 1e-8)
        assertEquals(11.0, second.shownLiters, 1e-8)
        assertEquals("13.8 km/L", second.averageText())
        val adjusted = FuelCalibration.fromFill(second, 10.0, null)!!
        assertEquals(2, adjusted.fills)
        assertEquals(32.0 / 30, adjusted.fuelFactor, 1e-9)
        assertEquals(1.01, adjusted.distanceFactor, 1e-9)
        assertEquals(adjusted, FuelCalibration.decode(adjusted.encode()))
    }

    @Test fun onlyExplicitConfirmationReplacesTheTripAndKeepsTheFactorAcrossNormalResets() {
        recorder.restore(full)
        val stale = requireNotNull(recorder.ticket())
        assertTrue(recorder.calibrateAndReset(full, 22.0, 303.0, 789))
        assertEquals(FuelTripTotals(789, calibration = reference), saved)
        assertTrue(saved.resetMessage(true).contains("보정값은 유지"))
        recorder.record(stale, 100, TripReading.Running(60, 8.0, Source.FUEL_RATE))
        sample(2000)
        assertEquals("-- km/L", current.averageText())
        sample(5000)
        assertEquals("11.0 km/L", saved.averageText())
        assertTrue(saved.coveredLiters > 0)
        recorder.restore(saved)
        assertEquals("11.0 km/L", current.averageText())
        recorder.reset(891)
        assertEquals(reference, current.calibration)
        assertEquals(0.0, current.coveredLiters, 0.0)
        assertFalse(recorder.calibrateAndReset(full, 22.0, 303.0, 999))
        assertEquals(891, saved.startedAtMillis)
    }

    @Test fun clearRevertsOnlyTheScaleNeverTheRecordedRawValuesOrStart() {
        val original = full.copy(calibration = reference, coveredLiters = 20.0)
        recorder.restore(original)
        assertFalse(recorder.clearCalibration(reference.copy(fills = 2)))
        assertEquals(original, current)
        assertTrue(recorder.clearCalibration(reference))
        assertEquals(full, saved)
        assertEquals("15.0 km/L", current.averageText())
    }

    @Test fun guardsWrongFillUnitsPartialTankAndUnmatchedOdometer() {
        for (liters in listOf(Double.NaN, Double.POSITIVE_INFINITY, -10.0, 0.0, 4.99, 13.999, 26.01)) {
            assertNull(FuelCalibration.fromFill(full, liters, null))
        }
        for (km in listOf(Double.NaN, Double.NEGATIVE_INFINITY, 0.0, 284.9, 315.01, 150000.0)) {
            assertNull(FuelCalibration.fromFill(full, 20.0, km))
        }
        assertNotNull(FuelCalibration.fromFill(full, 14.0, 285.0))
        assertNotNull(FuelCalibration.fromFill(full, 26.0, 315.0))
        assertNull(FuelCalibration.fromFill(full.copy(distanceKm = 49.9), 20.0, null))
        assertNull(FuelCalibration.fromFill(full.copy(fuelLiters = 4.9), 5.0, null))
        for (s in listOf("", " ", "20L", "1e2", "-20", "0", "10.2222", "1,2.3", "∞")) assertNull(parseFill(s))
        assertEquals(12.345, parseFill("12,345"))
        assertEquals(12.3, parseFill("12.3"))
    }

    @Test fun mixedSourcesAndOldEstimatedTotalsCannotBeTrainedAsOneMethod() {
        val legacy = FuelTripTotals(1, 120.0, 10.0, estimated = true)
        assertNotNull(legacy.calibrationBlock())
        assertNull(FuelCalibration.fromFill(legacy, 10.0, 120.0))
        recorder.restore(full.copy(calibration = reference, coveredLiters = 20.0))
        sample(0, Source.AIR_FLOW)
        sample(6000, Source.AIR_FLOW)
        assertEquals(300.1 * 1.01, current.shownKm, 1e-8)
        assertEquals(22.0 + 5.0 / 600, current.shownLiters, 1e-8)
        assertNull(current.method)
        assertNull(FuelCalibration.fromFill(current, 20.0, null))
        assertNotNull(current.calibrationBlock())
    }

    @Test fun correctionOnlyMatchesTheTrainedMethodAndEngineSize() {
        val density = FuelMethod(Source.MANIFOLD, 995)
        val factor = FuelCalibration.fromFill(full.copy(estimated = true, method = density), 21.0, null)!!
        assertEquals(factor, FuelCalibration.decode(factor.encode()))
        recorder.restore(FuelTripTotals(123, calibration = factor))
        sample(0, Source.MANIFOLD, 995)
        sample(6000, Source.MANIFOLD, 995)
        assertEquals("≈11.4 km/L", current.averageText())
        sample(7000, Source.MANIFOLD, 1600)
        sample(13000, Source.MANIFOLD, 1600)
        assertNull(current.method)
        assertEquals(5.0 / 600, current.coveredLiters, 1e-10)
        assertEquals(0.2, current.distanceKm, 1e-10)
        assertEquals(2.05 * 5.0 / 600, current.shownLiters, 1e-10)
    }

    @Test fun motionAndChangesWhileDialogIsOpenPreventApplyingAStaleReference() {
        recorder.restore(full)
        sample(0)
        assertFalse(recorder.calibrateAndReset(full, 20.0, null, 222))
        sample(3000)
        recorder.interrupt()
        assertFalse(recorder.calibrateAndReset(full, 20.0, null, 222))
        assertEquals(123L, current.startedAtMillis)
        assertNull(current.calibration)
    }

    @Test fun missingFuelDoesNotErasePositiveSpeedWhenCheckingForMotion() {
        recorder.restore(full)
        recorder.record(requireNotNull(recorder.ticket()), 100, TripReading.Pause.NO_PRESSURE,
            signals = mapOf("0D" to FuelSignal.Value(42.0)))
        assertTrue(recorder.state.value.moving)
        assertFalse(recorder.calibrateAndReset(full, 20.0, null, 222))
        recorder.record(requireNotNull(recorder.ticket()), 3100, TripReading.Pause.ENGINE_OFF)
        assertFalse(recorder.state.value.moving)
        assertTrue(recorder.calibrateAndReset(full, 20.0, null, 223))
    }

    @Test fun invalidMetadataIsDiscardedWithoutDestroyingRawTotals() {
        for (s in listOf("", "rate", "FUEL_RATE/0|0|10|10|300|300", "MANIFOLD/0|1|20|20|300|300",
            "AIR_FLOW/0|1|10|NaN|10|0", "FUEL_RATE/0|1|20|20|300|500", "UNKNOWN/0|1|10|10|0|0")) {
            assertNull(FuelCalibration.decode(s))
        }
        val invalid = full.copy(calibration = reference, coveredLiters = 200.0)
        assertEquals(full.copy(calibration = reference), invalid.validated())
    }
}
