package com.dudufix.cockpit.domain.obd

import com.dudufix.cockpit.domain.obd.TripReading.Running
import java.util.ArrayDeque

/** A local recent-efficiency indicator, independent of the trip average and any ECU drive mode. */
internal data class EcoDrive(
    val phase: Phase = Phase.WAITING,
    val kmPerLiter: Double? = null
) {
    enum class Phase { WAITING, STOPPED, SLOW, SAMPLING, NO_FLOW, NORMAL, ECO }

    companion object {
        const val DEFAULT_TARGET = 12
        val TARGET_RANGE = 5..40
        const val MIN_SPEED_KPH = 10
        const val WINDOW_SECONDS = 12
        const val WARMUP_SECONDS = 6
    }
}

/** Only continuous moving intervals enter this window. A pause immediately clears the badge. */
internal class EcoWindow {
    private data class Section(val start: Long, val end: Long, val from: Running, val to: Running)
    private val sections = ArrayDeque<Section>()
    private var lit = false
    private var accelerationUntil = 0L

    fun clear() {
        sections.clear()
        lit = false
        accelerationUntil = 0L
    }

    fun start(reading: Running): EcoDrive {
        clear()
        return EcoDrive(when {
            reading.speedKph == 0 -> EcoDrive.Phase.STOPPED
            reading.speedKph < EcoDrive.MIN_SPEED_KPH -> EcoDrive.Phase.SLOW
            else -> EcoDrive.Phase.SAMPLING
        })
    }

    fun add(
        start: Long,
        end: Long,
        from: Running,
        to: Running,
        target: Int,
        distanceFactor: Double,
        fuelFactor: Double
    ): EcoDrive {
        if (from.speedKph < EcoDrive.MIN_SPEED_KPH || to.speedKph < EcoDrive.MIN_SPEED_KPH) return start(to)
        val cutoff = end - 1000L * EcoDrive.WINDOW_SECONDS
        sections.addLast(Section(start, end, from, to))
        while (sections.first.end <= cutoff || sections.size > 64) sections.removeFirst()
        // Keep an earlier efficient stretch from showing a green badge during a burst of acceleration.
        val acceleration = (to.speedKph - from.speedKph) / 3.6 * 1000 / (end - start)
        if (acceleration > 1.5) accelerationUntil = end + 3000L
        if (sections.size < 2 || end - sections.first.start < 1000L * EcoDrive.WARMUP_SECONDS) {
            return EcoDrive(EcoDrive.Phase.SAMPLING)
        }
        var distance = 0.0
        var fuel = 0.0
        for (s in sections) {
            // Clip the oldest trapezoid at the exact time boundary, even with uneven Bluetooth latency.
            val dt = s.end - maxOf(cutoff, s.start)
            val fraction = dt.toDouble() / (s.end - s.start)
            distance += dt * (s.to.speedKph + (s.from.speedKph - s.to.speedKph) * fraction / 2)
            fuel += dt * (s.to.litersPerHour + (s.from.litersPerHour - s.to.litersPerHour) * fraction / 2)
        }
        if (fuel <= 0.0) {
            lit = false
            return EcoDrive(EcoDrive.Phase.NO_FLOW)
        }
        val recent = distance / fuel * distanceFactor / fuelFactor
        val threshold = if (lit) target * 0.95 else target.toDouble()
        lit = end >= accelerationUntil && recent >= threshold
        return EcoDrive(if (lit) EcoDrive.Phase.ECO else EcoDrive.Phase.NORMAL, recent)
    }
}
