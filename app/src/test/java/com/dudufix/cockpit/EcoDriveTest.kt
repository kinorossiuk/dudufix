package com.dudufix.cockpit

import com.dudufix.cockpit.domain.obd.EcoDrive.Phase
import com.dudufix.cockpit.domain.obd.FuelCalibration
import com.dudufix.cockpit.domain.obd.FuelTripRecorder
import com.dudufix.cockpit.domain.obd.FuelTripTotals
import com.dudufix.cockpit.domain.obd.TripReading
import com.dudufix.cockpit.domain.obd.TripReading.Running
import com.dudufix.cockpit.domain.obd.TripReading.Source
import com.dudufix.cockpit.ui.badge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EcoDriveTest {
    private val recorder = FuelTripRecorder {}.apply { reset(1L) }
    private val eco get() = recorder.state.value.eco
    private fun sample(t: Long, speed: Int = 60, rate: Double = 4.0, source: Source = Source.FUEL_RATE) {
        recorder.record(requireNotNull(recorder.ticket()), t, Running(speed, rate, source))
    }
    private fun cruise() {
        sample(0)
        sample(3000)
        sample(6000)
    }

    @Test fun onlyShowsAfterContinuousMovingDataAndIgnoresTripAverage() {
        recorder.restore(FuelTripTotals(1, 100.0, 20.0))
        assertNull(eco.badge)
        sample(0)
        sample(5999)
        assertEquals(Phase.SAMPLING, eco.phase)
        sample(6000)
        assertEquals(15.0, eco.kmPerLiter!!, 1e-9)
        assertEquals("ECO", eco.badge)
        sample(9000, 0, 1.0)
        assertEquals(Phase.STOPPED, eco.phase)
        assertNull(eco.badge)
        sample(12000, 9)
        assertEquals(Phase.SLOW, eco.phase)
        sample(15000)
        assertEquals(Phase.SAMPLING, eco.phase)
    }

    @Test fun noSingleDelayedPairOrZeroFlowCreatesAnEcoClaim() {
        sample(0, rate = 0.0)
        sample(7000, rate = 0.0)
        assertNull(eco.badge)
        sample(8000, rate = 0.0)
        assertEquals(Phase.NO_FLOW, eco.phase)
        assertNull(eco.kmPerLiter)
        assertNull(eco.badge)
    }

    @Test fun integratesTrapezoidsAndClipsTheBoundaryByTimeRatherThanBySampleCount() {
        sample(0, rate = 10.0)
        sample(6000)
        sample(10000)
        sample(15000)
        // Last 12 seconds: 3 s from 7 to 4 L/h, then 9 s at 4 L/h.
        assertEquals(720.0 / (3 * 5.5 + 9 * 4.0), eco.kmPerLiter!!, 1e-8)
        sample(18000)
        assertEquals(15.0, eco.kmPerLiter!!, 1e-9)
    }

    @Test fun hysteresisStopsFlickerAndAccelerationSuppressesOldEconomy() {
        cruise()
        sample(7000, 72)
        assertEquals("일반", eco.badge)
        sample(9000, 72)
        assertEquals(Phase.NORMAL, eco.phase)
        sample(10000, 72)
        assertEquals(Phase.ECO, eco.phase)
        for (i in 11..23) sample(i * 1000L, 72, 6.1)
        assertEquals(Phase.ECO, eco.phase) // 11.80, still above exit threshold.
        for (i in 24..36) sample(i * 1000L, 72, 7.0)
        assertEquals(Phase.NORMAL, eco.phase)
        for (i in 37..50) sample(i * 1000L, 72, 6.1)
        assertEquals(Phase.NORMAL, eco.phase) // Below entry threshold.
    }

    @Test fun noStaleBadgeAfterLossOfContactResetKeyOffOrModeChange() {
        cruise()
        val stale = requireNotNull(recorder.ticket())
        recorder.expire(14_001)
        assertNull(eco.badge)
        assertEquals(TripReading.Pause.INCOMPLETE, recorder.state.value.reading)
        recorder.record(stale, 14_010, Running(60, 4.0, Source.FUEL_RATE))
        assertEquals(Phase.WAITING, eco.phase)
        cruise()
        sample(9000, source = Source.AIR_FLOW)
        assertEquals(Phase.SAMPLING, eco.phase)
        recorder.setVehicleAwake(false)
        assertNull(eco.badge)
        recorder.setVehicleAwake(true)
        cruise()
        recorder.reset(2)
        assertNull(eco.badge)
        for (reason in TripReading.Pause.entries) {
            cruise()
            recorder.interrupt(reason)
            assertEquals(Phase.WAITING, eco.phase)
        }
    }

    @Test fun adjustableGoalAndDisableNeverInterruptFuelIntegration() {
        cruise()
        recorder.setEcoTarget(16)
        assertNull(eco.badge)
        sample(9000)
        sample(12000)
        assertEquals(Phase.NORMAL, eco.phase)
        recorder.setEcoTarget(0)
        sample(15000)
        sample(18000)
        assertNull(eco.badge)
        assertEquals(60.0 * 18 / 3600, recorder.state.value.totals.distanceKm, 1e-9)
    }

    @Test fun appliesOnlyTheCorrespondingCalibrationToTheRecentWindow() {
        val reference = FuelCalibration.fromFill(FuelTripTotals(1, 200.0, 10.0), 13.0, 198.0)!!
        recorder.restore(FuelTripTotals(2, calibration = reference))
        cruise()
        assertEquals(Phase.NORMAL, eco.phase)
        assertEquals(15.0 * 0.99 / 1.30, eco.kmPerLiter!!, 1e-8)
        for (i in 3..5) sample(i * 3000L, source = Source.AIR_FLOW)
        assertEquals(Phase.ECO, eco.phase)
        assertEquals(15.0 * 0.99, eco.kmPerLiter!!, 1e-8)
    }
}
