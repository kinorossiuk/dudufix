package com.dudufix.cockpit

import com.dudufix.cockpit.domain.obd.FuelTripPoller
import com.dudufix.cockpit.domain.obd.FuelSignal
import com.dudufix.cockpit.domain.obd.TripPid
import com.dudufix.cockpit.domain.obd.TripReading
import com.dudufix.cockpit.domain.obd.TripReading.Pause
import com.dudufix.cockpit.domain.obd.TripReading.Running
import com.dudufix.cockpit.domain.obd.TripReading.Source
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuelTripPollerTest {
    private val poller = FuelTripPoller()
    private val requests = mutableListOf<String>()
    private val replies = mutableMapOf(
        "010C" to "41 0C 0C 80\r>", // 800 rpm
        "010D" to "41 0D 3C\r>", // 60 km/h
        "015E" to "41 5E 00 64\r>", // 5 L/h
        "0110" to "41 10 04 4C\r>", // 11 g/s
        "0144" to "NO DATA>",
        "010B" to "41 0B 23\r>", // 35 kPa
        "010F" to "41 0F 41\r>" // 25 °C
    )

    private fun read(now: Long = 0, gasoline: Boolean = true, cc: Int = 0): TripReading = runBlocking {
        requests.clear()
        poller.read(now, gasoline, cc) { cmd ->
            assertTrue(cmd.endsWith('\r'))
            requests.add(cmd.trim())
            replies[cmd.trim()]
        }
    }

    @Test fun acceptsEchoCompactAndCanFramesWithoutMatchingArbitraryPayloads() {
        assertEquals(3200, TripPid.value("010c\rSEARCHING...\r410c0c80\r>", "0C", 2))
        assertEquals(60, TripPid.value("7E8 03 41 0D 3C\r>", "0D", 1))
        assertEquals(100, TripPid.value("18DAF110 04 41 5E 00 64 00 00 00\r>", "5E", 2))
        assertEquals(1100, TripPid.value("7E8 4110044C>", "10", 2))
        for (bad in listOf("NO DATA", "41 01 41 0D 3C FF", "43 02 41 0D 3C", "41 0D 3", "7E8 04 41 0D 3C", "41 0D FF 00")) {
            assertNull(bad, TripPid.value(bad, "0D", 1))
        }
    }

    @Test fun directFuelRateTakesPriorityAndZeroIsValidFuelCut() {
        assertEquals(Running(60, 5.0, Source.FUEL_RATE), read())
        assertEquals(listOf("010C", "010D", "015E"), requests)
        replies["015E"] = "415E0000>"
        assertEquals(Running(60, 0.0, Source.FUEL_RATE), read())
    }

    @Test fun queriesOnlyRpmWhenDongleRemainsPoweredAfterKeyOff() {
        for (rpm in listOf("410C0000>", "NO DATA>", "41 0C FF FF>", "UNABLE TO CONNECT>", "410c0c80")) {
            replies["010C"] = rpm
            assertTrue(read() is Pause)
            assertEquals(listOf("010C"), requests)
        }
    }

    @Test fun incompletePromptsNeverTriggerAnotherCommand() {
        replies["010D"] = "41 0D 1A"
        assertEquals(Pause.INCOMPLETE, read())
        assertEquals(listOf("010C", "010D"), requests)
        replies["010D"] = "NO DATA>"
        assertEquals(Pause.NO_SPEED, read())
        replies["010D"] = "410D1A>"
        replies["015E"] = "NO DATA"
        assertEquals(Pause.INCOMPLETE, read())
        assertEquals("015E", requests.last())
        replies.remove("015E")
        assertEquals(Pause.INCOMPLETE, read())
        assertEquals("015E", requests.last())
    }

    @Test fun gasolineMafIsMarkedAndUnsupportedProbeIsThrottledThenRetried() {
        replies["015E"] = "015E\rNO DATA\r>"
        val result = read() as Running
        assertEquals(Source.AIR_FLOW, result.source)
        assertEquals(11.0 * 3600 / (14.7 * 745), result.litersPerHour, 1e-8)
        assertEquals(listOf("010C", "010D", "015E", "0110", "0144"), requests)
        replies["015E"] = "415E0064>"
        assertEquals(result, read(3000))
        assertEquals(listOf("010C", "010D", "0110"), requests)
        assertEquals(Running(60, 5.0, Source.FUEL_RATE), read(61_000))
    }

    @Test fun directOnlyNeverUsesGasolineEvenWithAnEngineSize() {
        replies["015E"] = "NO DATA>"
        assertEquals(Pause.NO_FUEL, read(gasoline = false, cc = 995))
        assertEquals(listOf("010C", "010D", "015E"), requests)
    }

    @Test fun unsupportedCanResponseAndUnavailableValueAllowFallbackButNotTransientErrors() {
        replies["015E"] = "7E8 03 7F 01 31 00 00 00 00\r>"
        assertEquals(Source.AIR_FLOW, (read() as Running).source)
        replies["015E"] = "415EFFFF>"
        replies["0110"] = "4110FFFF>"
        assertEquals(Source.MANIFOLD, (read(65_000, cc = 995) as Running).source)
        for (error in listOf("CAN ERROR>", "7F 01 78>", "41 5E 03>", "STOPPED>")) {
            replies["015E"] = error
            assertEquals(Pause.NO_FUEL, read(130_000, cc = 995))
            assertEquals(listOf("010C", "010D", "015E"), requests)
        }
    }

    @Test fun cachedProbesDoNotOverrideASwitchToDirectOnly() {
        replies["015E"] = "NO DATA>"
        assertEquals(Source.AIR_FLOW, (read() as Running).source)
        assertEquals(Pause.NO_FUEL, read(now = 3000, gasoline = false))
        assertEquals(listOf("010C", "010D", "015E"), requests)
        replies["015E"] = "415E0000>"
        assertEquals(Running(60, 0.0, Source.FUEL_RATE), read(now = 6000, gasoline = false))
    }

    @Test fun neverAssumesEngineSizeAndUsesIntakeTemperatureOnlyWithConsent() {
        replies["015E"] = "NO DATA>"
        replies["0110"] = "NO DATA>"
        assertEquals(Pause.NO_AIRFLOW, read())
        assertEquals("0110", requests.last())
        assertEquals(Pause.NO_AIRFLOW, read(3000, cc = 10))
        assertEquals(listOf("010C", "010D"), requests)
        val result = read(6000, cc = 995) as Running
        assertEquals(listOf("010C", "010D", "010B", "010F", "0144"), requests)
        assertEquals(Source.MANIFOLD, result.source)
        val expected = 35 * 0.995 * 800 * 0.85 / (120 * 0.287 * 298.15) * 3600 / (14.7 * 745)
        assertEquals(expected, result.litersPerHour, 1e-8)
        replies["010B"] = "NO DATA>"
        assertEquals(Pause.NO_PRESSURE, read(9000, cc = 995))
        assertEquals("010B", requests.last())
    }

    @Test fun richAndLeanCommandsAffectOnlyTheMatchingEstimate() {
        replies["0144"] = "41 44 60 00>"
        assertEquals(5.0, (read() as Running).litersPerHour, 0.0)
        assertTrue("0144" !in requests)
        replies["015E"] = "NO DATA>"
        val rich = read(1000) as Running
        val base = 11.0 * 3600 / (14.7 * 745)
        assertEquals(0.75, rich.commandedLambda)
        assertEquals(base / 0.75, rich.litersPerHour, 1e-9)
        replies["0144"] = "7E8 04 41 44 A0 00>"
        val lean = read(2000) as Running
        assertEquals(1.25, lean.commandedLambda)
        assertEquals(base / 1.25, lean.litersPerHour, 1e-9)
        replies["0144"] = "41 44 80 00>"
        assertEquals(base, (read(3000) as Running).litersPerHour, 1e-9)
        replies["0110"] = "NO DATA>"
        replies["0144"] = "41 44 70 00>"
        val density = read(4000, cc = 995) as Running
        assertEquals(0.875, density.commandedLambda)
        assertEquals(995, density.engineCc)
        assertEquals(Source.MANIFOLD, density.source)
    }

    @Test fun invalidOrMissingLambdaNeverLeaksAcrossSamplesOrTriesAnotherCommand() {
        replies["015E"] = "NO DATA>"
        val base = 11.0 * 3600 / (14.7 * 745)
        for ((i, value) in listOf("41440000>", "4144FFFF>", "41447C", "41448000", "NODATA>", "410D60>").withIndex()) {
            val t = i * 70_000L
            replies["0144"] = value
            val first = read(t) as Running
            assertEquals(base, first.litersPerHour, 1e-9)
            assertNull(first.commandedLambda)
            assertEquals("0144", requests.last())
            assertEquals(!value.endsWith(">"), poller.promptLost)
            assertEquals(first, read(t + 3000))
            assertTrue("0144" !in requests)
        }
    }

    @Test fun ignoresImpossibleIdleAndSentinels() {
        replies["010D"] = "410DFF>"
        assertEquals(Pause.NO_SPEED, read())
        replies["010D"] = "410D00>"
        replies["015E"] = "415E0000>"
        assertEquals(Pause.NO_FUEL, read(gasoline = false))
        assertEquals(Source.AIR_FLOW, (read() as Running).source)
        replies["015E"] = "NO DATA>"
        replies["0110"] = "NO DATA>"
        replies["010F"] = "410FFF>"
        assertEquals(Pause.NO_PRESSURE, read(cc = 995))
        replies["010B"] = "410BFF>"
        assertEquals(Pause.NO_PRESSURE, read(cc = 995))
    }

    @Test fun sampleTimeUsesSpeedAndFuelMidpointsNotOptionalLatency() = runBlocking {
        var time = 1000L
        val timed = FuelTripPoller { time }
        replies["015E"] = "NO DATA>"
        timed.read(time, true, 0) {
            time += when (it.trim()) { "010D" -> 200; "0110" -> 400; "0144" -> 950; else -> 100 }
            replies[it.trim()]
        }
        assertEquals(2750L, time)
        assertEquals(1400L, timed.sampledAt) // Speed at 1200, airflow at 1600.
    }

    @Test fun fastSamplingBacksOffForSlowOrInactiveAdapters() {
        assertEquals(1050L, FuelTripPoller.nextDelay(200, true))
        assertEquals(750L, FuelTripPoller.nextDelay(750, true))
        assertEquals(2200L, FuelTripPoller.nextDelay(2200, true))
        assertEquals(2500L, FuelTripPoller.nextDelay(8000, true))
        assertEquals(2500L, FuelTripPoller.nextDelay(100, false))
    }

    @Test fun delayedOptionalPromptKeepsAFreshBaseSampleButNeverAnOldOne() = runBlocking {
        var clock = 0L
        val timed = FuelTripPoller { clock }
        replies["015E"] = "NO DATA>"
        val result = timed.read(0L, true, 0) { cmd ->
            clock += if (cmd.trim() == "0144") 1203 else 450
            if (cmd.trim() == "0144") null else replies[cmd.trim()]
        } as Running
        assertEquals(Source.AIR_FLOW, result.source)
        assertNull(result.commandedLambda)
        assertTrue(timed.promptLost)
        assertTrue(timed.withinBudget(0L, clock, 3000))
        assertFalse(timed.withinBudget(0L, clock + 3000, 3000))
        val start = clock
        timed.read(start, true, 0) { cmd -> clock += 1100; replies[cmd.trim()] }
        assertFalse(timed.withinBudget(start, clock, 3000))
    }

    @Test fun idleZeroDoesNotTurnAStuckFuelSignalIntoFreeDriving() {
        replies["010D"] = "410D00>"
        replies["015E"] = "415E0000>"
        assertEquals(Source.AIR_FLOW, (read() as Running).source)
        assertEquals(FuelSignal.Missing.INVALID, poller.signals["5E"])
        replies["010D"] = "410D3C>"
        assertEquals(Source.AIR_FLOW, (read(61_000) as Running).source)
        replies["015E"] = "415E0064>"
        assertEquals(Source.FUEL_RATE, (read(122_000) as Running).source)
        replies["015E"] = "415E0000>"
        assertEquals(Running(60, 0.0, Source.FUEL_RATE), read(124_000))
    }

    @Test fun configuredDisplacementOnlyScalesSpeedDensity() {
        val cc = FuelTripPoller.DEFAULT_ENGINE_CC
        assertEquals(1249, cc)
        assertEquals(read(cc = 2000), read(cc = cc))
        replies["015E"] = "NO DATA>"
        assertEquals(read(cc = 2000), read(cc = cc))
        replies["0110"] = "41100000>"
        val density = read(cc = cc) as Running
        assertEquals(cc, density.engineCc)
        val expected = 35 * 1.249 * 800 * 0.85 / (120 * 0.287 * 298.15) * 3600 / (14.7 * 745)
        assertEquals(expected, density.litersPerHour, 1e-10)
        assertEquals(FuelSignal.Missing.INVALID, poller.signals["10"])
        val other = read(3000, cc = 2000) as Running
        assertEquals(cc / 2000.0, density.litersPerHour / other.litersPerHour, 1e-10)
    }

    @Test fun snapshotsContainOnlyCurrentPhysicalValuesAndShowDeferredAndMissingSignals() {
        read()
        val first = poller.signals
        assertEquals(mapOf("0C" to FuelSignal.Value(800.0), "0D" to FuelSignal.Value(60.0),
            "5E" to FuelSignal.Value(5.0)), first)
        replies["015E"] = "NO DATA>"
        replies["0110"] = "4110FFFF>"
        replies["0144"] = "41448000>"
        read(3000, cc = 1600)
        assertEquals(FuelSignal.Missing.NO_DATA, poller.signals["5E"])
        assertEquals(FuelSignal.Missing.NO_DATA, poller.signals["10"])
        assertEquals(FuelSignal.Value(35.0), poller.signals["0B"])
        assertEquals(FuelSignal.Value(25.0), poller.signals["0F"])
        assertEquals(FuelSignal.Value(1.0), poller.signals["44"])
        read(5000, cc = 1600)
        assertEquals(FuelSignal.Missing.RETRY, poller.signals["5E"])
        assertEquals(FuelSignal.Value(5.0), first["5E"])
        replies.remove("010C")
        read(6000, cc = 1600)
        assertEquals(mapOf("0C" to FuelSignal.Missing.TIMEOUT), poller.signals)
    }
}
