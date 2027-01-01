package com.dudufix.cockpit

import com.dudufix.cockpit.domain.voice.CommandStatus
import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.VoiceCommandOutcome
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event
import com.dudufix.cockpit.domain.voice.VoiceExample
import com.dudufix.cockpit.domain.voice.VoiceGuideIndex
import com.dudufix.cockpit.domain.voice.VoiceJournal
import com.dudufix.cockpit.domain.voice.VoiceUsage
import java.io.File
import java.time.Instant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceGuideTest {
    @get:Rule val temp = TemporaryFolder()
    private val index = VoiceGuideIndex()
    private val trace = VoiceDiagnostics({ monitor, line -> if (!monitor) index.accept(line) }) { 123L }

    private fun wake() = trace.candidate(10f, 9f, 5f, direct = true)

    private fun command(value: VoiceCommand, result: CommandStatus = CommandStatus.COMPLETED) {
        wake()
        trace.event(Event.CUE_STARTED)
        trace.command(value)
        trace.result(VoiceCommandOutcome("not for storage", status = result))
    }

    @Test fun learningStartsAtTwoAndTiesUseMostRecentCommand() {
        assertEquals("미디어 볼륨", index.guide.suggestion)
        command(VoiceCommand.Music.NEXT, CommandStatus.REQUESTED)
        assertTrue(index.guide.frequent.isEmpty())
        command(VoiceCommand.Music.NEXT, CommandStatus.REQUESTED)
        assertEquals("다음 곡", index.guide.suggestion)
        repeat(2) { command(VoiceCommand.SetVolume(13 + it)) }
        repeat(2) { command(VoiceCommand.GetVolume) }
        repeat(3) { command(VoiceCommand.Music.PAUSE, CommandStatus.REQUESTED) }
        assertEquals(listOf(VoiceUsage(VoiceExample.PAUSE, 3), VoiceUsage(VoiceExample.VOLUME, 2),
            VoiceUsage(VoiceExample.LEVEL, 2)), index.guide.frequent)
        assertEquals("볼륨 설정", index.guide.frequent.last().example.usageLabel)
        assertEquals("앱에 요청 전달", index.guide.recent?.result)
        assertFalse(index.guide.toString().contains("not for storage"))
    }

    @Test fun tappingTheBadgeDoesNotCountAsAnAutomaticWakeOrDisplaceTheLastOne() {
        command(VoiceCommand.GetVolume)
        val saved = index.guide
        repeat(3) {
            trace.manualWake()
            trace.event(Event.CUE_PLAYED)
            trace.event(Event.VOLUME_QUESTION)
            trace.command(VoiceCommand.SetVolume(56))
            trace.result(VoiceCommandOutcome("not exported"))
        }
        assertEquals(saved, index.guide)
        wake()
        trace.event(Event.NO_VOLUME)
        assertEquals("볼륨 변경 없음", index.guide.recent?.result)
        wake()
        trace.event(Event.CANCELLED)
        assertEquals("취소함", index.guide.recent?.result)
    }

    @Test fun onlyAcceptedCommandsDisplaceOldUsageFromTheWindow() {
        repeat(2) { command(VoiceCommand.NavigateHome, CommandStatus.REQUESTED) }
        repeat(VoiceGuideIndex.WINDOW - 2) { command(VoiceCommand.GetVolume) }
        for (failure in CommandStatus.entries - setOf(CommandStatus.COMPLETED, CommandStatus.REQUESTED)) {
            repeat(2) { command(VoiceCommand.Music.PLAY, failure) }
        }
        assertEquals(listOf(VoiceExample.VOLUME, VoiceExample.HOME), index.guide.frequent.map { it.example })
        command(VoiceCommand.GetVolume)
        assertEquals(listOf(VoiceUsage(VoiceExample.VOLUME, VoiceGuideIndex.WINDOW - 1)), index.guide.frequent)
        repeat(20) { command(VoiceCommand.GetVolume) }
        assertEquals(VoiceGuideIndex.WINDOW, index.guide.frequent.single().count)
    }

    @Test fun lastWakeIsUsefulEvenWithNoCommandOrNoAudibleCue() {
        trace.candidate(-2f, -1f, 5f, false)
        trace.verification(false, false)
        assertNull(index.guide.recent)
        wake()
        trace.event(Event.CUE_MUTED)
        trace.event(Event.NO_SPEECH)
        assertEquals("미디어 음소거", index.guide.recent?.cue)
        assertEquals("명령 대기 시간 종료", index.guide.recent?.result)
        wake()
        assertNull(index.guide.recent?.cue)
        trace.event(Event.CUE_FAILED)
        trace.interruptTurn()
        assertEquals("안내음 재생 실패", index.guide.recent?.cue)
        assertEquals("중단됨", index.guide.recent?.result)
        assertTrue(index.guide.frequent.isEmpty())
    }

    @Test fun cueHistoryDistinguishesPlaybackFromFocusAndCallRestrictions() {
        for ((event, label) in listOf(
            Event.CUE_PLAYED to "안내음 재생 완료",
            Event.CUE_NO_FOCUS to "오디오 포커스 거부",
            Event.CUE_BUSY to "통화 등으로 안내음 생략",
            Event.CUE_STARTED to "기본 안내음 재생 요청"
        )) {
            wake()
            trace.event(event)
            assertEquals(label, index.guide.recent?.cue)
        }
    }

    private fun row(event: String, details: String = "", session: String = "abc", turn: Int = 1) =
        "2026-12-26T23:00:00Z\t42\t1.1.7\t$session\t$turn\t$event\t$details\n"

    @Test fun cannotJoinAcrossTurnsOrCountDuplicateOrInvalidEvents() {
        val ok = row("RESULT", "status=completed")
        index.accept(row("COMMAND", "type=play"))
        index.accept(ok)
        index.accept(row("WAKE", turn = 0))
        index.accept(row("WAKE").replace("2026-", "oops"))
        index.accept("garbage")
        assertNull(index.guide.recent)
        index.accept(row("WAKE"))
        index.accept(row("COMMAND", "type=home"))
        index.accept(row("RESULT", "status=completed", "def"))
        index.accept(row("RESULT", "status=completed", turn = 2))
        assertNull(index.guide.recent?.result)
        index.accept(ok)
        index.accept(ok)
        index.accept(row("WAKE"))
        index.accept(row("COMMAND", "type=home"))
        index.accept(ok)
        index.accept(row("WAKE", session = "def"))
        index.accept(row("COMMAND", "type=unknown", "def"))
        index.accept(row("RESULT", "status=requested", "def"))
        assertTrue(index.guide.frequent.isEmpty())
        assertNull(index.guide.recent?.command)
    }

    @Test fun restoresAcrossRotationAndIgnoresMonitorAndPowerLossTail() {
        val dir = temp.newFolder()
        val first = row("WAKE") + row("COMMAND", "type=play") + row("RESULT", "status=requested")
        val second = row("WAKE", turn = 2) + row("COMMAND", "type=play", turn = 2)
        val last = row("RESULT", "status=requested", turn = 2)
        File(dir, "turns.old").writeText(first + second)
        File(dir, "turns").writeText(last.trimEnd())
        File(dir, "monitor").writeText(first)
        val journal = VoiceJournal(dir)
        assertTrue(journal.readGuide().guide.frequent.isEmpty())
        journal.append(false, last)
        val guide = VoiceJournal(dir).readGuide().guide
        assertEquals(Instant.parse("2026-12-26T23:00:00Z"), guide.recent?.at)
        assertEquals(listOf(VoiceUsage(VoiceExample.PLAY, 2)), guide.frequent)
    }
}
