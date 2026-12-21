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
    fun testReportKeepsEventsForTheSameBuildAndDeviceButResetsOnChange() {
        val old = "2026-12-13T01:02:00Z | 1.0.31 | Maker Model | Android 10 (SDK 29)"
        val same = "2026-12-13T02:03:00Z | 1.0.31 | Maker Model | Android 10 (SDK 29)"
        val newVersion = same.replace("1.0.31", "1.0.32")
        val newDevice = newVersion.replace("Maker Model", "Maker Other")
        val existing = "$old\n+1ms TC old"

        assertEquals("$existing\n+2ms TC new", appendDiagnosticReportLine(existing, same, "+2ms TC new"))
        assertEquals("$newVersion\nnew", appendDiagnosticReportLine(existing, newVersion, "new"))
        assertEquals("$newDevice\nnew", appendDiagnosticReportLine("$newVersion\nold", newDevice, "new"))
        assertEquals("opaque\nold\nnew", appendDiagnosticReportLine("opaque\nold", newVersion, "new"))
        assertEquals("$old\nold\nnew", appendDiagnosticReportLine("$old\nold", "opaque", "new"))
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
            voiceTrial = BuildConfig.VOICE_TRIAL,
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
        assertTrue(snapshot.contains(if (BuildConfig.VOICE_TRIAL) "edition=Voice" else "edition=Stable"))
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
    fun longExportPreservesNewestApplicableLaunchRatherThanTheTestReport() {
        fun report(second: Int, label: String, result: String?, tc: Boolean = false): String {
            val header = "2026-12-13T01:02:${second.toString().padStart(2, '0')}Z | version | device"
            val events = (1..44).map { index ->
                "+${index}ms ${if (tc) "TC " else ""}$label-$index ${"x".repeat(400)}"
            }
            return (listOf(header) + events + listOfNotNull(result?.let { "+99ms Result: $it" }))
                .joinToString("\n")
        }
        val manual0 = report(30, "manual0", "Error")
        val manual1 = report(20, "manual1", "NeedsAccessibilityPermission")
        val manual2 = report(10, "manual2", "Requested")
        val tc = report(50, "test", null, tc = true)
        val automatic = report(40, "automatic", "Requested")
        val export = listOf("Dudufix PIP diagnostics", manual0, manual1, manual2, tc, automatic)
            .joinToString("\n\n")

        val failureBody = buildPipGitHubIssueBody("snapshot", export, "실패")
        val generalBody = buildPipGitHubIssueBody("snapshot", export, null)
        assertTrue(failureBody.length <= 60_000)
        assertTrue(generalBody.length <= 60_000)
        assertTrue(failureBody.contains(manual0))
        assertTrue(generalBody.contains(automatic))
        assertEquals(manual0, selectPipIssueReport(listOf(manual0, manual1, manual2, automatic), true))
        assertEquals(automatic, selectPipIssueReport(listOf(manual0, manual1, manual2, automatic), false))
        assertTrue(failureBody.contains("일부 중간 줄 생략"))
        assertFalse(generalBody.contains(tc))

        val embeddedBlankLine = manual0.replace("manual0-2 ", "\n\nmanual0-2 ")
        val unusualExport = export.replace(manual0, embeddedBlankLine)
        assertTrue(
            buildPipGitHubIssueBody(null, unusualExport, "실패", priorityReport = embeddedBlankLine)
                .contains(embeddedBlankLine)
        )

        val autoFailure = report(45, "automatic-failure", "Error")
        val manualSuccess = report(55, "manual-success", "Requested")
        val alternate = listOf("Dudufix PIP diagnostics", manualSuccess, manual1, manual2, tc, autoFailure)
            .joinToString("\n\n")
        assertTrue(buildPipGitHubIssueBody(null, alternate, "실패").contains(autoFailure))
        assertTrue(buildPipGitHubIssueBody(null, alternate, null).contains(manualSuccess))

        val tcOnly = "Dudufix PIP diagnostics\n\n$tc"
        assertTrue(buildPipGitHubIssueBody(null, tcOnly, null, maxBodyLength = 20_000).contains(tc))
        val short = "Dudufix PIP diagnostics\n\n2026-12-13T01:02:00Z | device\n+1ms Result: Error"
        assertTrue(buildPipGitHubIssueBody(null, short, "실패").contains(short))
        assertTrue(buildPipGitHubIssueBody("x".repeat(500), short, null, 50).length <= 50)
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
