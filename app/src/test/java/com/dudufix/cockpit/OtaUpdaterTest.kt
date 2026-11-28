package com.dudufix.cockpit

import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.domain.ota.OtaUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
              "sha256": "ABCDEF0123456789",
              "notes": "접근성 자동복구 및 \"OTA\" 업데이트 추가"
            }
        """.trimIndent()

        val release = OtaUpdater.parseManifestJson(json, "http://192.168.0.50:10002/dist/version.json")
        assertEquals(7L, release.versionCode)
        assertEquals("1.0.5-fyt7862s", release.versionName)
        assertEquals("http://192.168.0.50:10002/dist/dudufix-fyt7862s.apk", release.apkUrl)
        assertEquals(107173047L, release.apkSizeBytes)
        assertEquals("abcdef0123456789", release.sha256)
        assertEquals("접근성 자동복구 및 \"OTA\" 업데이트 추가", release.notes)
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
    fun recognizesHttpRedirectCodes() {
        listOf(301, 302, 303, 307, 308).forEach { code ->
            assertTrue("Expected redirect for $code", OtaUpdater.isRedirectStatus(code))
        }
        listOf(200, 404, 500).forEach { code ->
            assertFalse("Expected non-redirect for $code", OtaUpdater.isRedirectStatus(code))
        }
    }
}
