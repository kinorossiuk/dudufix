package com.dudufix.cockpit.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import com.dudufix.cockpit.domain.obd.EcoDrive
import kotlin.math.roundToInt

internal val EcoDrive.badge: String?
    get() = when (phase) {
        EcoDrive.Phase.ECO -> "ECO"
        EcoDrive.Phase.NORMAL -> "일반"
        else -> null
    }

/** Identical footprint and contrast in the Compose header and both overlay layouts. */
internal class EcoBadge(context: Context) : FrameLayout(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private val pill = GradientDrawable().apply { cornerRadius = dp(14).toFloat() }
    private val label = TextView(context).apply {
        minWidth = dp(44)
        minHeight = dp(25)
        setPadding(dp(7), 0, dp(7), 0)
        maxLines = 1
        textSize = 13f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        gravity = Gravity.CENTER
        background = pill
    }
    private var lastPhase: EcoDrive.Phase? = null
    private var lastNight = false

    init {
        visibility = GONE
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(eco: EcoDrive, night: Boolean) {
        if (lastPhase == eco.phase && lastNight == night) return
        lastPhase = eco.phase
        lastNight = night
        val text = eco.badge
        visibility = if (text == null) GONE else VISIBLE
        if (text == null) return
        val efficient = eco.phase == EcoDrive.Phase.ECO
        label.text = text
        label.contentDescription = "최근 주행 $text"
        pill.setColor(when {
            efficient && night -> 0xFF103D30.toInt()
            efficient -> 0xFFD6F7E3.toInt()
            night -> 0xFF253244.toInt()
            else -> 0xFFE6EBF1.toInt()
        })
        label.setTextColor(when {
            efficient && night -> 0xFF86EFAC.toInt()
            efficient -> 0xFF11613B.toInt()
            night -> 0xFFD5E0ED.toInt()
            else -> 0xFF415368.toInt()
        })
    }
}
