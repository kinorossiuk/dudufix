package com.dudufix.cockpit

import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.service.FreeformPaneObservation
import com.dudufix.cockpit.service.FreeformWindowBounds
import com.dudufix.cockpit.service.FreeformWindowRect
import com.dudufix.cockpit.service.FreeformWindowSnapshot
import com.dudufix.cockpit.service.LayeredWindowRect
import com.dudufix.cockpit.service.asFreeformWindow
import com.dudufix.cockpit.service.buildFreeformWindowSnapshot
import com.dudufix.cockpit.service.classifyFreeformPane
import com.dudufix.cockpit.service.isVerifiedFreeformPair
import com.dudufix.cockpit.service.needsFreeformRelayout
import com.dudufix.cockpit.service.placeFreeformSequentially
import com.dudufix.cockpit.service.placeObservedFreeform
import com.dudufix.cockpit.service.selectFreeformWindowBounds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FytMusicDialogTest {
    private val music = CockpitConfig.DEFAULT_LEFT_PACKAGE
    private val map = CockpitConfig.DEFAULT_RIGHT_PACKAGE
    private val left = FreeformWindowRect(0, 6, 639, 662)
    private val right = FreeformWindowRect(641, 6, 1280, 662)
    private val expected = mapOf(music to left, map to right)

    // The same 7862S task exposed just its centered dialog to accessibility.
    // Boot reported a clipped touch region and the manual retry reported its full height.
    private val boot = FreeformWindowRect(-11, 185, 569, 402)
    private val retry = FreeformWindowRect(-11, -34, 569, 622)
    private val dialog = FreeformWindowRect(29, 6, 609, 662)

    private fun window(
        raw: FreeformWindowRect,
        root: FreeformWindowRect? = dialog,
        pane: FreeformWindowRect? = left,
        pkg: String = music,
        sdk: Int = 29,
        device: String = "ums512_1h10"
    ) = FreeformWindowBounds(raw, root, selectFreeformWindowBounds(raw, root, pane))
        .asFreeformWindow(2, pkg, pane, sdk, device)

    private fun capture(vararg windows: LayeredWindowRect) =
        buildFreeformWindowSnapshot(windows.last().packageName, windows.toList(), expected.keys, expected)

    @Test
    fun bootAndManualRetryReachMapOnceAndStillRequireTheMapWindow() = runBlocking {
        for (raw in listOf(boot, retry)) {
            val requests = mutableListOf<String>()
            var snapshot = FreeformWindowSnapshot(null, emptyMap())
            fun observe() = classifyFreeformPane(snapshot, music, expected, isLeftPane = true)
            val placed = placeFreeformSequentially(
                placeLeft = {
                    placeObservedFreeform(
                        observe = { observe() },
                        requestInitial = {
                            requests.add(music)
                            snapshot = capture(window(raw))
                            assertEquals(dialog, snapshot.musicDialogRoot)
                            true
                        },
                        waitForPlacement = { observe() == FreeformPaneObservation.PLACED },
                        settleFullscreen = { error("The task is in freeform") },
                        tryMissingEntry = { error("Music is visible") },
                        trySeparateTask = { false }
                    )
                },
                placeRight = {
                    assertFalse(isVerifiedFreeformPair(snapshot, expected, setOf(music), false))
                    requests.add(map)
                    snapshot = capture(window(raw), LayeredWindowRect(3, right, map))
                    classifyFreeformPane(snapshot, map, expected, false) == FreeformPaneObservation.PLACED
                },
                verifyPair = { isVerifiedFreeformPair(snapshot, expected, setOf(map), false) }
            )
            assertEquals(listOf(music, map), requests)
            assertTrue(placed)
            assertFalse(needsFreeformRelayout(snapshot, expected))
            assertFalse(isVerifiedFreeformPair(snapshot, expected, emptySet(), false))
        }
    }

    @Test
    fun dialogCannotHideARealTaskOrAnOccludingWindow() {
        val popup = window(boot)
        val naver = LayeredWindowRect(3, right, map)
        val base = LayeredWindowRect(1, left, music)
        for (windows in listOf(listOf(base, popup, naver), listOf(popup, naver, base))) {
            val both = capture(*windows.toTypedArray())
            assertNull(both.musicDialogRoot)
            assertTrue(isVerifiedFreeformPair(both, expected, setOf(map), false))
        }
        for (bad in listOf(FreeformWindowRect(0, 0, 1280, 662), left.copy(top = 48))) {
            val actual = capture(base.copy(rect = bad), popup, naver)
            assertEquals(bad, actual.visibleBoundsByPackage[music])
            assertFalse(isVerifiedFreeformPair(actual, expected, setOf(map), false))
        }
        val covered = capture(popup, naver, LayeredWindowRect(4, left, "other"))
        assertTrue(music in covered.obscuredPackages)
        assertFalse(isVerifiedFreeformPair(covered, expected, setOf(map), true))
        assertFalse(isVerifiedFreeformPair(capture(popup, popup.copy(layer = 4), naver), expected, setOf(map), true))
        val overlap = capture(popup, naver.copy(rect = right.copy(left = 636)))
        assertFalse(isVerifiedFreeformPair(overlap, expected, setOf(map), true))
    }

    @Test
    fun aNormalTaskTranslatedByTheSurfaceInsetKeepsItsMeasuredBounds() {
        val actual = left.copy(left = 6, right = 633)
        val musicWindow = window(FreeformWindowRect(-34, -34, 593, 622), actual)
        assertNull(musicWindow.dialogPane)
        val snapshot = capture(musicWindow, LayeredWindowRect(3, right, map))
        assertEquals(actual, snapshot.visibleBoundsByPackage[music])
        assertTrue(isVerifiedFreeformPair(snapshot, expected, setOf(map), false))
    }

    @Test
    fun inferenceRequiresTheFytMusicSurfaceAndMatchingPane() {
        val smallRoot = FreeformWindowRect(120, 6, 519, 662)
        val shifted = FreeformWindowRect(32, 6, 612, 662)
        val tinyMapPopup = FreeformWindowRect(810, 225, 1110, 443)
        val rejected = listOf(
            window(boot, sdk = 30), window(retry, device = "other"), window(retry, pkg = map),
            window(boot, root = null), window(boot, pane = null), window(boot, pane = left.copy(right = 447)),
            window(boot.copy(top = 180)), window(boot.copy(right = 570)), window(boot.copy(top = 293, bottom = 294)),
            window(retry.copy(top = -40)), window(retry, dialog.copy(top = 7)),
            window(FreeformWindowRect(80, -34, 479, 622), smallRoot),
            window(FreeformWindowRect(-8, -34, 572, 622), shifted),
            window(FreeformWindowRect(770, 185, 1070, 403), tinyMapPopup, right, map)
        )
        for (candidate in rejected) {
            assertNull(candidate.dialogPane)
            assertFalse(isVerifiedFreeformPair(capture(candidate, LayeredWindowRect(3, right, map)), expected, setOf(map), true))
        }
    }
}
