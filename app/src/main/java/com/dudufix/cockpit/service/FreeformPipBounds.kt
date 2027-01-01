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
import android.view.Surface
import android.view.WindowInsets
import android.view.WindowManager
import com.dudufix.cockpit.data.CockpitPreferences
import kotlin.math.roundToInt

private const val WINDOWING_MODE_FREEFORM = 5
private const val WINDOWING_MODE_SPLIT_SCREEN_SECONDARY = 4
internal const val FREEFORM_TOP_BAR_HEIGHT_DP = 46

internal fun isFyt7862sAndroid10(sdk: Int, device: String): Boolean =
    sdk == 29 && device == "ums512_1h10"

// On the Android 10 FYT 7862S the framework's decor_caption row uses 32dp
// buttons with 5dp margins. The opaque Dudufix bar can cover that row while
// leaving the first pixel of app content below it. Other window managers
// can omit the caption or draw it over the content, so keep their full inset.
internal fun freeformCaptionOverlapPx(sdk: Int, device: String, density: Float): Int {
    if (!isFyt7862sAndroid10(sdk, device)) return 0
    return (32 * density).roundToInt() + 2 * (5 * density).roundToInt()
}

// DUDU leaves a transparent two-pixel system strip above application
// overlays. Paint only this sliver behind the status bar. The menu and app
// content keep their existing coordinates, including on ROMs with a full bar.
internal fun freeformHudTopExtensionPx(sdk: Int, device: String, statusBarHeightPx: Int): Int =
    if (isFyt7862sAndroid10(sdk, device) && statusBarHeightPx in 1..2) statusBarHeightPx else 0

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
    val statusBarHeightPx: Int,
    val leftInsetPx: Int = 0,
    val rightInsetPx: Int = 0
)

internal fun computeActiveFreeformPipLayout(
    context: Context,
    leftWeight: Float
): FreeformLayoutGeometry {
    val dm = context.resources.displayMetrics
    fun dpPx(dp: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), dm).roundToInt()

    val (screenW, screenH) = measureFreeformScreenSize(context)
    val insets = measureSystemBarInsetsPx(context, screenW, screenH)
    val (leftBounds, rightBounds) = computeFreeformPipBounds(
        screenWidthPx = screenW,
        screenHeightPx = screenH,
        statusBarHeightPx = insets.statusTop,
        navBarHeightPx = insets.navBottom,
        topBarHeightPx = dpPx(FREEFORM_TOP_BAR_HEIGHT_DP),
        edgePaddingPx = 0,
        centerGapPx = dpPx(2),
        leftWeight = leftWeight,
        leftInsetPx = insets.navLeft,
        rightInsetPx = insets.navRight,
        captionOverlapPx = freeformCaptionOverlapPx(Build.VERSION.SDK_INT, Build.DEVICE, dm.density)
    )
    return FreeformLayoutGeometry(
        leftBounds = leftBounds,
        rightBounds = rightBounds,
        screenWidthPx = screenW,
        statusBarHeightPx = insets.statusTop,
        leftInsetPx = insets.navLeft,
        rightInsetPx = insets.navRight
    )
}

internal data class VoiceSlotInsets(val left: Int = 0, val top: Int = 0, val right: Int = 0)

// A tap on an overlay can also start a freeform resize on Android 10. When
// captions sit under the bar, keep the entire badge inside one caption and
// away from both sides of the divider, regardless of which app has focus.
internal fun computeVoiceSlotInsets(
    layout: FreeformLayoutGeometry,
    slotLeftPx: Int,
    slotWidthPx: Int,
    barHeightPx: Int,
    guardPx: Int
): VoiceSlotInsets {
    val top = maxOf(layout.leftBounds.top, layout.rightBounds.top) - layout.statusBarHeightPx
    if (slotWidthPx <= 0 || top !in 0 until barHeightPx) return VoiceSlotInsets()
    val start = layout.leftInsetPx + slotLeftPx
    val leftRoom = (layout.leftBounds.right - guardPx - start).coerceIn(0, slotWidthPx)
    val rightStart = (layout.rightBounds.left + guardPx - start).coerceIn(0, slotWidthPx)
    // Use the wider interval so a change in the message never switches sides.
    return if (leftRoom >= slotWidthPx - rightStart) {
        VoiceSlotInsets(top = top, right = slotWidthPx - leftRoom)
    } else {
        VoiceSlotInsets(left = rightStart, top = top)
    }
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
    screenWidthPx: Int,
    leftInsetPx: Int = 0,
    rightInsetPx: Int = 0
): SeamGuardRect {
    val usableScreenWidth = (screenWidthPx - leftInsetPx - rightInsetPx).coerceAtLeast(1)
    val clampedWidth = guardWidthPx.coerceIn(1, usableScreenWidth)
    val maxX = (usableScreenWidth - clampedWidth).coerceAtLeast(0)
    val x = if (focusedIsRight) {
        (rightBounds.left - leftInsetPx + overlapPx - clampedWidth).coerceIn(0, maxX)
    } else {
        (leftBounds.right - leftInsetPx - overlapPx).coerceIn(0, maxX)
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
    leftWeight: Float,
    leftInsetPx: Int = 0,
    rightInsetPx: Int = 0,
    captionOverlapPx: Int = 0
): Pair<FreeformWindowRect, FreeformWindowRect> {
    val areaLeft = leftInsetPx + edgePaddingPx
    val caption = captionOverlapPx.takeIf { it in 1..topBarHeightPx } ?: 0
    val areaTop = statusBarHeightPx + topBarHeightPx - caption + edgePaddingPx
    val areaRight = (screenWidthPx - rightInsetPx - edgePaddingPx).coerceAtLeast(areaLeft + 200)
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

internal fun readFreeformDeviceSettings(context: Context): FreeformDeviceSettings {
    val cr = context.contentResolver
    return FreeformDeviceSettings(
        advertised = context.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT),
        enabled = Settings.Global.getInt(cr, "enable_freeform_support", 0) != 0,
        forceResizable = Settings.Global.getInt(cr, "force_resizable_activities", 0) != 0
    )
}

internal fun prepareFreeformSupport(context: Context): FreeformPreparation {
    val cr = context.contentResolver
    val prefs = CockpitPreferences(context)
    val bootCount = Settings.Global.getInt(cr, Settings.Global.BOOT_COUNT, -1)
    val settings = readFreeformDeviceSettings(context)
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

internal fun buildSplitSecondaryActivityOptionsBundle(): Bundle {
    return ActivityOptions.makeBasic().toBundle().apply {
        putInt("android.activity.windowingMode", WINDOWING_MODE_SPLIT_SCREEN_SECONDARY)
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
 * The expected task top already accounts for any system caption behind the HUD.
 * Keep the stricter vertical tolerance so app content cannot slide under it.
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

internal fun computeHorizontalNavigationInsetsPx(
    realScreenWidthPx: Int,
    appWidthPx: Int,
    rotation: Int
): Pair<Int, Int> {
    if (realScreenWidthPx <= 0 || appWidthPx !in 1..realScreenWidthPx) return 0 to 0
    val barWidth = (realScreenWidthPx - appWidthPx).coerceAtLeast(0)
    if (barWidth == 0) return 0 to 0
    return if (rotation == Surface.ROTATION_270) barWidth to 0 else 0 to barWidth
}

private data class SystemBarInsetsPx(
    val statusTop: Int,
    val navBottom: Int,
    val navLeft: Int,
    val navRight: Int
)

/**
 * Real system bar insets for the freeform bounds. On API 30+ the window
 * insets are authoritative; on Android 10 the app display metrics are compared
 * with the real display size because getMetrics() excludes the navigation bar
 * whether it sits at the bottom or along a landscape edge.
 */
private fun measureSystemBarInsetsPx(
    context: Context,
    realScreenWidthPx: Int,
    realScreenHeightPx: Int
): SystemBarInsetsPx {
    val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val insets = wm.currentWindowMetrics.windowInsets
        // getInsetsIgnoringVisibility also reports an absent bar as 0, so a 0
        // here means "no status bar on this device", not "unknown". Falling
        // back to the 24 dp framework resource would push the panes down on
        // head units that have no status bar at all.
        val statusTop = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        val navInsets = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
        return SystemBarInsetsPx(
            statusTop = statusTop.coerceAtLeast(0),
            navBottom = navInsets.bottom.coerceAtLeast(0),
            navLeft = navInsets.left.coerceAtLeast(0),
            navRight = navInsets.right.coerceAtLeast(0)
        )
    }

    val statusBarH = readSystemBarDimensionPx(context, "status_bar_height")
    val appDm = DisplayMetrics()
    @Suppress("DEPRECATION")
    val defaultDisplay = wm?.defaultDisplay
    @Suppress("DEPRECATION")
    defaultDisplay?.getMetrics(appDm)
    val navBarH = computeNavigationBarHeightPx(
        realScreenHeightPx = realScreenHeightPx,
        appHeightPx = appDm.heightPixels,
        hasHardwareNavBar = readSystemBoolResource(context, "config_showNavigationBar"),
        navigationBarResourcePx = readSystemBarDimensionPx(context, "navigation_bar_height")
    )
    @Suppress("DEPRECATION")
    val rotation = defaultDisplay?.rotation ?: Surface.ROTATION_0
    val (navLeft, navRight) = computeHorizontalNavigationInsetsPx(
        realScreenWidthPx = realScreenWidthPx,
        appWidthPx = appDm.widthPixels,
        rotation = rotation
    )
    return SystemBarInsetsPx(
        statusTop = statusBarH,
        navBottom = navBarH,
        navLeft = navLeft,
        navRight = navRight
    )
}
