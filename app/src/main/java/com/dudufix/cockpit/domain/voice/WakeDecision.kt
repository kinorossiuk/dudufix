package com.dudufix.cockpit.domain.voice

internal sealed interface WakeDecision {
    data object Wait : WakeDecision
    data object Accept : WakeDecision
    class Verify(val samples: FloatArray) : WakeDecision
}
