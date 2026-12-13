package com.dudufix.cockpit

import com.dudufix.cockpit.service.appendDiagnosticReportLine
import com.dudufix.cockpit.service.selectPipIssueReport
import com.dudufix.cockpit.ui.buildPipGitHubIssueUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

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

    @Test
    fun failureScreenSelectsNewestFailureAcrossManualAndAutomaticRuns() {
        val manualError = "2026-12-13T01:02:00Z | device\n+200ms Result: Error"
        val automaticError = "2026-12-13T01:02:00.125Z | device\n+900ms Result: NeedsAccessibilityPermission"
        val laterSuccess = "2026-12-13T01:03:00Z | device\n+200ms Result: Requested"
        val reports = listOf(manualError, laterSuccess, automaticError)

        assertEquals(automaticError, selectPipIssueReport(reports, failureScreen = true))
        assertEquals(laterSuccess, selectPipIssueReport(reports, failureScreen = false))
        assertNull(selectPipIssueReport(listOf(laterSuccess), failureScreen = true))
    }

    @Test
    fun githubDraftPrefillsTheFailureAndLogAsText() {
        val failure = "배치 실패 + 좌우 & 결과 #1"
        val log = "Android 10 (SDK 29)\n+20ms Result: Error"
        val uri = URI(buildPipGitHubIssueUrl(log, failure))
        val fields = uri.rawQuery.split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }

        assertEquals("https", uri.scheme)
        assertEquals("github.com", uri.host)
        assertEquals("/kinorossiuk/dudufix/issues/new", uri.path)
        assertTrue(fields.getValue("title").contains("[PIP]"))
        assertTrue(fields.getValue("body").contains(failure))
        assertTrue(fields.getValue("body").contains("    +20ms Result: Error"))
    }

    @Test
    fun longGithubDraftKeepsTheHeaderAndFailureWithinTheEncodedUrlLimit() {
        val header = "Dudufix test build | Android 10 (SDK 29)"
        val report = (listOf(header, "+2ms Config mode=SYSTEM_SPLIT") +
            (1..35).map { "+${it}ms ${"창이 안 보여요 & ".repeat(45)}" } +
            listOf("+90ms Failure shown: 배치 실패", "+91ms Result: Error")).joinToString("\n")

        val url = buildPipGitHubIssueUrl(report, "배치 실패")
        val body = URLDecoder.decode(URI(url).rawQuery.substringAfter("&body="), "UTF-8")
        assertTrue(url.length <= 3_500)
        assertTrue(body.contains(header))
        assertTrue(body.contains("Config mode=SYSTEM_SPLIT"))
        assertTrue(body.contains("Failure shown: 배치 실패"))
        assertTrue(body.contains("Result: Error"))
        assertTrue(body.contains("일부 줄을 생략했습니다"))
    }
}
