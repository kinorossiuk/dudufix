package com.dudufix.cockpit.service

import android.app.ActivityOptions
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.WindowManager
import kotlin.math.roundToInt

private const val WINDOWING_MODE_FREEFORM = 5

private val setLaunchWindowingModeMethod by lazy {
    runCatching {
        ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
    }.getOrNull()
}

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
    leftWeight: Float,
    canMaskCaption: Boolean
): FreeformLayoutGeometry {
    val dm = context.resources.displayMetrics
    fun dpPx(dp: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), dm).roundToInt()

    val (screenW, screenH) = measureFreeformScreenSize(context)
    val statusBarH = readSystemBarDimensionPx(context, "status_bar_height")
    val navBarH = readSystemBarDimensionPx(context, "navigation_bar_height")
    val (leftBounds, rightBounds) = computeFreeformPipBounds(
        screenWidthPx = screenW,
        screenHeightPx = screenH,
        statusBarHeightPx = statusBarH,
        navBarHeightPx = navBarH,
        topBarHeightPx = if (canMaskCaption) 0 else dpPx(44),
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

internal fun ensureFreeformEnabledIfPermitted(context: Context): Boolean {
    val cr = context.contentResolver
    val alreadyEnabled = runCatching {
        Settings.Global.getInt(cr, "enable_freeform_support", 0) == 1
    }.getOrDefault(false)
    if (alreadyEnabled) return true

    if (AccessibilitySelfHealer.hasWriteSecureSettings(context)) {
        runCatching {
            Settings.Global.putInt(cr, "enable_freeform_support", 1)
            Settings.Global.putInt(cr, "force_resizable_activities", 1)
        }
    }
    return runCatching {
        Settings.Global.getInt(cr, "enable_freeform_support", 0) == 1
    }.getOrDefault(false)
}

internal fun buildFreeformActivityOptionsBundle(bounds: Rect): Bundle {
    val options = ActivityOptions.makeBasic().setLaunchBounds(bounds)
    runCatching {
        setLaunchWindowingModeMethod?.invoke(options, WINDOWING_MODE_FREEFORM)
    }
    val bundle = options.toBundle()
    bundle.putInt("android.activity.windowingMode", WINDOWING_MODE_FREEFORM)
    return bundle
}

internal fun boundsRoughlyMatch(
    actualLeft: Int,
    actualTop: Int,
    actualRight: Int,
    actualBottom: Int,
    expected: FreeformWindowRect,
    tolerancePx: Int = 24
): Boolean {
    return kotlin.math.abs(actualLeft - expected.left) <= tolerancePx &&
        kotlin.math.abs(actualTop - expected.top) <= tolerancePx &&
        kotlin.math.abs(actualRight - expected.right) <= tolerancePx &&
        kotlin.math.abs(actualBottom - expected.bottom) <= tolerancePx
}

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
