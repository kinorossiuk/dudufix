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
    fun refreshesOnlyTheOfficialLatestManifestUrl() {
        val official = CockpitConfig.DEFAULT_OTA_URL
        val voice = OtaUpdater.VOICE_MANIFEST_URL
        assertEquals("$voice?ota_check=100", OtaUpdater.manifestRequestUrl(voice, 100L))
        val pinned = official.replace("latest/download", "download/v1.0.10-fyt7862s")
        val custom = "https://example.com/dist/version.json?token=abc"
        val directApk = "https://example.com/dist/dudufix.apk"

        assertEquals("$official?ota_check=100", OtaUpdater.manifestRequestUrl(official, 100L))
        assertEquals("$official?ota_check=101", OtaUpdater.manifestRequestUrl(official, 101L))
        assertEquals(pinned, OtaUpdater.manifestRequestUrl(pinned, 100L))
        assertEquals(custom, OtaUpdater.manifestRequestUrl(custom, 100L))
        assertEquals(directApk, OtaUpdater.manifestRequestUrl(directApk, 100L))
    }

    @Test
    fun remapsRetiredOfficialDiagnosticUrlsToStable() {
        val official = CockpitConfig.DEFAULT_OTA_URL
        val latest = official.substringBeforeLast('/')
        assertEquals(official, OtaUpdater.stableSource("$latest/version-pip-diagnostics.json"))
        assertEquals(official, OtaUpdater.stableSource("$latest/dudufix-fyt7862s-pip-diagnostics.apk"))
    }

    @Test
    fun preservesStableAndCustomOtaSources() {
        for (source in listOf(
            CockpitConfig.DEFAULT_OTA_URL,
            CockpitConfig.DEFAULT_OTA_URL.replace("latest/download", "download/v1.1.0-fyt7862s"),
            "https://example.com/version-pip-diagnostics.json",
            "https://example.com/version.json?token=abc",
            "https://example.com/dudufix.apk"
        )) {
            assertEquals(source, OtaUpdater.stableSource(source))
        }
    }

    @Test
    fun officialManifestMustPointToTheStableApkForTheSameTag() {
        val stable = OtaReleaseInfo(
            versionCode = 36L,
            versionName = "1.1.1-fyt7862s",
            apkUrl = "https://github.com/kinorossiuk/dudufix/releases/download/" +
                "v1.1.1-fyt7862s/dudufix-fyt7862s.apk",
            apkSizeBytes = 107_000_000,
            sha256 = "a".repeat(64),
            notes = ""
        )
        OtaUpdater.validateOfficialRelease(stable, CockpitConfig.DEFAULT_OTA_URL)
        for (badRelease in listOf(
            stable.copy(versionName = stable.versionName + "-pip-diagnostics"),
            stable.copy(versionName = stable.versionName + "-voice.2"),
            stable.copy(apkUrl = stable.apkUrl.replace(".apk", "-voice.apk")),
            stable.copy(apkUrl = stable.apkUrl.replace("v1.1.1-fyt7862s", "v1.1.0-fyt7862s")),
            stable.copy(apkUrl = stable.apkUrl.replace("github.com", "example.com")),
            stable.copy(sha256 = ""),
            stable.copy(apkSizeBytes = 0L)
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                OtaUpdater.validateOfficialRelease(badRelease, CockpitConfig.DEFAULT_OTA_URL)
            }
        }
    }

    @Test
    fun switchingTargetsTheOtherOfficialFeedAndPreservesTheStableServer() {
        val stable = CockpitConfig.DEFAULT_OTA_URL
        val voice = stable.replace("version.json", "version-voice-swap.json")
        val oldFeed = stable.replace("version.json", "version-voice.json")
        val custom = "https://example.com/stable.json"
        assertEquals(voice, OtaUpdater.officialSource(voice = true))
        assertEquals(stable, OtaUpdater.officialSource(voice = false))
        assertEquals(custom, OtaUpdater.updateSource(false, custom))
        assertEquals(voice, OtaUpdater.updateSource(true, custom))
        assertEquals(voice, OtaUpdater.updateSource(true, ""))
        assertEquals(stable, OtaUpdater.updateSource(false, oldFeed))
        assertNull(OtaUpdater.updateSource(false, voice))
        assertNull(OtaUpdater.updateSource(false, ""))
    }

    @Test
    fun bothFeedsRequireTheSamePackageAndTheirOwnVersionName() {
        val pkg = BuildConfig.APPLICATION_ID
        val stable = CockpitConfig.DEFAULT_OTA_URL
        val voice = OtaUpdater.VOICE_MANIFEST_URL
        val version = "1.1.4-fyt7862s"
        val trial = "$version-voice.5"
        assertTrue(OtaUpdater.acceptsArchive(pkg, stable, pkg, version))
        assertTrue(OtaUpdater.acceptsArchive(pkg, voice, pkg, trial))
        assertFalse(OtaUpdater.acceptsArchive(pkg, stable, pkg, trial))
        assertFalse(OtaUpdater.acceptsArchive(pkg, voice, pkg, version))
        for (url in listOf(stable, voice, "https://example.com/app.apk", "$voice?other=1")) {
            for (other in listOf(OtaUpdater.LEGACY_VOICE_PACKAGE, "com.example.other")) {
                assertFalse(OtaUpdater.acceptsArchive(pkg, url, other, trial))
                assertFalse(OtaUpdater.acceptsArchive(pkg, url, other, version))
            }
        }
    }

    @Test
    fun switchingAllowsEqualBuildsButRejectsDowngrades() {
        OtaUpdater.checkInstallVersion(39, 39)
        OtaUpdater.checkInstallVersion(39, 37)
        assertThrows(IllegalStateException::class.java) { OtaUpdater.checkInstallVersion(38, 39) }
    }

    @Test
    fun voiceManifestIsPinnedToTheVoiceApkOnTheBaseReleaseTag() {
        val voice = OtaReleaseInfo(
            versionCode = 39L,
            versionName = "1.1.4-fyt7862s-voice.5",
            apkUrl = "https://github.com/kinorossiuk/dudufix/releases/download/" +
                "v1.1.4-fyt7862s/dudufix-fyt7862s-voice.apk",
            apkSizeBytes = 107_000_000,
            sha256 = "b".repeat(64),
            notes = ""
        )
        OtaUpdater.validateOfficialRelease(voice, OtaUpdater.VOICE_MANIFEST_URL)
        assertThrows(IllegalArgumentException::class.java) {
            OtaUpdater.validateOfficialRelease(voice, CockpitConfig.DEFAULT_OTA_URL)
        }
        for (bad in listOf(
            voice.copy(versionName = "1.1.4-fyt7862s"),
            voice.copy(versionName = "1.1.4-fyt7862s-voice.0-extra"),
            voice.copy(apkUrl = voice.apkUrl.replace("-voice.apk", ".apk")),
            voice.copy(apkUrl = voice.apkUrl.replace("v1.1.4", "v1.1.0")),
            voice.copy(apkUrl = voice.apkUrl.replace("github.com", "example.com")),
            voice.copy(sha256 = ""),
            voice.copy(apkSizeBytes = 0)
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                OtaUpdater.validateOfficialRelease(bad, OtaUpdater.VOICE_MANIFEST_URL)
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
                            val target = if (revalidate) "/v34/version.json" else "/old.json"
                            "HTTP/1.1 302 Found\r\nLocation: $target\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        } else {
                            val code = if (requestLine.startsWith("GET /v34/version.json ") && revalidate) 12 else 11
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
            assertEquals("$baseUrl/v34/app.apk", release.apkUrl)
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
        val upgradedManifest = OtaUpdater.resolveSafeRedirectUrl(
            "http://example.com/version.json",
            "https://example.com/v34/version.json"
        )!!
        assertThrows(IllegalArgumentException::class.java) {
            OtaUpdater.parseManifestJson(downgradeJson, upgradedManifest)
        }
        val relativeJson = downgradeJson.replace("http://example.com/app.apk", "app.apk")
        assertEquals(
            "https://example.com/v34/app.apk",
            OtaUpdater.parseManifestJson(relativeJson, upgradedManifest).apkUrl
        )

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
