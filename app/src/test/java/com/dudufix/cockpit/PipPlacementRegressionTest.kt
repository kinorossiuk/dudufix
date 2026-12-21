package com.dudufix.cockpit

import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.service.FreeformPaneObservation
import com.dudufix.cockpit.service.FreeformWindowRect
import com.dudufix.cockpit.service.FreeformWindowSnapshot
import com.dudufix.cockpit.service.LayeredWindowRect
import com.dudufix.cockpit.service.SystemSplitEntrySnapshot
import com.dudufix.cockpit.service.SystemSplitExitTracker
import com.dudufix.cockpit.service.areDistinctSplitPackages
import com.dudufix.cockpit.service.awaitStableSystemSplitExit
import com.dudufix.cockpit.service.buildSystemSplitWindowSnapshot
import com.dudufix.cockpit.service.classifyFreeformPane
import com.dudufix.cockpit.service.doesSnapshotMatchFreeformLayout
import com.dudufix.cockpit.service.freeformPaneRequestBounds
import com.dudufix.cockpit.service.isAlreadySystemSplitLayout
import com.dudufix.cockpit.service.isSystemSplitPane
import com.dudufix.cockpit.service.isSystemSplitExitSettled
import com.dudufix.cockpit.service.isSystemSplitTransitionComplete
import com.dudufix.cockpit.service.placeFreeformSequentially
import com.dudufix.cockpit.service.placeObservedFreeform
import com.dudufix.cockpit.service.resolveInstalledSplitPackage
import com.dudufix.cockpit.service.shouldAcceptFallbackReversedSystemSplit
import com.dudufix.cockpit.service.shouldStartSecondPaneSeparately
import com.dudufix.cockpit.service.systemSplitDiagnosticPackage
import com.dudufix.cockpit.service.systemSplitDiagnosticWindow
import com.dudufix.cockpit.service.systemSplitEntryBounds
import com.dudufix.cockpit.service.systemSplitFirstPaneTimeoutMillis
import com.dudufix.cockpit.service.unobscuredSystemSplitBounds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PipPlacementRegressionTest {
    private val left = FreeformWindowRect(0, 48, 639, 662)
    private val right = FreeformWindowRect(641, 48, 1280, 662)
    private val expected = mapOf("music" to left, "map" to right)

    @Test
    fun secondPaneRepairsSeamThroughPlacementAndWait() = runBlocking {
        for (overlap in listOf(0, 2, 4, 8, 12)) {
            val leftActual = left.copy(right = 645)
            val rightActual = right.copy(left = 645 - overlap)
            var snapshot = FreeformWindowSnapshot("map", mapOf("music" to leftActual, "map" to rightActual))
            var requests = 0
            suspend fun place(pkg: String, isLeft: Boolean): Boolean {
                fun observe() = classifyFreeformPane(snapshot, pkg, expected, isLeft)
                return placeObservedFreeform(
                    observe = { observe() },
                    requestInitial = {
                        requests++
                        val bounds = freeformPaneRequestBounds(snapshot, pkg, expected, isLeft)
                        snapshot = snapshot.copy(visibleBoundsByPackage = snapshot.visibleBoundsByPackage + (pkg to bounds))
                        true
                    },
                    waitForPlacement = { observe() == FreeformPaneObservation.PLACED },
                    settleFullscreen = { observe() },
                    tryMissingEntry = { error("pane is present") },
                    trySeparateTask = { error("placement should succeed") }
                )
            }
            assertTrue(placeFreeformSequentially(
                placeLeft = { place("music", true) },
                placeRight = { place("map", false) },
                verifyPair = { doesSnapshotMatchFreeformLayout(snapshot, expected) }
            ))
            assertEquals("overlap=$overlap", if (overlap <= 2) 0 else 1, requests)
        }
    }

    @Test
    fun obscuredRightRequiresSeparateRequestAndDoesNotPassWaitEarly() = runBlocking {
        var snapshot = FreeformWindowSnapshot("music", expected, setOf("music", "map"))
        var requests = 0
        assertEquals(FreeformPaneObservation.PLACED, classifyFreeformPane(snapshot, "music", expected, true))
        assertEquals(FreeformPaneObservation.MISPLACED, classifyFreeformPane(snapshot, "map", expected, false))
        val separate = shouldStartSecondPaneSeparately(
            api29OrOlder = true, firstPanePlaced = true, secondAlreadyPlaced = false,
            secondWasFullscreen = true, firstNeededSeparateTask = false, separateTaskAllowed = true
        )
        assertTrue(separate)
        assertFalse(placeObservedFreeform(
            observe = { classifyFreeformPane(snapshot, "map", expected, false) },
            initialSeparate = separate,
            requestInitial = { requests++; true },
            waitForPlacement = { classifyFreeformPane(snapshot, "map", expected, false) == FreeformPaneObservation.PLACED },
            settleFullscreen = { error("not fullscreen") },
            tryMissingEntry = { error("no repeat") },
            trySeparateTask = { error("no repeat") }
        ))
        assertEquals(1, requests)
        assertTrue(placeObservedFreeform(
            observe = { classifyFreeformPane(snapshot, "map", expected, false) },
            initialSeparate = separate,
            requestInitial = { requests++; snapshot = snapshot.copy(obscuredPackages = emptySet()); true },
            waitForPlacement = { classifyFreeformPane(snapshot, "map", expected, false) == FreeformPaneObservation.PLACED },
            settleFullscreen = { error("not fullscreen") },
            tryMissingEntry = { error("no repeat") },
            trySeparateTask = { error("no repeat") }
        ))
        assertEquals(2, requests)
    }

    @Test
    fun unchangedOverlappingPaneCannotPassPlacementWait() = runBlocking {
        val snapshot = FreeformWindowSnapshot("map", mapOf(
            "music" to left.copy(right = 645),
            "map" to right.copy(left = 633)
        ))
        var requests = 0
        fun observe() = classifyFreeformPane(snapshot, "map", expected, false)
        assertFalse(placeObservedFreeform(
            observe = { observe() },
            initialSeparate = true,
            requestInitial = { requests++; true },
            waitForPlacement = { observe() == FreeformPaneObservation.PLACED },
            settleFullscreen = { error("not fullscreen") },
            tryMissingEntry = { error("no repeat") },
            trySeparateTask = { error("no repeat") }
        ))
        assertEquals(1, requests)
    }

    @Test
    fun splitSnapshotsRespectForegroundFullscreenButNotBackgroundOrPopups() {
        for (landscape in listOf(true, false)) {
            fun orient(rect: FreeformWindowRect) = if (landscape) rect
            else FreeformWindowRect(rect.top, rect.left, rect.bottom, rect.right)
            val first = orient(FreeformWindowRect(0, 0, 638, 662))
            val second = orient(FreeformWindowRect(642, 0, 1280, 662))
            val fullscreen = orient(FreeformWindowRect(0, 0, 1280, 662))
            val popup = orient(FreeformWindowRect(100, 100, 200, 200))
            val freeform = if (landscape) expected else mapOf(
                "music" to FreeformWindowRect(0, 48, 662, 639),
                "map" to FreeformWindowRect(0, 641, 662, 1280)
            )
            val panes = listOf(LayeredWindowRect(3, first, "music"), LayeredWindowRect(4, second, "map"))
            fun check(extra: LayeredWindowRect, covered: Boolean) {
                val snapshot = buildSystemSplitWindowSnapshot("music", freeform.keys, panes + extra, landscape, 1280, 662)
                val firstVisible = snapshot.unobscuredSystemSplitBounds("music")
                val secondVisible = snapshot.unobscuredSystemSplitBounds("map")
                assertEquals(!covered, firstVisible != null && isSystemSplitPane(firstVisible, landscape, 1280, 662))
                assertEquals(!covered, isSystemSplitTransitionComplete(firstVisible, secondVisible, landscape, 1280, 662, false))
                assertEquals(!covered, shouldAcceptFallbackReversedSystemSplit(secondVisible, firstVisible, landscape, 1280, 662, false))
                assertEquals(!covered, isAlreadySystemSplitLayout(snapshot, freeform, landscape, 1280, 662, true))
            }
            check(LayeredWindowRect(5, fullscreen, "music"), true)
            check(LayeredWindowRect(1, fullscreen, "music"), false)
            check(LayeredWindowRect(5, fullscreen, "other"), true)
            check(LayeredWindowRect(5, popup, "music"), false)
            check(LayeredWindowRect(5, popup, "other"), false)
            val rightCovered = buildSystemSplitWindowSnapshot(
                "music", freeform.keys, panes + LayeredWindowRect(5, second, "other"), landscape, 1280, 662
            )
            assertEquals(first, rightCovered.unobscuredSystemSplitBounds("music"))
            assertNull(rightCovered.unobscuredSystemSplitBounds("map"))
            assertFalse(isAlreadySystemSplitLayout(rightCovered, freeform, landscape, 1280, 662, true))
            assertFalse(isSystemSplitTransitionComplete(first, rightCovered.unobscuredSystemSplitBounds("map"), landscape, 1280, 662, false))
        }
    }

    @Test
    fun splitSnapshotsPreferVisibleFrontPaneRegardlessOfWindowOrder() {
        for (landscape in listOf(true, false)) {
            fun orient(rect: FreeformWindowRect) = if (landscape) rect
            else FreeformWindowRect(rect.top, rect.left, rect.bottom, rect.right)
            val music = orient(FreeformWindowRect(0, 0, 638, 662))
            val frontMap = orient(FreeformWindowRect(642, 0, 1280, 662))
            val backMap = orient(FreeformWindowRect(444, 0, 1280, 662))
            val fullscreen = orient(FreeformWindowRect(0, 0, 1280, 662))
            val windows = listOf(
                LayeredWindowRect(4, frontMap, "map"),
                LayeredWindowRect(3, music, "music"),
                LayeredWindowRect(1, backMap, "map")
            )
            for (first in windows.indices) {
                for (second in windows.indices.filter { it != first }) {
                    val third = windows.indices.first { it != first && it != second }
                    val ordered = listOf(windows[first], windows[second], windows[third])
                    fun snapshot(extra: List<LayeredWindowRect> = emptyList()) =
                        buildSystemSplitWindowSnapshot(
                            "music", setOf("music", "map"), ordered + extra, landscape, 1280, 662
                        )
                    val visible = snapshot()
                    assertEquals(music, visible.unobscuredSystemSplitBounds("music"))
                    assertEquals(frontMap, visible.unobscuredSystemSplitBounds("map"))
                    assertTrue(isSystemSplitTransitionComplete(
                        visible.unobscuredSystemSplitBounds("music"),
                        visible.unobscuredSystemSplitBounds("map"),
                        landscape, 1280, 662, false
                    ))

                    val lessThanHalf = orient(FreeformWindowRect(962, 0, 1280, 662))
                    val half = orient(FreeformWindowRect(961, 0, 1280, 662))
                    assertEquals(
                        frontMap,
                        snapshot(listOf(LayeredWindowRect(5, lessThanHalf, "other")))
                            .unobscuredSystemSplitBounds("map")
                    )
                    assertNull(
                        snapshot(listOf(LayeredWindowRect(5, half, "other")))
                            .unobscuredSystemSplitBounds("map")
                    )
                    val covered = snapshot(listOf(LayeredWindowRect(5, fullscreen, "map")))
                    assertEquals(backMap, covered.visibleBoundsByPackage["map"])
                    assertNull(covered.unobscuredSystemSplitBounds("map"))
                    assertTrue("map" in covered.obscuredPackages)
                }
            }
            val largerBack = orient(FreeformWindowRect(0, 0, 836, 662))
            val bothVisible = listOf(
                LayeredWindowRect(1, largerBack, "map"),
                LayeredWindowRect(4, frontMap, "map")
            )
            for (ordered in listOf(bothVisible, bothVisible.reversed())) {
                val snapshot = buildSystemSplitWindowSnapshot(
                    "map", setOf("map"), ordered, landscape, 1280, 662
                )
                assertEquals(frontMap, snapshot.unobscuredSystemSplitBounds("map"))
            }
        }
    }

    @Test
    fun api29CollapsedFirstPaneRequiresVisibleEdgeAndRealDivider() {
        for (landscape in listOf(true, false)) {
            for (atEnd in listOf(true, false)) {
                fun orient(rect: FreeformWindowRect): FreeformWindowRect {
                    val mirrored = if (atEnd) rect else
                        FreeformWindowRect(1280 - rect.right, rect.top, 1280 - rect.left, rect.bottom)
                    return if (landscape) mirrored else
                        FreeformWindowRect(mirrored.top, mirrored.left, mirrored.bottom, mirrored.right)
                }
                val pane = orient(FreeformWindowRect(1176, 0, 1280, 720))
                val divider = orient(FreeformWindowRect(1147, 0, 1195, 720))
                val launcher = orient(FreeformWindowRect(0, 0, 1166, 720))
                val full = orient(FreeformWindowRect(0, 0, 1280, 720))
                val windows = listOf(LayeredWindowRect(0, pane, "music"), LayeredWindowRect(1, launcher, "launcher"))
                fun entry(
                    apps: List<LayeredWindowRect> = windows,
                    dividers: List<FreeformWindowRect> = listOf(divider)
                ) = SystemSplitEntrySnapshot(
                    buildSystemSplitWindowSnapshot("launcher", setOf("music", "map"), apps, landscape, 1280, 720),
                    apps, dividers
                )
                fun accepted(value: SystemSplitEntrySnapshot, chrome: Boolean = false, api29: Boolean = true) =
                    systemSplitEntryBounds(value, "music", landscape, 1280, 720, chrome, api29)

                val snapshot = entry()
                assertFalse(isSystemSplitPane(pane, landscape, 1280, 720))
                assertEquals(pane, accepted(snapshot))
                assertNull(accepted(snapshot, api29 = false))
                assertNull(accepted(snapshot, chrome = true))
                assertNull(accepted(entry(dividers = emptyList())))
                assertNull(accepted(entry(dividers = listOf(orient(FreeformWindowRect(1000, 0, 1048, 720))))))
                assertNull(accepted(entry(dividers = listOf(orient(FreeformWindowRect(1147, 100, 1195, 300))))))
                assertEquals(pane, accepted(entry(dividers = listOf(orient(FreeformWindowRect(1140, 0, 1164, 720))))))
                assertNull(accepted(entry(dividers = listOf(orient(FreeformWindowRect(1139, 0, 1163, 720))))))
                assertNull(accepted(entry(apps = listOf(LayeredWindowRect(0, full, "music")))))
                assertNull(accepted(entry(apps = listOf(LayeredWindowRect(0, orient(FreeformWindowRect(1176, 100, 1280, 300)), "music")))))
                assertNull(accepted(entry(apps = listOf(LayeredWindowRect(0, orient(FreeformWindowRect(1176, 0, 1250, 720)), "music")))))
                assertNull(accepted(entry(apps = listOf(LayeredWindowRect(0, orient(FreeformWindowRect(1270, 0, 1280, 720)), "music")))))
                val covering = orient(FreeformWindowRect(1279, 0, 1280, 720))
                assertNull(accepted(entry(apps = windows + LayeredWindowRect(2, covering, "other"))))
                assertNull(accepted(entry(apps = windows + LayeredWindowRect(2, covering))))
                assertEquals(pane, accepted(entry(apps = windows +
                    LayeredWindowRect(2, covering, isApplication = false))))
                val statusBar = orient(FreeformWindowRect(0, 0, 1280, 1))
                assertEquals(pane, accepted(entry(apps = windows +
                    LayeredWindowRect(2, statusBar, isApplication = false))))
                val lessThanHalf = orient(FreeformWindowRect(1229, 0, 1280, 720))
                val half = orient(FreeformWindowRect(1228, 0, 1280, 720))
                assertEquals(pane, accepted(entry(apps = windows +
                    LayeredWindowRect(2, lessThanHalf, isApplication = false))))
                assertNull(accepted(entry(apps = windows +
                    LayeredWindowRect(2, half, isApplication = false))))
                assertNull(accepted(entry(apps = windows +
                    LayeredWindowRect(2, full, isApplication = false))))
                assertEquals(pane, accepted(entry(apps = windows +
                    LayeredWindowRect(-1, full, isApplication = false))))

                val background = LayeredWindowRect(-1, full, "music")
                assertEquals(pane, accepted(entry(apps = windows + background)))
                assertFalse(isSystemSplitTransitionComplete(pane, launcher, landscape, 1280, 720, false))
                assertFalse(isAlreadySystemSplitLayout(snapshot.snapshot, expected, landscape, 1280, 720, true))
            }
        }
    }

    @Test
    fun retryWaitsForStableObservedSplitExit() {
        val pane = FreeformWindowRect(1176, 0, 1280, 720)
        val divider = FreeformWindowRect(1147, 0, 1195, 720)
        val full = FreeformWindowRect(0, 0, 1280, 720)
        fun entry(
            bounds: FreeformWindowRect,
            dividers: List<FreeformWindowRect> = emptyList(),
            extra: List<LayeredWindowRect> = emptyList()
        ): SystemSplitEntrySnapshot {
            val apps = listOf(LayeredWindowRect(0, bounds, "music")) + extra
            return SystemSplitEntrySnapshot(
                buildSystemSplitWindowSnapshot("music", setOf("music"), apps, true, 1280, 720),
                apps, dividers
            )
        }
        fun exited(value: SystemSplitEntrySnapshot?, chrome: Boolean = false) =
            isSystemSplitExitSettled(value, "music", true, 1280, 720, chrome)
        assertFalse(exited(null))
        assertFalse(exited(entry(pane, listOf(divider))))
        assertFalse(exited(entry(pane)))
        assertFalse(exited(entry(full, listOf(divider))))
        assertFalse(exited(entry(full), chrome = true))
        assertFalse(exited(entry(full, extra = listOf(LayeredWindowRect(1, full, "other")))))
        assertTrue(exited(entry(full, extra = listOf(LayeredWindowRect(1, pane, "other")))))
        assertTrue(exited(entry(full)))

        val tracker = SystemSplitExitTracker(480)
        assertFalse(tracker.observe(0, exited(entry(full))))
        assertFalse(tracker.observe(300, exited(entry(pane, listOf(divider)))))
        assertFalse(tracker.observe(500, exited(entry(full))))
        assertFalse(tracker.observe(979, exited(entry(full))))
        assertTrue(tracker.observe(980, exited(entry(full))))
    }

    @Test
    fun retryExitDeadlineConfirmsOnlyAnOngoingStableObservation() = runBlocking {
        val full = FreeformWindowRect(0, 0, 1280, 720)
        val pane = FreeformWindowRect(1176, 0, 1280, 720)
        val divider = FreeformWindowRect(1147, 0, 1195, 720)
        fun entry(
            bounds: FreeformWindowRect = full,
            dividers: List<FreeformWindowRect> = emptyList(),
            extra: List<LayeredWindowRect> = emptyList()
        ): SystemSplitEntrySnapshot {
            val windows = listOf(LayeredWindowRect(0, bounds, "music")) + extra
            return SystemSplitEntrySnapshot(
                buildSystemSplitWindowSnapshot("music", setOf("music"), windows, true, 1280, 720),
                windows, dividers
            )
        }
        data class Sample(val entry: SystemSplitEntrySnapshot?, val chrome: Boolean = false)
        val good = Sample(entry())
        val unstable = Sample(entry(pane, listOf(divider)))
        val covered = Sample(entry(extra = listOf(LayeredWindowRect(1, full, "other"))))
        val missing = Sample(null)
        val chrome = Sample(entry(), chrome = true)

        suspend fun check(deadline: Sample, confirmation: Sample, expected: Boolean, expectedWait: Long?) {
            var time = 0L
            var captures = 0
            var waited: Long? = null
            val samples = listOf(good, deadline, confirmation)
            val result = awaitStableSystemSplitExit(
                stableMillis = 480,
                await = { observe ->
                    time = 5900
                    assertFalse(observe())
                    time = 6000
                    observe()
                },
                now = { time },
                wait = { waited = it; time += it },
                settled = {
                    val sample = samples[captures++]
                    isSystemSplitExitSettled(sample.entry, "music", true, 1280, 720, sample.chrome)
                }
            )
            assertEquals(expected, result)
            assertEquals(expectedWait, waited)
            assertEquals(if (expectedWait == null) 2 else 3, captures)
        }

        check(good, Sample(entry()), true, 380L)
        for (invalid in listOf(unstable, covered, missing, chrome)) {
            check(good, invalid, false, 380L)
            check(invalid, good, false, null)
        }

        for ((confirmation, expected) in listOf(
            Sample(entry()) to true, unstable to false, covered to false, missing to false
        )) {
            var time = 0L
            var captures = 0
            var waited = 0L
            val samples = listOf(good, unstable, good, confirmation)
            val result = awaitStableSystemSplitExit(
                stableMillis = 480,
                await = { observe ->
                    for (at in listOf(5900L, 5950L, 6000L)) {
                        time = at
                        assertFalse(observe())
                    }
                    false
                },
                now = { time },
                wait = { waited = it; time += it },
                settled = {
                    val sample = samples[captures++]
                    isSystemSplitExitSettled(sample.entry, "music", true, 1280, 720, sample.chrome)
                }
            )
            assertEquals(expected, result)
            assertEquals(480L, waited)
            assertEquals(4, captures)
        }
    }

    @Test
    fun onlyApi29DockSideCorrectionExtendsFirstPaneTimeout() {
        assertEquals(6000L, systemSplitFirstPaneTimeoutMillis(api29 = true, dockSideCorrected = false))
        assertEquals(12_000L, systemSplitFirstPaneTimeoutMillis(api29 = true, dockSideCorrected = true))
        assertEquals(3000L, systemSplitFirstPaneTimeoutMillis(api29 = false, dockSideCorrected = false))
        assertEquals(3000L, systemSplitFirstPaneTimeoutMillis(api29 = false, dockSideCorrected = true))
    }

    @Test
    fun splitExitChecksVisibleFullscreenCandidateInsteadOfStalePane() {
        for (landscape in listOf(true, false)) {
            fun orient(rect: FreeformWindowRect) = if (landscape) rect
            else FreeformWindowRect(rect.top, rect.left, rect.bottom, rect.right)
            val pane = orient(FreeformWindowRect(0, 0, 638, 720))
            val full = orient(FreeformWindowRect(0, 0, 1280, 720))
            val half = orient(FreeformWindowRect(0, 0, 640, 720))
            val smaller = orient(FreeformWindowRect(0, 0, 639, 720))
            val divider = orient(FreeformWindowRect(638, 0, 642, 720))
            val stale = LayeredWindowRect(1, pane, "music")
            val foreground = LayeredWindowRect(2, full, "music")
            fun entry(windows: List<LayeredWindowRect>, dividers: List<FreeformWindowRect> = emptyList()) =
                SystemSplitEntrySnapshot(
                    buildSystemSplitWindowSnapshot("music", setOf("music", "map"), windows, landscape, 1280, 720),
                    windows, dividers
                )
            fun exited(value: SystemSplitEntrySnapshot, chrome: Boolean = false) =
                isSystemSplitExitSettled(value, "music", landscape, 1280, 720, chrome)
            for (windows in listOf(listOf(stale, foreground), listOf(foreground, stale))) {
                val value = entry(windows)
                assertNull(value.snapshot.unobscuredSystemSplitBounds("music"))
                assertTrue(exited(value))
                assertFalse(exited(entry(windows, listOf(divider))))
                assertFalse(exited(value, chrome = true))
                assertTrue(exited(entry(windows + LayeredWindowRect(3, smaller, "other"))))
                assertFalse(exited(entry(windows + LayeredWindowRect(3, half, "other"))))
                assertFalse(exited(entry(windows + LayeredWindowRect(3, full, "other"))))
                assertTrue(exited(entry(windows + LayeredWindowRect(3, full, "music"))))
                assertTrue(exited(entry(windows + LayeredWindowRect(3, full, isApplication = false))))
            }
            assertFalse(exited(entry(listOf(stale, foreground.copy(layer = 0), LayeredWindowRect(1, half, "other")))))
        }
    }

    @Test
    fun splitFailureDiagnosticsMaskNonTargetPackages() {
        val targets = setOf("music", "map")
        val window = LayeredWindowRect(7, FreeformWindowRect(1, 2, 30, 40), "private.launcher")
        val masked = systemSplitDiagnosticWindow(window, targets)
        assertEquals(window.copy(packageName = "other"), masked)
        assertFalse(masked.toString().contains("private.launcher"))
        assertEquals("other", systemSplitDiagnosticPackage("private.launcher", targets))
        assertEquals("music", systemSplitDiagnosticPackage("music", targets))
        assertEquals("map", systemSplitDiagnosticWindow(window.copy(packageName = "map"), targets).packageName)
        assertNull(systemSplitDiagnosticPackage(null, targets))
        assertNull(systemSplitDiagnosticWindow(window.copy(packageName = null), targets).packageName)
    }

    @Test
    fun musicFallbackWorksOnEitherSideAndDuplicateResolvedAppsAreRejected() {
        val official = CockpitConfig.DEFAULT_LEFT_PACKAGE
        val alternative = CockpitConfig.ALT_LEFT_PACKAGE
        val map = CockpitConfig.DEFAULT_RIGHT_PACKAGE
        fun resolve(preferred: String, installed: Set<String>) =
            resolveInstalledSplitPackage(preferred) { it in installed }
        for ((preferred, fallback) in listOf(official to alternative, alternative to official)) {
            assertEquals(preferred, resolve(preferred, setOf(preferred, fallback)))
            assertEquals(fallback, resolve(preferred, setOf(fallback)))
            assertNull(resolve(preferred, emptySet()))
            val swappedLeft = resolve(map, setOf(map, fallback))!!
            val swappedRight = resolve(preferred, setOf(map, fallback))!!
            assertTrue(areDistinctSplitPackages(swappedLeft, swappedRight))
            assertFalse(areDistinctSplitPackages(resolve(fallback, setOf(fallback))!!, swappedRight))
        }
        assertEquals(map, resolve(map, setOf(map, official)))
        assertNull(resolve(map, setOf(official, alternative)))
    }
}
