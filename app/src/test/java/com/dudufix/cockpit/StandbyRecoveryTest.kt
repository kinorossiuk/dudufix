package com.dudufix.cockpit

import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.domain.weather.WEATHER_CACHE_TTL_MILLIS
import com.dudufix.cockpit.domain.weather.cachedWeather
import com.dudufix.cockpit.domain.weather.whileWaitingForLocation
import com.dudufix.cockpit.service.FreeformWakeRecovery
import com.dudufix.cockpit.service.PendingWakeLaunch
import com.dudufix.cockpit.service.SplitLaunchGate
import com.dudufix.cockpit.service.mergePendingWakeLaunch
import com.dudufix.cockpit.ui.toWeatherHud
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StandbyRecoveryTest {
    private val targets = setOf("music", "map")
    private val guard = FreeformWakeRecovery()
    private fun check(ms: Long, focus: String?, pair: Boolean = false, ready: Boolean = true) =
        guard.shouldRestore(ms, focus, targets, focus == "home", pair, ready)

    @Test fun fytHomeHidesBothPanesAfterSuccessfulWake() {
        assertTrue(guard.arm(0))
        assertFalse(guard.arm(1_000))
        assertFalse(check(2_179, "bluetooth"))
        assertFalse(check(6_180, "map", pair = true))
        assertFalse(check(8_854, "home"))
        assertTrue(check(10_500, "home"))
        assertFalse(check(12_000, "home"))
        assertFalse(guard.arm(14_000))
    }

    @Test fun neverReclaimsOrdinaryHomeOrAnotherApp() {
        assertFalse(check(10_500, "home"))
        guard.arm(0)
        assertFalse(check(6_000, "phone"))
        assertFalse(check(9_000, "home"))
        assertFalse(check(11_000, "home"))
        guard.sleep()
        assertTrue(guard.arm(12_000))
        assertFalse(check(21_000, "home"))
        assertFalse(check(22_500, "music", pair = true))
        assertFalse(check(24_000, "home"))
        assertFalse(check(26_000, "home"))
    }

    @Test fun retryWaitsForCooldownAndExpires() {
        val gate = SplitLaunchGate(4000)
        guard.arm(0)
        assertTrue(gate.tryStart(true, 1_000))
        gate.finish(7_500)
        assertFalse(check(10_500, "map", ready = gate.canStartAutomatic(10_500)))
        assertTrue(check(12_000, "map", ready = gate.canStartAutomatic(12_000)))
        guard.sleep()
        guard.arm(20_000)
        assertFalse(check(30_000, null))
        assertFalse(check(39_000, "music"))
    }

    @Test fun shortLauncherFlashDoesNotTriggerAnotherLaunch() {
        guard.arm(0)
        assertFalse(check(9_800, "home"))
        assertFalse(check(10_200, "home"))
        assertFalse(check(10_300, "map", pair = true))
        assertFalse(check(12_000, "home"))
        assertFalse(check(13_000, "home"))
    }

    @Test fun screenOffAndManualRequestsCancelAnOutstandingRetry() {
        guard.arm(0)
        assertFalse(check(9_200, "home"))
        guard.sleep()
        assertFalse(check(10_300, "home"))
        assertTrue(guard.arm(11_000))
        assertFalse(check(20_000, "home"))
        guard.cancel()
        assertFalse(guard.arm(21_000))
        assertFalse(check(21_500, "home"))
    }

    @Test fun queuedWakePreservesBindingWithoutReopeningMapSearch() {
        val boot = PendingWakeLaunch(waitForBootBinding = true, automatic = true,
            forceResize = true, cancellableRecovery = false, coldBoot = true)
        val wake = boot.copy(waitForBootBinding = false, coldBoot = false)
        assertTrue(mergePendingWakeLaunch(boot, boot).coldBoot)
        for (merged in listOf(mergePendingWakeLaunch(boot, wake), mergePendingWakeLaunch(wake, boot))) {
            assertTrue(merged.waitForBootBinding)
            assertFalse(merged.coldBoot)
        }
    }

    @Test fun gpsLossPreservesGwangjuUntilExpiryWithoutSavingSeoul() {
        val cfg = CockpitConfig(cachedWeatherTempC = 3f, cachedWeatherCity = "경기 광주시",
            cachedWeatherTimestampMillis = 1_000, fallbackCityKey = "SEOUL")
        for (source in listOf(null, true)) {
            val reading = cachedWeather(cfg.copy(cachedWeatherFromLocation = source), 10_000)
            val waiting = requireNotNull(reading.whileWaitingForLocation())
            assertEquals("경기 광주시*", waiting.toWeatherHud().city)
            assertTrue(waiting.retryLocation && waiting.isCached)
        }
        assertNull(cachedWeather(cfg, 1_001 + WEATHER_CACHE_TTL_MILLIS).whileWaitingForLocation())
        assertNull(cachedWeather(cfg.copy(cachedWeatherFromLocation = false), 10_000).whileWaitingForLocation())
        assertNull(cachedWeather(cfg.copy(cachedWeatherCity = "서울"), 10_000).whileWaitingForLocation())
    }
}
