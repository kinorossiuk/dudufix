package com.dudufix.cockpit

import com.dudufix.cockpit.domain.voice.CommandStatus
import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.VoiceCommandOutcome
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event
import com.dudufix.cockpit.domain.voice.VoiceJournal
import com.dudufix.cockpit.domain.voice.allowsVoiceRead
import com.dudufix.cockpit.domain.voice.listenAfterWake
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceHistoryTest {
    @get:Rule val temp = TemporaryFolder()

    private fun export(journal: VoiceJournal): String = ByteArrayOutputStream().use {
        VoiceJournal.writeSnapshot(journal.snapshot(), it)
        it.toString("UTF-8")
    }

    @Test
    fun rotationAndPartialLastLineDoNotLoseTurnsOrMutatePreviousSnapshot() {
        val dir = temp.newFolder()
        val journal = VoiceJournal(dir, 6)
        assertEquals(VoiceJournal.HEADER + "# end\n", export(journal))
        journal.append(false, "t1\n")
        File(dir, "turns").appendText("x")
        assertEquals(VoiceJournal.HEADER + "t1\n# end\n", export(journal))
        journal.append(false, "2\n")
        val before = journal.snapshot()
        repeat(9) { journal.append(true, "s$it\n") }
        val reopened = VoiceJournal(dir, 6)
        assertEquals(VoiceJournal.HEADER + "t1\n2\ns6\ns7\ns8\n# end\n", export(reopened))
        repeat(9) { reopened.append(false, "t$it\n") }
        assertEquals(VoiceJournal.HEADER + "t6\nt7\nt8\ns6\ns7\ns8\n# end\n", export(reopened))
        assertTrue(dir.listFiles()!!.sumOf { it.length() } <= 4 * 6)
        assertEquals("t1\n2\n", before.single().decodeToString())
    }

    @Test
    fun adbReaderIsOnlyAvailableAtOneExactReadOnlyUri() {
        val uri = "content://com.dudufix.cockpit.diagnostics/history"
        assertFalse(allowsVoiceRead(2000, "r", "content://com.dudufix.cockpit.voice.diagnostics/history"))
        assertTrue(allowsVoiceRead(2000, "r", uri))
        assertTrue(allowsVoiceRead(0, "r", uri))
        for (uid in listOf(1000, 10001, 102000)) assertFalse(allowsVoiceRead(uid, "r", uri))
        for (mode in listOf("w", "rw", "wt", "a")) assertFalse(allowsVoiceRead(2000, mode, uri))
        for (extra in listOf("/..", "?file=secret", "/1", "#test")) assertFalse(allowsVoiceRead(2000, "r", uri + extra))
    }

    @Test
    fun recordsOneTurnPerAcceptedWakeAndNeverLogsSpeechOrResponseText() = runBlocking {
        val dir = temp.newFolder()
        val journal = VoiceJournal(dir)
        val trace = VoiceDiagnostics(journal::append) { 123L }
        trace.event(Event.START)
        trace.candidate(-2f, -1f, 2.75f, false)
        trace.verification(accepted = false, empty = false)
        trace.candidate(1f, 2f, 2.75f, false)
        trace.verification(accepted = true, empty = false)
        val command = listenAfterWake({ trace.event(Event.CUE_STARTED) }, { "다음 곡" }, trace)
        assertEquals(VoiceCommand.Music.NEXT, command)
        trace.result(VoiceCommandOutcome("sensitive user content", status = CommandStatus.REQUESTED))
        trace.interruptTurn()
        for (text in listOf(null, "", "재미나이", "안녕하세요 비밀 발화")) {
            trace.candidate(5f, 4f, 2.75f, true)
            listenAfterWake({}, { text }, trace)
            trace.interruptTurn()
        }
        trace.candidate(4f, 6f, 2.75f, true)
        trace.interruptTurn()
        trace.interruptTurn()
        val report = export(VoiceJournal(dir))
        val rows = report.lines().drop(1).dropLast(2).map { it.split('\t') }
        assertTrue(rows.all { it.size == 7 && it[1] == "123" && it[2] == BuildConfig.VERSION_NAME })
        assertEquals(1, rows.map { it[3] }.distinct().size)
        assertEquals((1..6).map { it.toString() }, rows.filter { it[5] == "WAKE" }.map { it[4] })
        assertTrue(report.contains("route=verified first=1.0 second=2.0"))
        assertTrue(report.contains("reason=not_wake"))
        assertTrue(report.contains("type=next"))
        assertTrue(report.contains("status=requested"))
        assertFalse(report.contains("sensitive"))
        assertFalse(Regex("[가-힣]").containsMatchIn(report))
        for (event in listOf("NO_SPEECH", "EMPTY_DECODE", "REPEATED_WAKE", "UNKNOWN_COMMAND", "INTERRUPTED")) {
            assertEquals(event, 1, rows.count { it[5] == event })
        }
    }
}
