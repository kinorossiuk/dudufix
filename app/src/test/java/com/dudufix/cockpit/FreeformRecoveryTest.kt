package com.dudufix.cockpit

import com.dudufix.cockpit.data.SplitRatioPreset
import com.dudufix.cockpit.service.FreeformPaneObservation
import com.dudufix.cockpit.service.FreeformLayoutGeometry
import com.dudufix.cockpit.service.FreeformWindowRect
import com.dudufix.cockpit.service.FreeformWindowSnapshot
import com.dudufix.cockpit.service.LayeredWindowRect
import com.dudufix.cockpit.service.PendingWakeLaunch
import com.dudufix.cockpit.service.RetainedFreeformLayout
import com.dudufix.cockpit.service.canMoveCockpitForFreeform
import com.dudufix.cockpit.service.chooseFreeformRatio
import com.dudufix.cockpit.service.conflictFreeManualResizeBounds
import com.dudufix.cockpit.service.doesSnapshotMatchFreeformLayout
import com.dudufix.cockpit.service.findExistingFreeformRatio
import com.dudufix.cockpit.service.findPotentialFreeformRatio
import com.dudufix.cockpit.service.isFreeformPaneObscured
import com.dudufix.cockpit.service.isPreviousFreeformPairIntact
import com.dudufix.cockpit.service.isVerifiedFreeformPair
import com.dudufix.cockpit.service.matchesFreeformPaneGeometry
import com.dudufix.cockpit.service.mergePendingWakeLaunch
import com.dudufix.cockpit.service.needsFreeformRelayout
import com.dudufix.cockpit.service.placeFreeformSequentially
import com.dudufix.cockpit.service.placeObservedFreeform
import com.dudufix.cockpit.service.restorePreviousFreeformRatio
import com.dudufix.cockpit.service.selectBestLayeredWindowRect
import com.dudufix.cockpit.service.selectFreeformWindowBounds
import com.dudufix.cockpit.service.settleFreeformObservation
import com.dudufix.cockpit.service.shouldStartSecondPaneSeparately
import com.dudufix.cockpit.service.shouldAvoidManualResizeConflict
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeformRecoveryTest {
    private val left35 = FreeformWindowRect(0, 48, 447, 662)
    private val right35 = FreeformWindowRect(449, 48, 1280, 662)
    private val left50 = FreeformWindowRect(0, 48, 639, 662)
    private val right50 = FreeformWindowRect(641, 48, 1280, 662)
    private val layouts = mapOf(
        SplitRatioPreset.RATIO_35_65 to mapOf("music" to left35, "map" to right35),
        SplitRatioPreset.RATIO_50_50 to mapOf("music" to left50, "map" to right50)
    )

    @Test
    fun manualResizeAvoidsAndroid10CornerConflictsInBothDirections() {
        fun conflicts(a: FreeformWindowRect, b: FreeformWindowRect): Boolean {
            val xMatch = kotlin.math.abs(a.left - b.left) < 4 || kotlin.math.abs(a.right - b.right) < 4
            val yMatch = kotlin.math.abs(a.top - b.top) < 4 || kotlin.math.abs(a.bottom - b.bottom) < 4
            return xMatch && yMatch
        }
        val old35 = listOf(FreeformWindowRect(0, 70, 447, 672), FreeformWindowRect(449, 70, 1280, 672))
        val old50 = listOf(FreeformWindowRect(0, 70, 639, 672), FreeformWindowRect(641, 70, 1280, 672))
        for ((old, target) in listOf(old35 to old50, old50 to old35)) {
            assertTrue(conflicts(target[0], old[0]))
            assertTrue(conflicts(target[1], old[1]))
            val left = requireNotNull(conflictFreeManualResizeBounds(target[0], old, true))
            val right = requireNotNull(conflictFreeManualResizeBounds(target[1], old + left, false))
            assertEquals(target[0].copy(left = 4), left)
            assertEquals(target[1].copy(right = 1276), right)
            assertFalse(old.any { conflicts(left, it) })
            assertFalse((old + left).any { conflicts(right, it) })
            val expected = mapOf("music" to target[0], "map" to target[1])
            assertTrue(doesSnapshotMatchFreeformLayout(FreeformWindowSnapshot("map", mapOf("music" to left, "map" to right)), expected))
        }
        val insetOld = old35.mapIndexed { index, rect ->
            if (index == 0) rect.copy(left = 5) else rect.copy(right = 1275)
        }
        val left = requireNotNull(conflictFreeManualResizeBounds(old50[0], insetOld, true))
        val right = requireNotNull(conflictFreeManualResizeBounds(old50[1], insetOld, false))
        assertEquals(0, left.left)
        assertEquals(1280, right.right)
        assertFalse(insetOld.any { conflicts(left, it) || conflicts(right, it) })
        val nearOld = listOf(old35[0].copy(left = 2), old35[1].copy(right = 1278))
        assertEquals(6, requireNotNull(conflictFreeManualResizeBounds(old50[0], nearOld, true)).left)
        assertEquals(1274, requireNotNull(conflictFreeManualResizeBounds(old50[1], nearOld, false)).right)
        assertEquals(old50[0], conflictFreeManualResizeBounds(old50[0], emptyList(), true))
        val clustered = (0..8).map { old35[0].copy(left = it) }
        assertNull(conflictFreeManualResizeBounds(old50[0], clustered, true))
    }

    @Test
    fun collisionAvoidanceOnlyAppliesToVerifiedManualApi29RatioChanges() {
        val old = SplitRatioPreset.RATIO_35_65
        val target = SplitRatioPreset.RATIO_50_50
        assertTrue(shouldAvoidManualResizeConflict(29, false, true, old, target))
        assertTrue(shouldAvoidManualResizeConflict(29, false, true, target, old))
        assertFalse(shouldAvoidManualResizeConflict(29, false, true, null, target))
        assertFalse(shouldAvoidManualResizeConflict(29, false, true, target, target))
        assertFalse(shouldAvoidManualResizeConflict(29, true, true, old, target))
        assertFalse(shouldAvoidManualResizeConflict(29, false, false, old, target))
        assertFalse(shouldAvoidManualResizeConflict(28, false, true, old, target))
        assertFalse(shouldAvoidManualResizeConflict(30, false, true, old, target))
    }

    @Test
    fun restorationNeverAcceptsObscuredPreviousPaneOrRequestsMoreWindows() = runBlocking {
        val expected = layouts.getValue(SplitRatioPreset.RATIO_35_65)
        val covered = FreeformWindowSnapshot("map", expected, setOf("music"))
        var verified = false
        assertFalse(restorePreviousFreeformRatio(
            manualResize = true,
            previous = SplitRatioPreset.RATIO_35_65,
            requested = SplitRatioPreset.RATIO_50_50,
            place = { isPreviousFreeformPairIntact(covered, expected) },
            verify = { verified = true; true }
        ))
        assertFalse(verified)
        assertFalse(isPreviousFreeformPairIntact(null, expected))
        assertTrue(isPreviousFreeformPairIntact(covered.copy(obscuredPackages = emptySet()), expected))
    }

    @Test
    fun fullscreenReuseWouldHideLeftButSeparateRightPreservesPair() = runBlocking {
        suspend fun attempt(protect: Boolean): Pair<Boolean, List<String>> {
            val events = mutableListOf<String>()
            var leftVisible = false
            var rightVisible = false
            var mapFullscreenForeground = false
            val rightWasFullscreen = true
            val result = placeFreeformSequentially(
                placeLeft = {
                    placeObservedFreeform(
                        observe = { if (leftVisible) FreeformPaneObservation.PLACED else FreeformPaneObservation.FULLSCREEN },
                        requestInitial = { events.add("music bounds"); true },
                        waitForPlacement = { false },
                        settleFullscreen = { FreeformPaneObservation.FULLSCREEN },
                        tryMissingEntry = { error("music was visible") },
                        trySeparateTask = { events.add("music separate"); leftVisible = true; true }
                    )
                },
                placeRight = {
                    val separate = shouldStartSecondPaneSeparately(
                        api29OrOlder = true,
                        firstPanePlaced = leftVisible,
                        secondAlreadyPlaced = false,
                        secondWasFullscreen = protect && rightWasFullscreen,
                        firstNeededSeparateTask = protect,
                        separateTaskAllowed = true
                    )
                    placeObservedFreeform(
                        observe = {
                            when {
                                rightVisible -> FreeformPaneObservation.PLACED
                                mapFullscreenForeground -> FreeformPaneObservation.FULLSCREEN
                                else -> FreeformPaneObservation.MISSING
                            }
                        },
                        initialSeparate = separate,
                        requestInitial = {
                            events.add(if (separate) "map separate" else "map bounds")
                            if (separate) rightVisible = true else {
                                leftVisible = false
                                mapFullscreenForeground = true
                            }
                            true
                        },
                        waitForPlacement = { rightVisible },
                        settleFullscreen = { FreeformPaneObservation.FULLSCREEN },
                        tryMissingEntry = { error("not needed") },
                        trySeparateTask = { events.add("map separate"); rightVisible = true; true }
                    )
                },
                verifyPair = { leftVisible && rightVisible }
            )
            return result to events
        }
        val unsafe = attempt(false)
        assertFalse(unsafe.first)
        assertEquals(listOf("music bounds", "music separate", "map bounds", "map separate"), unsafe.second)
        val safe = attempt(true)
        assertTrue(safe.first)
        assertEquals(listOf("music bounds", "music separate", "map separate"), safe.second)
    }

    @Test
    fun separateFirstIsBoundedAndOnlyChosenWhenNeededAndAllowed() = runBlocking {
        fun choose(api: Boolean = true, left: Boolean = true, placed: Boolean = false, fullscreen: Boolean = true, firstSeparate: Boolean = false, allowed: Boolean = true) =
            shouldStartSecondPaneSeparately(api, left, placed, fullscreen, firstSeparate, allowed)
        assertTrue(choose())
        assertTrue(choose(fullscreen = false, firstSeparate = true))
        assertFalse(choose(api = false))
        assertFalse(choose(left = false))
        assertFalse(choose(placed = true))
        assertFalse(choose(fullscreen = false))
        assertFalse(choose(allowed = false))
        var requests = 0
        assertFalse(placeObservedFreeform(
            observe = { FreeformPaneObservation.MISSING },
            initialSeparate = true,
            requestInitial = { requests++; true },
            waitForPlacement = { false },
            settleFullscreen = { error("not fullscreen") },
            tryMissingEntry = { error("no repeat") },
            trySeparateTask = { error("no repeat") }
        ))
        assertEquals(1, requests)
        assertTrue(placeObservedFreeform(
            observe = { FreeformPaneObservation.PLACED },
            initialSeparate = true,
            requestInitial = { error("already placed") },
            waitForPlacement = { error("already placed") },
            settleFullscreen = { error("already placed") },
            tryMissingEntry = { error("already placed") },
            trySeparateTask = { error("already placed") }
        ))
    }

    @Test
    fun cockpitStaysVisibleForMissingPrerequisites() {
        fun canMove(service: Boolean = true, left: String? = "music", right: String? = "map", overlay: Boolean = true, support: Boolean = true, busy: Boolean = false) =
            canMoveCockpitForFreeform(service, left, right, overlay, support, busy)
        assertTrue(canMove())
        assertFalse(canMove(service = false))
        assertFalse(canMove(left = null))
        assertFalse(canMove(right = null))
        assertFalse(canMove(right = "music"))
        assertFalse(canMove(overlay = false))
        assertFalse(canMove(support = false))
        assertFalse(canMove(busy = true))
    }

    @Test
    fun translatedAccessibilityWindowsSelectBothRealPanesAheadOfFullscreen() {
        val left = FreeformWindowRect(0, 70, 639, 672)
        val right = FreeformWindowRect(641, 70, 1280, 672)
        val fullscreen = FreeformWindowRect(0, 0, 1280, 672)
        val leftRaw = FreeformWindowRect(-40, 30, 599, 632)
        val rightRaw = FreeformWindowRect(601, 30, 1240, 632)
        val selectedLeft = selectFreeformWindowBounds(leftRaw, left, left)
        val selectedRight = selectFreeformWindowBounds(rightRaw, right, right)
        assertEquals(left, selectedLeft)
        assertEquals(right, selectedRight)
        val musicWindows = listOf(LayeredWindowRect(1, fullscreen, "music"), LayeredWindowRect(4, selectedLeft, "music"))
        val mapWindows = listOf(LayeredWindowRect(2, fullscreen, "map"), LayeredWindowRect(5, selectedRight, "map"))
        assertEquals(left, selectBestLayeredWindowRect(musicWindows, left))
        assertEquals(right, selectBestLayeredWindowRect(mapWindows, right))
        assertFalse(isFreeformPaneObscured(left, 4, musicWindows, "music"))
        val expected = mapOf("music" to left, "map" to right)
        val snapshot = FreeformWindowSnapshot("map", mapOf(
            "music" to selectBestLayeredWindowRect(musicWindows, left)!!,
            "map" to selectBestLayeredWindowRect(mapWindows, right)!!
        ))
        assertTrue(isVerifiedFreeformPair(snapshot, expected, setOf("music", "map"), false))
        assertFalse(needsFreeformRelayout(snapshot, expected))
        val frontFullscreen = listOf(LayeredWindowRect(5, fullscreen, "music"), LayeredWindowRect(4, selectedLeft, "music"))
        assertEquals(fullscreen, selectBestLayeredWindowRect(frontFullscreen, left))
        assertTrue(isFreeformPaneObscured(left, 4, frontFullscreen, "music"))
    }

    @Test
    fun rootBoundsAreUsedOnlyForMatchingSameSizeDiagonalTranslation() {
        val expected = FreeformWindowRect(0, 70, 639, 672)
        val shifted = FreeformWindowRect(-40, 30, 599, 632)
        assertEquals(shifted, selectFreeformWindowBounds(shifted, null, expected))
        assertEquals(shifted, selectFreeformWindowBounds(shifted, FreeformWindowRect(0, 0, 0, 0), expected))
        assertEquals(shifted, selectFreeformWindowBounds(shifted, expected, null))
        assertEquals(shifted, selectFreeformWindowBounds(shifted, FreeformWindowRect(0, 70, 638, 672), expected))
        assertEquals(shifted, selectFreeformWindowBounds(shifted, FreeformWindowRect(0, 69, 639, 671), expected))
        val fullscreen = FreeformWindowRect(0, 0, 1280, 672)
        assertEquals(fullscreen, selectFreeformWindowBounds(fullscreen, expected, expected))
        val intrusion = FreeformWindowRect(0, 30, 639, 632)
        assertEquals(intrusion, selectFreeformWindowBounds(intrusion, intrusion, expected))
        assertEquals(intrusion, selectFreeformWindowBounds(intrusion, FreeformWindowRect(40, 70, 679, 672), expected))
        val inset = FreeformWindowRect(9, 72, 635, 665)
        val insetRoot = FreeformWindowRect(13, 76, 639, 669)
        assertEquals(inset, selectFreeformWindowBounds(inset, insetRoot, expected))
        assertEquals(expected, selectFreeformWindowBounds(expected, shifted, expected))
    }

    @Test
    fun separateTaskWithShiftedAccessibilityBoundsContinuesToSecondPane() = runBlocking {
        val left = FreeformWindowRect(0, 70, 639, 672)
        val right = FreeformWindowRect(641, 70, 1280, 672)
        val fullscreen = FreeformWindowRect(0, 0, 1280, 672)
        val rawLeft = FreeformWindowRect(-40, 30, 599, 632)
        val rawRight = FreeformWindowRect(601, 30, 1240, 632)
        val requests = mutableListOf<String>()
        var separate = false
        var rightOpened = false
        fun musicBounds(): FreeformWindowRect {
            val candidates = mutableListOf(LayeredWindowRect(1, fullscreen, "music"))
            if (separate) candidates.add(LayeredWindowRect(4, selectFreeformWindowBounds(rawLeft, left, left), "music"))
            return requireNotNull(selectBestLayeredWindowRect(candidates, left))
        }
        fun placed() = musicBounds() == left
        assertTrue(placeFreeformSequentially(
            placeLeft = {
                placeObservedFreeform(
                    observe = { if (placed()) FreeformPaneObservation.PLACED else FreeformPaneObservation.FULLSCREEN },
                    requestInitial = { requests.add("music bounds"); true },
                    waitForPlacement = { placed() },
                    settleFullscreen = { FreeformPaneObservation.FULLSCREEN },
                    tryMissingEntry = { error("not missing") },
                    trySeparateTask = { requests.add("music separate"); separate = true; placed() }
                )
            },
            placeRight = { requests.add("map bounds"); rightOpened = true; true },
            verifyPair = {
                val actualRight = if (rightOpened) selectFreeformWindowBounds(rawRight, right, right) else fullscreen
                val expected = mapOf("music" to left, "map" to right)
                isVerifiedFreeformPair(FreeformWindowSnapshot("map", mapOf("music" to musicBounds(), "map" to actualRight)), expected, setOf("music", "map"), false)
            }
        ))
        assertEquals(listOf("music bounds", "music separate", "map bounds"), requests)
    }

    @Test
    fun existingVehiclePairIsPreservedAutomaticallyButManualRatioWins() {
        val pair = FreeformWindowSnapshot("map", mapOf(
            "music" to FreeformWindowRect(9, 50, 445, 653),
            "map" to FreeformWindowRect(462, 50, 1271, 653)
        ))
        val found = findExistingFreeformRatio(layouts.mapValues { pair }, layouts, layouts.mapValues { setOf("music", "map") })
        assertEquals(SplitRatioPreset.RATIO_35_65, found)
        assertEquals(found, chooseFreeformRatio(true, SplitRatioPreset.RATIO_50_50, found, null))
        assertEquals(SplitRatioPreset.RATIO_50_50, chooseFreeformRatio(false, SplitRatioPreset.RATIO_50_50, found, null))
        assertEquals(found, chooseFreeformRatio(true, SplitRatioPreset.RATIO_50_50, null, found))
        assertFalse(com.dudufix.cockpit.service.needsFreeformRelayout(pair, layouts.getValue(found!!)))
    }

    @Test
    fun neitherSplitPopupNorCoveredPaneIsAcceptedAsExistingPair() {
        val pair = FreeformWindowSnapshot("map", layouts.getValue(SplitRatioPreset.RATIO_35_65))
        val snapshots = layouts.mapValues { pair }
        assertNull(findExistingFreeformRatio(snapshots, layouts, emptyMap()))
        assertEquals(SplitRatioPreset.RATIO_35_65, findExistingFreeformRatio(snapshots, layouts, layouts.mapValues { setOf("music") }))
        val covered = pair.copy(obscuredPackages = setOf("music"))
        assertNull(findExistingFreeformRatio(layouts.mapValues { covered }, layouts, layouts.mapValues { setOf("music", "map") }))
        assertFalse(doesSnapshotMatchFreeformLayout(covered, layouts.getValue(SplitRatioPreset.RATIO_35_65)))
        assertTrue(matchesFreeformPaneGeometry(covered, "music", left35))
        assertTrue(isFreeformPaneObscured(left35, 1, listOf(LayeredWindowRect(2, FreeformWindowRect(0, 0, 1280, 662)))))
        assertFalse(isFreeformPaneObscured(left35, 2, listOf(LayeredWindowRect(1, FreeformWindowRect(0, 0, 1280, 662)))))
        val popup = pair.copy(visibleBoundsByPackage = pair.visibleBoundsByPackage + ("map" to FreeformWindowRect(458, 151, 758, 449)))
        assertNull(findExistingFreeformRatio(layouts.mapValues { popup }, layouts, layouts.mapValues { setOf("music", "map") }))
    }

    @Test
    fun persistentFullscreenUsesOnlyOneDistinctRecoveryAndStopsBeforeOtherApp() = runBlocking {
        val requests = mutableListOf<String>()
        val result = placeFreeformSequentially(
            placeLeft = {
                placeObservedFreeform(
                    observe = { FreeformPaneObservation.FULLSCREEN },
                    requestInitial = { requests.add("bounds music"); true },
                    waitForPlacement = { false },
                    settleFullscreen = { FreeformPaneObservation.FULLSCREEN },
                    tryMissingEntry = { error("not missing") },
                    trySeparateTask = { requests.add("separate music"); false }
                )
            },
            placeRight = { requests.add("map"); true },
            verifyPair = { true }
        )
        assertFalse(result)
        assertEquals(listOf("bounds music", "separate music"), requests)
    }

    @Test
    fun transientFullscreenAndColdStartDoNotTriggerPrematureRecovery() = runBlocking {
        val requests = mutableListOf<String>()
        assertTrue(placeObservedFreeform(
            observe = { FreeformPaneObservation.MISSING },
            requestInitial = { requests.add("map view"); true },
            waitForPlacement = { true },
            settleFullscreen = { error("already placed") },
            tryMissingEntry = { error("already placed") },
            trySeparateTask = { error("already placed") }
        ))
        assertTrue(placeObservedFreeform(
            observe = { FreeformPaneObservation.FULLSCREEN },
            requestInitial = { error("do not repeat") },
            waitForPlacement = { false },
            settleFullscreen = { FreeformPaneObservation.PLACED },
            tryMissingEntry = { error("not missing") },
            trySeparateTask = { error("settled") }
        ))
        assertEquals(listOf("map view"), requests)
    }

    @Test
    fun onlyBrokenPaneIsRetriedAndUnavailableSeparateTaskFails() = runBlocking {
        val requests = mutableListOf<String>()
        assertFalse(placeFreeformSequentially(
            placeLeft = {
                placeObservedFreeform(
                    observe = { FreeformPaneObservation.PLACED },
                    requestInitial = { error("valid pane") },
                    waitForPlacement = { error("valid pane") },
                    settleFullscreen = { error("valid pane") },
                    tryMissingEntry = { error("valid pane") },
                    trySeparateTask = { error("valid pane") }
                )
            },
            placeRight = {
                placeObservedFreeform(
                    observe = { FreeformPaneObservation.FULLSCREEN },
                    requestInitial = { requests.add("bounds map"); true },
                    waitForPlacement = { false },
                    settleFullscreen = { FreeformPaneObservation.FULLSCREEN },
                    tryMissingEntry = { error("not missing") },
                    trySeparateTask = { requests.add("separate unavailable"); false }
                )
            },
            verifyPair = { error("cannot succeed") }
        ))
        assertEquals(listOf("bounds map", "separate unavailable"), requests)
    }

    @Test
    fun failedManualResizeRestoresOldRatioButAutomaticRecoveryDoesNot() = runBlocking {
        val requests = mutableListOf<String>()
        val old = SplitRatioPreset.RATIO_35_65
        val requested = SplitRatioPreset.RATIO_50_50
        assertTrue(restorePreviousFreeformRatio(
            manualResize = true,
            previous = old,
            requested = requested,
            place = { requests.add("restore $it"); true },
            verify = { requests.add("verify $it and menu"); true }
        ))
        assertEquals(listOf("restore $old", "verify $old and menu"), requests)
        assertFalse(restorePreviousFreeformRatio(
            manualResize = false,
            previous = old,
            requested = requested,
            place = { error("automatic failure must not loop") },
            verify = { error("automatic failure must not loop") }
        ))
        assertFalse(restorePreviousFreeformRatio(
            manualResize = true,
            previous = old,
            requested = requested,
            place = { true },
            verify = { false }
        ))
    }

    @Test
    fun missingMapUsesOnlyASeparateEntryAndAnUnstableFullscreenDoesNotRetry() = runBlocking {
        var observation = FreeformPaneObservation.MISSING
        val requests = mutableListOf<String>()
        assertTrue(placeObservedFreeform(
            observe = { observation },
            requestInitial = { requests.add("map view"); true },
            waitForPlacement = { false },
            settleFullscreen = { error("not fullscreen") },
            tryMissingEntry = { requests.add("map launcher with bounds"); true },
            trySeparateTask = { error("not visible") }
        ))
        assertEquals(listOf("map view", "map launcher with bounds"), requests)
        observation = FreeformPaneObservation.FULLSCREEN
        assertFalse(placeObservedFreeform(
            observe = { observation },
            requestInitial = { requests.add("bounds"); true },
            waitForPlacement = { false },
            settleFullscreen = { FreeformPaneObservation.MISSING },
            tryMissingEntry = { error("unstable") },
            trySeparateTask = { error("unstable") }
        ))
        assertEquals(listOf("map view", "map launcher with bounds", "bounds"), requests)
    }

    @Test
    fun fullscreenAlwaysGetsOneBoundsRequestBeforeAnyDistinctFallback() = runBlocking {
        val events = mutableListOf<String>()
        assertFalse(placeObservedFreeform(
            observe = { FreeformPaneObservation.FULLSCREEN },
            requestInitial = { events.add("bounds"); true },
            waitForPlacement = { events.add("wait"); false },
            settleFullscreen = { events.add("settle"); FreeformPaneObservation.FULLSCREEN },
            tryMissingEntry = { error("not missing") },
            trySeparateTask = { events.add("separate unavailable"); false }
        ))
        assertEquals(listOf("settle", "bounds", "wait", "settle", "separate unavailable"), events)
    }

    @Test
    fun transientMissingDuringFullscreenSettlingCanStillPlaceWithoutAnyRequest() = runBlocking {
        val observations = ArrayDeque(listOf(FreeformPaneObservation.MISSING, FreeformPaneObservation.PLACED))
        val events = mutableListOf<String>()
        assertTrue(placeObservedFreeform(
            observe = { FreeformPaneObservation.FULLSCREEN },
            requestInitial = { events.add("bounds"); true },
            waitForPlacement = { error("already placed") },
            settleFullscreen = {
                settleFreeformObservation(
                    await = { check -> while (observations.isNotEmpty() && !check()) { } },
                    observe = { observations.removeFirst() }
                )
            },
            tryMissingEntry = { error("already placed") },
            trySeparateTask = { error("already placed") }
        ))
        assertTrue(events.isEmpty())
    }

    @Test
    fun fullscreenAfterBoundsRequestSettlesThroughMissingWithoutRepeatingRequest() = runBlocking {
        val observations = ArrayDeque(listOf(FreeformPaneObservation.MISSING, FreeformPaneObservation.FULLSCREEN))
        val settling = ArrayDeque(listOf(FreeformPaneObservation.MISSING, FreeformPaneObservation.PLACED))
        val events = mutableListOf<String>()
        assertTrue(placeObservedFreeform(
            observe = { observations.removeFirst() },
            requestInitial = { events.add("bounds"); true },
            waitForPlacement = { events.add("wait"); false },
            settleFullscreen = {
                settleFreeformObservation(
                    await = { check -> while (settling.isNotEmpty() && !check()) { } },
                    observe = { settling.removeFirst() }
                )
            },
            tryMissingEntry = { error("settled") },
            trySeparateTask = { error("settled") }
        ))
        assertEquals(listOf("bounds", "wait"), events)
    }

    @Test
    fun smallOwnPopupLeavesRealPaneAndRecoveryAloneButOtherWindowsStillObscure() {
        val real = FreeformWindowRect(9, 50, 445, 653)
        val popup = FreeformWindowRect(50, 250, 350, 548)
        val windows = listOf(LayeredWindowRect(1, real, "music"), LayeredWindowRect(2, popup, "music"))
        val selected = selectBestLayeredWindowRect(windows, left35)
        assertEquals(real, selected)
        assertFalse(isFreeformPaneObscured(real, 1, windows, "music"))
        val snapshot = FreeformWindowSnapshot("music", mapOf("music" to real, "map" to right35))
        assertFalse(needsFreeformRelayout(snapshot, layouts.getValue(SplitRatioPreset.RATIO_35_65)))
        assertTrue(isFreeformPaneObscured(real, 1, windows.map { it.copy(packageName = "other") }, "music"))
        assertTrue(isFreeformPaneObscured(real, 1, listOf(LayeredWindowRect(2, FreeformWindowRect(0, 0, 1280, 662), "music")), "music"))
        assertFalse(doesSnapshotMatchFreeformLayout(snapshot.copy(visibleBoundsByPackage = mapOf("music" to popup, "map" to right35)), layouts.getValue(SplitRatioPreset.RATIO_35_65)))
    }

    @Test
    fun oneCaptionOrAValidSameSessionProvesPairButZeroCaptionAloneDoesNot() {
        val panes = layouts.getValue(SplitRatioPreset.RATIO_35_65)
        val pair = FreeformWindowSnapshot("map", panes)
        assertTrue(isVerifiedFreeformPair(pair, panes, setOf("music"), false))
        assertTrue(isVerifiedFreeformPair(pair, panes, setOf("map"), false))
        assertFalse(isVerifiedFreeformPair(pair, panes, emptySet(), false))
        assertEquals(SplitRatioPreset.RATIO_35_65, findPotentialFreeformRatio(layouts.mapValues { pair }, layouts))
        assertTrue(isVerifiedFreeformPair(pair, panes, emptySet(), true))
        assertFalse(isVerifiedFreeformPair(pair.copy(obscuredPackages = setOf("music")), panes, emptySet(), true))
        assertFalse(isVerifiedFreeformPair(pair.copy(visibleBoundsByPackage = panes + ("music" to FreeformWindowRect(0, 0, 1280, 662))), panes, setOf("map"), true))
        assertEquals(SplitRatioPreset.RATIO_35_65, findExistingFreeformRatio(layouts.mapValues { pair }, layouts, emptyMap(), SplitRatioPreset.RATIO_35_65))
        assertNull(findExistingFreeformRatio(layouts.mapValues { pair }, layouts, emptyMap(), SplitRatioPreset.RATIO_50_50))
    }

    @Test
    fun retainedRatioIsInvalidatedWhenConfigurationOrDisplayChanges() {
        val geometry = FreeformLayoutGeometry(left50, right50, 1280, 0)
        val retained = RetainedFreeformLayout("music", "map", SplitRatioPreset.RATIO_50_50, geometry, SplitRatioPreset.RATIO_35_65)
        assertTrue(retained.matches("music", "map", SplitRatioPreset.RATIO_50_50, geometry))
        assertFalse(retained.matches("other", "map", SplitRatioPreset.RATIO_50_50, geometry))
        assertFalse(retained.matches("music", "map", SplitRatioPreset.RATIO_35_65, geometry))
        assertFalse(retained.matches("music", "map", SplitRatioPreset.RATIO_50_50, geometry.copy(screenWidthPx = 1024)))
    }

    @Test
    fun appEntryAndUnchangedSettingsPreservePairButExplicitRequestUsesConfiguredRatio() {
        val old = SplitRatioPreset.RATIO_35_65
        val configured = SplitRatioPreset.RATIO_50_50
        assertEquals(old, chooseFreeformRatio(CockpitPipRequest.AUTO_ENTRY.preferExistingFreeform, configured, old, null))
        assertEquals(old, chooseFreeformRatio(CockpitPipRequest.SETTINGS_RETURN.preferExistingFreeform, configured, old, null))
        assertEquals(configured, chooseFreeformRatio(CockpitPipRequest.EXPLICIT.preferExistingFreeform, configured, old, null))
    }

    @Test
    fun queuedEntryPreservesPreferenceButExplicitResizeTakesPrecedence() {
        val wake = PendingWakeLaunch(true, true, false, false)
        val entry = PendingWakeLaunch(false, false, true, false, preferExistingFreeform = true)
        val explicit = entry.copy(preferExistingFreeform = false)
        assertTrue(mergePendingWakeLaunch(wake, entry).preferExistingFreeform)
        assertFalse(mergePendingWakeLaunch(wake, explicit).preferExistingFreeform)
    }
}
