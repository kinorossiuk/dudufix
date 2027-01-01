package com.dudufix.cockpit

import com.dudufix.cockpit.domain.voice.COMMAND_HINTS
import com.dudufix.cockpit.domain.voice.CommandStatus
import com.dudufix.cockpit.domain.voice.WAKE_HINT
import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.VoiceCommandOutcome
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event
import com.dudufix.cockpit.domain.voice.VoiceExample
import com.dudufix.cockpit.domain.voice.VoiceGuide
import com.dudufix.cockpit.domain.voice.commandInputLevel
import com.dudufix.cockpit.domain.voice.listenAfterWake
import com.dudufix.cockpit.service.CommandPlayback
import com.dudufix.cockpit.service.VoiceWakeStatus
import com.dudufix.cockpit.service.WakePhase
import com.dudufix.cockpit.service.missedCommand
import com.dudufix.cockpit.service.voiceResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VoiceFeedbackTest {
    @Test fun hintsUseOnlyPackagedTokensAndKeepWakeSeparateFromActions() {
        val vocabulary = File("src/main/assets/voice/tokens.txt").readLines().map { it.substringBefore(' ') }.toSet()
        fun parseHint(hint: String): VoiceCommand? {
            val tokens = hint.substringBefore(" :")
            for (token in tokens.split(' ')) assertTrue(token, token in vocabulary)
            val intent = VoiceCommand.parse(tokens.replace(" ", "").replace("▁", " "))
            if (tokens != hint) {
                // A per-phrase score must never promote an action or a particular number.
                assertEquals(VoiceCommand.AskVolume, intent)
                assertEquals("4.0", hint.substringAfter(" :"))
            }
            return intent
        }
        assertEquals(listOf(VoiceCommand.Wake, VoiceCommand.Wake), WAKE_HINT.split('/').map(::parseHint))
        val allowed = VoiceCommand.Music.entries.toSet<VoiceCommand>() + listOf(
            VoiceCommand.GetVolume, VoiceCommand.AskVolume, VoiceCommand.AdjustVolume(true), VoiceCommand.AdjustVolume(false)
        )
        val commands = COMMAND_HINTS.split('/').map(::parseHint)
        assertEquals(allowed, commands.toSet())
        assertTrue("▁음악 ▁볼 륨 :4.0" in COMMAND_HINTS.split('/'))
    }

    @Test fun everySpokenExampleParsesToItsIntendedOperation() {
        val expected = listOf(
            VoiceCommand.GetVolume, VoiceCommand.SetVolume(30),
            VoiceCommand.AdjustVolume(true), VoiceCommand.AdjustVolume(false),
            VoiceCommand.Music.PLAY, VoiceCommand.Music.PAUSE, VoiceCommand.Music.NEXT,
            VoiceCommand.Music.PREVIOUS, VoiceCommand.NavigateHome
        )
        assertEquals(expected, VoiceExample.entries.map { VoiceCommand.parse(it.phrase) })
        assertEquals(VoiceCommand.AskVolume, VoiceCommand.parse(VoiceGuide().suggestion))
        assertTrue(VoiceGuide().frequent.isEmpty())
    }

    @Test fun meterFollowsInputPowerAndIsBounded() {
        assertEquals(0, commandInputLevel(floatArrayOf()))
        assertEquals(0, commandInputLevel(FloatArray(512)))
        assertEquals(0, commandInputLevel(floatArrayOf(Float.NaN)))
        val quiet = commandInputLevel(floatArrayOf(0.005f, -0.005f))
        val loud = commandInputLevel(floatArrayOf(-0.2f, 0.2f))
        assertTrue(quiet in 1 until loud)
        assertEquals(100, commandInputLevel(floatArrayOf(1f, -1f)))
    }

    @Test fun rejectedSpeechShowsOneReasonAndCannotExecute() = runBlocking {
        val cases = listOf(null to Event.NO_SPEECH, "" to Event.EMPTY_DECODE,
            "픽스야" to Event.REPEATED_WAKE, "엉뚱한 명령" to Event.UNKNOWN_COMMAND)
        for ((input, expected) in cases) {
            val missed = mutableListOf<Event>()
            assertNull(listenAfterWake({}, { input }, onMiss = { missed.add(it) }))
            assertEquals(listOf(expected), missed)
            assertEquals(WakePhase.MISSED, missedCommand(missed.single()).phase)
        }
        assertEquals(VoiceCommand.GetVolume, listenAfterWake({}, { "미디어 볼륨 얼마야" }, onMiss = { fail() }))
    }

    @Test fun cueAndRecordingStagesAreDistinctFromStandbyAndTransientResults() {
        assertFalse(VoiceWakeStatus().enabled)
        assertFalse(VoiceWakeStatus(WakePhase.ERROR).enabled)
        assertTrue(VoiceWakeStatus(WakePhase.STANDBY).enabled)
        assertNotEquals(WakePhase.DETECTED.label, WakePhase.LISTENING.label)
        for (phase in WakePhase.entries) {
            assertEquals(phase in listOf(WakePhase.RESULT, WakePhase.MISSED), VoiceWakeStatus(phase).temporary)
        }
        for (status in CommandStatus.entries) {
            val feedback = voiceResult(VoiceCommandOutcome("응답", status = status))
            val success = status == CommandStatus.COMPLETED || status == CommandStatus.REQUESTED
            assertEquals(if (success) WakePhase.RESULT else WakePhase.MISSED, feedback.phase)
        }
    }

    @Test fun doNotPauseOrStartAnIdleOrFocusCompliantPlayer() {
        val gate = CommandPlayback<String>()
        for ((before, after) in listOf(null to null, null to "B", "A" to null, "A" to "B")) {
            gate.begin(before)
            gate.silenceIfNeeded(after) { error("unrelated playback") }
            assertFalse(gate.finish(null, "A"))
        }
    }

    @Test fun resumeOnlyOnceForTheSameSessionAfterAnActualPause() {
        for (command in listOf(null, VoiceCommand.Music.NEXT, VoiceCommand.GetVolume)) {
            val gate = CommandPlayback<String>()
            gate.begin("A")
            gate.silenceIfNeeded("A") { true }
            gate.silenceIfNeeded("A") { error("double pause") }
            assertTrue(gate.finish(command, "A"))
            assertFalse(gate.finish(command, "A"))
        }
    }

    @Test fun pauseFailureChangedSessionExplicitTransportAndScreenOffSuppressResume() {
        val gate = CommandPlayback<String>()
        for (command in listOf(VoiceCommand.Music.PAUSE, VoiceCommand.Music.PLAY)) {
            gate.begin("A")
            gate.silenceIfNeeded("A") { true }
            assertFalse(gate.finish(command, "A"))
        }
        gate.begin("A")
        gate.silenceIfNeeded("A") { false }
        assertFalse(gate.finish(null, "A"))
        for (current in listOf(null, "B")) {
            gate.begin("A")
            gate.silenceIfNeeded("A") { true }
            assertFalse(gate.finish(null, current))
        }
    }
}
