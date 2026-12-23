package com.dudufix.cockpit

import android.view.Surface
import android.view.accessibility.AccessibilityWindowInfo
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.ObdConnectionMode
import com.dudufix.cockpit.data.OtaReinstallMarker
import com.dudufix.cockpit.data.PipLaunchMode
import com.dudufix.cockpit.data.SplitRatioPreset
import com.dudufix.cockpit.domain.obd.BLE_HANDSHAKE_TIMEOUT_MILLIS
import com.dudufix.cockpit.domain.obd.CONNECT_TIMEOUT_MILLIS
import com.dudufix.cockpit.domain.obd.COOLANT_FRESHNESS_MILLIS
import com.dudufix.cockpit.domain.obd.ObdConnectionStatus
import com.dudufix.cockpit.domain.obd.ObdTelemetryState
import com.dudufix.cockpit.domain.obd.computeReconnectBackoffMillis
import com.dudufix.cockpit.domain.obd.expireCoolant
import com.dudufix.cockpit.domain.obd.shouldAcceptPassiveObdBroadcast
import com.dudufix.cockpit.domain.obd.shouldSkipReconnect
import com.dudufix.cockpit.domain.obd.shouldTriggerWatchdogReconnect
import com.dudufix.cockpit.domain.obd.withLiveReadings
import com.dudufix.cockpit.domain.obd.withLiveVoltage
import com.dudufix.cockpit.domain.obd.withTestCoolant
import com.dudufix.cockpit.domain.ota.OtaReleaseInfo
import com.dudufix.cockpit.domain.ota.OtaUpdater
import com.dudufix.cockpit.domain.weather.WEATHER_CACHE_TTL_MILLIS
import com.dudufix.cockpit.domain.weather.WEATHER_LOCATION_MAX_AGE_MILLIS
import com.dudufix.cockpit.domain.weather.isUsableLocation
import com.dudufix.cockpit.domain.weather.isWeatherCacheFresh
import com.dudufix.cockpit.service.FreeformDeviceSettings
import com.dudufix.cockpit.service.FreeformLayoutGeometry
import com.dudufix.cockpit.service.FreeformSupport
import com.dudufix.cockpit.service.FreeformWindowRect
import com.dudufix.cockpit.service.FreeformWindowSnapshot
import com.dudufix.cockpit.service.LayeredWindowRect
import com.dudufix.cockpit.service.PendingWakeLaunch
import com.dudufix.cockpit.service.SplitLaunchGate
import com.dudufix.cockpit.service.areAllPackagesInSnapshot
import com.dudufix.cockpit.service.areSystemSplitPanes
import com.dudufix.cockpit.service.areTwoSystemSplitPanes
import com.dudufix.cockpit.service.boundsRoughlyMatch
import com.dudufix.cockpit.service.canAcceptFreeformPanePlacement
import com.dudufix.cockpit.service.clampHudOffsetX
import com.dudufix.cockpit.service.computeFreeformPipBounds
import com.dudufix.cockpit.service.computeHorizontalNavigationInsetsPx
import com.dudufix.cockpit.service.computeMaxHudOffsetX
import com.dudufix.cockpit.service.computeNavigationBarHeightPx
import com.dudufix.cockpit.service.computeSeamGuardRect
import com.dudufix.cockpit.service.doesSnapshotMatchExpectedBounds
import com.dudufix.cockpit.service.doesSnapshotMatchFreeformLayout
import com.dudufix.cockpit.service.intrudesTopBar
import com.dudufix.cockpit.service.isAlreadySystemSplitLayout
import com.dudufix.cockpit.service.isFreeformTopBarReady
import com.dudufix.cockpit.service.isOutsideFreeformPipPair
import com.dudufix.cockpit.service.isPrimaryDockOnRight
import com.dudufix.cockpit.service.isSplitPaneOnRight
import com.dudufix.cockpit.service.isSecuritySensitivePackage
import com.dudufix.cockpit.service.shouldBlockOverlayForFocusedPackage
import com.dudufix.cockpit.service.shouldKeepOverlayBlockedOnServiceStart
import com.dudufix.cockpit.service.shouldStartWithOverlayBlocked
import com.dudufix.cockpit.service.isSystemOverlayExemptPackage
import com.dudufix.cockpit.service.isAnyWindowInExpectedPane
import com.dudufix.cockpit.service.isSystemSplitPane
import com.dudufix.cockpit.service.isSystemSplitTransitionComplete
import com.dudufix.cockpit.service.mergePendingWakeLaunch
import com.dudufix.cockpit.service.needsFreeformRelayout
import com.dudufix.cockpit.service.placeFreeformPair
import com.dudufix.cockpit.service.placeFreeformPane
import com.dudufix.cockpit.service.preferredFreeformEntry
import com.dudufix.cockpit.service.resolvePrimaryDockOnRight
import com.dudufix.cockpit.service.resolveSplitLaunchOrder
import com.dudufix.cockpit.service.selectBestLayeredWindowRect
import com.dudufix.cockpit.service.selectPrimaryWindowRect
import com.dudufix.cockpit.service.selectSplitWindowRect
import com.dudufix.cockpit.service.shouldAcceptFallbackReversedSystemSplit
import com.dudufix.cockpit.service.shouldAcceptWindowStatePackage
import com.dudufix.cockpit.service.shouldArmFreeformPipSession
import com.dudufix.cockpit.service.shouldQueueWakeLaunch
import com.dudufix.cockpit.service.spansFreeformLayout
import com.dudufix.cockpit.ui.checkedOtaReleaseForInstall
import com.dudufix.cockpit.ui.installableCachedOtaApk
import com.dudufix.cockpit.ui.isReinstallMarkerValid
import com.dudufix.cockpit.ui.pendingOtaSource
import com.dudufix.cockpit.ui.reusableOtaRelease
import com.dudufix.cockpit.ui.shouldClearOtaServerResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReviewRegressionTest {
    private val connected = ObdTelemetryState(
        status = ObdConnectionStatus.CONNECTED,
        transportLabel = "BLE GATT",
        lastUpdatedMillis = 100L
    )

    @Test
    fun gateReportsBusyUntilTheCurrentLaunchFinishes() {
        val gate = SplitLaunchGate(4000L)
        assertFalse(gate.isLaunching())
        assertTrue(gate.tryStart(automatic = false, now = 1L))
        assertTrue(gate.isLaunching())
        gate.finish(now = 2L)
        assertFalse(gate.isLaunching())
    }

    @Test
    fun duplicateWakeSignalIsNotQueuedBehindItsOwnLaunch() {
        // A duplicate screen-on/boot broadcast must not run the split twice.
        assertFalse(shouldQueueWakeLaunch(queueIfBusy = true, currentLaunchWakeLike = true))
        // A wake request arriving during a manual or drift-recovery launch is
        // queued so it runs after that launch finishes.
        assertTrue(shouldQueueWakeLaunch(queueIfBusy = true, currentLaunchWakeLike = false))
        assertFalse(shouldQueueWakeLaunch(queueIfBusy = false, currentLaunchWakeLike = false))
    }

    @Test
    fun canceledRecoveryDoesNotLockTheGateOrStartCooldown() {
        val gate = SplitLaunchGate(4000L)
        assertTrue(gate.tryStart(automatic = true, now = 100L))
        gate.abort()
        // A wake/boot launch arriving right after the canceled recovery runs.
        assertTrue(gate.tryStart(automatic = true, now = 150L))
        gate.finish(now = 200L)
        assertFalse(gate.tryStart(automatic = true, now = 4199L))
        assertTrue(gate.tryStart(automatic = true, now = 4200L))
    }

    @Test
    fun voltageStaysVisibleWhenOnlyTheCoolantPidIsMissing() {
        val coolantAt = 1_000L
        val state = connected.copy(
            coolantTempC = 92,
            batteryVoltage = 13.8,
            lastUpdatedMillis = coolantAt,
            batteryVoltageUpdatedMillis = coolantAt
        )
        val voltageAt = coolantAt + COOLANT_FRESHNESS_MILLIS + 500L
        val voltageOnly = state.withLiveVoltage(12.6, voltageAt)

        // A voltage read must not make a stale coolant look fresh.
        assertEquals(coolantAt, voltageOnly.lastUpdatedMillis)

        val expired = voltageOnly.expireCoolant(voltageAt + 1)
        assertNull(expired.coolantTempC)
        assertEquals(12.6, expired.batteryVoltage ?: 0.0, 0.001)
        assertEquals("수온 응답을 받지 못했습니다.", expired.errorMessage)

        val stillFresh = expired.expireCoolant(voltageAt + COOLANT_FRESHNESS_MILLIS - 1)
        assertEquals(12.6, stillFresh.batteryVoltage ?: 0.0, 0.001)

        val voltageExpired = stillFresh.expireCoolant(voltageAt + COOLANT_FRESHNESS_MILLIS + 1)
        assertNull(voltageExpired.batteryVoltage)
    }

    @Test
    fun freshCoolantDoesNotKeepAnExpiredVoltage() {
        val now = 50_000L
        val state = ObdTelemetryState(
            coolantTempC = 91,
            batteryVoltage = 12.4,
            status = ObdConnectionStatus.CONNECTED,
            lastUpdatedMillis = now,
            batteryVoltageUpdatedMillis = now - COOLANT_FRESHNESS_MILLIS - 1_000L
        )
        val expired = state.expireCoolant(now)
        assertEquals(91, expired.coolantTempC)
        assertNull(expired.batteryVoltage)
    }

    @Test
    fun freshVoltageAvoidsReconnectWhileCoolantIsMissing() {
        val target = "00:11:22:33:44:55"
        val cfg = CockpitConfig(obdAddress = target, obdMode = ObdConnectionMode.BLE_GATT)
        val now = 60_000L
        val liveVoltage = ObdTelemetryState(
            coolantTempC = null,
            batteryVoltage = 13.9,
            status = ObdConnectionStatus.CONNECTED,
            deviceAddress = target,
            lastUpdatedMillis = now - COOLANT_FRESHNESS_MILLIS - 1_000L,
            batteryVoltageUpdatedMillis = now - 1_000L
        )
        // A live ATRV response keeps the link up even with no coolant PID.
        assertTrue(shouldSkipReconnect(liveVoltage, target, hasTransport = true, now = now))
        assertFalse(
            shouldTriggerWatchdogReconnect(
                liveVoltage,
                cfg,
                hasTransport = true,
                now = now,
                nextRetryAtMillis = 0L
            )
        )

        val silentAdapter = liveVoltage.copy(
            batteryVoltageUpdatedMillis = now - COOLANT_FRESHNESS_MILLIS - 1_000L
        )
        assertFalse(shouldSkipReconnect(silentAdapter, target, hasTransport = true, now = now))
        assertTrue(
            shouldTriggerWatchdogReconnect(
                silentAdapter,
                cfg,
                hasTransport = true,
                now = now,
                nextRetryAtMillis = 0L
            )
        )
    }

    @Test
    fun sameBuildSwitchSurvivesInstallerPermissionInBothDirections() {
        val custom = "https://example.com/stable.json"
        for (voice in listOf(false, true)) {
            val current = OtaUpdater.updateSource(voice, custom)
            val target = OtaUpdater.officialSource(!voice)
            val marker = OtaReinstallMarker(39, 39, target, 1000)
            val pending = pendingOtaSource(marker, current, target)
            assertEquals(target, pending)
            val apk = File("other-edition.apk")
            val allowEqual = isReinstallMarkerValid(marker, 39, pending, 1001)
            assertEquals(apk, installableCachedOtaApk(apk, target, pending, 39, 39, allowSameVersion = allowEqual))
            assertNull(installableCachedOtaApk(apk, current, pending, 39, 39, allowSameVersion = true))
            assertEquals(current, pendingOtaSource(null, current, target))
            assertEquals(current, pendingOtaSource(marker.copy(serverUrl = "https://other.example/"), current, target))
        }
    }

    @Test
    fun cachedOtaApkOnlyInstallsForTheSameServer() {
        val apk = File("app-release.apk")
        assertEquals(apk, installableCachedOtaApk(apk, "https://a.example/", "https://a.example/"))
        assertNull(installableCachedOtaApk(apk, "https://a.example/", "https://b.example/"))
        assertNull(installableCachedOtaApk(apk, null, "https://a.example/"))
        assertNull(installableCachedOtaApk(null, "https://a.example/", "https://a.example/"))
        assertNull(installableCachedOtaApk(apk, "https://a.example/", null))
    }

    @Test
    fun cachedOtaApkMustBeNewerThanInstalledAndCheckedRelease() {
        val apk = File("app-release.apk")
        val url = "https://a.example/"
        // A cached file that is not newer than the installed build can never
        // be installed, even when the server still matches.
        assertNull(
            installableCachedOtaApk(apk, url, url, cachedVersionCode = 11L, currentVersionCode = 11L)
        )
        assertNull(
            installableCachedOtaApk(apk, url, url, cachedVersionCode = 10L, currentVersionCode = 11L)
        )
        assertEquals(
            apk,
            installableCachedOtaApk(apk, url, url, cachedVersionCode = 12L, currentVersionCode = 11L)
        )
        // An APK left over from an older release must not shadow the release
        // that was just checked.
        val checked = OtaReleaseInfo(
            versionCode = 12L,
            versionName = "1.0.10",
            apkUrl = "https://a.example/app.apk",
            apkSizeBytes = 1024L,
            sha256 = "",
            notes = ""
        )
        assertNull(
            installableCachedOtaApk(
                apk,
                url,
                url,
                cachedVersionCode = 11L,
                currentVersionCode = 10L,
                checkedRelease = checked
            )
        )
        assertEquals(
            apk,
            installableCachedOtaApk(
                apk,
                url,
                url,
                cachedVersionCode = 12L,
                currentVersionCode = 11L,
                checkedRelease = checked
            )
        )
    }

    @Test
    fun directApkUrlSkipsTheExactCheckedVersionGuard() {
        val directUrl = "https://example.com/dudufix-fyt7862s.apk"
        val placeholder = OtaReleaseInfo(
            versionCode = 12L,
            versionName = "직접 지정 APK",
            apkUrl = directUrl,
            apkSizeBytes = 0L,
            sha256 = "",
            notes = ""
        )
        // A direct APK can be several versions newer than the synthetic
        // installed+1 placeholder, so the exact-match guard must not run.
        assertNull(checkedOtaReleaseForInstall(placeholder, directUrl, directUrl))
        // Manifest-based OTA still requires the exact checked release.
        val manifestUrl = "https://example.com/dudufix/version.json"
        val release = placeholder.copy(apkUrl = "https://example.com/dist/dudufix-fyt7862s.apk")
        assertEquals(release, checkedOtaReleaseForInstall(release, manifestUrl, manifestUrl))
        assertNull(
            checkedOtaReleaseForInstall(
                release,
                manifestUrl,
                "https://example.com/other/version.json"
            )
        )
    }

    @Test
    fun changingOtaServerClearsThePreviousStatusResult() {
        assertTrue(shouldClearOtaServerResult("https://a.example/", "https://b.example/"))
        assertFalse(shouldClearOtaServerResult("https://a.example/", "https://a.example/"))
        assertFalse(shouldClearOtaServerResult(null, "https://b.example/"))
    }

    @Test
    fun changedOtaServerForcesANewReleaseLookup() {
        val fromServerA = OtaReleaseInfo(
            versionCode = 10,
            versionName = "1.0.8",
            apkUrl = "https://a.example/app.apk",
            apkSizeBytes = 1_000L,
            sha256 = "abc",
            notes = ""
        )
        assertEquals(fromServerA, reusableOtaRelease(fromServerA, "https://a.example/", "https://a.example/"))
        assertNull(reusableOtaRelease(fromServerA, "https://a.example/", "https://b.example/"))
        assertNull(reusableOtaRelease(fromServerA, null, "https://a.example/"))
        assertNull(reusableOtaRelease(null, "https://a.example/", "https://a.example/"))
    }

    @Test
    fun staleReadingClearsWithoutDisconnectingAdapter() {
        val reading = connected.copy(
            coolantTempC = 108,
            batteryVoltage = 12.5
        )
        val expiresAt = reading.lastUpdatedMillis + COOLANT_FRESHNESS_MILLIS
        assertEquals(reading, reading.expireCoolant(expiresAt - 1))

        val expired = reading.expireCoolant(expiresAt)
        assertEquals("--°C", expired.coolantDisplayText)
        assertNull(expired.batteryVoltage)
        assertEquals("-- V", expired.voltageDisplayText)
        assertEquals(ObdConnectionStatus.CONNECTED, expired.status)
        assertEquals("BLE GATT", expired.transportLabel)
        assertEquals("수온 응답을 받지 못했습니다.", expired.errorMessage)
    }

    @Test
    fun connectedAdapterWithNoFirstReadingReportsTimeout() {
        val expiresAt = connected.lastUpdatedMillis + COOLANT_FRESHNESS_MILLIS
        assertNull(connected.expireCoolant(expiresAt - 1).errorMessage)
        assertEquals("수온 응답을 받지 못했습니다.", connected.expireCoolant(expiresAt).errorMessage)
        assertNull(ObdTelemetryState().expireCoolant(expiresAt).errorMessage)
    }

    @Test
    fun testReadingLeavesLiveLinkAndReadingIntact() {
        val live = connected.copy(coolantTempC = 88, batteryVoltage = 14.2)
        val test = live.withTestCoolant(108)

        assertEquals("108°C 테스트", test.coolantDisplayText)
        assertTrue(test.isSimulated)
        assertEquals("14.2 V", test.voltageDisplayText)
        assertEquals(live.status, test.status)
        assertEquals(live.transportLabel, test.transportLabel)
        assertEquals("88°C", live.withTestCoolant(null).coolantDisplayText)
    }

    @Test
    fun launchGateCoalescesWakeSignalsAndAllowsManualRetry() {
        val gate = SplitLaunchGate(4000L)
        assertTrue(gate.tryStart(automatic = true, now = 100L))
        assertFalse(gate.tryStart(automatic = true, now = 5100L))
        assertFalse(gate.tryStart(automatic = false, now = 5100L))
        gate.finish(now = 5200L)
        assertFalse(gate.tryStart(automatic = true, now = 9199L))
        assertTrue(gate.tryStart(automatic = false, now = 9199L))
        gate.finish(now = 9300L)
        assertFalse(gate.tryStart(automatic = true, now = 13299L))
        assertTrue(gate.tryStart(automatic = true, now = 13300L))
    }

    @Test
    fun defaultPreviewRatioIsFiftyFifty() {
        assertEquals(SplitRatioPreset.RATIO_50_50, CockpitConfig().splitRatio)
    }

    @Test
    fun coolantShowsMeasuredTemperatureAndMissingVoltageClearsThePreviousValue() {
        val sampled = connected.withLiveReadings(tempC = 105, voltage = 13.96, voltageQueried = true, now = 200L)
        assertEquals("105°C", sampled.coolantDisplayText)
        assertEquals("14.0 V", sampled.voltageDisplayText)

        val nextCoolant = sampled.withLiveReadings(tempC = 108, voltage = null, voltageQueried = false, now = 300L)
        assertEquals("108°C", nextCoolant.coolantDisplayText)
        assertEquals("14.0 V", nextCoolant.voltageDisplayText)

        val missedVoltage = nextCoolant.withLiveReadings(tempC = 108, voltage = null, voltageQueried = true, now = 400L)
        assertEquals("108°C", missedVoltage.coolantDisplayText)
        assertEquals("-- V", missedVoltage.voltageDisplayText)
        assertEquals(ObdConnectionStatus.CONNECTED, missedVoltage.status)
    }

    @Test
    fun reconnectSkipsFreshSessionAndRetriesStaleHalfOpenSession() {
        val target = "00:11:22:33:44:55"
        val fresh = connected.copy(deviceAddress = target, lastUpdatedMillis = 1000L)
        val staleAt = 1000L + COOLANT_FRESHNESS_MILLIS

        assertTrue(shouldSkipReconnect(fresh, target, hasTransport = true, now = staleAt - 1))
        assertFalse(shouldSkipReconnect(fresh, target, hasTransport = true, now = staleAt))
        assertFalse(shouldSkipReconnect(fresh, target, hasTransport = false, now = staleAt - 1))
        assertFalse(shouldSkipReconnect(fresh, "AA:BB:CC:DD:EE:FF", hasTransport = true, now = staleAt - 1))
    }

    @Test
    fun hudOffsetClampsWithinVisibleScreenBounds() {
        val maxOffset = computeMaxHudOffsetX(screenWidthPx = 1280, hudWidthPx = 180)
        assertEquals(1100, maxOffset)
        assertEquals(0, computeMaxHudOffsetX(screenWidthPx = 160, hudWidthPx = 200))
        assertEquals(0, clampHudOffsetX(-40, maxOffset))
        assertEquals(240, clampHudOffsetX(240, maxOffset))
        assertEquals(1100, clampHudOffsetX(2000, maxOffset))
        assertEquals(0, clampHudOffsetX(50, 0))
    }

    @Test
    fun otaProgressEmissionThrottlesAndFlushesCompletion() {
        assertTrue(OtaUpdater.shouldEmitProgress(0L, 1_000_000L, 65_536L, 1_000_000L))
        assertFalse(OtaUpdater.shouldEmitProgress(1_000_000_000L, 1_050_000_000L, 131_072L, 1_000_000L))
        assertTrue(OtaUpdater.shouldEmitProgress(1_000_000_000L, 1_120_000_000L, 262_144L, 1_000_000L))
        assertTrue(OtaUpdater.shouldEmitProgress(1_000_000_000L, 1_005_000_000L, 1_000_000L, 1_000_000L))
    }

    @Test
    fun launcherOpensPipAndSettingsAndFailureRequestsDoNotRelaunch() {
        val main = "android.intent.action.MAIN"
        assertEquals(
            CockpitEntry.PIP,
            resolveCockpitEntry(main, openedSettingsAlias = false, autoLaunchPip = CockpitConfig().autoLaunchOnAppOpen)
        )
        assertEquals(CockpitEntry.PIP, resolveCockpitEntry(main, openedSettingsAlias = false, autoLaunchPip = true))
        assertEquals(CockpitEntry.PIP, resolveCockpitEntry(null, openedSettingsAlias = false, autoLaunchPip = true))
        assertEquals(CockpitEntry.SETTINGS, resolveCockpitEntry(main, openedSettingsAlias = false, autoLaunchPip = false))
        assertEquals(CockpitEntry.SETTINGS, resolveCockpitEntry(main, openedSettingsAlias = true, autoLaunchPip = true))
        assertEquals(
            CockpitEntry.SETTINGS,
            resolveCockpitEntry(MainActivity.ACTION_OPEN_SETTINGS, openedSettingsAlias = false, autoLaunchPip = true)
        )
        assertEquals(
            CockpitEntry.PIP_STATUS,
            resolveCockpitEntry(MainActivity.ACTION_SHOW_PIP_STATUS, openedSettingsAlias = false, autoLaunchPip = true)
        )
    }

    @Test
    fun hungConnectingStateTimesOutAndAllowsReconnect() {
        val target = "00:11:22:33:44:55"
        val connecting = ObdTelemetryState(
            status = ObdConnectionStatus.CONNECTING,
            deviceAddress = target,
            lastUpdatedMillis = 1_000L
        )
        assertTrue(shouldSkipReconnect(connecting, target, hasTransport = false, now = 1_000L + CONNECT_TIMEOUT_MILLIS - 1))
        assertFalse(shouldSkipReconnect(connecting, target, hasTransport = false, now = 1_000L + CONNECT_TIMEOUT_MILLIS))
    }

    @Test
    fun watchdogReconnectRespectsBackoffAndSimulationMode() {
        assertEquals(3_000L, computeReconnectBackoffMillis(-1))
        assertEquals(3_000L, computeReconnectBackoffMillis(0))
        assertEquals(5_000L, computeReconnectBackoffMillis(1))
        assertEquals(8_000L, computeReconnectBackoffMillis(2))
        assertEquals(12_000L, computeReconnectBackoffMillis(3))
        assertEquals(15_000L, computeReconnectBackoffMillis(4))
        assertEquals(15_000L, computeReconnectBackoffMillis(9))

        val target = "00:11:22:33:44:55"
        val cfg = CockpitConfig(obdAddress = target, obdMode = ObdConnectionMode.BLE_GATT)
        val errored = ObdTelemetryState(status = ObdConnectionStatus.ERROR, deviceAddress = target, lastUpdatedMillis = 5_000L)

        assertFalse(shouldTriggerWatchdogReconnect(errored, CockpitConfig(), hasTransport = false, now = 10_000L, nextRetryAtMillis = 0L))
        assertFalse(shouldTriggerWatchdogReconnect(errored, cfg.copy(obdMode = ObdConnectionMode.SIMULATION), hasTransport = false, now = 10_000L, nextRetryAtMillis = 0L))
        assertFalse(shouldTriggerWatchdogReconnect(errored.copy(status = ObdConnectionStatus.SCANNING), cfg, hasTransport = false, now = 10_000L, nextRetryAtMillis = 0L))
        assertFalse(shouldTriggerWatchdogReconnect(errored, cfg, hasTransport = false, now = 9_999L, nextRetryAtMillis = 10_000L))
        assertTrue(shouldTriggerWatchdogReconnect(errored, cfg, hasTransport = false, now = 10_000L, nextRetryAtMillis = 10_000L))
        // A slow poll cycle must not be interrupted by the watchdog.
        assertTrue(shouldTriggerWatchdogReconnect(errored, cfg, hasTransport = true, now = 10_000L, nextRetryAtMillis = 0L))
        assertFalse(
            shouldTriggerWatchdogReconnect(
                errored,
                cfg,
                hasTransport = true,
                now = 10_000L,
                nextRetryAtMillis = 0L,
                pollLoopActive = true
            )
        )
    }

    @Test
    fun splitLaunchOrderPlacesLeftAndRightAppsCorrectlyByDockSide() {
        assertFalse(isPrimaryDockOnRight(Surface.ROTATION_0, isLandscape = true))
        assertTrue(isPrimaryDockOnRight(Surface.ROTATION_270, isLandscape = true))
        assertFalse(isPrimaryDockOnRight(Surface.ROTATION_90, isLandscape = true))
        assertFalse(isPrimaryDockOnRight(Surface.ROTATION_0, isLandscape = false))

        assertEquals("nmap" to "ytm", resolveSplitLaunchOrder("ytm", "nmap", primaryDocksOnRight = true))
        assertEquals("ytm" to "nmap", resolveSplitLaunchOrder("ytm", "nmap", primaryDocksOnRight = false))
    }

    @Test
    fun observedPrimaryDockSideOverridesHeuristicAndDetectsPhysicalSide() {
        assertFalse(resolvePrimaryDockOnRight(null, Surface.ROTATION_0, isLandscape = true))
        assertTrue(resolvePrimaryDockOnRight(true, Surface.ROTATION_0, isLandscape = true))
        assertFalse(resolvePrimaryDockOnRight(false, Surface.ROTATION_270, isLandscape = true))
        assertFalse(resolvePrimaryDockOnRight(true, Surface.ROTATION_0, isLandscape = false))

        assertFalse(isSplitPaneOnRight(FreeformWindowRect(0, 0, 636, 662), 1280))
        assertFalse(isSplitPaneOnRight(FreeformWindowRect(0, 0, 220, 662), 1280))
        assertTrue(isSplitPaneOnRight(FreeformWindowRect(644, 0, 1280, 662), 1280))
        assertTrue(isSplitPaneOnRight(FreeformWindowRect(1060, 0, 1280, 662), 1280))
        assertFalse(isSplitPaneOnRight(FreeformWindowRect(72, 0, 672, 662), 1280))
    }

    @Test
    fun fallbackReversedSystemSplitAcceptsSideBySidePanesWithoutFreeformChrome() {
        val reversedLeft = FreeformWindowRect(644, 24, 1280, 672)
        val reversedRight = FreeformWindowRect(0, 24, 636, 672)
        val fullscreen = FreeformWindowRect(0, 24, 1280, 672)

        assertTrue(
            shouldAcceptFallbackReversedSystemSplit(
                first = reversedLeft,
                second = reversedRight,
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 720,
                freeformChromeDetected = false
            )
        )
        assertFalse(
            shouldAcceptFallbackReversedSystemSplit(
                first = reversedLeft,
                second = reversedRight,
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 720,
                freeformChromeDetected = true
            )
        )
        assertFalse(
            shouldAcceptFallbackReversedSystemSplit(
                first = fullscreen,
                second = reversedRight,
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 720,
                freeformChromeDetected = false
            )
        )
    }

    @Test
    fun layeredWindowSelectionPrefersUnoccludedFreeformPaneOverBackgroundFullscreen() {
        val expected = FreeformWindowRect(641, 48, 1280, 662)
        val fullscreen = FreeformWindowRect(0, 0, 1280, 662)
        val dialog = FreeformWindowRect(700, 200, 1100, 500)

        assertEquals(
            expected,
            selectBestLayeredWindowRect(
                candidates = listOf(
                    LayeredWindowRect(layer = 5, rect = fullscreen),
                    LayeredWindowRect(layer = 10, rect = expected)
                ),
                expected = expected
            )
        )
        assertEquals(
            fullscreen,
            selectBestLayeredWindowRect(
                candidates = listOf(
                    LayeredWindowRect(layer = 10, rect = expected),
                    LayeredWindowRect(layer = 15, rect = fullscreen)
                ),
                expected = expected
            )
        )
        assertEquals(
            expected,
            selectBestLayeredWindowRect(
                candidates = listOf(
                    LayeredWindowRect(layer = 10, rect = expected),
                    LayeredWindowRect(layer = 12, rect = dialog)
                ),
                expected = expected
            )
        )
        assertEquals(
            fullscreen,
            selectBestLayeredWindowRect(
                candidates = listOf(LayeredWindowRect(layer = 10, rect = fullscreen)),
                expected = expected
            )
        )
    }

    @Test
    fun splitWindowSelectionPrefersSplitPaneOverBackgroundFullscreen() {
        val splitPane = FreeformWindowRect(0, 0, 636, 662)
        val fullscreen = FreeformWindowRect(0, 0, 1280, 662)
        val dialog = FreeformWindowRect(100, 150, 420, 450)

        assertEquals(
            splitPane,
            selectSplitWindowRect(
                candidates = listOf(fullscreen, splitPane),
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 662
            )
        )
        assertEquals(
            splitPane,
            selectSplitWindowRect(
                candidates = listOf(dialog, splitPane),
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 662
            )
        )
        assertEquals(
            fullscreen,
            selectSplitWindowRect(
                candidates = listOf(fullscreen),
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 662
            )
        )
    }

    @Test
    fun systemSplitRejectsCenteredSmallWindow() {
        val fullscreen = FreeformWindowRect(0, 0, 1280, 662)
        val small = FreeformWindowRect(458, 151, 758, 449)
        val selected = selectSplitWindowRect(listOf(fullscreen, small), true, 1280, 662)
        assertEquals(fullscreen, selected)
        assertEquals(small, selectSplitWindowRect(listOf(small), true, 1280, 662))
        assertFalse(isSystemSplitPane(small, true, 1280, 662))
        assertFalse(isSystemSplitPane(selected!!, true, 1280, 662))
        assertFalse(isSystemSplitTransitionComplete(selected, null, true, 1280, 662, false))
    }

    @Test
    fun systemSplitRejectsDisjointPanes() {
        val first = FreeformWindowRect(100, 100, 580, 320)
        val second = FreeformWindowRect(620, 362, 1180, 582)
        assertFalse(areSystemSplitPanes(first, second, true, 1280, 662))
        assertFalse(areTwoSystemSplitPanes(second, first, true, 1280, 662))
        assertFalse(shouldAcceptFallbackReversedSystemSplit(second, first, true, 1280, 662, false))
        val snapshot = FreeformWindowSnapshot("map", mapOf("music" to first, "map" to second))
        val expected = mapOf(
            "music" to FreeformWindowRect(0, 500, 636, 662),
            "map" to FreeformWindowRect(644, 500, 1280, 662)
        )
        assertFalse(isAlreadySystemSplitLayout(snapshot, expected, true, 1280, 662, lastLaunchWasSystemSplit = true))
    }

    @Test
    fun systemSplitValidatesEdgesCrossAxisAndOverlapInBothOrientations() {
        val narrow = FreeformWindowRect(0, 0, 220, 662)
        val other = FreeformWindowRect(228, 0, 1280, 662)
        val popup = FreeformWindowRect(0, 100, 220, 400)
        val fullscreen = FreeformWindowRect(0, 0, 1280, 662)
        assertTrue(isSystemSplitPane(narrow, true, 1280, 662))
        assertTrue(areSystemSplitPanes(narrow, other, true, 1280, 662))
        assertEquals(narrow, selectSplitWindowRect(listOf(fullscreen, popup, narrow), true, 1280, 662))
        assertFalse(isSystemSplitPane(popup, true, 1280, 662))
        assertFalse(isSystemSplitPane(FreeformWindowRect(300, 0, 900, 662), true, 1280, 662))
        assertFalse(isSystemSplitPane(narrow, true, 0, 662))

        val left = FreeformWindowRect(20, 0, 636, 530)
        val right = FreeformWindowRect(644, 132, 1255, 662)
        assertTrue(isSystemSplitPane(left, true, 1280, 662))
        assertTrue(isSystemSplitPane(right, true, 1280, 662))
        assertFalse(areSystemSplitPanes(left, right, true, 1280, 662))
        assertFalse(areTwoSystemSplitPanes(right, left, true, 1280, 662))
        assertFalse(isSystemSplitTransitionComplete(left, right, true, 1280, 662, false))
        assertFalse(shouldAcceptFallbackReversedSystemSplit(right, left, true, 1280, 662, false))
        val snapshot = FreeformWindowSnapshot("map", mapOf("music" to left, "map" to right))
        val expected = mapOf(
            "music" to FreeformWindowRect(0, 200, 636, 662),
            "map" to FreeformWindowRect(644, 200, 1280, 662)
        )
        assertFalse(isAlreadySystemSplitLayout(snapshot, expected, true, 1280, 662, lastLaunchWasSystemSplit = true))

        val top = FreeformWindowRect(24, 24, 696, 636)
        val bottom = FreeformWindowRect(24, 644, 696, 1240)
        assertTrue(areSystemSplitPanes(top, bottom, false, 1280, 720))
        assertTrue(areTwoSystemSplitPanes(bottom, top, false, 1280, 720))
        assertFalse(isSystemSplitPane(FreeformWindowRect(200, 300, 500, 700), false, 1280, 720))
        val shiftedTop = FreeformWindowRect(0, 24, 576, 636)
        val shiftedBottom = FreeformWindowRect(144, 644, 720, 1240)
        assertTrue(isSystemSplitPane(shiftedTop, false, 1280, 720))
        assertTrue(isSystemSplitPane(shiftedBottom, false, 1280, 720))
        assertFalse(areTwoSystemSplitPanes(shiftedTop, shiftedBottom, false, 1280, 720))

        assertTrue(
            areSystemSplitPanes(
                FreeformWindowRect(0, 48, 954, 1008),
                FreeformWindowRect(966, 48, 1920, 1008),
                true, 1920, 1080
            )
        )
    }

    @Test
    fun freeformPipBoundsMatchRatiosAndLeaveTopCockpitBarUncovered() {
        assertEquals(PipLaunchMode.FREEFORM_PIP, CockpitConfig().pipLaunchMode)

        val (left35, right35) = computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 24,
            navBarHeightPx = 48,
            topBarHeightPx = 48,
            edgePaddingPx = 10,
            centerGapPx = 10,
            leftWeight = 0.35f
        )
        assertEquals(10, left35.left)
        assertEquals(82, left35.top)
        assertEquals(662, left35.bottom)
        assertEquals(82, right35.top)
        assertEquals(662, right35.bottom)
        assertEquals(1270, right35.right)
        assertEquals(10, right35.left - left35.right)
        val usable = 1280 - 20 - 10 // 1250
        assertEquals(438, left35.right - left35.left)

        val (left50, right50) = computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 24,
            navBarHeightPx = 48,
            topBarHeightPx = 48,
            edgePaddingPx = 10,
            centerGapPx = 10,
            leftWeight = 0.50f
        )
        assertEquals(625, left50.right - left50.left)
        assertEquals(625, right50.right - right50.left)
        assertEquals(10, right50.left - left50.right)
    }

    @Test
    fun freeformBoundsMatcherAcceptsMinorRoundingAndRejectsRatioMismatch() {
        val (left50, right50) = computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 24,
            navBarHeightPx = 48,
            topBarHeightPx = 44,
            edgePaddingPx = 16,
            centerGapPx = 12,
            leftWeight = 0.50f
        )
        val (left35, right35) = computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 24,
            navBarHeightPx = 48,
            topBarHeightPx = 44,
            edgePaddingPx = 16,
            centerGapPx = 12,
            leftWeight = 0.35f
        )
        assertTrue(
            boundsRoughlyMatch(
                actualLeft = left50.left + 8,
                actualTop = left50.top,
                actualRight = left50.right - 6,
                actualBottom = left50.bottom + 4,
                expected = left50
            )
        )
        assertFalse(
            boundsRoughlyMatch(
                actualLeft = left50.left,
                actualTop = left50.top,
                actualRight = left50.right,
                actualBottom = left50.bottom,
                expected = left35
            )
        )
        assertFalse(
            boundsRoughlyMatch(
                actualLeft = right50.left,
                actualTop = right50.top,
                actualRight = right50.right,
                actualBottom = right50.bottom,
                expected = right35
            )
        )
    }

    @Test
    fun fullBleedFreeformPipBoundsStartAtStatusBarWithEdgeToEdgeWidth() {
        val (left35, right35) = computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 24,
            navBarHeightPx = 48,
            topBarHeightPx = 0,
            edgePaddingPx = 0,
            centerGapPx = 2,
            leftWeight = 0.35f
        )
        assertEquals(0, left35.left)
        assertEquals(24, left35.top)
        assertEquals(672, left35.bottom)
        assertEquals(24, right35.top)
        assertEquals(672, right35.bottom)
        assertEquals(1280, right35.right)
        assertEquals(2, right35.left - left35.right)

        val (left50, right50) = computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 24,
            navBarHeightPx = 48,
            topBarHeightPx = 0,
            edgePaddingPx = 0,
            centerGapPx = 2,
            leftWeight = 0.50f
        )
        assertEquals(0, left50.left)
        assertEquals(639, left50.right)
        assertEquals(641, right50.left)
        assertEquals(1280, right50.right)
    }

    @Test
    fun seamGuardRectCoversFocusedWindowOuterResizeZoneInBothRatios() {
        val (left35, right35) = computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 24,
            navBarHeightPx = 48,
            topBarHeightPx = 0,
            edgePaddingPx = 0,
            centerGapPx = 2,
            leftWeight = 0.35f
        )
        val guard35LeftFocused = computeSeamGuardRect(
            leftBounds = left35,
            rightBounds = right35,
            topBarHeightPx = 46,
            statusBarHeightPx = 24,
            focusedIsRight = false,
            guardWidthPx = 40,
            overlapPx = 4,
            screenWidthPx = 1280
        )
        assertEquals(443, guard35LeftFocused.x)
        assertEquals(46, guard35LeftFocused.y)
        assertEquals(40, guard35LeftFocused.width)
        assertEquals(602, guard35LeftFocused.height)

        val guard35RightFocused = computeSeamGuardRect(
            leftBounds = left35,
            rightBounds = right35,
            topBarHeightPx = 46,
            statusBarHeightPx = 24,
            focusedIsRight = true,
            guardWidthPx = 40,
            overlapPx = 4,
            screenWidthPx = 1280
        )
        assertEquals(413, guard35RightFocused.x)
        assertEquals(46, guard35RightFocused.y)
        assertEquals(40, guard35RightFocused.width)

        val (left50, right50) = computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 24,
            navBarHeightPx = 48,
            topBarHeightPx = 0,
            edgePaddingPx = 0,
            centerGapPx = 2,
            leftWeight = 0.50f
        )
        val guard50LeftFocused = computeSeamGuardRect(
            leftBounds = left50,
            rightBounds = right50,
            topBarHeightPx = 46,
            statusBarHeightPx = 24,
            focusedIsRight = false,
            guardWidthPx = 40,
            overlapPx = 4,
            screenWidthPx = 1280
        )
        assertEquals(635, guard50LeftFocused.x)

        val guard50RightFocused = computeSeamGuardRect(
            leftBounds = left50,
            rightBounds = right50,
            topBarHeightPx = 46,
            statusBarHeightPx = 24,
            focusedIsRight = true,
            guardWidthPx = 40,
            overlapPx = 4,
            screenWidthPx = 1280
        )
        assertEquals(605, guard50RightFocused.x)

        assertFalse(
            boundsRoughlyMatch(
                actualLeft = 434,
                actualTop = right35.top,
                actualRight = right35.right,
                actualBottom = right35.bottom,
                expected = right35,
                tolerancePx = 8
            )
        )
    }

    @Test
    fun freeformSnapshotChecksVisibilityAndBoundsInSinglePass() {
        val leftPkg = "com.google.android.apps.youtube.music"
        val rightPkg = "com.google.android.apps.maps"
        val expected = mapOf(
            leftPkg to FreeformWindowRect(0, 24, 639, 672),
            rightPkg to FreeformWindowRect(641, 24, 1280, 672)
        )
        val matchedSnapshot = FreeformWindowSnapshot(
            focusedPackage = rightPkg,
            visibleBoundsByPackage = mapOf(
                leftPkg to FreeformWindowRect(0, 24, 639, 672),
                rightPkg to FreeformWindowRect(641, 24, 1280, 672)
            )
        )
        assertTrue(areAllPackagesInSnapshot(matchedSnapshot, setOf(leftPkg, rightPkg)))
        assertTrue(doesSnapshotMatchExpectedBounds(matchedSnapshot, expected, tolerancePx = 8))

        val driftedSnapshot = matchedSnapshot.copy(
            visibleBoundsByPackage = mapOf(
                leftPkg to FreeformWindowRect(0, 24, 520, 672),
                rightPkg to FreeformWindowRect(641, 24, 1280, 672)
            )
        )
        assertTrue(areAllPackagesInSnapshot(driftedSnapshot, setOf(leftPkg, rightPkg)))
        assertFalse(doesSnapshotMatchExpectedBounds(driftedSnapshot, expected, tolerancePx = 8))

        val missingSnapshot = matchedSnapshot.copy(
            visibleBoundsByPackage = mapOf(rightPkg to FreeformWindowRect(641, 24, 1280, 672))
        )
        assertFalse(areAllPackagesInSnapshot(missingSnapshot, setOf(leftPkg, rightPkg)))
        assertFalse(doesSnapshotMatchExpectedBounds(missingSnapshot, expected, tolerancePx = 8))
    }

    @Test
    fun freeformLaunchRequiresBothAppsInTheirPanesBelowTheMenu() {
        val expected = mapOf(
            "music" to FreeformWindowRect(0, 70, 639, 672),
            "map" to FreeformWindowRect(641, 70, 1280, 672)
        )
        val fullscreen = FreeformWindowRect(0, 24, 1280, 672)
        val twoFullscreenApps = FreeformWindowSnapshot(
            focusedPackage = "map",
            visibleBoundsByPackage = mapOf("music" to fullscreen, "map" to fullscreen)
        )
        assertFalse(doesSnapshotMatchExpectedBounds(twoFullscreenApps, expected))
        val menuOverlap = FreeformWindowSnapshot(
            focusedPackage = "map",
            visibleBoundsByPackage = expected + ("map" to expected.getValue("map").copy(top = 24))
        )
        assertFalse(doesSnapshotMatchExpectedBounds(menuOverlap, expected))
        assertTrue(doesSnapshotMatchExpectedBounds(menuOverlap.copy(visibleBoundsByPackage = expected), expected))
    }

    @Test
    fun freeformLayoutAcceptsInsetTouchableFramesBelowTheMenu() {
        val expected = linkedMapOf(
            "music" to FreeformWindowRect(0, 70, 639, 672),
            "map" to FreeformWindowRect(641, 70, 1280, 672)
        )
        val insetFrames = FreeformWindowSnapshot(
            focusedPackage = "map",
            visibleBoundsByPackage = mapOf(
                "music" to FreeformWindowRect(12, 82, 627, 660),
                "map" to FreeformWindowRect(653, 82, 1268, 660)
            )
        )

        assertTrue(doesSnapshotMatchFreeformLayout(insetFrames, expected))
        assertTrue(canAcceptFreeformPanePlacement(insetFrames, "music", expected))
        assertTrue(canAcceptFreeformPanePlacement(insetFrames, "map", expected))
        assertFalse(needsFreeformRelayout(insetFrames, expected))

        val mapFrame = insetFrames.visibleBoundsByPackage.getValue("map")
        val coversMenu = insetFrames.copy(
            visibleBoundsByPackage = insetFrames.visibleBoundsByPackage + ("map" to mapFrame.copy(top = 62))
        )
        assertTrue(needsFreeformRelayout(coversMenu, expected))

        val wrongRatio = insetFrames.copy(
            visibleBoundsByPackage = insetFrames.visibleBoundsByPackage + ("map" to mapFrame.copy(left = 700))
        )
        assertTrue(needsFreeformRelayout(wrongRatio, expected))
    }

    @Test
    fun freeformWindowCannotOverlapMenuEvenWithinPositionTolerance() {
        val expected = mapOf(
            "music" to FreeformWindowRect(0, 70, 639, 672),
            "map" to FreeformWindowRect(641, 70, 1280, 672)
        )
        val overlapping = FreeformWindowSnapshot(
            focusedPackage = "map",
            visibleBoundsByPackage = mapOf(
                "music" to FreeformWindowRect(0, 50, 639, 672),
                "map" to FreeformWindowRect(641, 70, 1280, 672)
            )
        )
        // 20 px of menu overlap is inside the generic 24 px position
        // tolerance, but it hides the menu buttons and must still fail.
        assertFalse(doesSnapshotMatchExpectedBounds(overlapping, expected, tolerancePx = 24))
        assertTrue(needsFreeformRelayout(overlapping, expected, tolerancePx = 24))
        assertTrue(intrudesTopBar(FreeformWindowRect(0, 50, 639, 672), menuBottomPx = 70))
        assertFalse(intrudesTopBar(FreeformWindowRect(0, 70, 639, 672), menuBottomPx = 70))

        // Drifting downward only adds a gap under the menu and stays valid.
        val lowered = overlapping.copy(
            visibleBoundsByPackage = mapOf(
                "music" to FreeformWindowRect(0, 72, 639, 672),
                "map" to FreeformWindowRect(641, 72, 1280, 672)
            )
        )
        assertTrue(doesSnapshotMatchExpectedBounds(lowered, expected, tolerancePx = 24))
    }

    @Test
    fun freeformSeamOverlapIsRejectedEvenWhenEachPaneIsWithinTolerance() {
        val leftPkg = "music"
        val rightPkg = "map"
        val expected = mapOf(
            leftPkg to FreeformWindowRect(0, 70, 639, 672),
            rightPkg to FreeformWindowRect(641, 70, 1280, 672)
        )
        // Each pane is only 11 px from its expected edge, so the per-pane
        // 24 px tolerance accepts both, yet they cover each other by 20 px.
        val seamOverlap = FreeformWindowSnapshot(
            focusedPackage = rightPkg,
            visibleBoundsByPackage = mapOf(
                leftPkg to FreeformWindowRect(0, 70, 650, 672),
                rightPkg to FreeformWindowRect(630, 70, 1280, 672)
            )
        )
        assertTrue(doesSnapshotMatchExpectedBounds(seamOverlap, expected, tolerancePx = 24))
        assertFalse(doesSnapshotMatchFreeformLayout(seamOverlap, expected, tolerancePx = 24))
        assertTrue(needsFreeformRelayout(seamOverlap, expected, tolerancePx = 24))

        // A 3 px gap between the panes is still a valid, non-overlapping seam.
        val adjacent = seamOverlap.copy(
            visibleBoundsByPackage = mapOf(
                leftPkg to FreeformWindowRect(0, 70, 650, 672),
                rightPkg to FreeformWindowRect(653, 70, 1280, 672)
            )
        )
        assertTrue(doesSnapshotMatchFreeformLayout(adjacent, expected, tolerancePx = 24))
        assertFalse(needsFreeformRelayout(adjacent, expected, tolerancePx = 24))
    }

    @Test
    fun pipSessionClearsWhenDriverLeavesThePair() {
        val leftPkg = "music"
        val rightPkg = "map"
        val ownPkg = "com.dudufix.cockpit"
        // Home screen or another app ends the PIP session, so a later
        // single-app launch is not pulled back into PIP.
        assertTrue(isOutsideFreeformPipPair("com.android.launcher3", leftPkg, rightPkg, ownPkg))
        assertTrue(isOutsideFreeformPipPair("com.spotify.music", leftPkg, rightPkg, ownPkg))
        assertFalse(isOutsideFreeformPipPair(leftPkg, leftPkg, rightPkg, ownPkg))
        assertFalse(isOutsideFreeformPipPair(rightPkg, leftPkg, rightPkg, ownPkg))
        // Opening and closing Settings over the pair must not end the session:
        // the restored windows stay recoverable.
        assertFalse(isOutsideFreeformPipPair(ownPkg, leftPkg, rightPkg, ownPkg))
        // System dialogs must not end the session.
        assertFalse(isOutsideFreeformPipPair("com.android.systemui", leftPkg, rightPkg, ownPkg))
        assertFalse(isOutsideFreeformPipPair("com.android.permissioncontroller", leftPkg, rightPkg, ownPkg))
        assertFalse(isOutsideFreeformPipPair(null, leftPkg, rightPkg, ownPkg))
        assertFalse(isOutsideFreeformPipPair("", leftPkg, rightPkg, ownPkg))
    }

    @Test
    fun freeformSessionArmsOnlyWhenPairHasFocusAfterLaunch() {
        val leftPkg = "music"
        val rightPkg = "map"
        assertTrue(shouldArmFreeformPipSession(null, leftPkg, rightPkg))
        assertTrue(shouldArmFreeformPipSession(leftPkg, leftPkg, rightPkg))
        assertTrue(shouldArmFreeformPipSession(rightPkg, leftPkg, rightPkg))
        // The driver went home or to another app while the launch was still
        // finishing: the pair must not become recoverable afterwards.
        assertFalse(shouldArmFreeformPipSession("com.android.launcher3", leftPkg, rightPkg))
        assertFalse(shouldArmFreeformPipSession("com.spotify.music", leftPkg, rightPkg))
        assertFalse(shouldArmFreeformPipSession("com.dudufix.cockpit", leftPkg, rightPkg))
    }

    @Test
    fun freeformPaneRetryRejectsSeamOverlapBetweenValidPanes() {
        val leftPkg = "music"
        val rightPkg = "map"
        val expected = mapOf(
            leftPkg to FreeformWindowRect(0, 70, 639, 672),
            rightPkg to FreeformWindowRect(641, 70, 1280, 672)
        )

        val leftOnly = FreeformWindowSnapshot(
            focusedPackage = leftPkg,
            visibleBoundsByPackage = mapOf(leftPkg to expected.getValue(leftPkg))
        )
        // Music is already placed and only Map is missing: Music must not be
        // relaunched, while Map still has to be opened.
        assertTrue(canAcceptFreeformPanePlacement(leftOnly, leftPkg, expected))
        assertFalse(canAcceptFreeformPanePlacement(leftOnly, rightPkg, expected))

        val matched = FreeformWindowSnapshot(focusedPackage = rightPkg, visibleBoundsByPackage = expected)
        assertTrue(canAcceptFreeformPanePlacement(matched, leftPkg, expected))
        assertTrue(canAcceptFreeformPanePlacement(matched, rightPkg, expected))

        // Each pane is within the 8 px position tolerance, yet they overlap by
        // 12 px, so both pane passes must fall through to a forced relayout.
        val seamOverlap = FreeformWindowSnapshot(
            focusedPackage = rightPkg,
            visibleBoundsByPackage = mapOf(
                leftPkg to FreeformWindowRect(0, 70, 645, 672),
                rightPkg to FreeformWindowRect(633, 70, 1280, 672)
            )
        )
        assertTrue(doesSnapshotMatchExpectedBounds(seamOverlap, expected))
        assertFalse(canAcceptFreeformPanePlacement(seamOverlap, leftPkg, expected))
        assertFalse(canAcceptFreeformPanePlacement(seamOverlap, rightPkg, expected))

        // A badly placed counterpart is that pane's own problem: this pane can
        // be accepted and the other pass will reposition it.
        val counterpartFullscreen = FreeformWindowSnapshot(
            focusedPackage = rightPkg,
            visibleBoundsByPackage = mapOf(
                leftPkg to expected.getValue(leftPkg),
                rightPkg to FreeformWindowRect(0, 24, 1280, 672)
            )
        )
        assertTrue(canAcceptFreeformPanePlacement(counterpartFullscreen, leftPkg, expected))
        assertFalse(canAcceptFreeformPanePlacement(counterpartFullscreen, rightPkg, expected))
    }

    @Test
    fun voiceLaunchAcceptsThePaneEvenWhenAFullscreenWindowIsAlsoVisible() {
        val expectedPane = FreeformWindowRect(641, 46, 1280, 672)
        val fullscreen = FreeformWindowRect(0, 24, 1280, 672)
        val onlyFullscreen = mapOf("right" to listOf(fullscreen))
        val bothWindows = mapOf("right" to listOf(fullscreen, expectedPane))

        assertFalse(isAnyWindowInExpectedPane(onlyFullscreen, "right", expectedPane))
        assertTrue(isAnyWindowInExpectedPane(bothWindows, "right", expectedPane))
        assertTrue(isAnyWindowInExpectedPane(mapOf("right" to listOf(expectedPane)), "right", expectedPane))
        assertFalse(isAnyWindowInExpectedPane(emptyMap(), "right", expectedPane))
    }

    @Test
    fun anAdvertisedFreeformDeviceStillNeedsItsResizeSettingChecked() {
        val device = FreeformDeviceSettings(advertised = true, enabled = false, forceResizable = false)
        assertEquals(listOf("force_resizable_activities"), device.changesNeeded())
        assertEquals(FreeformSupport.RESTART_REQUIRED, device.support(restartPending = true))
        assertEquals(FreeformSupport.READY, device.support(restartPending = false))
        assertTrue(device.copy(forceResizable = true).changesNeeded().isEmpty())

        val softwareOnly = device.copy(advertised = false)
        assertEquals(listOf("enable_freeform_support", "force_resizable_activities"), softwareOnly.changesNeeded())
        assertEquals(FreeformSupport.DISABLED, softwareOnly.support(restartPending = false))
    }

    @Test
    fun coldNaverMapUsesItsMainScreenAndVisibleAppsKeepTheirLauncherEntry() {
        assertEquals("VIEW", preferredFreeformEntry("MAIN", "VIEW", alreadyVisible = false))
        assertEquals("MAIN", preferredFreeformEntry("MAIN", "VIEW", alreadyVisible = true))
        assertEquals("MAIN", preferredFreeformEntry("MAIN", null, alreadyVisible = false))
    }

    @Test
    fun identifiesTheFullscreenWindowInTheVehiclePipLog() {
        val layout = FreeformLayoutGeometry(
            leftBounds = FreeformWindowRect(0, 48, 639, 662),
            rightBounds = FreeformWindowRect(641, 48, 1280, 662),
            screenWidthPx = 1280,
            statusBarHeightPx = 0
        )
        assertTrue(spansFreeformLayout(FreeformWindowRect(0, 0, 1280, 662), layout))
        assertFalse(spansFreeformLayout(FreeformWindowRect(458, 151, 758, 449), layout))
        assertFalse(spansFreeformLayout(layout.leftBounds, layout))
    }

    @Test
    fun freeformPairRequestsBothAppsBeforeWaitingForPlacement() = runBlocking {
        val events = mutableListOf<String>()

        assertTrue(
            placeFreeformPair(
                requestLeft = { events.add("music requested") },
                requestRight = { events.add("map requested") },
                recoverLeft = { error("The pair is already in place") },
                recoverRight = { error("The pair is already in place") },
                awaitPair = {
                    events.add("check pair")
                    true
                }
            )
        )
        assertEquals(listOf("music requested", "map requested", "check pair"), events)
    }

    @Test
    fun fullscreenMusicDoesNotBlockMapAndCanBeRepositionedAfterItOpens() = runBlocking {
        val expected = mapOf(
            "music" to FreeformWindowRect(0, 70, 639, 672),
            "map" to FreeformWindowRect(641, 70, 1280, 672)
        )
        val visible = mutableMapOf<String, FreeformWindowRect>()
        val launches = mutableListOf<String>()

        assertTrue(
            placeFreeformPair(
                requestLeft = {
                    launches.add("music")
                    visible["music"] = FreeformWindowRect(0, 24, 1280, 672)
                },
                requestRight = {
                    launches.add("map")
                    visible["map"] = expected.getValue("map")
                },
                recoverRight = {
                    assertTrue(canAcceptFreeformPanePlacement(FreeformWindowSnapshot("map", visible), "map", expected))
                },
                recoverLeft = {
                    launches.add("restore music")
                    visible["music"] = expected.getValue("music")
                },
                awaitPair = {
                    doesSnapshotMatchFreeformLayout(FreeformWindowSnapshot("map", visible), expected)
                }
            )
        )
        assertEquals(listOf("music", "map", "restore music"), launches)
    }

    @Test
    fun fullscreenAppsGetOnlyOneRecoveryPassWhenThePairNeverSettles() = runBlocking {
        val launches = mutableListOf<String>()

        assertFalse(
            placeFreeformPair(
                requestLeft = { launches.add("music") },
                requestRight = { launches.add("map") },
                recoverLeft = { launches.add("restore music") },
                recoverRight = { launches.add("restore map") },
                awaitPair = { false }
            )
        )
        assertEquals(listOf("music", "map", "restore map", "restore music"), launches)
    }

    @Test
    fun coldNaverMapTriesItsMainScreenBeforeReusingTheLauncher() = runBlocking {
        var visible = false
        val launches = mutableListOf<String>()

        assertTrue(
            placeFreeformPane(
                isPlaced = { false },
                isVisible = { visible },
                launchFreeform = {
                    launches.add("freeform")
                    visible
                },
                launchMainScreen = {
                    launches.add("map main screen")
                    visible = true
                    true
                },
                launchNormally = { error("The map entry point already opened the app") },
                retryMisplaced = { error("The map reached its requested bounds") }
            )
        )
        assertEquals(listOf("freeform", "map main screen", "freeform"), launches)
    }

    @Test
    fun noWindowFromNaverMapMainScreenStillTriesTheLauncher() = runBlocking {
        val launches = mutableListOf<String>()

        assertFalse(
            placeFreeformPane(
                isPlaced = { false },
                isVisible = { false },
                launchFreeform = {
                    launches.add("freeform")
                    false
                },
                launchMainScreen = {
                    launches.add("map main screen")
                    false
                },
                launchNormally = {
                    launches.add("launcher")
                    false
                },
                retryMisplaced = { error("There is no window to reposition") }
            )
        )
        assertEquals(listOf("freeform", "map main screen", "launcher"), launches)
    }

    @Test
    fun coldFreeformLaunchOpensMissingAppNormallyBeforeRetryingPlacement() = runBlocking {
        var visible = false
        val launches = mutableListOf<String>()

        assertTrue(
            placeFreeformPane(
                isPlaced = { false },
                isVisible = { visible },
                launchFreeform = {
                    launches.add("freeform")
                    visible
                },
                launchNormally = {
                    launches.add("launcher")
                    visible = true
                    true
                },
                retryMisplaced = { error("The pane reached its requested bounds") }
            )
        )
        assertEquals(listOf("freeform", "launcher", "freeform"), launches)
    }

    @Test
    fun coldFreeformLaunchFailsWhenTheNormalLauncherNeverShowsTheApp() = runBlocking {
        var freeformAttempts = 0
        var launcherAttempts = 0

        assertFalse(
            placeFreeformPane(
                isPlaced = { false },
                isVisible = { false },
                launchFreeform = {
                    freeformAttempts++
                    false
                },
                launchNormally = {
                    launcherAttempts++
                    false
                },
                retryMisplaced = { error("There is no window to reposition") }
            )
        )
        assertEquals(1, freeformAttempts)
        assertEquals(1, launcherAttempts)
    }

    @Test
    fun warmFreeformLaunchReusesAPaneAlreadyInPlace() = runBlocking {
        assertTrue(
            placeFreeformPane(
                isPlaced = { true },
                isVisible = { true },
                launchFreeform = { error("The existing pane should be reused") },
                launchMainScreen = { error("The existing pane is in place") },
                launchNormally = { error("The app is already visible") },
                retryMisplaced = { error("The existing pane is in place") }
            )
        )
    }

    @Test
    fun visibleMisplacedPaneUsesTheExistingResizeFallback() = runBlocking {
        val launches = mutableListOf<String>()

        assertTrue(
            placeFreeformPane(
                isPlaced = { false },
                isVisible = { true },
                launchFreeform = {
                    launches.add("freeform")
                    false
                },
                launchNormally = { error("The app is already visible") },
                retryMisplaced = {
                    launches.add("resize")
                    true
                }
            )
        )
        assertEquals(listOf("freeform", "resize"), launches)
    }

    @Test
    fun freeformAutoRecoveryTriggersWhenOneAppCoversTheOther() {
        val leftPkg = "music"
        val rightPkg = "map"
        val expected = mapOf(
            leftPkg to FreeformWindowRect(0, 70, 639, 672),
            rightPkg to FreeformWindowRect(641, 70, 1280, 672)
        )
        val matched = FreeformWindowSnapshot(
            focusedPackage = rightPkg,
            visibleBoundsByPackage = expected
        )
        assertFalse(needsFreeformRelayout(matched, expected))

        // Naver Map returns to fullscreen and covers YouTube Music, so only the
        // fullscreen window is reported.
        val mapFullscreen = FreeformWindowSnapshot(
            focusedPackage = rightPkg,
            visibleBoundsByPackage = mapOf(rightPkg to FreeformWindowRect(0, 24, 1280, 672))
        )
        assertTrue(needsFreeformRelayout(mapFullscreen, expected))

        // One pane disappeared while the other is still where it belongs.
        val musicMissing = FreeformWindowSnapshot(
            focusedPackage = rightPkg,
            visibleBoundsByPackage = mapOf(rightPkg to expected.getValue(rightPkg))
        )
        assertTrue(needsFreeformRelayout(musicMissing, expected))

        // The driver is in an unrelated app: neither pane is reported and the
        // PIP pair must not be forced back to the foreground.
        val otherAppOnly = FreeformWindowSnapshot(focusedPackage = null, visibleBoundsByPackage = emptyMap())
        assertFalse(needsFreeformRelayout(otherAppOnly, expected))
    }

    @Test
    fun pipLayoutOnlyCompletesWithVisibleMenuButtons() {
        assertTrue(
            isFreeformTopBarReady(
                attachedAsFreeformBar = true,
                barShown = true,
                barWidthPx = 1280,
                barHeightPx = 138,
                settingsButtonShown = true,
                relayoutButtonShown = true
            )
        )
        assertFalse(
            isFreeformTopBarReady(
                attachedAsFreeformBar = true,
                barShown = false,
                barWidthPx = 1280,
                barHeightPx = 138,
                settingsButtonShown = true,
                relayoutButtonShown = true
            )
        )
        // Overlay permission revoked: the service never attached the bar.
        assertFalse(
            isFreeformTopBarReady(
                attachedAsFreeformBar = null,
                barShown = true,
                barWidthPx = 1280,
                barHeightPx = 138,
                settingsButtonShown = true,
                relayoutButtonShown = true
            )
        )
        assertFalse(
            isFreeformTopBarReady(
                attachedAsFreeformBar = true,
                barShown = true,
                barWidthPx = 0,
                barHeightPx = 0,
                settingsButtonShown = true,
                relayoutButtonShown = true
            )
        )
        assertFalse(
            isFreeformTopBarReady(
                attachedAsFreeformBar = true,
                barShown = true,
                barWidthPx = 1280,
                barHeightPx = 138,
                settingsButtonShown = false,
                relayoutButtonShown = true
            )
        )
        assertFalse(
            isFreeformTopBarReady(
                attachedAsFreeformBar = true,
                barShown = true,
                barWidthPx = 1280,
                barHeightPx = 138,
                settingsButtonShown = true,
                relayoutButtonShown = false
            )
        )
    }

    @Test
    fun freeformPipPairIsNotMistakenForASystemSplit() {
        val freeformLayout = mapOf(
            "music" to FreeformWindowRect(0, 70, 639, 672),
            "map" to FreeformWindowRect(641, 70, 1280, 672)
        )
        val freeformSnapshot = FreeformWindowSnapshot(
            focusedPackage = "map",
            visibleBoundsByPackage = freeformLayout
        )
        // Pane extents alone look split-like (the original misclassification)...
        assertTrue(areTwoSystemSplitPanes(freeformLayout["music"], freeformLayout["map"], true, 1280, 720))
        // ...but the 46 dp top-menu gap keeps freeform PIP out of the split check.
        assertFalse(isAlreadySystemSplitLayout(freeformSnapshot, freeformLayout, isLandscape = true, splitExtent = 1280, crossExtent = 720))

        // Only one pane pushed up (24) while the other keeps the freeform top
        // (70): a broken freeform pair, still not a system split.
        val mixedTops = mapOf(
            "music" to FreeformWindowRect(0, 24, 639, 672),
            "map" to FreeformWindowRect(641, 70, 1280, 672)
        )
        assertFalse(
            isAlreadySystemSplitLayout(
                FreeformWindowSnapshot(focusedPackage = "map", visibleBoundsByPackage = mixedTops),
                freeformLayout,
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 720
            )
        )

        // Both freeform panes pushed up to the split top (24) look identical to
        // a system split by geometry. They must still be rejected: the app did
        // not finish a system split launch, and freeform captions are present.
        val bothPushedUp = mapOf(
            "music" to FreeformWindowRect(0, 24, 639, 672),
            "map" to FreeformWindowRect(641, 24, 1280, 672)
        )
        assertFalse(
            isAlreadySystemSplitLayout(
                FreeformWindowSnapshot(focusedPackage = "map", visibleBoundsByPackage = bothPushedUp),
                freeformLayout,
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 720
            )
        )
        assertFalse(
            isAlreadySystemSplitLayout(
                FreeformWindowSnapshot(focusedPackage = "map", visibleBoundsByPackage = bothPushedUp),
                freeformLayout,
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 720,
                lastLaunchWasSystemSplit = true,
                freeformChromeDetected = true
            )
        )

        val systemSplit = mapOf(
            "music" to FreeformWindowRect(0, 24, 636, 672),
            "map" to FreeformWindowRect(644, 24, 1280, 672)
        )
        assertTrue(
            isAlreadySystemSplitLayout(
                FreeformWindowSnapshot(focusedPackage = "map", visibleBoundsByPackage = systemSplit),
                freeformLayout,
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 720,
                lastLaunchWasSystemSplit = true
            )
        )
    }

    @Test
    fun systemSplitRequiresTwoPanesInConfiguredOrder() {
        val left = FreeformWindowRect(0, 24, 636, 672)
        val right = FreeformWindowRect(644, 24, 1280, 672)
        val fullscreen = FreeformWindowRect(0, 24, 1280, 672)
        assertTrue(areSystemSplitPanes(left, right, isLandscape = true, splitExtent = 1280, crossExtent = 720))
        assertFalse(areSystemSplitPanes(right, left, isLandscape = true, splitExtent = 1280, crossExtent = 720))
        assertFalse(areSystemSplitPanes(left, fullscreen, isLandscape = true, splitExtent = 1280, crossExtent = 720))
        assertFalse(areSystemSplitPanes(left, null, isLandscape = true, splitExtent = 1280, crossExtent = 720))

        // Before re-entering split the physical order is irrelevant: an
        // already-open split must be accepted instead of toggled closed.
        assertTrue(areTwoSystemSplitPanes(left, right, isLandscape = true, splitExtent = 1280, crossExtent = 720))
        assertTrue(areTwoSystemSplitPanes(right, left, isLandscape = true, splitExtent = 1280, crossExtent = 720))
        assertFalse(areTwoSystemSplitPanes(left, fullscreen, isLandscape = true, splitExtent = 1280, crossExtent = 720))
        assertFalse(areTwoSystemSplitPanes(left, null, isLandscape = true, splitExtent = 1280, crossExtent = 720))
    }

    @Test
    fun systemOverlayExemptPackagesIncludePermissionDialogsOnly() {
        assertTrue(isSystemOverlayExemptPackage("com.android.systemui"))
        assertTrue(isSystemOverlayExemptPackage("android"))
        assertTrue(isSystemOverlayExemptPackage("com.android.permissioncontroller"))
        assertTrue(isSystemOverlayExemptPackage("com.google.android.permissioncontroller"))
        assertTrue(isSystemOverlayExemptPackage("com.android.packageinstaller"))
        assertFalse(isSystemOverlayExemptPackage("com.google.android.apps.maps"))
        assertFalse(isSystemOverlayExemptPackage("com.dudufix.cockpit"))
    }

    @Test
    fun sppFallbackRefreshExtendsConnectingTimeoutWindow() {
        val target = "00:11:22:33:44:55"
        val bleStartedAt = 1_000L
        val sppFallbackAt = bleStartedAt + CONNECT_TIMEOUT_MILLIS - 1_000L
        val refreshedConnecting = ObdTelemetryState(
            status = ObdConnectionStatus.CONNECTING,
            deviceAddress = target,
            transportLabel = "RFCOMM SPP",
            lastUpdatedMillis = sppFallbackAt
        )
        assertTrue(
            shouldSkipReconnect(
                live = refreshedConnecting,
                targetAddress = target,
                hasTransport = false,
                now = bleStartedAt + CONNECT_TIMEOUT_MILLIS + 2_000L
            )
        )
        assertFalse(
            shouldSkipReconnect(
                live = refreshedConnecting,
                targetAddress = target,
                hasTransport = false,
                now = sppFallbackAt + CONNECT_TIMEOUT_MILLIS
            )
        )
    }

    @Test
    fun passiveObdBroadcastNeverReplacesAnActiveBluetoothSession() {
        // The BLE/SPP session owns the telemetry.
        assertFalse(
            shouldAcceptPassiveObdBroadcast(
                hasActiveHardwareTransport = true,
                pollLoopActive = false,
                currentStatus = ObdConnectionStatus.CONNECTED,
                configuredAddress = "AA:BB:CC:DD:EE:FF",
                configuredMode = ObdConnectionMode.BLE_GATT
            )
        )
        assertFalse(
            shouldAcceptPassiveObdBroadcast(
                hasActiveHardwareTransport = false,
                pollLoopActive = true,
                currentStatus = ObdConnectionStatus.CONNECTED,
                configuredAddress = "AA:BB:CC:DD:EE:FF",
                configuredMode = ObdConnectionMode.CLASSIC_SPP
            )
        )
        // A hardware device is configured but still connecting.
        assertFalse(
            shouldAcceptPassiveObdBroadcast(
                hasActiveHardwareTransport = false,
                pollLoopActive = false,
                currentStatus = ObdConnectionStatus.CONNECTING,
                configuredAddress = "AA:BB:CC:DD:EE:FF",
                configuredMode = ObdConnectionMode.AUTO_BLE_THEN_SPP
            )
        )
        // No hardware configured: the broadcast bridge is the only source.
        assertTrue(
            shouldAcceptPassiveObdBroadcast(
                hasActiveHardwareTransport = false,
                pollLoopActive = false,
                currentStatus = ObdConnectionStatus.IDLE,
                configuredAddress = "",
                configuredMode = ObdConnectionMode.SIMULATION
            )
        )
    }

    @Test
    fun navigationBarHeightUsesTheAppAreaOnlyWhenItDiffers() {
        // Head unit without a bottom navigation bar: the app area is the whole
        // screen, so the framework's 48 dp resource must be ignored.
        assertEquals(
            0,
            computeNavigationBarHeightPx(
                realScreenHeightPx = 1280,
                appHeightPx = 1280,
                hasHardwareNavBar = false,
                navigationBarResourcePx = 96
            )
        )
        assertEquals(
            0,
            computeNavigationBarHeightPx(
                realScreenHeightPx = 1280,
                appHeightPx = 1280,
                hasHardwareNavBar = true,
                navigationBarResourcePx = 96
            )
        )
        // The app area is shorter than the real display: that gap is the bar.
        assertEquals(
            96,
            computeNavigationBarHeightPx(
                realScreenHeightPx = 1280,
                appHeightPx = 1184,
                hasHardwareNavBar = false,
                navigationBarResourcePx = 0
            )
        )
        // Unusable metrics fall back to the resource only on hardware that
        // actually shows a navigation bar.
        assertEquals(
            96,
            computeNavigationBarHeightPx(
                realScreenHeightPx = 1280,
                appHeightPx = 0,
                hasHardwareNavBar = true,
                navigationBarResourcePx = 96
            )
        )
        assertEquals(
            0,
            computeNavigationBarHeightPx(
                realScreenHeightPx = 1280,
                appHeightPx = 0,
                hasHardwareNavBar = false,
                navigationBarResourcePx = 96
            )
        )
    }

    @Test
    fun systemSplitTransitionRejectsFreeformChromeWithSplitLikeBounds() {
        val left = FreeformWindowRect(0, 24, 639, 720)
        val right = FreeformWindowRect(641, 24, 1280, 720)
        // Bounds alone look like a system split...
        assertTrue(areSystemSplitPanes(left, right, isLandscape = true, splitExtent = 1280, crossExtent = 720))
        assertTrue(
            isSystemSplitTransitionComplete(
                left,
                right,
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 720,
                freeformChromeDetected = false
            )
        )
        // ...but a still-open freeform pair must not be recorded as success.
        assertFalse(
            isSystemSplitTransitionComplete(
                left,
                right,
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 720,
                freeformChromeDetected = true
            )
        )
        assertFalse(
            isSystemSplitTransitionComplete(
                null,
                right,
                isLandscape = true,
                splitExtent = 1280,
                crossExtent = 720,
                freeformChromeDetected = false
            )
        )
    }

    @Test
    fun equalVersionCacheSurvivesTheReinstallPermissionRoundTrip() {
        // Older than installed: leftover from an in-place update.
        assertTrue(OtaUpdater.shouldDiscardCachedApk(10L, 11L, 0L))
        // Same version: kept for the reinstall window, then cleaned up.
        assertFalse(OtaUpdater.shouldDiscardCachedApk(11L, 11L, 60_000L))
        assertTrue(
            OtaUpdater.shouldDiscardCachedApk(
                11L,
                11L,
                OtaUpdater.EQUAL_VERSION_CACHE_TTL_MILLIS + 1L
            )
        )
        // Newer than installed: always kept.
        assertFalse(OtaUpdater.shouldDiscardCachedApk(12L, 11L, 24L * 60L * 60L * 1000L))

        val apk = File("app-release.apk")
        val url = "https://a.example/"
        assertNull(
            installableCachedOtaApk(apk, url, url, cachedVersionCode = 11L, currentVersionCode = 11L)
        )
        assertEquals(
            apk,
            installableCachedOtaApk(
                apk,
                url,
                url,
                cachedVersionCode = 11L,
                currentVersionCode = 11L,
                allowSameVersion = true
            )
        )
    }

    @Test
    fun reinstallMarkerSurvivesRecreationForTheSameInstallOnly() {
        val downloadedAt = 1_000L
        val marker = OtaReinstallMarker(
            versionCode = 11L,
            installedVersionCode = 11L,
            serverUrl = "https://a.example/",
            downloadedAtMillis = downloadedAt
        )
        // Activity recreation while the driver is in the permission screen
        // re-reads the same persisted marker, so the button must still show.
        assertTrue(
            isReinstallMarkerValid(
                marker,
                currentVersionCode = 11L,
                currentUrl = "https://a.example/",
                nowMillis = downloadedAt + 1L
            )
        )
        // After an in-place update the installed build no longer matches the
        // build that was installed at download time.
        assertFalse(
            isReinstallMarkerValid(
                marker.copy(installedVersionCode = 10L),
                currentVersionCode = 11L,
                currentUrl = "https://a.example/",
                nowMillis = downloadedAt
            )
        )
        assertFalse(
            isReinstallMarkerValid(
                marker,
                currentVersionCode = 12L,
                currentUrl = "https://a.example/",
                nowMillis = downloadedAt
            )
        )
        assertFalse(
            isReinstallMarkerValid(
                marker,
                currentVersionCode = 11L,
                currentUrl = "https://b.example/",
                nowMillis = downloadedAt
            )
        )
        assertFalse(isReinstallMarkerValid(null, 11L, "https://a.example/", downloadedAt))
        assertFalse(
            isReinstallMarkerValid(
                marker,
                currentVersionCode = 11L,
                currentUrl = "https://a.example/",
                nowMillis = downloadedAt + OtaUpdater.EQUAL_VERSION_CACHE_TTL_MILLIS + 1L
            )
        )
    }

    @Test
    fun mergingWakeLaunchesKeepsTheBootBinding() {
        val boot = PendingWakeLaunch(
            waitForBootBinding = true,
            automatic = true,
            forceResize = false,
            cancellableRecovery = false
        )
        val screenOn = PendingWakeLaunch(
            waitForBootBinding = false,
            automatic = true,
            forceResize = true,
            cancellableRecovery = true
        )
        val merged = mergePendingWakeLaunch(boot, screenOn)
        assertTrue(merged.waitForBootBinding)
        assertTrue(merged.automatic)
        assertTrue(merged.forceResize)
        assertFalse(merged.cancellableRecovery)
        assertEquals(boot, mergePendingWakeLaunch(null, boot))
        // Two non-cancellable requests stay non-cancellable when merged.
        assertFalse(
            mergePendingWakeLaunch(boot, screenOn.copy(cancellableRecovery = false)).cancellableRecovery
        )
    }

    @Test
    fun portraitSystemSplitIsDetectedInEitherPaneOrder() {
        val top = FreeformWindowRect(0, 24, 720, 636)
        val bottom = FreeformWindowRect(0, 644, 720, 1280)
        assertTrue(areTwoSystemSplitPanes(top, bottom, isLandscape = false, splitExtent = 1280, crossExtent = 720))
        assertTrue(areTwoSystemSplitPanes(bottom, top, isLandscape = false, splitExtent = 1280, crossExtent = 720))
        // The same stacked geometry is not a landscape split.
        assertFalse(areTwoSystemSplitPanes(top, bottom, isLandscape = true, splitExtent = 1280, crossExtent = 720))
    }

    @Test
    fun portraitStackedPanesAreRecognizedAsAnExistingSplit() {
        val expected = mapOf(
            "music" to FreeformWindowRect(0, 70, 720, 636),
            "map" to FreeformWindowRect(0, 644, 720, 1280)
        )
        // The lower pane differs from the expected freeform bound, so the
        // snapshot never counts as the app's own freeform pair.
        fun snapshot(top: Int) = FreeformWindowSnapshot(
            focusedPackage = "map",
            visibleBoundsByPackage = mapOf(
                "music" to FreeformWindowRect(0, top, 720, 636),
                "map" to FreeformWindowRect(0, 644, 720, 1200)
            )
        )
        assertTrue(
            isAlreadySystemSplitLayout(
                snapshot = snapshot(24),
                expectedFreeform = expected,
                isLandscape = false,
                splitExtent = 1280,
                crossExtent = 720,
                lastLaunchWasSystemSplit = true
            )
        )
        // The upper pane still starts at the freeform top line, so this is a
        // freeform pair rather than a system split.
        assertFalse(
            isAlreadySystemSplitLayout(
                snapshot = snapshot(70),
                expectedFreeform = expected,
                isLandscape = false,
                splitExtent = 1280,
                crossExtent = 720,
                lastLaunchWasSystemSplit = true
            )
        )
    }

    @Test
    fun primaryWindowSelectionPrefersLargerPaneOverInAppDialog() {
        val dialog = FreeformWindowRect(700, 200, 1100, 500)
        val mainPane = FreeformWindowRect(641, 70, 1280, 672)
        assertEquals(mainPane, selectPrimaryWindowRect(dialog, mainPane))
        assertEquals(mainPane, selectPrimaryWindowRect(mainPane, dialog))
        assertEquals(dialog, selectPrimaryWindowRect(null, dialog))
    }

    @Test
    fun bleHandshakeTimeoutIsShorterThanWatchdogConnectTimeout() {
        assertTrue(BLE_HANDSHAKE_TIMEOUT_MILLIS in 1_000L until CONNECT_TIMEOUT_MILLIS)
    }

    @Test
    fun signerVerificationRequiresMatchingNonEmptyDigests() {
        val certA = setOf("aa".repeat(32))
        val certB = setOf("bb".repeat(32))
        assertTrue(OtaUpdater.hasMatchingSigner(certA, certA))
        assertTrue(OtaUpdater.hasMatchingSigner(certA, certA + certB))
        assertFalse(OtaUpdater.hasMatchingSigner(certA, certB))
        assertFalse(OtaUpdater.hasMatchingSigner(emptySet(), certA))
        assertFalse(OtaUpdater.hasMatchingSigner(certA, emptySet()))
    }

    @Test
    fun weatherCacheAndLocationValidationRejectStaleAndInvalidData() {
        val now = 1_000_000_000L
        assertTrue(isWeatherCacheFresh(now - 60_000L, now))
        assertFalse(isWeatherCacheFresh(0L, now))
        assertFalse(isWeatherCacheFresh(now - WEATHER_CACHE_TTL_MILLIS - 1L, now))

        assertTrue(isUsableLocation(37.5665, 126.9780, now - 60_000L, now))
        assertFalse(isUsableLocation(0.0, 0.0, now - 60_000L, now))
        assertFalse(isUsableLocation(Double.NaN, 126.9780, now - 60_000L, now))
        assertFalse(isUsableLocation(37.5665, 126.9780, now - WEATHER_LOCATION_MAX_AGE_MILLIS - 1L, now))
        assertFalse(isUsableLocation(37.5665, 126.9780, 0L, now))
        assertFalse(isUsableLocation(37.5665, 126.9780, -1000L, now))
        assertFalse(isUsableLocation(37.5665, 126.9780, now + 10L * 60L * 1000L, now))
    }

    @Test
    fun accessibilityWindowFilterRejectsToastsAndUnfocusedOverlays() {
        assertFalse(
            shouldAcceptWindowStatePackage(
                eventPackage = "com.syu.ms",
                eventClassName = "android.widget.Toast\$TN",
                windowType = null,
                focusedApplicationPackage = null,
                hasWindowList = false
            )
        )
        assertFalse(
            shouldAcceptWindowStatePackage(
                eventPackage = "com.syu.ms",
                eventClassName = "com.syu.ms.VolumeOsd",
                windowType = AccessibilityWindowInfo.TYPE_SYSTEM,
                focusedApplicationPackage = "com.nhn.android.nmap",
                hasWindowList = true
            )
        )
        assertFalse(
            shouldAcceptWindowStatePackage(
                eventPackage = "com.syu.ms",
                eventClassName = "com.syu.ms.VolumeOsd",
                windowType = null,
                focusedApplicationPackage = "com.nhn.android.nmap",
                hasWindowList = true
            )
        )
        assertTrue(
            shouldAcceptWindowStatePackage(
                eventPackage = "com.nhn.android.nmap",
                eventClassName = "com.nhn.android.nmap.MapActivity",
                windowType = null,
                focusedApplicationPackage = "com.nhn.android.nmap",
                hasWindowList = true
            )
        )
        assertTrue(
            shouldAcceptWindowStatePackage(
                eventPackage = "com.nhn.android.nmap",
                eventClassName = "com.nhn.android.nmap.MapActivity",
                windowType = null,
                focusedApplicationPackage = null,
                hasWindowList = true
            )
        )
    }

    @Test
    fun securitySensitivePackagesIdentifyInstallerAndPermissionDialogsOnly() {
        assertTrue(isSecuritySensitivePackage("com.android.packageinstaller"))
        assertTrue(isSecuritySensitivePackage("com.google.android.packageinstaller"))
        assertTrue(isSecuritySensitivePackage("com.android.permissioncontroller"))
        assertTrue(isSecuritySensitivePackage("com.google.android.permissioncontroller"))
        assertFalse(isSecuritySensitivePackage("com.android.systemui"))
        assertFalse(isSecuritySensitivePackage("com.nhn.android.nmap"))
        assertFalse(isSecuritySensitivePackage(null))
        assertFalse(isSecuritySensitivePackage(""))
    }

    @Test
    fun installPermissionSettingsRetainsAnExistingOverlayBlock() {
        assertTrue(shouldBlockOverlayForFocusedPackage("com.android.settings", alreadyBlocked = true))
        assertFalse(shouldBlockOverlayForFocusedPackage("com.android.settings", alreadyBlocked = false))
        assertTrue(shouldBlockOverlayForFocusedPackage("com.android.packageinstaller", alreadyBlocked = false))
        assertFalse(shouldBlockOverlayForFocusedPackage("com.nhn.android.nmap", alreadyBlocked = true))
    }

    @Test
    fun otaBlockSurvivesAServiceRestartWithoutFocusInformation() {
        assertTrue(shouldStartWithOverlayBlocked(otaInstallBlocked = true, keepDialogBlock = false))
        assertTrue(shouldStartWithOverlayBlocked(otaInstallBlocked = false, keepDialogBlock = true))
        assertFalse(shouldStartWithOverlayBlocked(otaInstallBlocked = false, keepDialogBlock = false))
    }

    @Test
    fun serviceRestartKeepsOnlyADialogThatIsStillFocused() {
        assertFalse(
            shouldKeepOverlayBlockedOnServiceStart(
                alreadyBlocked = false,
                lastFocusedPackage = "com.android.settings",
                lastSystemDialogPackage = null
            )
        )
        assertTrue(
            shouldKeepOverlayBlockedOnServiceStart(
                alreadyBlocked = true,
                lastFocusedPackage = "com.dudufix.cockpit",
                lastSystemDialogPackage = "com.android.permissioncontroller"
            )
        )
        assertTrue(
            shouldKeepOverlayBlockedOnServiceStart(
                alreadyBlocked = true,
                lastFocusedPackage = "com.android.settings",
                lastSystemDialogPackage = null
            )
        )
        assertFalse(
            shouldKeepOverlayBlockedOnServiceStart(
                alreadyBlocked = true,
                lastFocusedPackage = "com.nhn.android.nmap",
                lastSystemDialogPackage = null
            )
        )
        assertFalse(
            shouldKeepOverlayBlockedOnServiceStart(
                alreadyBlocked = true,
                lastFocusedPackage = null,
                lastSystemDialogPackage = null
            )
        )
    }

    @Test
    fun reconnectAddressMatchingIgnoresCaseAndWhitespace() {
        val now = 60_000L
        val live = connected.copy(
            deviceAddress = "AA:BB:CC:DD:EE:FF",
            lastUpdatedMillis = now - 1_000L
        )
        assertTrue(shouldSkipReconnect(live, "aa:bb:cc:dd:ee:ff", hasTransport = true, now = now))
        assertTrue(shouldSkipReconnect(live, "  aa:bb:cc:dd:ee:ff  ", hasTransport = true, now = now))
        assertFalse(shouldSkipReconnect(live, " ", hasTransport = true, now = now))
        assertFalse(shouldSkipReconnect(live, "11:22:33:44:55:66", hasTransport = true, now = now))
    }

    @Test
    fun horizontalNavigationBarInsetsShiftFreeformPanesAndSeamGuard() {
        assertEquals(0 to 0, computeHorizontalNavigationInsetsPx(1280, 1280, Surface.ROTATION_0))
        assertEquals(0 to 72, computeHorizontalNavigationInsetsPx(1280, 1208, Surface.ROTATION_90))
        assertEquals(72 to 0, computeHorizontalNavigationInsetsPx(1280, 1208, Surface.ROTATION_270))

        val (leftRightBar, rightRightBar) = computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 24,
            navBarHeightPx = 0,
            topBarHeightPx = 46,
            edgePaddingPx = 0,
            centerGapPx = 2,
            leftWeight = 0.50f,
            leftInsetPx = 0,
            rightInsetPx = 72
        )
        assertEquals(0, leftRightBar.left)
        assertEquals(1208, rightRightBar.right)
        assertEquals(2, rightRightBar.left - leftRightBar.right)

        val (leftLeftBar, rightLeftBar) = computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 24,
            navBarHeightPx = 0,
            topBarHeightPx = 46,
            edgePaddingPx = 0,
            centerGapPx = 2,
            leftWeight = 0.50f,
            leftInsetPx = 72,
            rightInsetPx = 0
        )
        assertEquals(72, leftLeftBar.left)
        assertEquals(1280, rightLeftBar.right)
        assertEquals(2, rightLeftBar.left - leftLeftBar.right)

        val seamGuard = computeSeamGuardRect(
            leftBounds = leftLeftBar,
            rightBounds = rightLeftBar,
            topBarHeightPx = 46,
            statusBarHeightPx = 24,
            focusedIsRight = true,
            guardWidthPx = 40,
            overlapPx = 4,
            screenWidthPx = 1280,
            leftInsetPx = 72,
            rightInsetPx = 0
        )
        assertEquals(rightLeftBar.left - 72 + 4 - 40, seamGuard.x)
    }
}
