package com.dudufix.cockpit.domain.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal class VoiceMicrophone private constructor(
    private val recorder: AudioRecord,
    val isDefaultSource: Boolean
) {
    val sourceLabel: String get() = if (isDefaultSource) "기본 마이크" else "음성 인식"
    private val primed = ShortArray(VOICE_SAMPLE_RATE / 2)
    private var primedSize = 0
    private var primedOffset = 0

    fun read(buffer: ShortArray, offset: Int, length: Int): Int {
        if (primedOffset < primedSize) {
            val count = minOf(length, primedSize - primedOffset)
            primed.copyInto(buffer, offset, primedOffset, primedOffset + count)
            primedOffset += count
            return count
        }
        return recorder.read(buffer, offset, length, AudioRecord.READ_NON_BLOCKING)
    }

    fun isSilenced(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        runCatching { recorder.activeRecordingConfiguration?.isClientSilenced }.getOrNull() == true

    fun stop() {
        runCatching { recorder.stop() }
    }

    fun close() = recorder.release()

    // Keep the probe frames so switching from the probe to wake detection
    // does not drop the start of an utterance.
    private suspend fun prime(): Boolean {
        val deadline = SystemClock.elapsedRealtime() + PROBE_MILLIS
        while (primedSize < primed.size && SystemClock.elapsedRealtime() < deadline) {
            currentCoroutineContext().ensureActive()
            val count = recorder.read(
                primed, primedSize, minOf(VOICE_WINDOW_SAMPLES, primed.size - primedSize),
                AudioRecord.READ_NON_BLOCKING
            )
            check(count >= 0) { "마이크 입력을 읽을 수 없습니다. ($count)" }
            if (count == 0) {
                delay(15L)
                continue
            }
            primedSize += count
            if (hasMicrophoneSignal(primed, primedSize - count, count)) return true
        }
        return false
    }

    companion object {
        private const val PROBE_MILLIS = 500L
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val FORMAT = AudioFormat.ENCODING_PCM_16BIT

        suspend fun open(): VoiceMicrophone {
            val recognitionMic = tryOpen(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            if (recognitionMic != null) {
                var keepRecognition = false
                try {
                    val hasSignal = recognitionMic.prime()
                    keepRecognition = hasSignal || recognitionMic.isSilenced()
                    if (keepRecognition) return recognitionMic
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IllegalStateException) {
                    // Try the normal mic when the voice-recognition route cannot read.
                } finally {
                    if (!keepRecognition) recognitionMic.close()
                }
            }
            return tryOpen(MediaRecorder.AudioSource.MIC)
                ?: openSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        }

        private suspend fun tryOpen(source: Int): VoiceMicrophone? =
            try {
                openSource(source)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (denied: SecurityException) {
                throw denied
            } catch (_: RuntimeException) {
                null
            }

        @SuppressLint("MissingPermission") // Each entry point checks RECORD_AUDIO before opening.
        private suspend fun openSource(source: Int): VoiceMicrophone {
            val minBuffer = AudioRecord.getMinBufferSize(VOICE_SAMPLE_RATE, CHANNEL, FORMAT)
            check(minBuffer > 0) { "마이크에서 16kHz 녹음을 사용할 수 없습니다." }
            val recorder = AudioRecord(source, VOICE_SAMPLE_RATE, CHANNEL, FORMAT, maxOf(minBuffer, VOICE_SAMPLE_RATE * 4))
            try {
                check(recorder.state == AudioRecord.STATE_INITIALIZED) { "마이크를 열 수 없습니다." }
                currentCoroutineContext().ensureActive()
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "녹음을 시작할 수 없습니다." }
                return VoiceMicrophone(recorder, source == MediaRecorder.AudioSource.MIC)
            } catch (error: Throwable) {
                recorder.release()
                throw error
            }
        }
    }
}
