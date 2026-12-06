package com.dudufix.cockpit.service

import android.app.ActivityOptions
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.WindowInsets
import android.view.WindowManager
import com.dudufix.cockpit.data.CockpitPreferences
import kotlin.math.roundToInt

private const val WINDOWING_MODE_FREEFORM = 5
internal const val FREEFORM_TOP_BAR_HEIGHT_DP = 46

internal data class FreeformWindowRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    fun toAndroidRect(): Rect = Rect(left, top, right, bottom)
}

internal data class FreeformLayoutGeometry(
    val leftBounds: FreeformWindowRect,
    val rightBounds: FreeformWindowRect,
    val screenWidthPx: Int,
    val statusBarHeightPx: Int
)

internal fun computeActiveFreeformPipLayout(
    context: Context,
    leftWeight: Float
): FreeformLayoutGeometry {
    val dm = context.resources.displayMetrics
    fun dpPx(dp: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), dm).roundToInt()

    val (screenW, screenH) = measureFreeformScreenSize(context)
    val (statusBarH, navBarH) = measureSystemBarHeightsPx(context, screenH)
    val (leftBounds, rightBounds) = computeFreeformPipBounds(
        screenWidthPx = screenW,
        screenHeightPx = screenH,
        statusBarHeightPx = statusBarH,
        navBarHeightPx = navBarH,
        topBarHeightPx = dpPx(FREEFORM_TOP_BAR_HEIGHT_DP),
        edgePaddingPx = 0,
        centerGapPx = dpPx(2),
        leftWeight = leftWeight
    )
    return FreeformLayoutGeometry(
        leftBounds = leftBounds,
        rightBounds = rightBounds,
        screenWidthPx = screenW,
        statusBarHeightPx = statusBarH
    )
}

internal data class SeamGuardRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int
)

internal fun computeSeamGuardRect(
    leftBounds: FreeformWindowRect,
    rightBounds: FreeformWindowRect,
    topBarHeightPx: Int,
    statusBarHeightPx: Int,
    focusedIsRight: Boolean,
    guardWidthPx: Int,
    overlapPx: Int,
    screenWidthPx: Int
): SeamGuardRect {
    val clampedWidth = guardWidthPx.coerceIn(1, screenWidthPx.coerceAtLeast(1))
    val maxX = (screenWidthPx - clampedWidth).coerceAtLeast(0)
    val x = if (focusedIsRight) {
        (rightBounds.left + overlapPx - clampedWidth).coerceIn(0, maxX)
    } else {
        (leftBounds.right - overlapPx).coerceIn(0, maxX)
    }
    val height = (leftBounds.bottom - statusBarHeightPx - topBarHeightPx).coerceAtLeast(100)
    return SeamGuardRect(x = x, y = topBarHeightPx, width = clampedWidth, height = height)
}

internal fun computeFreeformPipBounds(
    screenWidthPx: Int,
    screenHeightPx: Int,
    statusBarHeightPx: Int,
    navBarHeightPx: Int,
    topBarHeightPx: Int,
    edgePaddingPx: Int,
    centerGapPx: Int,
    leftWeight: Float
): Pair<FreeformWindowRect, FreeformWindowRect> {
    val areaLeft = edgePaddingPx
    val areaTop = statusBarHeightPx + topBarHeightPx + edgePaddingPx
    val areaRight = (screenWidthPx - edgePaddingPx).coerceAtLeast(areaLeft + 200)
    val areaBottom = (screenHeightPx - navBarHeightPx - edgePaddingPx).coerceAtLeast(areaTop + 200)
    val usableWidth = (areaRight - areaLeft - centerGapPx).coerceAtLeast(100)
    val weight = leftWeight.coerceIn(0.25f, 0.75f)
    val leftWidth = (usableWidth * weight).roundToInt()

    val leftRect = FreeformWindowRect(
        left = areaLeft,
        top = areaTop,
        right = areaLeft + leftWidth,
        bottom = areaBottom
    )
    val rightRect = FreeformWindowRect(
        left = areaLeft + leftWidth + centerGapPx,
        top = areaTop,
        right = areaRight,
        bottom = areaBottom
    )
    return leftRect to rightRect
}

internal enum class FreeformSupport {
    READY,
    RESTART_REQUIRED,
    DISABLED
}

internal data class FreeformDeviceSettings(
    val advertised: Boolean,
    val enabled: Boolean,
    val forceResizable: Boolean
) {
    fun changesNeeded(): List<String> = listOfNotNull(
        "enable_freeform_support".takeUnless { advertised || enabled },
        "force_resizable_activities".takeUnless { forceResizable }
    )

    fun support(restartPending: Boolean): FreeformSupport = when {
        restartPending -> FreeformSupport.RESTART_REQUIRED
        advertised || enabled -> FreeformSupport.READY
        else -> FreeformSupport.DISABLED
    }
}

internal data class FreeformPreparation(val support: FreeformSupport, val settings: FreeformDeviceSettings)

internal fun prepareFreeformSupport(context: Context): FreeformPreparation {
    val cr = context.contentResolver
    val prefs = CockpitPreferences(context)
    val bootCount = Settings.Global.getInt(cr, Settings.Global.BOOT_COUNT, -1)
    val settings = FreeformDeviceSettings(
        advertised = context.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT),
        enabled = Settings.Global.getInt(cr, "enable_freeform_support", 0) != 0,
        forceResizable = Settings.Global.getInt(cr, "force_resizable_activities", 0) != 0
    )
    val restartPending = bootCount >= 0 && prefs.freeformSettingsChangedOnBoot(bootCount)
    if (!restartPending && AccessibilitySelfHealer.hasWriteSecureSettings(context)) {
        val changed = settings.changesNeeded().map { key ->
            runCatching { Settings.Global.putInt(cr, key, 1) }.getOrDefault(false)
        }.any { it }
        if (changed) {
            if (bootCount >= 0) prefs.markFreeformSettingsChanged(bootCount)
            return FreeformPreparation(FreeformSupport.RESTART_REQUIRED, settings)
        }
    }
    return FreeformPreparation(settings.support(restartPending), settings)
}

internal fun spansFreeformLayout(window: FreeformWindowRect, layout: FreeformLayoutGeometry): Boolean =
    intrudesTopBar(window, minOf(layout.leftBounds.top, layout.rightBounds.top)) &&
        window.left <= layout.leftBounds.left + FREEFORM_LAYOUT_TOLERANCE_PX &&
        window.right >= layout.rightBounds.right - FREEFORM_LAYOUT_TOLERANCE_PX &&
        window.bottom >= minOf(layout.leftBounds.bottom, layout.rightBounds.bottom) - FREEFORM_LAYOUT_TOLERANCE_PX

internal fun buildFreeformActivityOptionsBundle(bounds: Rect): Bundle {
    return ActivityOptions.makeBasic().setLaunchBounds(bounds).toBundle().apply {
        // ActivityOptions reads this key on Android 10, including releases that block its hidden setter.
        putInt("android.activity.windowingMode", WINDOWING_MODE_FREEFORM)
    }
}

internal fun boundsRoughlyMatch(
    actualLeft: Int,
    actualTop: Int,
    actualRight: Int,
    actualBottom: Int,
    expected: FreeformWindowRect,
    tolerancePx: Int = 24,
    inwardTolerancePx: Int = tolerancePx
): Boolean {
    val allowedOffsets = -tolerancePx..inwardTolerancePx
    return actualLeft - expected.left in allowedOffsets &&
        actualTop - expected.top in allowedOffsets &&
        expected.right - actualRight in allowedOffsets &&
        expected.bottom - actualBottom in allowedOffsets
}

/**
 * Slack allowed for the status-bar/top-bar rounding difference between the
 * measured layout and the real overlay window.
 */
internal const val TOP_BAR_INTRUSION_TOLERANCE_PX = 2

/**
 * The bottom edge of the overlay menu is the top edge of the app panes.
 * Position tolerance may let a pane drift sideways or down, but a pane that
 * starts above that line covers the Settings / PIP relayout buttons and must
 * never be accepted as a valid layout.
 */
internal fun intrudesTopBar(
    window: FreeformWindowRect,
    menuBottomPx: Int,
    tolerancePx: Int = TOP_BAR_INTRUSION_TOLERANCE_PX
): Boolean = window.top < menuBottomPx - tolerancePx

/**
 * Single position tolerance shared by the launch, "PIP relayout" and automatic
 * drift recovery paths. If these disagree, recovery can request a relayout
 * that the launch path then skips as "already matching".
 */
internal const val FREEFORM_LAYOUT_TOLERANCE_PX = 8

// Accessibility can report the touchable frame inside the requested bounds.
// An inset leaves more space for the menu and does not cover the neighboring pane.
internal const val FREEFORM_TOUCHABLE_INSET_TOLERANCE_PX = 24

/**
 * Panes may meet at the seam, but a real overlap would cover part of an app.
 * The seam guard matters because two panes can each stay within the position
 * tolerance while overlapping by more than 20 px in the middle.
 */
internal const val FREEFORM_SEAM_OVERLAP_TOLERANCE_PX = 2

internal fun measureFreeformScreenSize(context: Context): Pair<Int, Int> {
    val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    if (wm != null) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay?.getRealMetrics(dm)
        if (dm.widthPixels > 0 && dm.heightPixels > 0) {
            return dm.widthPixels to dm.heightPixels
        }
    }
    val dm = context.resources.displayMetrics
    return dm.widthPixels to dm.heightPixels
}

internal fun readSystemBarDimensionPx(context: Context, name: String): Int {
    val res = context.resources
    val id = res.getIdentifier(name, "dimen", "android")
    return if (id > 0) res.getDimensionPixelSize(id) else 0
}

private fun readSystemBoolResource(context: Context, name: String): Boolean {
    val id = context.resources.getIdentifier(name, "bool", "android")
    if (id <= 0) return false
    return runCatching { context.resources.getBoolean(id) }.getOrDefault(false)
}

/**
 * Picks the bottom system bar height from the real screen height and the app
 * area. A head unit without a navigation bar reports appHeight == screenHeight,
 * so the framework's 48 dp navigation_bar_height resource must not be
 * subtracted there. Kept free of Android APIs so it can be unit tested.
 */
internal fun computeNavigationBarHeightPx(
    realScreenHeightPx: Int,
    appHeightPx: Int,
    hasHardwareNavBar: Boolean,
    navigationBarResourcePx: Int
): Int {
    if (realScreenHeightPx > 0 && appHeightPx in 1..realScreenHeightPx) {
        return (realScreenHeightPx - appHeightPx).coerceAtLeast(0)
    }
    return if (hasHardwareNavBar) navigationBarResourcePx.coerceAtLeast(0) else 0
}

/**
 * Real system bar heights for the freeform bounds. On API 30+ the window
 * insets are authoritative; on Android 10 the app display metrics are compared
 * with the real display size because getMetrics() excludes only the bottom
 * navigation bar.
 */
private fun measureSystemBarHeightsPx(context: Context, realScreenHeightPx: Int): Pair<Int, Int> {
    val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val insets = wm.currentWindowMetrics.windowInsets
        // getInsetsIgnoringVisibility also reports an absent bar as 0, so a 0
        // here means "no status bar on this device", not "unknown". Falling
        // back to the 24 dp framework resource would push the panes down on
        // head units that have no status bar at all.
        val statusTop = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val navBottom = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        return statusTop.coerceAtLeast(0) to navBottom.coerceAtLeast(0)
    }

    val statusBarH = readSystemBarDimensionPx(context, "status_bar_height")
    val appDm = DisplayMetrics()
    @Suppress("DEPRECATION")
    wm?.defaultDisplay?.getMetrics(appDm)
    val navBarH = computeNavigationBarHeightPx(
        realScreenHeightPx = realScreenHeightPx,
        appHeightPx = appDm.heightPixels,
        hasHardwareNavBar = readSystemBoolResource(context, "config_showNavigationBar"),
        navigationBarResourcePx = readSystemBarDimensionPx(context, "navigation_bar_height")
    )
    return statusBarH to navBarH
}
