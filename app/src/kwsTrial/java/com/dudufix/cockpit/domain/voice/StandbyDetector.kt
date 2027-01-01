package com.dudufix.cockpit.domain.voice

import android.content.res.AssetManager
import java.io.Closeable

internal class StandbyDetector(assets: AssetManager, diagnostics: VoiceDiagnostics?) : Closeable {
    private val detector = WakeWordDetector(assets.open("voice/fixya.kws").use { it.readBytes() }, diagnostics)

    fun directSamples(): FloatArray = detector.directSamples()
    fun reset() = detector.reset()
    fun accept(window: FloatArray): WakeDecision = detector.accept(window)
    override fun close() = reset()
}
