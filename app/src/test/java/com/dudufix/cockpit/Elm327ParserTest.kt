package com.dudufix.cockpit

import com.dudufix.cockpit.domain.obd.Elm327Parser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Elm327ParserTest {

    @Test
    fun parsesStandardSpacedCoolantFrame() {
        // 0x80 (128) - 40 = 88 C
        assertEquals(88, Elm327Parser.parseCoolantTempCelsius("41 05 80\r\r>"))
    }

    @Test
    fun parsesCompactAndEchoedCoolantFrame() {
        // 0x58 (88) - 40 = 48 C
        assertEquals(48, Elm327Parser.parseCoolantTempCelsius("0105\r410558\r>"))
    }

    @Test
    fun parsesCanHeaderPrefixedFrame() {
        // 0x94 (148) - 40 = 108 C
        assertEquals(108, Elm327Parser.parseCoolantTempCelsius("7E8 03 41 05 94\r>"))
    }

    @Test
    fun parsesCoolantTempFollowingSearchingAndBusInitLines() {
        assertEquals(83, Elm327Parser.parseCoolantTempCelsius("SEARCHING...\r\n41 05 7B\r\n>"))
        assertEquals(88, Elm327Parser.parseCoolantTempCelsius("BUS INIT: ...OK\r41 05 80\r>"))
    }

    @Test
    fun returnsNullOnNoDataOrError() {
        assertNull(Elm327Parser.parseCoolantTempCelsius("NO DATA\r>"))
        assertNull(Elm327Parser.parseCoolantTempCelsius("UNABLE TO CONNECT\r>"))
        assertNull(Elm327Parser.parseCoolantTempCelsius(""))
    }

    @Test
    fun parsesBatteryVoltage() {
        val v = Elm327Parser.parseBatteryVoltage("14.2V\r>")
        assertEquals(14.2, v ?: 0.0, 0.01)
        assertEquals(13.96, Elm327Parser.parseBatteryVoltage("ATRV\r13.96 V>") ?: 0.0, 0.01)
    }

    @Test
    fun rejectsMissingOrInvalidAdapterVoltage() {
        assertNull(Elm327Parser.parseBatteryVoltage("ATRV\r?\r>"))
        assertNull(Elm327Parser.parseBatteryVoltage("0.0V\r>"))
        assertNull(Elm327Parser.parseBatteryVoltage("113.5V\r>"))
    }

    @Test
    fun ignoresCoincidental4105InsideUnrelatedObdFrames() {
        assertNull(Elm327Parser.parseCoolantTempCelsius("43 02 41 05 01 33\r>"))
        assertNull(Elm327Parser.parseCoolantTempCelsius("41 01 81 41 05 00\r>"))
        assertNull(Elm327Parser.parseCoolantTempCelsius("0410580\r>"))
    }
}
