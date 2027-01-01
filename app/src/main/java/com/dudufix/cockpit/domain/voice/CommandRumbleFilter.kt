package com.dudufix.cockpit.domain.voice

/** Inspect the first 96 ms after the cue, keeping every sample. Enable a 150 Hz
 * two-pole high pass only for sustained low-frequency input. Each recording starts fresh. */
internal class CommandRumbleFilter(private val emit: (FloatArray) -> Unit) {
    private val probe = Array(3) { FloatArray(VOICE_WINDOW_SAMPLES) }
    private val filtered = Array(probe.size) { FloatArray(VOICE_WINDOW_SAMPLES) }
    private var count = 0
    private var active = false
    private var inputPower = 0.0
    private var outputPower = 0.0
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    fun reset() {
        count = 0
        active = false
        inputPower = 0.0
        outputPower = 0.0
        x1 = 0.0
        x2 = 0.0
        y1 = 0.0
        y2 = 0.0
    }

    fun append(frame: FloatArray) {
        if (count == probe.size) {
            if (active) filter(frame, filtered[0])
            emit(if (active) filtered[0] else frame)
            return
        }
        frame.copyInto(probe[count])
        filter(frame, filtered[count])
        for (i in frame.indices) {
            inputPower += frame[i] * frame[i]
            outputPower += filtered[count][i] * filtered[count][i]
        }
        count++
        if (count == probe.size) {
            active = inputPower > probe.size * VOICE_WINDOW_SAMPLES * 1e-6 && outputPower < inputPower * .8
            (if (active) filtered else probe).forEach(emit)
        }
    }

    // Butterworth high pass at 16 kHz. Preserve state across 32 ms block boundaries.
    private fun filter(frame: FloatArray, output: FloatArray) {
        for (i in frame.indices) {
            val x = frame[i].toDouble()
            val y = .95920315 * (x - 2 * x1 + x2) + 1.91674122 * y1 - .92007138 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            output[i] = y.toFloat()
        }
    }
}
