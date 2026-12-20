package com.dudufix.cockpit

import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.PipLaunchMode
import com.dudufix.cockpit.data.SplitRatioPreset
import com.dudufix.cockpit.service.FREEFORM_TOP_BAR_HEIGHT_DP
import com.dudufix.cockpit.service.FreeformLayoutGeometry
import com.dudufix.cockpit.service.FreeformWindowRect
import com.dudufix.cockpit.service.FreeformWindowSnapshot
import com.dudufix.cockpit.service.computeFreeformPipBounds
import com.dudufix.cockpit.service.computeSeamGuardRect
import com.dudufix.cockpit.service.freeformCaptionOverlapPx
import com.dudufix.cockpit.service.freeformHudTopExtensionPx
import com.dudufix.cockpit.service.isVerifiedFreeformPair
import com.dudufix.cockpit.service.selectFreeformWindowBounds
import com.dudufix.cockpit.service.spansFreeformLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Window frames measured on an Android 10 FYT 7862S at 1280 x 720, 160 dpi. */
class Fyt7862sPipTest {
    private val music = "com.google.android.apps.youtube.music"
    private val map = "com.nhn.android.nmap"
    private val left = FreeformWindowRect(0, 6, 639, 662)
    private val right = FreeformWindowRect(641, 6, 1280, 662)
    private val expected = mapOf(music to left, map to right)

    private fun layout(weight: Float, overlap: Int) =
        computeFreeformPipBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            statusBarHeightPx = 2,
            navBarHeightPx = 58,
            topBarHeightPx = FREEFORM_TOP_BAR_HEIGHT_DP,
            edgePaddingPx = 0,
            centerGapPx = 2,
            leftWeight = weight,
            captionOverlapPx = overlap
        )

    @Test
    fun defaultConfigPutsOnlyTheCaptionUnderTheHud() {
        val config = CockpitConfig()
        assertEquals(PipLaunchMode.FREEFORM_PIP, config.pipLaunchMode)
        assertEquals(SplitRatioPreset.RATIO_50_50, config.splitRatio)
        val overlap = freeformCaptionOverlapPx(29, "ums512_1h10", 1f)
        assertEquals(42, overlap)
        val (first, second) = layout(config.splitRatio.leftWeight, overlap)
        assertEquals(expected, mapOf(config.leftPackage to first, config.rightPackage to second))
        assertEquals(48, first.top + overlap)
        assertEquals(48, second.top + overlap)
        val guard = computeSeamGuardRect(first, second, 46, 2, true, 40, 4, 1280)
        assertEquals(46, guard.y)
        assertEquals(614, guard.height)
    }

    @Test
    fun hudFillsOnlyTheTinyTransparentSystemStripWithoutMovingContent() {
        for (inset in 1..2) {
            val extra = freeformHudTopExtensionPx(29, "ums512_1h10", inset)
            assertEquals(inset, extra)
            assertEquals(0, inset - extra)
            assertEquals(inset + 46, FREEFORM_TOP_BAR_HEIGHT_DP + extra)
        }
        for (inset in listOf(-1, 0, 3, 24)) {
            assertEquals(0, freeformHudTopExtensionPx(29, "ums512_1h10", inset))
        }
        assertEquals(0, freeformHudTopExtensionPx(30, "ums512_1h10", 2))
        assertEquals(0, freeformHudTopExtensionPx(29, "generic_x86_64", 2))
    }

    @Test
    fun asymmetricLayoutAlsoKeepsItsContentBelowTheHud() {
        val (first, second) = layout(0.35f, freeformCaptionOverlapPx(29, "ums512_1h10", 1f))
        assertEquals(FreeformWindowRect(0, 6, 447, 662), first)
        assertEquals(FreeformWindowRect(449, 6, 1280, 662), second)
    }

    @Test
    fun otherDevicesAndInvalidCaptionsRetainTheOriginalMenuInset() {
        assertEquals(0, freeformCaptionOverlapPx(30, "ums512_1h10", 1f))
        assertEquals(0, freeformCaptionOverlapPx(29, "generic_x86_64", 1f))
        for (overlap in listOf(-1, 0, 47)) {
            assertEquals(left.copy(top = 48) to right.copy(top = 48), layout(0.5f, overlap))
        }
    }

    @Test
    fun accessibilityTranslationRequiresMatchingWindowBounds() {
        val rawLeft = FreeformWindowRect(-40, -34, 599, 622)
        val rawRight = FreeformWindowRect(601, -34, 1240, 622)
        val raw = FreeformWindowSnapshot(map, mapOf(music to rawLeft, map to rawRight))
        assertFalse(isVerifiedFreeformPair(raw, expected, expected.keys, false))
        val resolved = FreeformWindowSnapshot(map, mapOf(
            music to selectFreeformWindowBounds(rawLeft, left, left),
            map to selectFreeformWindowBounds(rawRight, right, right)
        ))
        assertTrue(isVerifiedFreeformPair(resolved, expected, expected.keys, false))
    }

    @Test
    fun systemSplitAndReusedFullscreenMusicAreNotTheFreeformPair() {
        val split = FreeformWindowSnapshot(map, mapOf(
            music to FreeformWindowRect(0, 0, 640, 662),
            map to FreeformWindowRect(650, 0, 1280, 662)
        ))
        val fullscreen = FreeformWindowRect(0, 0, 1280, 662)
        assertTrue(spansFreeformLayout(fullscreen, FreeformLayoutGeometry(left, right, 1280, 2)))
        val reused = FreeformWindowSnapshot(music, mapOf(music to fullscreen))
        val overlapping = FreeformWindowSnapshot(map, mapOf(music to fullscreen, map to right))
        val exposedCaptions = FreeformWindowSnapshot(map, mapOf(music to left.copy(top = 48), map to right.copy(top = 48)))
        for (snapshot in listOf(split, reused, overlapping, exposedCaptions)) {
            assertFalse(isVerifiedFreeformPair(snapshot, expected, expected.keys, true))
        }
    }
}
