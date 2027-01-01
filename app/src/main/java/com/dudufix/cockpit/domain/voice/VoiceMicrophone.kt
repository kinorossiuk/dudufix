package com.dudufix.cockpit.domain.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal enum class MicrophoneProbe(val keep: Boolean) {
    SIGNAL(true), SILENCED(true), QUIET(false), UNREADABLE(false)
}

/**
 * An open recorder returning digital silence may just be in a quiet cabin. Voice standby
 * compares the default input in this case. Prefer a live default input, but keep the
 * speech route on a tie. Some Android 10 devices mute the default input on Home.
 * Never switch inputs in response to Android silencing a client.
 */
internal suspend fun <T : Closeable> selectVoiceMicrophone(
    compareQuietInputs: Boolean,
    openRecognition: suspend () -> T?,
    openDefault: suspend () -> T?,
    probe: suspend (T) -> MicrophoneProbe
): T {
    suspend fun checkInput(input: T): MicrophoneProbe {
        var keep = false
        try {
            val result = probe(input)
            keep = result.keep
            return result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            return MicrophoneProbe.UNREADABLE
        } finally {
            if (!keep) input.close()
        }
    }

    val first = openRecognition()?.let { input ->
        val result = checkInput(input)
        if (result.keep) return input
        result
    }

    val fallback = openDefault()
    if (fallback != null) {
        if (!compareQuietInputs || first != MicrophoneProbe.QUIET) return fallback
        if (checkInput(fallback).keep) return fallback
    }
    // Release each probe before opening another recorder. A previously viable route
    // can disappear between probes, e.g. when a USB microphone is disconnected.
    return openRecognition() ?: (if (fallback != null) openDefault() else null)
        ?: error("마이크를 열 수 없습니다.")
}

internal class VoiceMicrophone private constructor(
    private val recorder: AudioRecord,
    val isDefaultSource: Boolean
) : Closeable {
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

    override fun close() = recorder.release()

    // Keep the probe frames so switching from the probe to wake detection
    // does not drop the start of an utterance.
    private suspend fun prime(): MicrophoneProbe {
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
            if (hasMicrophoneSignal(primed, primedSize - count, count)) return MicrophoneProbe.SIGNAL
        }
        return when {
            isSilenced() -> MicrophoneProbe.SILENCED
            primedSize >= VOICE_WINDOW_SAMPLES -> MicrophoneProbe.QUIET
            else -> MicrophoneProbe.UNREADABLE
        }
    }

    companion object {
        private const val PROBE_MILLIS = 500L
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val FORMAT = AudioFormat.ENCODING_PCM_16BIT

        suspend fun open(compareQuietInputs: Boolean): VoiceMicrophone = selectVoiceMicrophone(
            compareQuietInputs = compareQuietInputs,
            openRecognition = { tryOpen(MediaRecorder.AudioSource.VOICE_RECOGNITION) },
            openDefault = { tryOpen(MediaRecorder.AudioSource.MIC) },
            probe = { it.prime() }
        )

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
