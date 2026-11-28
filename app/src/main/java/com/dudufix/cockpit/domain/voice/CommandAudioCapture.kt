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
    readFrames: (ShortArray, Int, Int) -> Int
): FloatArray? {
    val deadline = elapsedMillis() + MAX_RECORDING_SECONDS * 1000L
    val frames = ShortArray(VOICE_SAMPLE_RATE * MAX_RECORDING_SECONDS)
    var count = 0
    var stopped = false
    while (count < frames.size && (stopped || elapsedMillis() < deadline || isComplete())) {
        currentCoroutineContext().ensureActive()
        if (!stopped && isComplete()) {
            stopped = true
            onStopRecording()
        }
        val read = readFrames(frames, count, minOf(VOICE_WINDOW_SAMPLES, frames.size - count))
        check(read >= 0) { "마이크 입력을 읽을 수 없습니다." }
        count += read
        if (read == 0) {
            if (stopped) return FloatArray(count) { frames[it] / 32768f }
            delay(15L)
        }
    }
    if (!stopped && isComplete()) {
        stopped = true
        onStopRecording()
    }
    return if (stopped) FloatArray(count) { frames[it] / 32768f } else null
}
