package com.dudufix.cockpit

import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.domain.ota.OtaUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PipMigrationTest {
    @Test
    fun matchesDiagnosticArchiveAndUsesStableUpdatesAfterInstall() {
        assertEquals("com.dudufix.cockpit", BuildConfig.APPLICATION_ID)
        assertTrue(BuildConfig.VERSION_NAME.matches(Regex("""\d+\.\d+\.\d+-fyt7862s-pip-diagnostics""")))
        assertFalse(BuildConfig.VOICE_TRIAL)

        val latest = "https://github.com/kinorossiuk/dudufix/releases/latest/download/"
        for (saved in listOf("version.json", "version-pip-diagnostics.json", "dudufix-fyt7862s-pip-diagnostics.apk")) {
            assertEquals(CockpitConfig.DEFAULT_OTA_URL, OtaUpdater.updateSource(BuildConfig.VOICE_TRIAL, latest + saved))
        }
        assertEquals(latest + "version-voice-swap.json", OtaUpdater.officialSource(!BuildConfig.VOICE_TRIAL))
    }
}
