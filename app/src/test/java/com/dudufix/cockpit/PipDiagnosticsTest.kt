package com.dudufix.cockpit

import com.dudufix.cockpit.service.appendDiagnosticReportLine
import com.dudufix.cockpit.service.formatDiagnosticDeviceSnapshot
import com.dudufix.cockpit.service.selectPipIssueReport
import com.dudufix.cockpit.ui.buildPipGitHubIssueBody
import com.dudufix.cockpit.ui.buildPipGitHubIssuePayloadJson
import com.dudufix.cockpit.ui.buildPipGitHubIssueTitle
import com.dudufix.cockpit.ui.buildPipGitHubIssueUrl
import com.dudufix.cockpit.ui.formatGitHubIssueUploadError
import com.dudufix.cockpit.ui.maskGitHubToken
import com.dudufix.cockpit.ui.normalizeGitHubToken
import com.dudufix.cockpit.ui.parseCreatedGitHubIssueResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    @Test
    fun normalizeAndMaskGitHubTokenValidateAndHideSecret() {
        val pat = "github_pat_11ABCDEF0123456789_XYZ9876543210"
        val classic = "ghp_1234567890abcdefghijKLMN"
        assertEquals(pat, normalizeGitHubToken("  $pat\r\n  "))
        assertEquals(classic, normalizeGitHubToken(classic))
        assertNull(normalizeGitHubToken(""))
        assertNull(normalizeGitHubToken("short_token"))
        assertNull(normalizeGitHubToken("github_pat_with space_1234567890"))
        assertNull(normalizeGitHubToken("github_pat_한글_12345678901234567"))

        assertEquals("github_pat_...3210", maskGitHubToken(pat))
        assertEquals("ghp_...KLMN", maskGitHubToken(classic))
        assertEquals("****", maskGitHubToken("abcd"))
        assertFalse(maskGitHubToken(pat).contains("ABCDEF"))
    }

    @Test
    fun directIssueTitleAndBodyFormatSnapshotAndTruncateMiddleLines() {
        assertEquals(
            "[PIP] [1.0.30-fyt7862s] 배치 실패 안내",
            buildPipGitHubIssueTitle("배치\n실패   안내", "1.0.30-fyt7862s")
        )
        assertEquals(
            "[PIP] [1.0.30-fyt7862s] 진단 로그",
            buildPipGitHubIssueTitle(null, "1.0.30-fyt7862s")
        )

        val snapshot = formatDiagnosticDeviceSnapshot(
            versionName = "1.0.30-fyt7862s",
            versionCode = 32,
            pipDiagnosticsEdition = false,
            deviceLabel = "sprd ums512_1h10_Natv",
            androidRelease = "10",
            sdkInt = 29,
            pipMode = "SYSTEM_SPLIT",
            splitRatio = "RATIO_50_50",
            leftPackage = "com.google.android.apps.youtube.music",
            rightPackage = "com.nhn.android.nmap",
            writeSecureSettingsGranted = true,
            accessibilitySwitchEnabled = true,
            accessibilityConnected = true,
            overlayGranted = true,
            freeformAdvertised = true,
            freeformEnabled = true,
            forceResizable = true
        )
        assertTrue(snapshot.contains("writeSecureSettings=true"))
        assertTrue(snapshot.contains("diagnosticEdition=false"))
        assertTrue(snapshot.contains("enable_freeform_support=true"))

        val header = "Dudufix PIP diagnostics"
        val middle = (1..25).joinToString("\n") { "+${it}00ms line-$it " + "x".repeat(40) }
        val longReport = "$header\n$middle\n+9999ms Result: Error"
        val truncatedBody = buildPipGitHubIssueBody(snapshot, longReport, "배치 실패", maxBodyLength = 900)
        assertTrue(truncatedBody.length <= 900)
        assertTrue(truncatedBody.contains(header))
        assertTrue(truncatedBody.contains("... (일부 중간 줄 생략) ..."))
        assertTrue(truncatedBody.contains("+9999ms Result: Error"))
        assertTrue(truncatedBody.contains("### 기기 및 권한 상태"))

        val payloadJson = buildPipGitHubIssuePayloadJson(
            title = "Title \"quoted\" \\ path",
            body = "Line1\nLine2\t\"end\""
        )
        assertTrue(payloadJson.contains("""\"quoted\""""))
        assertTrue(payloadJson.contains("""\\ path"""))
        assertTrue(payloadJson.contains("""\nLine2\t\"end\""""))
    }

    @Test
    fun parseCreatedIssueAndFormatErrorsHandleResponsesSafely() {
        val response = """
            {
              "id": 999,
              "number": 42,
              "user": {
                "html_url": "https:\/\/github.com\/tester"
              },
              "html_url": "https:\/\/github.com\/kinorossiuk\/dudufix\/issues\/42"
            }
        """.trimIndent()
        val parsed = parseCreatedGitHubIssueResponse(response)
        assertNotNull(parsed)
        assertEquals(42, parsed!!.number)
        assertEquals("https://github.com/kinorossiuk/dudufix/issues/42", parsed.htmlUrl)
        assertNull(parseCreatedGitHubIssueResponse("{}"))

        val fakeSecret = "github_pat_secret_1234567890"
        for (code in listOf(401, 403, 404, 422, 429, 500)) {
            val msg = formatGitHubIssueUploadError(code, """{"message":"bad"}""")
            assertTrue(msg.isNotBlank())
            assertFalse(msg.contains(fakeSecret))
        }
    }
}
