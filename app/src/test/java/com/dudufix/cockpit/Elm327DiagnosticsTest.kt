package com.dudufix.cockpit

import com.dudufix.cockpit.domain.obd.Elm327Diagnostics
import com.dudufix.cockpit.domain.obd.ObdDiagnosticState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Elm327DiagnosticsTest {
    @Test
    fun parsesSpacedAndCompactCanRepliesFromSeveralModules() {
        val raw = "03\rSEARCHING...\r43 02 03 00 C1 00\r43010300\r43 00\r>"
        assertEquals(listOf("P0300", "U0100"), Elm327Diagnostics.storedCodes(raw, usesCan = true))
        assertEquals(emptyList<String>(), Elm327Diagnostics.storedCodes("43 00 00 00\r>", usesCan = true))
    }

    @Test
    fun parsesMultiFrameCanReplyAndRejectsMissingFrames() {
        val raw = "00A\r0: 43 04 01 33 03 01\r1: 41 23 81 23 00 00 00\r>"
        assertEquals(listOf("P0133", "P0301", "C0123", "B0123"), Elm327Diagnostics.storedCodes(raw, usesCan = true))
        assertNull(Elm327Diagnostics.storedCodes(raw.replace("1:", "2:"), usesCan = true))
        assertNull(Elm327Diagnostics.storedCodes("00A\r0: 43 04 01 33 03 01\r>", usesCan = true))
    }

    @Test
    fun parsesLegacyPaddedRepliesWithoutTreatingTheFirstCodeByteAsACount() {
        assertEquals(
            listOf("P0133", "U1016"),
            Elm327Diagnostics.storedCodes("43 01 33 00 00 00 00\r43 D0 16 00 00 00 00\r>", usesCan = false)
        )
        assertEquals(emptyList<String>(), Elm327Diagnostics.storedCodes("43 00 00 00 00 00 00\r>", usesCan = false))
    }

    @Test
    fun aMissingOrMalformedResponseDoesNotAppearAsAnEmptyCodeList() {
        for (raw in listOf("NO DATA\r>", "7F 03 11\r>", "43 02 01 33\r>", "43 00", "43 00\rCAN ERROR\r>")) {
            assertNull(Elm327Diagnostics.storedCodes(raw, usesCan = true))
        }
        assertFalse(Elm327Diagnostics.confirmsClear("44\r"))
        assertFalse(Elm327Diagnostics.confirmsClear("04\r7F 04 22\r>"))
        assertTrue(Elm327Diagnostics.confirmsClear("04\r44\r44 00\r>"))
    }

    @Test
    fun readUsesTheActiveProtocolAndRequestsStoredCodesWhenReported() = runBlocking {
        val commands = mutableListOf<String>()
        val replies = mapOf(
            "ATDPN\r" to "AT DPN\rA3\r>",
            "0101\r" to "41 01 81 00 00 00\r>",
            "03\r" to "43 01 33 00 00 00 00\r>"
        )

        val result = Elm327Diagnostics.read { command ->
            commands += command
            replies[command]
        }

        assertEquals(listOf("ATDPN\r", "0101\r", "03\r"), commands)
        val diagnosis = result as ObdDiagnosticState.Result
        assertEquals(listOf("P0133"), diagnosis.codes)
        assertFalse(diagnosis.usesCan)
        assertFalse(diagnosis.afterClear)
    }

    @Test
    fun afterConfirmedClearItChecksForStoredCodesAgain() = runBlocking {
        val commands = mutableListOf<String>()
        val replies = mapOf("04\r" to "44\r>", "0101\r" to "41 01 00 00 00 00\r>")

        val result = Elm327Diagnostics.clear(true) { command ->
            commands += command
            replies[command]
        }

        assertEquals(listOf("04\r", "0101\r"), commands)
        val diagnosis = result as ObdDiagnosticState.Result
        assertTrue(diagnosis.codes.isEmpty())
        assertTrue(diagnosis.afterClear)
    }

    @Test
    fun aCodeStillPresentAfterClearRemainsVisible() = runBlocking {
        val replies = mapOf(
            "04\r" to "44\r>",
            "0101\r" to "41 01 01 00 00 00\r>",
            "03\r" to "43 01 03 00\r>"
        )

        val result = Elm327Diagnostics.clear(true) { replies[it] } as ObdDiagnosticState.Result

        assertTrue(result.afterClear)
        assertEquals(listOf("P0300"), result.codes)
    }

    @Test
    fun aFailedClearIsNeverSilentlyRetriedOrReportedSuccessful() = runBlocking {
        val commands = mutableListOf<String>()
        val result = Elm327Diagnostics.clear(true) { command ->
            commands += command
            "NO DATA\r>"
        }

        assertEquals(listOf("04\r"), commands)
        assertTrue(result is ObdDiagnosticState.Message && result.isError)
    }

    @Test
    fun filtersKwp2000FastInitBannerAndSupportsExtendedCanProtocols() {
        assertEquals(
            listOf("P0133"),
            Elm327Diagnostics.storedCodes("03\rBUS INIT: OK\r43 01 33 00 00 00 00\r>", usesCan = false)
        )
        assertTrue(Elm327Diagnostics.confirmsClear("04\rBUS INIT: OK\r44\r>"))
        assertEquals(true, Elm327Diagnostics.usesCan("A6\r>"))
        assertEquals(true, Elm327Diagnostics.usesCan("A\r>"))
        assertEquals(true, Elm327Diagnostics.usesCan("B\r>"))
        assertEquals(true, Elm327Diagnostics.usesCan("C\r>"))
        assertEquals(false, Elm327Diagnostics.usesCan("5\r>"))
        assertNull(Elm327Diagnostics.usesCan("A0\r>"))
        assertTrue(Elm327Diagnostics.isProtocolUnlocked("A0\r>"))
        assertTrue(Elm327Diagnostics.isProtocolUnlocked("0\r>"))
    }

    @Test
    fun readLocksProtocolWhenAtdpnInitiallyReportsUnlockedZero() = runBlocking {
        val commands = mutableListOf<String>()
        var dpnCalls = 0
        val result = Elm327Diagnostics.read { command ->
            commands += command
            when (command) {
                "ATDPN\r" -> if (dpnCalls++ == 0) "A0\r>" else "A6\r>"
                "0101\r" -> "41 01 81 00 00 00\r>"
                "03\r" -> "43 01 03 00\r>"
                else -> null
            }
        }

        assertEquals(listOf("ATDPN\r", "0101\r", "ATDPN\r", "03\r"), commands)
        val diagnosis = result as ObdDiagnosticState.Result
        assertEquals(listOf("P0300"), diagnosis.codes)
        assertTrue(diagnosis.usesCan)
    }

    @Test
    fun parsesMultiFrameCanReplyWhenAnotherEcuInterleavesASingleFrame() {
        val interleavedZero = "00A\r0: 43 04 01 33 03 01\r43 00\r1: 41 23 81 23 00 00 00\r>"
        assertEquals(
            listOf("P0133", "P0301", "C0123", "B0123"),
            Elm327Diagnostics.storedCodes(interleavedZero, usesCan = true)
        )
        val interleavedWithDtc = "00A\r0: 43 04 01 33 03 01\r43 01 07 00\r1: 41 23 81 23 00 00 00\r>"
        assertEquals(
            listOf("P0700", "P0133", "P0301", "C0123", "B0123"),
            Elm327Diagnostics.storedCodes(interleavedWithDtc, usesCan = true)
        )
        val missingContinuation = "00A\r0: 43 04 01 33 03 01\r43 00\r>"
        assertNull(Elm327Diagnostics.storedCodes(missingContinuation, usesCan = true))
    }

    @Test
    fun incompleteCanCodeCountsAreNotReportedAsResultsEvenAfterClear() = runBlocking {
        val replies = mapOf(
            "ATDPN\r" to "6\r>",
            "04\r" to "44\r>",
            "0101\r" to "41 01 82 00 00 00\r>",
            "03\r" to "43 01 03 00\r>"
        )
        val read = Elm327Diagnostics.read { replies[it] }
        val clear = Elm327Diagnostics.clear(true) { replies[it] }
        assertTrue(read is ObdDiagnosticState.Message && read.isError)
        assertTrue(clear is ObdDiagnosticState.Message && !clear.isError)
    }

    @Test
    fun canCountChecksResponsesBeforeDeduplicatingCodes() = runBlocking {
        val replies = mapOf(
            "ATDPN\r" to "6\r>",
            "04\r" to "44\r>",
            "0101\r" to "41 01 81 00 00 00\r41 01 81 00 00 00\r>",
            "03\r" to "43 01 03 00\r43 01 03 00\r>"
        )
        val read = Elm327Diagnostics.read { replies[it] } as ObdDiagnosticState.Result
        val clear = Elm327Diagnostics.clear(true) { replies[it] } as ObdDiagnosticState.Result
        assertEquals(listOf("P0300"), read.codes)
        assertEquals(listOf("P0300"), clear.codes)
    }

    @Test
    fun missingCountAndLegacyCountStillUseTheirExistingFallbacks() = runBlocking {
        val unknownCount = Elm327Diagnostics.read {
            when (it) {
                "ATDPN\r" -> "6\r>"
                "03\r" -> "43 01 03 00\r>"
                else -> "NO DATA\r>"
            }
        } as ObdDiagnosticState.Result
        val legacy = Elm327Diagnostics.read {
            when (it) {
                "ATDPN\r" -> "3\r>"
                "0101\r" -> "41 01 81 00 00 00\r>"
                "03\r" -> "43 03 00 00 00\r>"
                else -> null
            }
        } as ObdDiagnosticState.Result
        assertEquals(listOf("P0300"), unknownCount.codes)
        assertEquals(listOf("P0300"), legacy.codes)
    }

    @Test
    fun incompleteLegacyReplyIsNotReportedAsACompleteResult() = runBlocking {
        val result = Elm327Diagnostics.read {
            when (it) {
                "ATDPN\r" -> "3\r>"
                "0101\r" -> "41 01 82 00 00 00\r>"
                "03\r" -> "43 03 00 00 00\r>"
                else -> null
            }
        }
        assertTrue(result is ObdDiagnosticState.Message && result.isError)
    }
}
