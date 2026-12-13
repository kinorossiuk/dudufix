package com.dudufix.cockpit

import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.domain.ota.OtaReleaseInfo
import com.dudufix.cockpit.domain.ota.OtaUpdater
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class OtaUpdaterTest {

    @Test
    fun validatesHttpAndHttpsUrlsOnly() {
        assertEquals(
            "http://192.168.0.50:10002/dist/version.json",
            OtaUpdater.validateOtaUrl("  http://192.168.0.50:10002/dist/version.json  ")
        )
        assertEquals(
            "https://example.com/dudufix/version.json",
            OtaUpdater.validateOtaUrl("https://example.com/dudufix/version.json")
        )
        assertNull(OtaUpdater.validateOtaUrl(""))
        assertNull(OtaUpdater.validateOtaUrl("ftp://192.168.0.50/version.json"))
        assertNull(OtaUpdater.validateOtaUrl("http:///missing-host"))
    }

    @Test
    fun detectsDirectApkUrls() {
        assertTrue(OtaUpdater.isDirectApkUrl("http://192.168.0.50:10002/dist/dudufix-fyt7862s.apk"))
        assertTrue(OtaUpdater.isDirectApkUrl("https://example.com/app.APK?v=7"))
        assertFalse(OtaUpdater.isDirectApkUrl("http://192.168.0.50:10002/dist/version.json"))
    }

    @Test
    fun parsesManifestWithRelativeApkFileAndEscapedNotes() {
        val json = """
            {
              "versionCode": 7,
              "versionName": "1.0.5-fyt7862s",
              "apkFile": "dudufix-fyt7862s.apk",
              "apkSizeBytes": 107173047,
              "sha256": "ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789ABCDEF0123456789",
              "notes": "접근성 자동복구 및 \"OTA\" 업데이트 추가"
            }
        """.trimIndent()

        val release = OtaUpdater.parseManifestJson(json, "http://192.168.0.50:10002/dist/version.json")
        assertEquals(7L, release.versionCode)
        assertEquals("1.0.5-fyt7862s", release.versionName)
        assertEquals("http://192.168.0.50:10002/dist/dudufix-fyt7862s.apk", release.apkUrl)
        assertEquals(107173047L, release.apkSizeBytes)
        assertEquals("abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789", release.sha256)
        assertEquals("접근성 자동복구 및 \"OTA\" 업데이트 추가", release.notes)
    }

    @Test
    fun requiresAValidSha256InTheManifest() {
        val base = """
            {
              "versionCode": 11,
              "versionName": "1.0.9-fyt7862s",
              "apkFile": "dudufix-fyt7862s.apk",
              "apkSizeBytes": 107173047,
              "sha256": %s
            }
        """.trimIndent()
        val manifestUrl = "https://example.com/dudufix/version.json"
        listOf(
            "\"\"",
            "\"abcdef0123456789\"",
            "\"${"z".repeat(64)}\"",
            "\"${"a".repeat(63)}\"",
            "\"${"a".repeat(65)}\""
        ).forEach { hash ->
            val thrown = runCatching {
                OtaUpdater.parseManifestJson(base.format(hash), manifestUrl)
            }.exceptionOrNull()
            assertTrue(
                "Expected sha256 rejection for $hash but got a parsed release",
                thrown is IllegalArgumentException
            )
        }
        val release = OtaUpdater.parseManifestJson(
            base.format("\"${"a".repeat(64)}\""),
            manifestUrl
        )
        assertEquals("a".repeat(64), release.sha256)
    }

    @Test
    fun manifestParserIgnoresNestedPreviousObjects() {
        val json = """
            {
              "previous": { "versionCode": 99, "versionName": "old" },
              "versionCode": 11,
              "versionName": "1.0.9-fyt7862s",
              "apkFile": "dudufix-fyt7862s.apk",
              "apkSizeBytes": 107173047,
              "sha256": "${"b".repeat(64)}",
              "notes": "최상위 필드만 읽는다"
            }
        """.trimIndent()
        val release = OtaUpdater.parseManifestJson(json, "https://example.com/dudufix/version.json")
        assertEquals(11L, release.versionCode)
        assertEquals("1.0.9-fyt7862s", release.versionName)
        assertEquals("최상위 필드만 읽는다", release.notes)
    }

    @Test
    fun resolvesRedirectsWithoutDowngradingTransport() {
        assertEquals(
            "https://example.com/b.apk",
            OtaUpdater.resolveSafeRedirectUrl("https://example.com/a.apk", "https://example.com/b.apk")
        )
        assertEquals(
            "https://example.com/b.apk",
            OtaUpdater.resolveSafeRedirectUrl("http://example.com/a.apk", "https://example.com/b.apk")
        )
        assertEquals(
            "https://example.com/dist/b.apk",
            OtaUpdater.resolveSafeRedirectUrl("https://example.com/dist/version.json", "b.apk")
        )
        assertNull(OtaUpdater.resolveSafeRedirectUrl("https://example.com/a.apk", "http://example.com/b.apk"))
        assertNull(OtaUpdater.resolveSafeRedirectUrl("https://example.com/a.apk", "ftp://example.com/b.apk"))
        assertNull(OtaUpdater.resolveSafeRedirectUrl("https://example.com/a.apk", "http:///missing-host"))
    }

    @Test
    fun checksZipApkMagicBytes() {
        assertTrue(OtaUpdater.hasZipApkMagic(byteArrayOf(0x50, 0x4B, 0x03, 0x04), 4))
        assertFalse(OtaUpdater.hasZipApkMagic(byteArrayOf('<'.code.toByte(), 'h'.code.toByte(), 't'.code.toByte(), 'm'.code.toByte()), 4))
        assertFalse(OtaUpdater.hasZipApkMagic(byteArrayOf(0x50, 0x4B, 0x03), 3))
    }

    @Test
    fun defaultOtaUrlTargetsGithubReleasesAndResolvesRelativeApk() {
        assertEquals(
            "https://github.com/kinorossiuk/dudufix/releases/latest/download/version.json",
            CockpitConfig.DEFAULT_OTA_URL
        )
        val json = """
            {
              "versionCode": 8,
              "versionName": "1.0.6-fyt7862s",
              "apkFile": "dudufix-fyt7862s.apk",
              "apkSizeBytes": 107328843,
              "sha256": "90645f98e35d89d45131bb5a63b9dfc4177c5d8512f0216a91d29415f1e5b7ee",
              "notes": "GitHub Releases OTA"
            }
        """.trimIndent()
        val release = OtaUpdater.parseManifestJson(json, CockpitConfig.DEFAULT_OTA_URL)
        assertEquals(
            "https://github.com/kinorossiuk/dudufix/releases/latest/download/dudufix-fyt7862s.apk",
            release.apkUrl
        )
    }

    @Test
    fun refreshesOnlyTheOfficialLatestManifestUrls() {
        val official = CockpitConfig.DEFAULT_OTA_URL
        val diagnostic = OtaUpdater.DIAGNOSTIC_MANIFEST_URL
        val pinned = official.replace("latest/download", "download/v1.0.10-fyt7862s")
        val custom = "https://example.com/dist/version.json?token=abc"
        val directApk = "https://example.com/dist/dudufix.apk"

        assertEquals("$official?ota_check=100", OtaUpdater.manifestRequestUrl(official, 100L))
        assertEquals("$official?ota_check=101", OtaUpdater.manifestRequestUrl(official, 101L))
        assertEquals("$diagnostic?ota_check=100", OtaUpdater.manifestRequestUrl(diagnostic, 100L))
        assertEquals(pinned, OtaUpdater.manifestRequestUrl(pinned, 100L))
        assertEquals(custom, OtaUpdater.manifestRequestUrl(custom, 100L))
        assertEquals(directApk, OtaUpdater.manifestRequestUrl(directApk, 100L))
    }

    @Test
    fun officialUpdatesKeepTheInstalledEdition() {
        val official = CockpitConfig.DEFAULT_OTA_URL
        assertEquals(official, OtaUpdater.updateSourceUrl(official, diagnosticBuild = false))
        assertEquals(
            OtaUpdater.DIAGNOSTIC_MANIFEST_URL,
            OtaUpdater.updateSourceUrl(official, diagnosticBuild = true)
        )
    }

    @Test
    fun explicitOtaSourcesArePreservedForBothEditions() {
        for (source in listOf(
            OtaUpdater.DIAGNOSTIC_MANIFEST_URL,
            "https://example.com/version.json",
            "https://example.com/dudufix.apk",
            null
        )) {
            assertEquals(source, OtaUpdater.updateSourceUrl(source, diagnosticBuild = false))
            assertEquals(source, OtaUpdater.updateSourceUrl(source, diagnosticBuild = true))
        }
    }

    @Test
    fun diagnosticOtaAllowsSwitchingAtTheSameVersionCode() {
        val diagnostic = OtaReleaseInfo(
            versionCode = 13L,
            versionName = "1.0.11-fyt7862s-pip-diagnostics",
            apkUrl = "https://github.com/kinorossiuk/dudufix/releases/download/" +
                "v1.0.11-fyt7862s/dudufix-fyt7862s-pip-diagnostics.apk",
            apkSizeBytes = 107_000_000,
            sha256 = "a".repeat(64),
            notes = ""
        )
        OtaUpdater.validateDiagnosticRelease(diagnostic, currentVersionCode = 13L)
        OtaUpdater.validateDiagnosticRelease(diagnostic, currentVersionCode = 12L)
        assertThrows(IllegalArgumentException::class.java) {
            OtaUpdater.validateDiagnosticRelease(diagnostic, currentVersionCode = 14L)
        }
        for (badRelease in listOf(
            diagnostic.copy(versionName = "1.0.11-fyt7862s"),
            diagnostic.copy(apkUrl = diagnostic.apkUrl.replace("-pip-diagnostics.apk", ".apk")),
            diagnostic.copy(apkUrl = diagnostic.apkUrl.replace("v1.0.11-fyt7862s", "v1.0.10-fyt7862s")),
            diagnostic.copy(apkUrl = diagnostic.apkUrl.replace("github.com", "example.com")),
            diagnostic.copy(sha256 = ""),
            diagnostic.copy(apkSizeBytes = 0L)
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                OtaUpdater.validateDiagnosticRelease(badRelease, currentVersionCode = 13L)
            }
        }
    }

    @Test
    fun fetchRevalidatesTheManifestAndItsRedirect() = runBlocking {
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val requests = FutureTask {
                List(2) {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val requestLine = reader.readLine()
                        val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotBlank() }.toList()
                        val revalidate = headers.any { it.equals("Cache-Control: no-cache", ignoreCase = true) }
                        val response = if (requestLine.startsWith("GET /version.json ")) {
                            val target = if (revalidate) "/latest.json" else "/old.json"
                            "HTTP/1.1 302 Found\r\nLocation: $target\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        } else {
                            val code = if (requestLine.startsWith("GET /latest.json ") && revalidate) 12 else 11
                            val json = """{"versionCode":$code,"versionName":"build-$code","apkFile":"app.apk","sha256":"${"a".repeat(64)}"}"""
                            "HTTP/1.1 200 OK\r\nContent-Length: ${json.length}\r\nConnection: close\r\n\r\n$json"
                        }
                        socket.getOutputStream().write(response.toByteArray(Charsets.US_ASCII))
                        revalidate
                    }
                }
            }
            thread(isDaemon = true) { requests.run() }
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            val release = OtaUpdater.fetchReleaseInfo("$baseUrl/version.json", currentVersionCode = 11L)
            assertEquals(12L, release.versionCode)
            assertEquals("$baseUrl/app.apk", release.apkUrl)
            assertEquals(listOf(true, true), requests.get(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun recognizesHttpRedirectCodes() {
        listOf(301, 302, 303, 307, 308).forEach { code ->
            assertTrue("Expected redirect for $code", OtaUpdater.isRedirectStatus(code))
        }
        listOf(200, 404, 500).forEach { code ->
            assertFalse("Expected non-redirect for $code", OtaUpdater.isRedirectStatus(code))
        }
    }

    @Test
    fun rejectsHttpsManifestDowngradingApkToHttpAndNonIntegerVersionCode() {
        val downgradeJson = """
            {
              "versionCode": 19,
              "versionName": "1.0.17-fyt7862s",
              "apkUrl": "http://example.com/app.apk",
              "apkSizeBytes": 1000,
              "sha256": "${"a".repeat(64)}"
            }
        """.trimIndent()
        assertThrows(IllegalArgumentException::class.java) {
            OtaUpdater.parseManifestJson(downgradeJson, "https://example.com/version.json")
        }

        for (badNumber in listOf("19.5", "1e5")) {
            val badJson = """
                {
                  "versionCode": $badNumber,
                  "versionName": "1.0.17-fyt7862s",
                  "apkFile": "app.apk",
                  "sha256": "${"a".repeat(64)}"
                }
            """.trimIndent()
            assertThrows(IllegalArgumentException::class.java) {
                OtaUpdater.parseManifestJson(badJson, "https://example.com/version.json")
            }
        }
    }
}
