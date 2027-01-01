package com.dudufix.cockpit

import com.dudufix.cockpit.domain.voice.WakeWordDetector
import com.dudufix.cockpit.domain.voice.WakeEndpoint
import com.dudufix.cockpit.domain.voice.wakeTailQuiet
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics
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

class WakeWordDetectorTest {
    private val model = File("src/kwsTrial/assets/voice/fixya.kws").readBytes()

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
    fun wakesOnBothLengthsAndSimilarPronunciationButRejectsAJoinedCommand() {
        val detector = WakeWordDetector(model)
        // "similar" is 피스야. "weak" was a missed slow 픽스야 in the previous model.
        for (name in listOf("similar", "joined", "wake", "short", "weak")) {
            detector.reset()
            assertEquals(name, name != "joined", blocks(name).any { detector.accept(it) == WakeDecision.Accept })
        }
    }

    @Test
    fun neitherTheAppNameNorTheOldWordEvenRequestsVerification() {
        val detector = WakeWordDetector(model)
        for (name in listOf("old", "app")) {
            detector.reset()
            assertTrue(name, blocks(name).all { detector.accept(it) == WakeDecision.Wait })
        }
    }

    @Test
    fun resettingAfterAMatchClearsPendingWindowsAndOverlaps() {
        val detector = WakeWordDetector(model)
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
        val detector = WakeWordDetector(model)
        val audio = blocks("candidate") // 믹스야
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

    @Test fun steadyNoiseOnlyRelaxesTheEndpointForStrongPairs() {
        assertFalse(wakeTailQuiet(0f, 0f, 0f, true))
        assertTrue(wakeTailQuiet(1f, .11f, 0f, false))
        assertTrue(wakeTailQuiet(1f, .16f, .08f, true))
        assertFalse(wakeTailQuiet(1f, .16f, .08f, false))
        assertFalse(wakeTailQuiet(1f, .16f, .01f, true))
        assertFalse(wakeTailQuiet(1f, .19f, .15f, true))
    }

    @Test fun noisyEndRequiresAPriorBackgroundAndStrongMatch() {
        val endpoint = WakeEndpoint()
        fun check(prior: Float, strong: Boolean): Boolean {
            endpoint.reset()
            endpoint.observe(1f, prior, 0f, false)
            repeat(13) { endpoint.observe(1f, .24f, 0f, false) }
            return endpoint.observe(1f, .24f, 0f, strong)
        }
        assertFalse(check(0f, true))
        assertFalse(check(.2f, false))
        assertFalse(check(.95f, true))
        assertTrue(check(.2f, true))
        endpoint.reset()
        assertFalse(endpoint.observe(1f, 0f, 0f, false))
        assertFalse(endpoint.observe(1f, 0f, 0f, false))
        assertTrue(endpoint.observe(1f, 0f, 0f, false))
        assertFalse(endpoint.observe(1f, .9f, 0f, true))
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesUnexpectedModelFormat() {
        WakeWordDetector(model.also { "JMK1".toByteArray().copyInto(it) })
    }

    @Test
    fun trialLogsTheActualScorePairWithoutChangingDetections() {
        val events = mutableListOf<String>()
        val trace = VoiceDiagnostics({ _, line -> events.add(line) }) { 42L }
        val observed = WakeWordDetector(model, trace)
        val control = WakeWordDetector(model)
        for (name in listOf("similar", "joined", "wake", "short", "weak", "candidate")) {
            observed.reset()
            control.reset()
            events.clear()
            for (block in blocks(name)) {
                val decision = observed.accept(block)
                assertEquals(control.accept(block).javaClass, decision.javaClass)
                if (decision == WakeDecision.Accept || decision is WakeDecision.Verify) {
                    val line = events.last { it.contains("\tWAKE\t") || it.contains("\tVERIFY\t") }
                    val pair = Regex("(?:first|second)=([^ ]+)").findAll(line).map { it.groupValues[1].toFloat() }.toList()
                    assertEquals(2, pair.size)
                    assertTrue(pair.min() >= -1f)
                    assertEquals(decision == WakeDecision.Accept, pair.min() >= ByteBuffer.wrap(model).order(ByteOrder.LITTLE_ENDIAN).getFloat(4))
                    if (decision == WakeDecision.Accept) break
                    trace.verification(accepted = false, empty = true)
                }
            }
            observed.reset()
            assertEquals(name, if (name in listOf("wake", "short", "similar", "weak")) 1 else 0, events.count { it.contains("\tWAKE\t") })
            if (name == "candidate") assertEquals(1, events.count { it.contains("reason=empty") })
            assertTrue(events.any { it.contains("\tSTANDBY\t") })
        }
    }

    @Test
    fun silenceIsAggregatedAndTheFinalPartialWindowIsFlushedOnlyOnce() {
        val events = mutableListOf<String>()
        val trace = VoiceDiagnostics({ monitor, line -> assertTrue(monitor); events.add(line) }) { 0L }
        val detector = WakeWordDetector(model, trace)
        repeat(470 * 4) { detector.accept(FloatArray(VOICE_WINDOW_SAMPLES)) }
        assertEquals(1, events.size)
        assertTrue(events.first().contains("windows=469 no_energy=469"))
        detector.reset()
        detector.reset()
        assertEquals(2, events.size)
        assertTrue(events.last().contains("windows=1 no_energy=1"))
    }
}
