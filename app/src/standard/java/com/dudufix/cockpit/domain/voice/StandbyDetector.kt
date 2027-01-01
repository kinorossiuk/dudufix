package com.dudufix.cockpit.domain.voice

import android.content.res.AssetManager
import java.io.Closeable

/** Stable edition. Only a standalone transcript of a short utterance can wake the app. */
internal class StandbyDetector(assets: AssetManager, @Suppress("UNUSED_PARAMETER") diagnostics: VoiceDiagnostics?) : Closeable {
    private val vad = createVoiceVad(assets, .45f, maxSpeech = 5f)
    private val history = VoiceAudioHistory(VOICE_SAMPLE_RATE * 8)

    fun directSamples(): FloatArray = error("Stable always verifies an utterance")

    fun reset() {
        vad.reset()
        history.reset()
    }

    fun accept(window: FloatArray): WakeDecision {
        history.append(window)
        vad.acceptWaveform(window)
        if (vad.empty()) return WakeDecision.Wait
        val segment = vad.front()
        val samples = history.readSpeech(segment.start, segment.samples.size)
        vad.pop()
        reset()
        return if (samples.size <= VOICE_SAMPLE_RATE * 5 / 2) WakeDecision.Verify(samples) else WakeDecision.Wait
    }

    override fun close() = vad.release()
}
