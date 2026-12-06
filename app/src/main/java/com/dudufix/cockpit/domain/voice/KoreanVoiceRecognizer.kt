package com.dudufix.cockpit.domain.voice

import android.content.res.AssetManager
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface VoiceTestResult {
    data object InputSilenced : VoiceTestResult
    data object NoMicrophoneSignal : VoiceTestResult
    data object TimedOut : VoiceTestResult
    data object NoRecognizedSpeech : VoiceTestResult
    data class Recognized(val text: String) : VoiceTestResult
}

internal class KoreanVoiceRecognizer(private val assets: AssetManager) {
    private data class RecordedAudio(val samples: FloatArray?, val inputDetected: Boolean, val silenced: Boolean)

    private val recognizerLock = Mutex()
    private var cachedRecognizer: OfflineRecognizer? = null
    private var closed = false

    suspend fun listen(
        isComplete: () -> Boolean,
        onListening: (sourceLabel: String) -> Unit,
        onInputDetected: () -> Unit,
        onDecoding: () -> Unit
    ): VoiceTestResult =
        withContext(Dispatchers.IO) {
            val recording = record(isComplete, onListening, onInputDetected)
            if (!recording.inputDetected) {
                return@withContext if (recording.silenced) VoiceTestResult.InputSilenced else VoiceTestResult.NoMicrophoneSignal
            }
            val samples = recording.samples ?: return@withContext VoiceTestResult.TimedOut
            ensureActive()
            withContext(Dispatchers.Main) { onDecoding() }
            if (!hasSpeech(samples)) return@withContext VoiceTestResult.NoRecognizedSpeech
            val text = decodeWithCachedRecognizer(samples)
            if (text.isBlank()) VoiceTestResult.NoRecognizedSpeech else VoiceTestResult.Recognized(text)
        }

    suspend fun close() {
        withContext(NonCancellable) {
            recognizerLock.withLock {
                closed = true
                cachedRecognizer?.release()
                cachedRecognizer = null
            }
        }
    }

    private suspend fun decodeWithCachedRecognizer(samples: FloatArray): String = recognizerLock.withLock {
        if (closed) throw CancellationException("음성 인식기가 종료되었습니다.")
        val recognizer = cachedRecognizer ?: createRecognizer().also { cachedRecognizer = it }
        decode(recognizer, samples)
    }

    private suspend fun record(
        isComplete: () -> Boolean,
        onListening: (String) -> Unit,
        onInputDetected: () -> Unit
    ): RecordedAudio =
        withMicrophone { microphone ->
            var inputDetected = false
            var silenced = false
            withContext(Dispatchers.Main) { onListening(microphone.sourceLabel) }
            val samples = captureCommandAudio(
                isComplete = isComplete,
                elapsedMillis = SystemClock::elapsedRealtime,
                onStopRecording = {
                    silenced = microphone.isSilenced()
                    microphone.stop()
                },
                onInputDetected = {
                    inputDetected = true
                    withContext(Dispatchers.Main) { onInputDetected() }
                },
                readFrames = microphone::read
            )
            RecordedAudio(samples, inputDetected, silenced)
        }

    suspend fun listenForWakeWord(
        onStandby: () -> Unit,
        onSilenced: () -> Unit = {},
        onWake: suspend () -> Unit,
        onCommand: suspend (VoiceCommand?) -> Unit
    ) = withContext(Dispatchers.IO) {
        recognizerLock.withLock {
            if (closed) throw CancellationException("음성 인식기가 종료되었습니다.")
            if (cachedRecognizer == null) cachedRecognizer = createRecognizer()
        }
        try {
            val standbyVad = createVad(0.45f, maxSpeech = 5f)
            try {
                val commandVad = createVad(1.8f, maxSpeech = 20f)
                try {
                    withMicrophone { microphone ->
                        val history = VoiceAudioHistory(VOICE_SAMPLE_RATE * 24)
                        withContext(Dispatchers.Main) { onStandby() }
                        while (isActive) {
                            val segment = nextSpeech(
                                microphone = microphone,
                                vad = standbyVad,
                                history = history,
                                onSilenced = { withContext(Dispatchers.Main) { onSilenced() } },
                                onResumed = { withContext(Dispatchers.Main) { onStandby() } }
                            ) ?: break
                            if (segment.size > VOICE_SAMPLE_RATE * 5 / 2) continue
                            if (!VoiceCommand.isWakeWord(decodeWithCachedRecognizer(segment))) continue
                            ensureActive()
                            discardBufferedAudio(microphone)
                            withContext(Dispatchers.Main) { onWake() }
                            // Drain the ready-tone beep captured while playReadyTone() ran so
                            // PRE_ROLL_SAMPLES cannot splice the beep onto the first syllable.
                            discardBufferedAudio(microphone, maxSamples = VOICE_SAMPLE_RATE / 4)
                            val deadline = SystemClock.elapsedRealtime() + COMMAND_TIMEOUT_MS
                            val samples = nextSpeech(microphone, commandVad, history, deadline)
                            val spoken = samples?.let { decodeWithCachedRecognizer(it) }
                            val command = spoken?.let { VoiceCommand.parse(it) }?.takeUnless { it == VoiceCommand.Wake }
                            onCommand(command)
                            discardBufferedAudio(microphone)
                        }
                    }
                } finally {
                    commandVad.release()
                }
            } finally {
                standbyVad.release()
            }
        } finally {
            close()
        }
    }

    private suspend fun <T> withMicrophone(block: suspend (VoiceMicrophone) -> T): T = microphoneLock.withLock {
        val microphone = VoiceMicrophone.open()
        try {
            block(microphone)
        } finally {
            microphone.close()
        }
    }

    private suspend fun nextSpeech(
        microphone: VoiceMicrophone,
        vad: Vad,
        history: VoiceAudioHistory,
        deadline: Long = Long.MAX_VALUE,
        onSilenced: (suspend () -> Unit)? = null,
        onResumed: (suspend () -> Unit)? = null
    ): FloatArray? {
        vad.reset()
        history.reset()
        val input = ShortArray(VOICE_WINDOW_SAMPLES)
        val window = FloatArray(VOICE_WINDOW_SAMPLES)
        var offset = 0
        var silentWindows = 0
        var reportedSilenced = false
        while (SystemClock.elapsedRealtime() < deadline) {
            currentCoroutineContext().ensureActive()
            val read = microphone.read(input, offset, input.size - offset)
            check(read >= 0) { "마이크 입력을 읽을 수 없습니다." }
            if (read == 0) {
                delay(15L)
                continue
            }
            offset += read
            if (offset < input.size) continue
            if (!hasMicrophoneSignal(input, 0, input.size)) {
                silentWindows++
                val currentlySilenced = silentWindows >= 30 && microphone.isSilenced()
                if (currentlySilenced) {
                    if (!reportedSilenced) {
                        reportedSilenced = true
                        vad.reset()
                        history.reset()
                        onSilenced?.invoke()
                    }
                    offset = 0
                    delay(250L)
                    continue
                } else if (reportedSilenced && !microphone.isSilenced()) {
                    reportedSilenced = false
                    silentWindows = 0
                    onResumed?.invoke()
                }
            } else {
                silentWindows = 0
                if (reportedSilenced) {
                    reportedSilenced = false
                    onResumed?.invoke()
                }
            }
            for (index in input.indices) window[index] = input[index] / 32768f
            history.append(window)
            vad.acceptWaveform(window)
            offset = 0
            if (!vad.empty()) {
                val segment = vad.front()
                vad.pop()
                // VAD can find the speech after its first phoneme, so preserve both edges for decoding.
                return history.read(segment.start - PRE_ROLL_SAMPLES, segment.start + segment.samples.size + POST_ROLL_SAMPLES)
            }
        }
        vad.flush()
        if (!vad.empty()) {
            val segment = vad.front()
            vad.pop()
            return history.read(segment.start - PRE_ROLL_SAMPLES, segment.start + segment.samples.size + POST_ROLL_SAMPLES)
        }
        return null
    }

    private fun discardBufferedAudio(microphone: VoiceMicrophone, maxSamples: Int = VOICE_SAMPLE_RATE * 2) {
        val scratch = ShortArray(VOICE_WINDOW_SAMPLES)
        var discarded = 0
        while (discarded < maxSamples) {
            val read = microphone.read(scratch, 0, minOf(scratch.size, maxSamples - discarded))
            check(read >= 0) { "마이크 입력을 읽을 수 없습니다." }
            if (read == 0) return
            discarded += read
        }
    }

    private suspend fun hasSpeech(samples: FloatArray): Boolean {
        if (samples.isEmpty()) return false
        val vad = createVad(0.6f, maxSpeech = 5f)
        try {
            val window = FloatArray(VOICE_WINDOW_SAMPLES)
            for (offset in samples.indices step VOICE_WINDOW_SAMPLES) {
                currentCoroutineContext().ensureActive()
                val end = minOf(offset + VOICE_WINDOW_SAMPLES, samples.size)
                samples.copyInto(window, startIndex = offset, endIndex = end)
                if (end - offset < VOICE_WINDOW_SAMPLES) window.fill(0f, fromIndex = end - offset)
                vad.acceptWaveform(window)
                if (!vad.empty()) return true
            }
            vad.flush()
            return !vad.empty()
        } finally {
            vad.release()
        }
    }

    private fun createVad(silence: Float, maxSpeech: Float): Vad = Vad(
        assetManager = assets,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "voice/silero_vad.onnx",
                minSilenceDuration = silence,
                minSpeechDuration = 0.2f,
                maxSpeechDuration = maxSpeech,
                windowSize = VOICE_WINDOW_SAMPLES
            ),
            sampleRate = VOICE_SAMPLE_RATE
        )
    )

    private fun createRecognizer(): OfflineRecognizer = OfflineRecognizer(
        assetManager = assets,
        config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = "voice/encoder.onnx",
                    decoder = "voice/decoder.onnx",
                    joiner = "voice/joiner.onnx"
                ),
                tokens = "voice/tokens.txt",
                numThreads = 2,
                modelingUnit = "cjkchar"
            )
        )
    )

    private fun decode(recognizer: OfflineRecognizer, samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, VOICE_SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    private companion object {
        val microphoneLock = Mutex()
        const val COMMAND_TIMEOUT_MS = 8_000L
        const val PRE_ROLL_SAMPLES = 8_800
        const val POST_ROLL_SAMPLES = 1_600
    }
}
