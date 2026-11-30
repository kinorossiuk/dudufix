package com.dudufix.cockpit.domain.voice

import android.annotation.SuppressLint
import android.content.res.AssetManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class KoreanVoiceRecognizer(private val assets: AssetManager) {
    private val recognizerLock = Mutex()
    private var cachedRecognizer: OfflineRecognizer? = null
    private var closed = false

    suspend fun listen(
        isComplete: () -> Boolean,
        onListening: () -> Unit,
        onDecoding: () -> Unit
    ): String? =
        withContext(Dispatchers.IO) {
            val samples = record(isComplete, onListening) ?: return@withContext null
            ensureActive()
            withContext(Dispatchers.Main) { onDecoding() }
            if (!hasSpeech(samples)) return@withContext ""
            decodeWithCachedRecognizer(samples)
        }

    suspend fun close() {
        recognizerLock.withLock {
            closed = true
            cachedRecognizer?.release()
            cachedRecognizer = null
        }
    }

    private suspend fun decodeWithCachedRecognizer(samples: FloatArray): String = recognizerLock.withLock {
        if (closed) throw CancellationException("음성 인식기가 종료되었습니다.")
        val recognizer = cachedRecognizer ?: createRecognizer().also { cachedRecognizer = it }
        decode(recognizer, samples)
    }

    private suspend fun record(isComplete: () -> Boolean, onListening: () -> Unit): FloatArray? =
        withMicrophone { microphone ->
            withContext(Dispatchers.Main) { onListening() }
            captureCommandAudio(
                isComplete = isComplete,
                elapsedMillis = SystemClock::elapsedRealtime,
                onStopRecording = { runCatching { microphone.stop() } }
            ) { frames, offset, length ->
                microphone.read(frames, offset, length, AudioRecord.READ_NON_BLOCKING)
            }
        }

    suspend fun listenForWakeWord(
        onStandby: () -> Unit,
        onWake: suspend () -> Unit,
        onCommand: (VoiceCommand?) -> Unit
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
                            val segment = nextSpeech(microphone, standbyVad, history) ?: break
                            if (segment.size > VOICE_SAMPLE_RATE * 5 / 2) continue
                            if (!VoiceCommand.isWakeWord(decodeWithCachedRecognizer(segment))) continue
                            ensureActive()
                            // Drain the wake-word tail *before* the ready tone.
                            // Discarding after the prompt also dropped the first
                            // syllable when the driver answered immediately; the
                            // 120 ms tone is shorter than the VAD minimum speech
                            // duration, so it does not open a command segment.
                            discardBufferedAudio(microphone)
                            withContext(Dispatchers.Main) { onWake() }
                            val deadline = SystemClock.elapsedRealtime() + COMMAND_TIMEOUT_MS
                            val samples = nextSpeech(microphone, commandVad, history, deadline)
                            val spoken = samples?.let { decodeWithCachedRecognizer(it) }
                            val command = spoken?.let { VoiceCommand.parse(it) }?.takeUnless { it == VoiceCommand.Wake }
                            withContext(Dispatchers.Main) { onCommand(command) }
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

    private suspend fun <T> withMicrophone(block: suspend (AudioRecord) -> T): T = microphoneLock.withLock {
        val microphone = openMicrophone()
        try {
            block(microphone)
        } finally {
            microphone.release()
        }
    }

    @SuppressLint("MissingPermission") // Both the settings entry and the voice service check RECORD_AUDIO.
    private suspend fun openMicrophone(): AudioRecord {
        val minimumBuffer = AudioRecord.getMinBufferSize(VOICE_SAMPLE_RATE, CHANNEL, FORMAT)
        check(minimumBuffer > 0) { "마이크가 16kHz 녹음을 지원하지 않습니다." }
        val microphone = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            VOICE_SAMPLE_RATE, CHANNEL, FORMAT, maxOf(minimumBuffer, VOICE_SAMPLE_RATE * 4)
        )
        try {
            check(microphone.state == AudioRecord.STATE_INITIALIZED) { "마이크를 열 수 없습니다." }
            currentCoroutineContext().ensureActive()
            microphone.startRecording()
            check(microphone.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "녹음을 시작할 수 없습니다." }
            return microphone
        } catch (error: Throwable) {
            microphone.release()
            throw error
        }
    }

    private suspend fun nextSpeech(
        microphone: AudioRecord,
        vad: Vad,
        history: VoiceAudioHistory,
        deadline: Long = Long.MAX_VALUE
    ): FloatArray? {
        vad.reset()
        history.reset()
        val input = ShortArray(VOICE_WINDOW_SAMPLES)
        val window = FloatArray(VOICE_WINDOW_SAMPLES)
        var offset = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            currentCoroutineContext().ensureActive()
            val read = microphone.read(input, offset, input.size - offset, AudioRecord.READ_NON_BLOCKING)
            check(read >= 0) { "마이크 입력을 읽을 수 없습니다." }
            if (read == 0) {
                delay(15L)
                continue
            }
            offset += read
            if (offset < input.size) continue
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

    private fun discardBufferedAudio(microphone: AudioRecord) {
        val scratch = ShortArray(VOICE_WINDOW_SAMPLES)
        repeat(VOICE_SAMPLE_RATE * 2 / VOICE_WINDOW_SAMPLES) {
            val read = microphone.read(scratch, 0, scratch.size, AudioRecord.READ_NON_BLOCKING)
            check(read >= 0) { "마이크 입력을 읽을 수 없습니다." }
            if (read == 0) return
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
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }
}
