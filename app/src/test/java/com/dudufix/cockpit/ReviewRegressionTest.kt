package com.dudufix.cockpit

import android.view.Surface
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.ObdConnectionMode
import com.dudufix.cockpit.data.PipLaunchMode
import com.dudufix.cockpit.data.SplitRatioPreset
import com.dudufix.cockpit.domain.obd.CONNECT_TIMEOUT_MILLIS
import com.dudufix.cockpit.domain.obd.COOLANT_FRESHNESS_MILLIS
import com.dudufix.cockpit.domain.obd.ObdConnectionStatus
import com.dudufix.cockpit.domain.obd.ObdTelemetryState
import com.dudufix.cockpit.domain.obd.computeReconnectBackoffMillis
import com.dudufix.cockpit.domain.obd.expireCoolant
import com.dudufix.cockpit.domain.obd.shouldSkipReconnect
import com.dudufix.cockpit.domain.obd.shouldTriggerWatchdogReconnect
import com.dudufix.cockpit.domain.obd.withLiveReadings
import com.dudufix.cockpit.domain.obd.withTestCoolant
import com.dudufix.cockpit.domain.ota.OtaUpdater
import com.dudufix.cockpit.service.FreeformWindowRect
import com.dudufix.cockpit.service.FreeformWindowSnapshot
import com.dudufix.cockpit.service.SplitLaunchGate
import com.dudufix.cockpit.service.areAllPackagesInSnapshot
import com.dudufix.cockpit.service.areSystemSplitPanes
import com.dudufix.cockpit.service.boundsRoughlyMatch
import com.dudufix.cockpit.service.clampHudOffsetX
import com.dudufix.cockpit.service.computeFreeformPipBounds
import com.dudufix.cockpit.service.computeMaxHudOffsetX
import com.dudufix.cockpit.service.computeSeamGuardRect
import com.dudufix.cockpit.service.doesSnapshotMatchExpectedBounds
import com.dudufix.cockpit.service.isPrimaryDockOnRight
import com.dudufix.cockpit.service.isSystemOverlayExemptPackage
import com.dudufix.cockpit.service.resolveSplitLaunchOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewRegressionTest {
    private val connected = ObdTelemetryState(
        status = ObdConnectionStatus.CONNECTED,
        transportLabel = "BLE GATT",
        lastUpdatedMillis = 100L
    )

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
        assertTrue(CockpitConfig().autoLaunchOnAppOpen)
        val main = "android.intent.action.MAIN"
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
    }

    @Test
    fun splitLaunchOrderPlacesLeftAndRightAppsCorrectlyByDockSide() {
        assertTrue(isPrimaryDockOnRight(Surface.ROTATION_0, isLandscape = true))
        assertTrue(isPrimaryDockOnRight(Surface.ROTATION_270, isLandscape = true))
        assertFalse(isPrimaryDockOnRight(Surface.ROTATION_90, isLandscape = true))
        assertFalse(isPrimaryDockOnRight(Surface.ROTATION_0, isLandscape = false))

        assertEquals("nmap" to "ytm", resolveSplitLaunchOrder("ytm", "nmap", primaryDocksOnRight = true))
        assertEquals("ytm" to "nmap", resolveSplitLaunchOrder("ytm", "nmap", primaryDocksOnRight = false))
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
    fun systemSplitRequiresTwoPanesInConfiguredOrder() {
        val left = FreeformWindowRect(0, 24, 636, 672)
        val right = FreeformWindowRect(644, 24, 1280, 672)
        val fullscreen = FreeformWindowRect(0, 24, 1280, 672)
        assertTrue(areSystemSplitPanes(left, right, isLandscape = true, splitExtent = 1280))
        assertFalse(areSystemSplitPanes(right, left, isLandscape = true, splitExtent = 1280))
        assertFalse(areSystemSplitPanes(left, fullscreen, isLandscape = true, splitExtent = 1280))
        assertFalse(areSystemSplitPanes(left, null, isLandscape = true, splitExtent = 1280))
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
}
