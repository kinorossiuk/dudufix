package com.dudufix.cockpit

import com.dudufix.cockpit.domain.voice.JaemiKws
import com.dudufix.cockpit.domain.voice.WakeDecision
import com.dudufix.cockpit.domain.voice.VOICE_SAMPLE_RATE
import com.dudufix.cockpit.domain.voice.VOICE_WINDOW_SAMPLES
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JaemiKwsTest {
    private val model = File("src/kwsTrial/assets/voice/jaemi.kws").readBytes()

    // Synthetic Korean speaker 4, held out from training. No real microphone recordings.
    private fun blocks(name: String): List<FloatArray> {
        val raw = checkNotNull(javaClass.getResourceAsStream("/kws/$name.pcm")).use { it.readBytes() }
        val pcm = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return List((pcm.limit() + 2 * VOICE_SAMPLE_RATE) / VOICE_WINDOW_SAMPLES) { block ->
            FloatArray(VOICE_WINDOW_SAMPLES) { sample ->
                val i = block * VOICE_WINDOW_SAMPLES + sample - VOICE_SAMPLE_RATE
                if (i in 0 until pcm.limit()) pcm[i] / 32768f else 0f
            }
        }
    }

    @Test
    fun wakesOnStandalonePhraseAndRejectsLookalikeAndContinuousCommand() {
        val detector = JaemiKws(model)
        for (name in listOf("similar", "joined", "wake")) {
            detector.reset()
            assertEquals(name, name == "wake", blocks(name).any { detector.accept(it) == WakeDecision.Accept })
        }
    }

    @Test
    fun resettingAfterAMatchClearsPendingWindowsAndOverlaps() {
        val detector = JaemiKws(model)
        val samples = blocks("wake")
        val detected = samples.indexOfFirst { detector.accept(it) == WakeDecision.Accept }
        assertTrue(detected > 0)
        detector.reset()
        assertFalse(samples.drop(detected + 1).any { detector.accept(it) == WakeDecision.Accept })
        repeat(64) { assertEquals(WakeDecision.Wait, detector.accept(FloatArray(VOICE_WINDOW_SAMPLES))) }
        assertTrue(samples.any { detector.accept(it) == WakeDecision.Accept })
    }

    @Test
    fun weakExampleRequiresConfirmationAndPreservesTheOriginalPcm() {
        val detector = JaemiKws(model)
        val audio = blocks("weak")
        val decisions = audio.map(detector::accept)
        assertFalse(decisions.contains(WakeDecision.Accept))
        val check = decisions.filterIsInstance<WakeDecision.Verify>().single()
        val end = decisions.indexOf(check) + 1
        assertEquals(60 * VOICE_WINDOW_SAMPLES, check.samples.size)
        for (i in check.samples.indices) {
            val block = end - 60 + i / VOICE_WINDOW_SAMPLES
            assertEquals(audio[block][i % VOICE_WINDOW_SAMPLES], check.samples[i], 0f)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesUnexpectedModelFormat() {
        JaemiKws(model.also { it[0] = 0 })
    }
}
