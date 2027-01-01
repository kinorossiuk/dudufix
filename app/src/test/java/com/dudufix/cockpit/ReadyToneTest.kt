package com.dudufix.cockpit

import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event
import com.dudufix.cockpit.domain.voice.cueProblem
import com.dudufix.cockpit.domain.voice.shouldRecheckWake
import com.dudufix.cockpit.service.ReadyTone
import com.dudufix.cockpit.service.cueBlockReason
import org.junit.Assert.*
import org.junit.Test

class ReadyToneTest {
    @Test fun twoDistinctPulsesHaveQuietEdgesAndNoClipping() {
        val pcm = ReadyTone.samples
        val ms = ReadyTone.RATE / 1000
        assertEquals(560 * ms, pcm.size)
        fun quiet(from: Int, until: Int) =
            (from * ms until until * ms).all { pcm[it].toInt() == 0 }
        assertTrue(quiet(0, 100))
        assertTrue(quiet(235, 330))
        assertTrue(quiet(465, 560))
        for (start in listOf(100, 330)) {
            val pulse = pcm.sliceArray(start * ms until (start + 135) * ms)
            assertEquals(0, pulse.first().toInt())
            assertEquals(0, pulse.last().toInt())
            assertTrue(pulse.maxOf { kotlin.math.abs(it.toInt()) } in 13_000..14_000)
            val cycles = (1 until pulse.size).count { pulse[it - 1] <= 0 && pulse[it] > 0 }
            assertTrue(cycles in if (start == 100) 118..120 else 157..159)
        }
    }

    @Test fun audioRestrictionsAreReportedWithoutPlayingOverThem() {
        assertEquals(Event.CUE_MUTED, cueBlockReason(true, true, true))
        assertEquals(Event.CUE_BUSY, cueBlockReason(false, false, false))
        assertEquals(Event.CUE_NO_FOCUS, cueBlockReason(false, true, false))
        assertNull(cueBlockReason(false, true, true))
        assertNull(cueProblem(Event.CUE_PLAYED))
        assertNotNull(cueProblem(Event.CUE_NO_FOCUS))
    }

    @Test fun ambiguousFirstSyllableCanOnlyRequestAnotherPass() {
        for (text in listOf("믹스", "픽 6", "피엑스")) {
            assertTrue(shouldRecheckWake(text))
            assertFalse(VoiceCommand.isWakeWord(text))
        }
        for (text in listOf("픽스야", "픽쓰야", "픽스", "빅스야 다음 곡", "픽시야", "피스야", "믹스 커피", "")) {
            assertFalse(shouldRecheckWake(text))
        }
    }
}
