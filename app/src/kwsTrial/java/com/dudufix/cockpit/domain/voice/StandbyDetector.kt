package com.dudufix.cockpit.domain.voice

import android.content.res.AssetManager
import java.io.Closeable

internal class StandbyDetector(assets: AssetManager) : Closeable {
    private val detector = JaemiKws(assets.open("voice/jaemi.kws").use { it.readBytes() })

    fun reset() = detector.reset()
    fun accept(window: FloatArray): WakeDecision = detector.accept(window)
    override fun close() = reset()
}
