package com.dudufix.cockpit

import com.dudufix.cockpit.domain.voice.CommandRumbleFilter
import com.dudufix.cockpit.domain.voice.ManualWake
import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.VoiceCommand.Music
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event
import com.dudufix.cockpit.domain.voice.listenAfterWake
import com.dudufix.cockpit.service.VoiceWakeStatus
import com.dudufix.cockpit.service.WakePhase
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VoiceDialogueTest {
    @Test fun commandRumbleFilterRetainsEveryFrameAndResetsBetweenRecordings() {
        val output = mutableListOf<FloatArray>()
        val filter = CommandRumbleFilter { output.add(it.copyOf()) }
        val rumble = FloatArray(512) { kotlin.math.sin(2 * Math.PI * it / 512 * 2).toFloat() * .1f }
        repeat(7) { filter.append(rumble) }
        assertEquals(7, output.size)
        assertTrue(output.last().maxOf { kotlin.math.abs(it) } < .025f)
        filter.reset()
        output.clear()
        val speech = FloatArray(512) { kotlin.math.sin(2 * Math.PI * it / 16).toFloat() * .1f }
        repeat(4) { filter.append(speech) }
        assertEquals(4, output.size)
        output.forEach { assertArrayEquals(speech, it, 0f) }
        filter.reset()
        filter.append(rumble)
        filter.reset()
        repeat(3) { filter.append(FloatArray(512)) }
        assertEquals(7, output.size)
        assertTrue(output.takeLast(3).all { block -> block.all { it == 0f } })
    }

    @Test fun oneTapOpensOnlyOneCommandInAnActiveStandbyPeriod() {
        for (phase in WakePhase.entries) {
            assertEquals(phase.name, phase in listOf(WakePhase.STANDBY, WakePhase.VERIFYING, WakePhase.RESULT, WakePhase.MISSED),
                VoiceWakeStatus(phase).canTap)
        }
        val taps = ManualWake()
        assertFalse(taps.request())
        taps.open()
        assertTrue(taps.request())
        assertFalse(taps.request())
        assertTrue(taps.take())
        assertFalse(taps.take())
        assertFalse(taps.request())
        taps.open()
        assertTrue(taps.request())
        taps.close() // an automatic wake, silencing the mic or cancelling the service wins
        taps.open()
        assertFalse(taps.take())
    }

    @Test fun colloquialCommandsResolveToOneSupportedAction() {
        val phrases = mapOf(
            VoiceCommand.AskVolume to listOf("미디어 볼륨", "음량", "볼륨 좀 바꿔 줄래", "소리 좀 조절해 줘", "볼륨을 35 맞춰 줘"),
            VoiceCommand.GetVolume to listOf("지금 소리 몇이야?", "지금 볼륨 얼마야", "미디어 볼륨이 몇 퍼센트야",
                "픽스야, 현재 음악 소리 알려 줘", "볼륨 몇인지 알려줘"),
            VoiceCommand.AdjustVolume(true) to listOf("소리 좀 더 크게 해 줘", "음량 키워 줄래?", "음악 볼륨 조금만 더 올려 줘"),
            VoiceCommand.AdjustVolume(false) to listOf("노래 좀 줄여 줘", "음량 좀 낮춰 줘", "소리 조금만 작게 해 줄래"),
            VoiceCommand.SetVolume(30) to listOf("노래 소리 삼십으로 해줄래?", "볼륨 30으로 줄여 줘", "음량 서른으로 바꿔주세요"),
            Music.PLAY to listOf("음악 다시 틀어 줘", "듣던 노래 계속 틀어줘", "노래 좀 틀어 줄래"),
            Music.PAUSE to listOf("노래 잠깐 멈춰", "음악 좀 꺼 줘", "음악 잠시 멈춰 줘", "재생 중지해 줘"),
            Music.NEXT to listOf("다음 노래 틀어줘", "이 곡 좀 넘겨줘", "다음 트랙으로 바꿔줘"),
            Music.PREVIOUS to listOf("이전 노래", "이전 곡으로 돌아가 줘", "아까 듣던 곡 틀어줘", "전 노래 다시 틀어 줘"),
            VoiceCommand.NavigateHome to listOf("집에 가자", "집으로 가자", "우리 집까지 길 좀 알려줘", "집으로 가는 길 안내해 줘")
        )
        for ((intent, examples) in phrases) for (example in examples) {
            assertEquals(example, intent, VoiceCommand.parse(example))
        }
    }

    @Test fun easilyConfusedMusicVolumeTranscriptOnlyOpensAQuestion() {
        for (phrase in listOf("음악 볼륨", "음악 올려.", "음악올려", "픽스야, 음악 올려!")) {
            assertEquals(phrase, VoiceCommand.AskVolume, VoiceCommand.parse(phrase))
        }
        for (phrase in listOf("볼륨 올려", "음악 좀 올려", "음악 올려 줘", "음악 볼륨 올려", "소리 키워 줘")) {
            assertEquals(phrase, VoiceCommand.AdjustVolume(true), VoiceCommand.parse(phrase))
        }
        assertNull(VoiceCommand.parse("음악 올려 놓지 마"))
        assertNull(VoiceCommand.parseVolumeReply("음악 올려"))
    }

    @Test fun misheardMusicVolumeCannotRaiseVolumeWithoutAPercentage() = runBlocking {
        for ((reply, expected) in listOf(
            null to null,
            "취소" to null,
            "음악 올려" to null,
            "오십으로" to VoiceCommand.SetVolume(50)
        )) {
            var questions = 0
            val result = listenAfterWake(
                playCue = {},
                readOneCommand = { "음악 올려." },
                askVolume = { questions++; reply }
            )
            assertEquals(1, questions)
            assertEquals(expected, result)
        }
    }

    @Test fun onlyASingleExplicitRequestCanAct() {
        for (phrase in listOf("넘기지 마", "그냥 둬", "소리 줄이지 말고 올려 줘", "노래 좀 작게 하지 마",
            "다음 곡 넘기고 소리 줄여 줘", "음악 멈추고 집으로 가자", "지금 볼륨이 삼십인가",
            "볼륨이", "노래 듣고 싶지 않아", "우리 집 앞", "집으로 안 가", "볼륨 10 올려 줘",
            "다음 곡이 뭐야", "이전 노래는 좋았어", "오십", "50으로", "50%", "네", "픽스야 삼십")) {
            assertNull(phrase, VoiceCommand.parse(phrase))
        }
    }

    @Test fun percentageQuestionAndReplyAreOneTurnAndOnlyTheFinalIntentIsLogged() = runBlocking {
        val events = mutableListOf<String>()
        val trace = VoiceDiagnostics({ _, line -> events.add(line) }) { 1L }
        val order = mutableListOf<String>()
        trace.manualWake()
        val result = listenAfterWake(
            playCue = { order.add("cue") },
            readOneCommand = { order.add("command"); "미디어 볼륨" },
            diagnostics = trace,
            onMiss = { fail("unexpected $it") },
            askVolume = { order.add("question"); "오십으로 해 줘" }
        )
        assertEquals(listOf("cue", "command", "question"), order)
        assertEquals(VoiceCommand.SetVolume(50), result)
        assertEquals(listOf("TAP", "VOLUME_QUESTION", "COMMAND"), events.map { it.split('\t')[5] })
        assertTrue(events.last().contains("type=set_volume"))
        assertFalse(events.any { it.contains("오십") || it.contains("미디어") })
        val voice = File("src/main/assets/voice/volume-question.pcm").readBytes()
        assertTrue(voice.size in 32_000..96_000 && voice.size % 2 == 0 && voice.any { it.toInt() != 0 })
    }

    @Test fun onlyOneBoundedReplyCanChangeTheLevel() = runBlocking {
        for (phrase in listOf("오십", "50으로", "쉰", "50%", "오십 프로로 맞춰 줘", "볼륨 50으로 해 줘")) {
            assertEquals(phrase, VoiceCommand.SetVolume(50), VoiceCommand.parseVolumeReply(phrase))
        }
        for (percent in 0..100) assertEquals(VoiceCommand.SetVolume(percent), VoiceCommand.parseVolumeReply("$percent%"))
        for (answer in listOf(null, "", "취소", "됐어", "그대로 둬", "아니야", "네", "50으로 하지 마",
            "음악 멈춰", "집으로 가자", "픽스야", "50 또는 60", "35 맞춰 줘", "-1", "+30", "101", "50.5", "백오")) {
            var count = 0
            val missing = mutableListOf<Event>()
            assertNull(answer, listenAfterWake({}, { "미디어 볼륨" }, onMiss = { missing.add(it) },
                askVolume = { count++; answer }))
            assertEquals(1, count)
            assertEquals(if (answer in listOf("취소", "됐어", "그대로 둬", "아니야")) Event.CANCELLED else Event.NO_VOLUME, missing.single())
        }
        for (phrase in listOf("지금 볼륨 몇이야", "미디어 볼륨 50", "볼륨 줄여 줘", "다음 곡")) {
            assertEquals(VoiceCommand.parse(phrase), listenAfterWake({}, { phrase }, askVolume = { error("unexpected question") }))
        }
    }

    @Test(expected = CancellationException::class)
    fun screenOffDuringThePromptCannotIssueAnAction() {
        runBlocking {
            listenAfterWake({}, { "미디어 볼륨" }, askVolume = { throw CancellationException() })
        }
    }
}
