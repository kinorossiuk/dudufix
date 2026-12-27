package com.dudufix.cockpit.domain.voice

import android.content.res.AssetManager
import android.os.SystemClock
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// SentencePiece tokens from the packaged Korean Zipformer. Keep numbers and destinations unbiased.
internal const val WAKE_HINT = "▁ 픽 스 야"
internal const val COMMAND_HINTS = "▁다음 ▁ 곡/▁이 전 ▁ 곡/▁음악 ▁ 멈 춰/▁일 시 ▁정 지/" +
    "▁음악 ▁재 생/▁볼 륨 ▁올려/▁볼 륨 ▁내려/▁미 디 어 ▁볼 륨"

/** One bounded intensity for the live command meter. Never keep or publish sample data. */
internal fun commandInputLevel(window: FloatArray): Int {
    if (window.isEmpty()) return 0
    var energy = 0.0
    for (v in window) energy += v * v
    if (energy <= 0 || !energy.isFinite()) return 0
    // Map -60..-12 dBFS to 0..100 for quiet and close microphones alike.
    return ((10.0 * log10(energy / window.size) + 60) * (100.0 / 48)).roundToInt().coerceIn(0, 100)
}

internal sealed interface VoiceTestResult {
    data object InputSilenced : VoiceTestResult
    data object NoMicrophoneSignal : VoiceTestResult
    data object TimedOut : VoiceTestResult
    data object NoRecognizedSpeech : VoiceTestResult
    data class Recognized(val text: String) : VoiceTestResult
}

internal class VoiceWakeAudioStability {
    private var samples = 0
    private var confirmed = false

    fun onRead(count: Int, silenced: Boolean): Boolean {
        if (confirmed) return false
        if (silenced) {
            samples = 0
            return false
        }
        samples += count
        if (samples < VOICE_SAMPLE_RATE) return false
        confirmed = true
        return true
    }
}

/** Only the new recording made after the cue can produce an action. */
internal suspend fun listenAfterWake(
    playCue: suspend () -> Unit,
    readOneCommand: suspend () -> String?,
    diagnostics: VoiceDiagnostics? = null,
    onMiss: (Event) -> Unit = {}
): VoiceCommand? {
    currentCoroutineContext().ensureActive()
    playCue()
    currentCoroutineContext().ensureActive()
    val text = readOneCommand()
    currentCoroutineContext().ensureActive()
    val command = text?.let { VoiceCommand.parse(it) }
    val miss = when {
        text == null -> Event.NO_SPEECH
        text.isBlank() -> Event.EMPTY_DECODE
        command == VoiceCommand.Wake -> Event.REPEATED_WAKE
        command == null -> Event.UNKNOWN_COMMAND
        else -> null
    }
    if (miss != null) {
        diagnostics?.event(miss)
        onMiss(miss)
        return null
    }
    diagnostics?.command(checkNotNull(command))
    return command
}

internal class KoreanVoiceRecognizer(private val assets: AssetManager) {
    private data class RecordedAudio(val samples: FloatArray?, val inputDetected: Boolean, val silenced: Boolean)

    private enum class Mode(val decoding: String) {
        MANUAL("greedy_search"), VERIFY_WAKE("modified_beam_search"), COMMAND("modified_beam_search")
    }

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

    private suspend fun decodeWithCachedRecognizer(
        samples: FloatArray,
        requestedMode: Mode = Mode.MANUAL
    ): String = recognizerLock.withLock {
        if (closed) throw CancellationException("음성 인식기가 종료되었습니다.")
        val mode = if (BuildConfig.VOICE_TRIAL) requestedMode else Mode.MANUAL
        if (cachedRecognizer?.config?.decodingMethod != mode.decoding) {
            cachedRecognizer?.release()
            cachedRecognizer = null
        }
        val recognizer = cachedRecognizer ?: createRecognizer(mode).also { cachedRecognizer = it }
        decode(recognizer, samples, mode)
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
        diagnostics: VoiceDiagnostics?,
        onStandby: () -> Unit,
        onVerifying: (Boolean) -> Unit,
        onSilenced: () -> Unit = {},
        onAudioRead: () -> Unit = {},
        onWake: suspend () -> Unit,
        onListening: () -> Unit,
        onLevel: (Int) -> Unit,
        onProcessing: () -> Unit,
        onCommand: suspend (VoiceCommand?, Event?) -> Unit
    ) = withContext(Dispatchers.IO) {
        recognizerLock.withLock {
            if (closed) throw CancellationException("음성 인식기가 종료되었습니다.")
            if (!BuildConfig.VOICE_TRIAL && cachedRecognizer == null) cachedRecognizer = createRecognizer(Mode.MANUAL)
        }
        try {
            StandbyDetector(assets, diagnostics).use { wake ->
                val commandVad = createVoiceVad(assets, COMMAND_SILENCE_SECONDS, maxSpeech = 20f)
                try {
                    withMicrophone { microphone ->
                        diagnostics?.event(if (microphone.isDefaultSource) Event.MIC_DEFAULT else Event.MIC_RECOGNITION)
                        val history = VoiceAudioHistory(VOICE_SAMPLE_RATE * 24)
                        val stability = VoiceWakeAudioStability()
                        var confirmedRead = false
                        var firstWake = true
                        withContext(Dispatchers.Main) { onStandby() }
                        while (isActive) {
                            wake.reset()
                            val detected = readUntil(
                                microphone,
                                reset = wake::reset,
                                accept = { window ->
                                    when (val decision = wake.accept(window)) {
                                        WakeDecision.Wait -> false
                                        WakeDecision.Accept -> true
                                        is WakeDecision.Verify -> {
                                            // In Stable every short utterance reaches this branch. Only the
                                            // keyword detector has evidence for showing a pending candidate.
                                            if (BuildConfig.VOICE_TRIAL) withContext(Dispatchers.Main) { onVerifying(true) }
                                            val text = decodeWithCachedRecognizer(decision.samples, Mode.VERIFY_WAKE)
                                            ensureActive()
                                            val matched = VoiceCommand.isWakeWord(text)
                                            diagnostics?.verification(matched, text.isBlank())
                                            if (!matched && BuildConfig.VOICE_TRIAL) {
                                                withContext(Dispatchers.Main) { onVerifying(false) }
                                            }
                                            matched
                                        }
                                    }
                                },
                                onSilenced = {
                                    diagnostics?.event(Event.MIC_SILENCED)
                                    withContext(Dispatchers.Main) { onSilenced() }
                                },
                                onResumed = {
                                    diagnostics?.event(Event.MIC_RESUMED)
                                    withContext(Dispatchers.Main) { onStandby() }
                                },
                                onAudioRead = { count ->
                                    if (!confirmedRead && stability.onRead(count, microphone.isSilenced())) {
                                        confirmedRead = true
                                        withContext(Dispatchers.Main) { onAudioRead() }
                                    }
                                }
                            )
                            if (!detected) break
                            ensureActive()
                            if (BuildConfig.VOICE_TRIAL && firstWake) {
                                // Load once, in parallel with the first prompt and capture. Quiet standby
                                // needs only the small detector. The same mutex protects decode and close.
                                firstWake = false
                                launch(Dispatchers.Default) {
                                    recognizerLock.withLock {
                                        if (!closed && cachedRecognizer == null) cachedRecognizer = createRecognizer(Mode.COMMAND)
                                    }
                                }
                            }
                            discardBufferedAudio(microphone)
                            var miss: Event? = null
                            val command = listenAfterWake(
                                diagnostics = diagnostics,
                                onMiss = { miss = it },
                                playCue = { withContext(Dispatchers.Main) { onWake() } },
                                readOneCommand = {
                                    // Keep the tone out of the new command's pre-roll.
                                    discardBufferedAudio(microphone, maxSamples = VOICE_SAMPLE_RATE / 2)
                                    withContext(Dispatchers.Main) { onListening() }
                                    nextCommand(microphone, commandVad, history, diagnostics, onSilenced, onListening, onLevel)?.let {
                                        withContext(Dispatchers.Main) { onProcessing() }
                                        decodeWithCachedRecognizer(it, Mode.COMMAND)
                                    }
                                }
                            )
                            onCommand(command, miss)
                            discardBufferedAudio(microphone)
                        }
                    }
                } finally {
                    commandVad.release()
                }
            }
        } finally {
            diagnostics?.interruptTurn()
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

    private suspend fun nextCommand(
        microphone: VoiceMicrophone,
        vad: Vad,
        history: VoiceAudioHistory,
        diagnostics: VoiceDiagnostics?,
        onSilenced: () -> Unit,
        onResumed: () -> Unit,
        onLevel: (Int) -> Unit
    ): FloatArray? {
        fun reset() {
            vad.reset()
            history.reset()
        }
        reset()
        var frames = 0
        var peak = 0
        val complete = readUntil(
            microphone,
            deadline = SystemClock.elapsedRealtime() + COMMAND_TIMEOUT_MS,
            reset = ::reset,
            onSilenced = {
                diagnostics?.event(Event.MIC_SILENCED)
                withContext(Dispatchers.Main) { onSilenced() }
            },
            onResumed = {
                diagnostics?.event(Event.MIC_RESUMED)
                withContext(Dispatchers.Main) { onResumed() }
            },
            accept = { window ->
                peak = maxOf(peak, commandInputLevel(window))
                if (++frames % 3 == 0) {
                    onLevel(peak)
                    peak = 0
                }
                history.append(window)
                vad.acceptWaveform(window)
                !vad.empty()
            }
        )
        if (!complete) vad.flush()
        if (vad.empty()) return null
        val segment = vad.front()
        vad.pop()
        // VAD can find the speech after its first phoneme, so preserve both edges.
        return history.readSpeech(segment.start, segment.samples.size)
    }

    private suspend fun readUntil(
        microphone: VoiceMicrophone,
        reset: () -> Unit,
        accept: suspend (FloatArray) -> Boolean,
        deadline: Long = Long.MAX_VALUE,
        onSilenced: (suspend () -> Unit)? = null,
        onResumed: (suspend () -> Unit)? = null,
        onAudioRead: (suspend (Int) -> Unit)? = null
    ): Boolean {
        val input = ShortArray(VOICE_WINDOW_SAMPLES)
        val window = FloatArray(VOICE_WINDOW_SAMPLES)
        var offset = 0
        var silentWindows = 0
        var reportedSilenced = false
        while (SystemClock.elapsedRealtime() < deadline) {
            currentCoroutineContext().ensureActive()
            val read = microphone.read(input, offset, input.size - offset)
            check(read >= 0) { "마이크 입력을 읽을 수 없습니다." }
            onAudioRead?.invoke(read)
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
                        reset()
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
            offset = 0
            if (accept(window)) return true
        }
        return false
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
        val vad = createVoiceVad(assets, 0.6f, maxSpeech = 5f)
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

    private fun createRecognizer(mode: Mode): OfflineRecognizer = OfflineRecognizer(
        assetManager = assets,
        config = OfflineRecognizerConfig(
            decodingMethod = mode.decoding,
            maxActivePaths = if (mode == Mode.MANUAL) 4 else 8,
            hotwordsScore = 2f,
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

    private fun decode(recognizer: OfflineRecognizer, samples: FloatArray, mode: Mode): String {
        val stream = when (mode) {
            Mode.MANUAL -> recognizer.createStream()
            Mode.VERIFY_WAKE -> recognizer.createStream(WAKE_HINT)
            Mode.COMMAND -> recognizer.createStream(COMMAND_HINTS)
        }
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
        // End input 28 whole 32 ms frames earlier than 1.8 s, keeping the same VAD end offset.
        const val COMMAND_SILENCE_SECONDS = 0.904f
    }
}

internal fun createVoiceVad(assets: AssetManager, silence: Float, maxSpeech: Float): Vad = Vad(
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
