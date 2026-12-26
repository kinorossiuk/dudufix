package com.dudufix.cockpit

import com.dudufix.cockpit.domain.obd.FuelTripRecorder
import com.dudufix.cockpit.domain.obd.FuelTripTotals
import com.dudufix.cockpit.domain.obd.TripReading
import com.dudufix.cockpit.domain.obd.TripReading.Pause
import com.dudufix.cockpit.domain.obd.TripReading.Running
import com.dudufix.cockpit.domain.obd.TripReading.Source
import com.dudufix.cockpit.ui.averageText
import com.dudufix.cockpit.ui.resetMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuelTripTest {
    private var saved = FuelTripTotals()
    private val recorder = FuelTripRecorder { saved = it }
    private val moving = Running(60, 5.0, Source.FUEL_RATE)
    private val idle = Running(0, 1.0, Source.FUEL_RATE)
    private val totals get() = recorder.state.value.totals

    private fun sample(t: Long, reading: TripReading = moving) {
        recorder.record(requireNotNull(recorder.ticket()), t, reading)
    }

    @Test fun noPollingBeforeConfirmationAndNoCreditForTheFirstReading() {
        assertNull(recorder.ticket())
        assertEquals("-- km/L", totals.averageText())
        recorder.reset(123)
        assertEquals(123, saved.startedAtMillis)
        sample(89_000)
        assertEquals(FuelTripTotals(123), totals)
        assertNull(totals.averageKmPerLiter)
        sample(92_000)
        assertEquals(0.05, totals.distanceKm, 1e-9)
        assertEquals(5.0 / 1200, totals.fuelLiters, 1e-9)
        assertEquals("12.0 km/L", totals.averageText())
        assertEquals(totals, saved)
    }

    @Test fun onlyConfirmingResetsAndAnInFlightReplyCannotSeedTheNewTrip() {
        recorder.reset(111)
        sample(0)
        sample(3000)
        val before = saved
        val oldTicket = requireNotNull(recorder.ticket())
        assertTrue(totals.resetMessage(true).contains("12.0 km/L"))
        assertEquals(before, saved)
        assertEquals(before, totals)
        sample(6000)
        assertTrue(totals.distanceKm > before.distanceKm)
        recorder.reset(222)
        recorder.record(oldTicket, 7000, moving)
        sample(9000)
        assertEquals(FuelTripTotals(222), totals)
        assertEquals(totals, saved)
    }

    @Test fun sameWallClockResetStillRejectsOldSamples() {
        recorder.reset(123)
        val ticket = requireNotNull(recorder.ticket())
        recorder.reset(123)
        recorder.record(ticket, 2300, moving)
        sample(4000)
        assertEquals(FuelTripTotals(123), totals)
    }

    @Test fun usesRatioOfIntegratedTotalsAndCountsIdlingFuel() {
        recorder.reset(500)
        sample(0)
        sample(3000)
        sample(5000, idle)
        sample(9000, idle)
        // 3 s at 60/5, 2 s deceleration averaging 30/3, 4 s stopped at 0/1.
        assertEquals(240.0 / 3600, totals.distanceKm, 1e-9)
        assertEquals(25.0 / 3600, totals.fuelLiters, 1e-9)
        assertEquals("9.6 km/L", totals.averageText())
    }

    @Test fun initialFuelCutNeverDisplaysInfinityAndCanAddDistance() {
        recorder.reset(500)
        val coast = moving.copy(litersPerHour = 0.0)
        sample(0, coast)
        sample(4000, coast)
        assertEquals("-- km/L", totals.averageText())
        assertEquals(0.0, totals.fuelLiters, 0.0)
        sample(8000, moving)
        assertEquals("48.0 km/L", totals.averageText())
    }

    @Test fun idlingFromStartIsZeroRatherThanUnknown() {
        recorder.reset(500)
        sample(0, idle)
        sample(4000, idle)
        assertEquals("0.0 km/L", totals.averageText())
    }

    @Test fun keyOffSuppressesEvenAStillPoweredAdapterWithStaleRpm() {
        recorder.reset(10)
        sample(0)
        sample(3000)
        val ticket = requireNotNull(recorder.ticket())
        val before = saved
        recorder.setVehicleAwake(false)
        assertNull(recorder.ticket())
        recorder.record(ticket, 4000, moving)
        recorder.setVehicleAwake(true)
        recorder.record(ticket, 5000, moving)
        sample(6000, idle)
        assertEquals(before, saved)
        sample(8500, idle)
        assertEquals(before.distanceKm, saved.distanceKm, 0.0)
        assertTrue(saved.fuelLiters > before.fuelLiters)
    }

    @Test fun zeroRpmMissingValuesDiagnosticsAndReconnectBreakTheInterval() {
        recorder.reset(11)
        var time = 0L
        for (reason in Pause.entries) {
            sample(time)
            sample(time + 1000)
            val before = saved
            sample(time + 2000, reason)
            assertEquals(reason, recorder.state.value.reading)
            sample(time + 3000)
            assertEquals(before, totals)
            recorder.interrupt()
            time += 4000
            sample(time)
            assertEquals(before, saved)
        }
    }

    @Test fun restoredTripNeverIntegratesFromThePreviousProcess() {
        recorder.reset(1_700_000_000_000L)
        sample(1000)
        sample(3000)
        val existing = saved
        val next = FuelTripRecorder { saved = it }
        next.restore(existing)
        next.record(requireNotNull(next.ticket()), 5000, idle)
        assertEquals(existing, next.state.value.totals)
        next.record(requireNotNull(next.ticket()), 8000, idle)
        assertTrue(saved.fuelLiters > existing.fuelLiters)
        assertEquals(existing.startedAtMillis, saved.startedAtMillis)
        assertEquals(existing.distanceKm, saved.distanceKm, 0.0)
    }

    @Test fun badTimesAndLongGapsAreNotIntegrated() {
        recorder.reset(900)
        sample(11_000)
        sample(11_000)
        sample(9000)
        sample(10_000 + FuelTripRecorder.MAX_INTERVAL_MILLIS)
        sample(12 * 3600_000)
        assertEquals(FuelTripTotals(900), totals)
        sample(12 * 3600_000 + 3000)
        assertEquals(0.05, totals.distanceKm, 1e-9)
    }

    @Test fun estimatorFlagSurvivesSourceChangesAndRebootsUntilNextReset() {
        recorder.reset(900)
        sample(1000)
        val estimated = moving.copy(source = Source.AIR_FLOW)
        sample(2000, estimated)
        assertFalse(saved.estimated)
        sample(5000, estimated)
        assertEquals("≈12.0 km/L", saved.averageText())
        recorder.restore(saved)
        sample(7000)
        sample(9000)
        assertTrue(totals.estimated)
        recorder.reset(901)
        assertFalse(totals.estimated)
        assertFalse(totals.resetMessage(false).contains("휘발유"))
    }

    @Test fun badReadingsAndCorruptTotalsDoNotPoisonFutureTrips() {
        for (invalid in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            recorder.restore(FuelTripTotals(123, invalid, 1.0))
            assertNull(recorder.ticket())
            recorder.restore(FuelTripTotals(123, 1.0, invalid))
            assertNull(recorder.ticket())
            recorder.reset(123)
            sample(0)
            sample(1000, moving.copy(litersPerHour = invalid))
            sample(2000)
            sample(3000, moving.copy(speedKph = -1))
            sample(4000)
            assertEquals(FuelTripTotals(123), totals)
        }
    }
}
