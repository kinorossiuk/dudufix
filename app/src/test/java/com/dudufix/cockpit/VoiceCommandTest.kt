package com.dudufix.cockpit

import com.dudufix.cockpit.domain.voice.HomeCoordinates
import com.dudufix.cockpit.domain.voice.VoiceAudioHistory
import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.VoiceMap
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.domain.voice.captureCommandAudio
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandTest {
    @Test
    fun recognizesVolumePercentInKoreanAndDigits() {
        for (phrase in listOf("볼륨 30", "미디어 볼륨 삼십 퍼센트로 맞춰 줘", "픽스야 > 볼륨 서른", "소리 ３０")) {
            assertEquals(phrase, VoiceCommand.SetVolume(30), VoiceCommand.parse(phrase))
        }
        assertEquals(VoiceCommand.SetVolume(0), VoiceCommand.parse("볼륨 영"))
        assertEquals(VoiceCommand.SetVolume(100), VoiceCommand.parse("볼륨 백"))
        assertEquals(VoiceCommand.SetVolume(28), VoiceCommand.parse("볼륨 이십팔"))
        assertEquals(VoiceCommand.SetVolume(25), VoiceCommand.parse("볼륨 스물다섯"))
        assertEquals(VoiceCommand.SetVolume(34), VoiceCommand.parse("볼륨 서른네"))
        assertEquals(VoiceCommand.SetVolume(30), VoiceCommand.parse("볼륨 삼십으로 맞춰"))
        assertEquals(VoiceCommand.SetVolume(50), VoiceCommand.parse("볼륨 50으로 설정해"))
        assertEquals(VoiceCommand.SetVolume(4), VoiceCommand.parse("볼륨 네 퍼센트"))
        assertEquals(VoiceCommand.AskVolume, VoiceCommand.parse("볼륨"))
        assertEquals(VoiceCommand.AdjustVolume(true), VoiceCommand.parse("볼륨 좀 올려 줘"))
        assertEquals(VoiceCommand.AdjustVolume(false), VoiceCommand.parse("미디어 볼륨을 낮춰주세요"))
    }

    @Test
    fun recognizesMusicAndHomeWithOrWithoutWakeWord() {
        assertEquals(VoiceCommand.Wake, VoiceCommand.parse("픽스 야!"))
        assertEquals(VoiceCommand.Music.PLAY, VoiceCommand.parse("음악을 틀어 줘"))
        assertEquals(VoiceCommand.Music.PAUSE, VoiceCommand.parse("음악 일시 정지"))
        assertEquals(VoiceCommand.Music.NEXT, VoiceCommand.parse("다음 곡으로 넘겨줘"))
        assertEquals(VoiceCommand.Music.PREVIOUS, VoiceCommand.parse("이전 곡"))
        assertEquals(VoiceCommand.NavigateHome, VoiceCommand.parse("픽스야, 집으로 길 안내해 줘"))
        assertEquals(VoiceCommand.NavigateHome, VoiceCommand.parse("우리 집으로 안내해 줘"))
        assertEquals(VoiceCommand.NavigateHome, VoiceCommand.parse("집으로 안내해"))
        assertEquals(VoiceCommand.UnsupportedDestination, VoiceCommand.parse("서울역으로 안내"))
        assertEquals(VoiceCommand.UnsupportedDestination, VoiceCommand.parse("서울 시청까지 길찾기"))
    }

    @Test
    fun backgroundStandbyAcceptsOnlyTheStandaloneWakeWord() {
        assertTrue(VoiceCommand.isWakeWord("픽스야"))
        assertTrue(VoiceCommand.isWakeWord("픽 스!"))
        assertTrue(VoiceCommand.isWakeWord("픽쓰"))
        for (variant in listOf("빅스", "빅스야", "빅쓰", "빅쓰야", "피스", "피스야", "피쓰", "피쓰야", "믹스야")) {
            assertTrue(variant, VoiceCommand.isWakeWord(variant))
            assertFalse(VoiceCommand.isWakeWord("$variant 다음 곡"))
            assertNull(VoiceCommand.parse("$variant 다음 곡"))
        }
        assertEquals(VoiceCommand.Music.NEXT, VoiceCommand.parse("픽스, 다음 곡"))
        assertTrue(VoiceCommand.isWakeWord("픽쓰 야!"))
        for (text in listOf("다음 곡", "볼륨 삼십", "집으로 안내", "픽스야 볼륨 삼십", "픽스야 이야기", "픽스 다음 곡", "픽스픽스", "픽스요", "픽시", "빅스비", "믹스", "믹스 커피", "피스톤", "빅스야 다음 곡", "두두픽스", "두두 픽스야", "재미나이", "제미나이", "헤이 픽스")) {
            assertFalse(text, VoiceCommand.isWakeWord(text))
        }
    }

    @Test
    fun keepsAvailableAudioContextWhenTheHistoryWraps() {
        val audio = VoiceAudioHistory(5)
        audio.append(floatArrayOf(0f, 1f, 2f, 3f))
        audio.append(floatArrayOf(4f, 5f, 6f, 7f))
        assertArrayEquals(floatArrayOf(3f, 4f, 5f, 6f), audio.read(1, 7), 0f)
        assertArrayEquals(floatArrayOf(6f, 7f), audio.read(6, 12), 0f)
        audio.reset()
        audio.append(floatArrayOf(8f, 9f))
        assertArrayEquals(floatArrayOf(8f, 9f), audio.read(-1, 7), 0f)
    }

    @Test
    fun unknownOrNegativeSpeechDoesNotExecuteAnyAction() {
        for (phrase in listOf("", "안녕하세요", "볼륨 101", "볼륨 -1", "볼륨 삼십일까", "베이스 볼륨 삼십", "집으로 안내하지 마", "재생하지 마")) {
            assertNull(phrase, VoiceCommand.parse(phrase))
        }
    }

    @Test
    fun homeCoordinatesRequireFiniteLatitudeAndLongitude() {
        assertEquals(HomeCoordinates(37.5665, 126.978), HomeCoordinates.parse("37.5665, 126.978"))
        for (text in listOf("", "37.5665", "37.5665,", "126.978, 37.5665", "NaN, 126.978", "37, Infinity", "0x25, 127", "37d, 127")) {
            assertNull(text, HomeCoordinates.parse(text))
        }
    }

    @Test
    fun checksHomeAgainstTheSelectedProvider() {
        val outsideKorea = HomeCoordinates(0.0, 0.0)
        assertFalse(VoiceMap.NAVER.supports(outsideKorea))
        assertTrue(VoiceMap.GOOGLE.supports(outsideKorea))
        assertTrue(VoiceMap.NAVER.supports(HomeCoordinates(31.43, 132.0)))
        assertFalse(VoiceMap.NAVER.supports(HomeCoordinates(31.429, 132.0)))
        assertEquals(VoiceMap.NAVER, VoiceMap.from(CockpitConfig()))
        assertEquals(VoiceMap.GOOGLE, VoiceMap.from(CockpitConfig(leftPackage = VoiceMap.GOOGLE.packageName, rightPackage = "com.example.other")))
        assertNull(VoiceMap.from(CockpitConfig(rightPackage = "com.example.other")))
    }

    @Test
    fun keepsSpeechOnBothSidesOfAPauseAndDrainsOnCompletion() = runBlocking {
        val speech = ShortArray(8000) { 8192 } + ShortArray(19200) + ShortArray(8000) { 16384 }
        var readCount = 0
        val captured = captureCommandAudio(
            isComplete = { readCount >= speech.size - 2000 },
            elapsedMillis = { readCount * 1000L / 16000 }
        ) { buffer, offset, maxLength ->
            val length = minOf(maxLength, speech.size - readCount)
            speech.copyInto(buffer, offset, readCount, readCount + length)
            readCount += length
            length
        }
        assertArrayEquals(FloatArray(speech.size) { speech[it] / 32768f }, captured, 0f)
    }

    @Test
    fun discardsAnUnfinishedCommandWhenRecordingTimesOut() = runBlocking {
        var now = 0L
        val captured = captureCommandAudio(isComplete = { false }, elapsedMillis = { now }) { frames, offset, _ ->
            frames[offset] = 8192
            now += 1000L
            1
        }
        assertEquals(12000L, now)
        assertNull(captured)
    }

    @Test
    fun drainsQueuedAudioBeforeStoppingHardwareAtDeadline() = runBlocking {
        var stopCalls = 0
        var now = 0L
        var complete = false
        var chunks = 0
        val captured = captureCommandAudio(
            isComplete = { complete },
            elapsedMillis = { now },
            onStopRecording = { stopCalls++ }
        ) { frames, offset, _ ->
            assertEquals(0, stopCalls)
            if (chunks == 0) {
                frames[offset] = 16384
                now = 12000L
                complete = true
                chunks++
                1
            } else if (chunks == 1) {
                frames[offset] = 8192
                chunks++
                1
            } else {
                0
            }
        }
        assertEquals(1, stopCalls)
        assertArrayEquals(floatArrayOf(16384f / 32768f, 8192f / 32768f), captured, 0f)
    }

    @Test
    fun signalsLiveInputOnlyOnceAndIgnoresSilenceAndDcOffset() = runBlocking {
        val chunks = listOf(
            shortArrayOf(0, 0, 0),
            shortArrayOf(400, 400, 400),
            shortArrayOf(-200, 0, 300),
            shortArrayOf(1000, 0, -1000)
        )
        var readCount = 0
        val signals = mutableListOf<Int>()
        val captured = captureCommandAudio(
            isComplete = { readCount == chunks.size },
            elapsedMillis = { 0L },
            onInputDetected = { signals += readCount }
        ) { frames, offset, _ ->
            val samples = chunks.getOrNull(readCount) ?: return@captureCommandAudio 0
            samples.copyInto(frames, offset)
            readCount++
            samples.size
        }
        assertEquals(listOf(3), signals)
        assertEquals(12, captured?.size)
    }

    @Test
    fun handlesPunctuationAfterWakeWordPoliteTrackCommandsAndRejectsSignedVolume() {
        assertEquals(VoiceCommand.SetVolume(30), VoiceCommand.parse("픽스야. 볼륨 30"))
        assertEquals(VoiceCommand.NavigateHome, VoiceCommand.parse("픽스야? 집으로 안내"))
        assertEquals(VoiceCommand.Music.NEXT, VoiceCommand.parse("다음 곡 넘겨주세요"))
        assertEquals(VoiceCommand.Music.PREVIOUS, VoiceCommand.parse("이전 곡 틀어주세요"))
        assertNull(VoiceCommand.parse("볼륨 +30"))
    }
}
