package com.dudufix.cockpit

import com.dudufix.cockpit.service.appendDiagnosticReportLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PipDiagnosticsTest {

    @Test
    fun appendsToAnExistingReportWithoutDroppingPreviousLines() {
        val updated = appendDiagnosticReportLine(
            existing = "header\nold",
            header = "header",
            event = "new",
            maxEvents = 48
        )

        assertEquals("header\nold\nnew", updated)
    }

    @Test
    fun startsANewReportWithTheHeaderWhenNoneExists() {
        assertEquals(
            "header\nnew",
            appendDiagnosticReportLine(existing = null, header = "header", event = "new")
        )
    }

    @Test
    fun capsOldEventsButKeepsTheFirstHeaderLine() {
        var report: String? = null
        repeat(4) { index ->
            report = appendDiagnosticReportLine(
                existing = report,
                header = "header",
                event = "event$index",
                maxEvents = 2
            )
        }

        assertEquals("header\nevent2\nevent3", report)
        assertTrue(report!!.startsWith("header\n"))
    }
}
