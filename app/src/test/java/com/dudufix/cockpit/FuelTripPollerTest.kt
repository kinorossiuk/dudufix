package com.dudufix.cockpit

import com.dudufix.cockpit.domain.obd.FuelTripPoller
import com.dudufix.cockpit.domain.obd.TripPid
import com.dudufix.cockpit.domain.obd.TripReading
import com.dudufix.cockpit.domain.obd.TripReading.Pause
import com.dudufix.cockpit.domain.obd.TripReading.Running
import com.dudufix.cockpit.domain.obd.TripReading.Source
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
        assertEquals(listOf("010C", "010D", "015E", "0110"), requests)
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
        assertEquals(listOf("010C", "010D", "010B", "010F"), requests)
        assertEquals(Source.MANIFOLD, result.source)
        val expected = 35 * 0.995 * 800 * 0.85 / (120 * 0.287 * 298.15) * 3600 / (14.7 * 745)
        assertEquals(expected, result.litersPerHour, 1e-8)
        replies["010B"] = "NO DATA>"
        assertEquals(Pause.NO_PRESSURE, read(9000, cc = 995))
        assertEquals("010B", requests.last())
    }
}
