package com.dudufix.cockpit

import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.listenAfterWake
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeTurnTest {
    @Test
    fun waitsForTheCueThenReadsExactlyOneCommand() = runBlocking {
        val events = mutableListOf<String>()
        val result = listenAfterWake(
            playCue = { events.add("cue") },
            readOneCommand = { events.add("read"); "다음 곡" }
        )
        assertEquals(listOf("cue", "read"), events)
        assertEquals(VoiceCommand.Music.NEXT, result)
    }

    @Test
    fun timeoutRepeatWakeAndNegatedOrMultipleCommandsDoNothing() = runBlocking {
        for (text in listOf(null, "재미나이", "노래 멈추지 말아 줘", "다음 곡 넘기고 소리 줄여 줘")) {
            assertNull(listenAfterWake({}, { text }))
        }
    }

    @Test
    fun cancellationDuringCueOrRecognitionSuppressesExecution() = runBlocking {
        for (duringCue in listOf(true, false)) {
            val job = launch {
                listenAfterWake(
                    playCue = { if (duringCue) cancel() },
                    readOneCommand = {
                        check(!duringCue)
                        cancel()
                        "집으로 안내"
                    }
                )
                error("A cancelled turn returned a command")
            }
            job.join()
            assertTrue(job.isCancelled)
        }
    }
}
