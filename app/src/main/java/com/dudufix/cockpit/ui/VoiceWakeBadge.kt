package com.dudufix.cockpit.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.service.VoiceWakeService
import com.dudufix.cockpit.service.VoiceWakeStatus
import com.dudufix.cockpit.service.WakePhase
import kotlin.math.roundToInt

/** Shared by the overlay and the settings header. Only the badge itself is a microphone button. */
internal class VoiceWakeBadge(context: Context, private val compact: Boolean) : LinearLayout(context) {
    constructor(context: Context) : this(context, compact = false)

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    private val shape = GradientDrawable().apply { cornerRadius = dp(20).toFloat() }
    private val symbol = VoiceSymbol(context)
    private val label = TextView(context).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
    }
    private var lastStatus: VoiceWakeStatus? = null
    private var lastNight = false

    init {
        gravity = Gravity.CENTER_VERTICAL
        isSoundEffectsEnabled = false
        setOnClickListener { if (lastStatus?.canTap == true) VoiceWakeService.requestManualWake() }
        background = shape
        setPadding(dp(12), 0, dp(14), 0)
        addView(symbol, LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(7) })
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        label.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    fun bind(status: VoiceWakeStatus, night: Boolean) {
        if (status == lastStatus && night == lastNight) return
        lastStatus = status
        lastNight = night
        val phase = status.phase
        val idle = phase == WakePhase.STANDBY || phase == WakePhase.OFF || phase == WakePhase.PAUSED
        visibility = if (phase == WakePhase.OFF && (!BuildConfig.VOICE_TRIAL || compact)) GONE else VISIBLE
        val fill = when (phase) {
            WakePhase.VERIFYING, WakePhase.DETECTED, WakePhase.ASKING_VOLUME, WakePhase.PROCESSING, WakePhase.STARTING -> 0xFF1957CC.toInt()
            WakePhase.LISTENING -> 0xFF007456.toInt()
            WakePhase.RESULT -> 0xFF006273.toInt()
            WakePhase.MISSED, WakePhase.ERROR, WakePhase.RETRYING, WakePhase.BLOCKED -> 0xFF984400.toInt()
            else -> if (night) 0xFF212F43.toInt() else 0xFFE1EAF6.toInt()
        }
        val ink = if (!idle) Color.WHITE else if (night) 0xFFD4E2F6.toInt() else 0xFF274366.toInt()
        shape.setColor(fill)
        minimumHeight = dp(if (compact) 36 else 44)
        label.textSize = if (compact || idle) 14f else 17f
        label.setTextColor(ink)
        label.text = if (compact && phase == WakePhase.LISTENING) status.message.substringBefore("  ·  ") else status.headline
        isClickable = status.canTap
        isFocusable = status.canTap
        contentDescription = if (status.canTap) "${status.message}. 눌러서 음성 명령 시작" else status.message
        symbol.bind(phase, ink)
    }

    fun showLevel(value: Int) = symbol.setLevel(value)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // The movable HUD shares its row with speed-independent telemetry and the trip control.
        if (compact && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.EXACTLY) {
            val limit = minOf(dp(240), resources.displayMetrics.widthPixels / 3)
            val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) limit
                else minOf(limit, MeasureSpec.getSize(widthMeasureSpec))
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), heightMeasureSpec)
        } else super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

private class VoiceSymbol(context: Context) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.2f
    }
    private var phase = WakePhase.OFF
    private var level = 0

    fun bind(next: WakePhase, ink: Int) {
        if (phase != next) level = 0
        phase = next
        pen.color = ink
        invalidate()
    }

    fun setLevel(value: Int) {
        if (phase == WakePhase.LISTENING && value != level) {
            level = value
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.scale(width / 24f, height / 24f)
        when (phase) {
            WakePhase.LISTENING -> {
                for (i in 0..4) {
                    val half = 1.5f + level * (0.085f - kotlin.math.abs(i - 2) * 0.029f)
                    val x = 3f + i * 4.5f
                    canvas.drawLine(x, 12f - half, x, 12f + half, pen)
                }
            }
            WakePhase.RESULT -> {
                canvas.drawLine(3f, 12f, 9f, 18f, pen)
                canvas.drawLine(9f, 18f, 21f, 5f, pen)
            }
            WakePhase.MISSED, WakePhase.BLOCKED, WakePhase.ERROR, WakePhase.RETRYING -> {
                canvas.drawCircle(12f, 12f, 9.5f, pen)
                canvas.drawLine(12f, 7f, 12f, 13f, pen)
                canvas.drawPoint(12f, 17f, pen)
            }
            else -> {
                canvas.drawRoundRect(9f, 2f, 15f, 14f, 3f, 3f, pen)
                canvas.drawArc(5f, 4f, 19f, 18f, 0f, 180f, false, pen)
                canvas.drawLine(12f, 18f, 12f, 22f, pen)
                if (phase == WakePhase.OFF || phase == WakePhase.PAUSED) {
                    canvas.drawLine(3f, 3f, 21f, 21f, pen)
                }
            }
        }
    }
}
