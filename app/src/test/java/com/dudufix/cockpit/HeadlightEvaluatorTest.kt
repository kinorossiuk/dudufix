package com.dudufix.cockpit

import com.dudufix.cockpit.data.ThemeMode
import com.dudufix.cockpit.service.HeadlightEvaluator
import com.dudufix.cockpit.service.HeadlightSource
import com.dudufix.cockpit.service.desiredSystemNightMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadlightEvaluatorTest {

    @Test
    fun systemThemeTracksHeadlightsOnlyWhenSyncIsEnabled() {
        assertNull(desiredSystemNightMode(syncEnabled = false, brightnessNight = true, simulatedHeadlights = true))
        assertNull(desiredSystemNightMode(syncEnabled = true, brightnessNight = null, simulatedHeadlights = null))
        assertEquals(true, desiredSystemNightMode(syncEnabled = true, brightnessNight = true, simulatedHeadlights = null))
        assertEquals(false, desiredSystemNightMode(syncEnabled = true, brightnessNight = false, simulatedHeadlights = null))
        assertEquals(true, desiredSystemNightMode(syncEnabled = true, brightnessNight = null, simulatedHeadlights = true))
        assertEquals(false, desiredSystemNightMode(syncEnabled = true, brightnessNight = true, simulatedHeadlights = false))
    }

    @Test
    fun staysDaytimeWhenHeadlightsOffAndBrightnessHigh() {
        val state = HeadlightEvaluator.evaluate(
            themeMode = ThemeMode.AUTO_HEADLIGHT,
            configNight = false,
            secureNightMode = 1,
            fytBrightnessDetect = true,
            syncSystemNightOnBrightness = false,
            currentBrightness = 210,
            threshold = 115,
            simulatedHeadlightsOn = null
        )
        assertFalse(state.isNight)
        assertFalse(state.headlightsOn)
        assertEquals(HeadlightSource.OFF_DAYTIME, state.source)
    }

    @Test
    fun switchesToNightOnSystemUiModeNight() {
        val state = HeadlightEvaluator.evaluate(
            themeMode = ThemeMode.AUTO_HEADLIGHT,
            configNight = true,
            secureNightMode = 2,
            fytBrightnessDetect = true,
            syncSystemNightOnBrightness = false,
            currentBrightness = 200,
            threshold = 115,
            simulatedHeadlightsOn = null
        )
        assertTrue(state.isNight)
        assertTrue(state.headlightsOn)
        assertEquals(HeadlightSource.SYSTEM_UI_NIGHT, state.source)
    }

    @Test
    fun switchesToNightOnFytBrightnessDropAndRestoresWhenSyncEnabled() {
        val illOn = HeadlightEvaluator.evaluate(
            themeMode = ThemeMode.AUTO_HEADLIGHT,
            configNight = false,
            secureNightMode = 1,
            fytBrightnessDetect = true,
            syncSystemNightOnBrightness = true,
            currentBrightness = 90,
            threshold = 115,
            simulatedHeadlightsOn = null
        )
        assertTrue(illOn.isNight)
        assertEquals(HeadlightSource.FYT_ILL_BRIGHTNESS, illOn.source)

        // Even while secureNightMode is still 2 from the previous ILL ON sync, raising brightness returns to daytime
        val illOff = HeadlightEvaluator.evaluate(
            themeMode = ThemeMode.AUTO_HEADLIGHT,
            configNight = true,
            secureNightMode = 2,
            fytBrightnessDetect = true,
            syncSystemNightOnBrightness = true,
            currentBrightness = 200,
            threshold = 115,
            simulatedHeadlightsOn = null
        )
        assertFalse(illOff.isNight)
        assertEquals(HeadlightSource.OFF_DAYTIME, illOff.source)
    }

    @Test
    fun respectsForcedDarkAndForcedLightOverrides() {
        val forcedDark = HeadlightEvaluator.evaluate(
            themeMode = ThemeMode.ALWAYS_DARK,
            configNight = false,
            secureNightMode = 1,
            fytBrightnessDetect = true,
            syncSystemNightOnBrightness = false,
            currentBrightness = 255,
            threshold = 115,
            simulatedHeadlightsOn = false
        )
        assertTrue(forcedDark.isNight)
        assertEquals(HeadlightSource.FORCED_DARK, forcedDark.source)

        val forcedLight = HeadlightEvaluator.evaluate(
            themeMode = ThemeMode.ALWAYS_LIGHT,
            configNight = true,
            secureNightMode = 2,
            fytBrightnessDetect = true,
            syncSystemNightOnBrightness = false,
            currentBrightness = 30,
            threshold = 115,
            simulatedHeadlightsOn = true
        )
        assertFalse(forcedLight.isNight)
        assertEquals(HeadlightSource.FORCED_LIGHT, forcedLight.source)
    }

    @Test
    fun appliesBrightnessHysteresisAroundThreshold() {
        val belowExit = HeadlightEvaluator.evaluate(
            themeMode = ThemeMode.AUTO_HEADLIGHT,
            configNight = false,
            secureNightMode = 1,
            fytBrightnessDetect = true,
            syncSystemNightOnBrightness = false,
            currentBrightness = 120,
            threshold = 115,
            simulatedHeadlightsOn = null,
            previouslyBrightnessNight = false
        )
        assertFalse(belowExit.isNight)

        val heldNight = HeadlightEvaluator.evaluate(
            themeMode = ThemeMode.AUTO_HEADLIGHT,
            configNight = false,
            secureNightMode = 1,
            fytBrightnessDetect = true,
            syncSystemNightOnBrightness = false,
            currentBrightness = 120,
            threshold = 115,
            simulatedHeadlightsOn = null,
            previouslyBrightnessNight = true
        )
        assertTrue(heldNight.isNight)
        assertEquals(HeadlightSource.FYT_ILL_BRIGHTNESS, heldNight.source)

        val restoredDay = HeadlightEvaluator.evaluate(
            themeMode = ThemeMode.AUTO_HEADLIGHT,
            configNight = false,
            secureNightMode = 1,
            fytBrightnessDetect = true,
            syncSystemNightOnBrightness = false,
            currentBrightness = 125,
            threshold = 115,
            simulatedHeadlightsOn = null,
            previouslyBrightnessNight = true
        )
        assertFalse(restoredDay.isNight)
    }
}
