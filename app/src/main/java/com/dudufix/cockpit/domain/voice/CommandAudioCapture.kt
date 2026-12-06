package com.dudufix.cockpit.domain.voice

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal const val VOICE_SAMPLE_RATE = 16000
internal const val VOICE_WINDOW_SAMPLES = 512
private const val MAX_RECORDING_SECONDS = 12

// Drain the microphone once the driver completes the utterance. An unfinished recording never reaches transcription.
internal suspend fun captureCommandAudio(
    isComplete: () -> Boolean,
    elapsedMillis: () -> Long,
    onStopRecording: () -> Unit = {},
    onInputDetected: suspend () -> Unit = {},
    readFrames: (ShortArray, Int, Int) -> Int
): FloatArray? {
    val deadline = elapsedMillis() + MAX_RECORDING_SECONDS * 1000L
    val frames = ShortArray(VOICE_SAMPLE_RATE * MAX_RECORDING_SECONDS + VOICE_SAMPLE_RATE / 2)
    var count = 0
    var drainUntil: Int? = null
    var inputDetected = false
    try {
        while (count < frames.size) {
            currentCoroutineContext().ensureActive()
            if (drainUntil == null && isComplete()) {
                // Drain queued frames while recording is active; some devices
                // no longer allow reads after AudioRecord.stop().
                drainUntil = minOf(frames.size, count + VOICE_SAMPLE_RATE / 5)
            }
            if (drainUntil == null && elapsedMillis() >= deadline) break
            val remaining = (drainUntil ?: frames.size) - count
            if (remaining <= 0) break
            val read = readFrames(frames, count, minOf(VOICE_WINDOW_SAMPLES, remaining))
            check(read >= 0) { "마이크 입력을 읽을 수 없습니다. ($read)" }
            if (!inputDetected && hasMicrophoneSignal(frames, count, read)) {
                inputDetected = true
                onInputDetected()
            }
            count += read
            if (read == 0) {
                if (drainUntil != null) break
                delay(15L)
            }
        }
        return if (drainUntil != null || isComplete()) FloatArray(count) { frames[it] / 32768f } else null
    } finally {
        onStopRecording()
    }
}

/** A steady DC offset and digital silence do not indicate an active input. */
internal fun hasMicrophoneSignal(frames: ShortArray, offset: Int, count: Int): Boolean {
    if (count < 2) return false
    var lowest = frames[offset].toInt()
    var highest = lowest
    for (index in offset + 1 until offset + count) {
        val sample = frames[index].toInt()
        lowest = minOf(lowest, sample)
        highest = maxOf(highest, sample)
        if (highest - lowest >= 16) return true
    }
    return false
}
