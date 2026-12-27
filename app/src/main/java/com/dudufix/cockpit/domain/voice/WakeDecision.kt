package com.dudufix.cockpit.domain.voice

internal sealed interface WakeDecision {
    data object Wait : WakeDecision
    data object Accept : WakeDecision
    class Verify(val samples: FloatArray) : WakeDecision
}

/** Optional diagnostics for the detector, which also runs in the offline JVM replay. */
internal interface WakeMonitor {
    fun candidate(first: Float, second: Float, threshold: Float, direct: Boolean)
    fun standby(windows: Int, noEnergy: Int, below: Int, single: Int, continuing: Int,
                cooldown: Int, best: Float, verifyThreshold: Float)
}
