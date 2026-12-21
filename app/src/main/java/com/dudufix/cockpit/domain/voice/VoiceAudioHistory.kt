package com.dudufix.cockpit.domain.voice

internal class VoiceAudioHistory(capacity: Int) {
    private val frames = FloatArray(capacity)
    private var size = 0L

    fun reset() {
        size = 0L
    }

    fun append(window: FloatArray) {
        for (frame in window) {
            frames[(size % frames.size).toInt()] = frame
            size++
        }
    }

    // Preserve 550 ms before the VAD start and 100 ms after the end at 16 kHz.
    fun readSpeech(start: Long, size: Int): FloatArray = read(start - 8_800, start + size + 1_600)

    fun recent(): FloatArray = read(size - frames.size, size)

    fun read(from: Long, until: Long): FloatArray {
        val firstAvailable = (size - frames.size).coerceAtLeast(0L)
        val start = from.coerceIn(firstAvailable, size)
        val end = until.coerceIn(start, size)
        return FloatArray((end - start).toInt()) { index -> frames[((start + index) % frames.size).toInt()] }
    }
}
