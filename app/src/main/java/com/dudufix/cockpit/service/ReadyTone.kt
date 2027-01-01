package com.dudufix.cockpit.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.os.SystemClock
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// Use the same output policy for the transient focus request and the actual cue.
internal fun voiceCueAttributes(): AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()

internal object ReadyTone {
    const val RATE = 48_000
    private const val MS = RATE / 1000
    private const val PULSE = 135 * MS
    private const val FADE = 8 * MS

    // Leave time for a cold media route to open. Fade both ends to avoid clicks.
    val samples by lazy {
        val pcm = ShortArray(560 * MS)
        fun pulse(startMs: Int, frequency: Int) {
            for (i in 0 until PULSE) {
                val gain = min(FADE, min(i, PULSE - 1 - i)).toDouble() / FADE
                pcm[startMs * MS + i] = (14_000 * gain * sin(2 * PI * frequency * i / RATE)).toInt().toShort()
            }
        }
        pulse(100, 880)
        pulse(330, 1170)
        pcm
    }
}

internal fun cueBlockReason(muted: Boolean, normalMode: Boolean, hasFocus: Boolean): Event? = when {
    muted -> Event.CUE_MUTED
    !normalMode -> Event.CUE_BUSY
    !hasFocus -> Event.CUE_NO_FOCUS
    else -> null
}

internal suspend fun playReadyTone(context: Context, hasFocus: Boolean): Event = playVoiceAudio(context, hasFocus) {
    playPcm(ReadyTone.samples, ReadyTone.RATE) ?: legacyTone()
}

// A fixed Korean prompt works offline even when the head unit has no Korean TTS voice installed.
internal suspend fun playVolumePrompt(context: Context, hasFocus: Boolean): Event = playVoiceAudio(context, hasFocus) {
    val bytes = context.assets.open("voice/volume-question.pcm").use { it.readBytes() }
    val samples = ShortArray(bytes.size / 2)
    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
    playPcm(samples, 16_000) ?: Event.CUE_FAILED
}

private suspend fun playVoiceAudio(
    context: Context,
    hasFocus: Boolean,
    play: suspend () -> Event
): Event = withContext(Dispatchers.IO) {
    val audio = context.getSystemService(AudioManager::class.java) ?: return@withContext Event.CUE_FAILED
    val stream = AudioManager.STREAM_MUSIC
    try {
        val muted = audio.isStreamMute(stream) || audio.getStreamVolume(stream) == 0
        cueBlockReason(muted, audio.mode == AudioManager.MODE_NORMAL, hasFocus)?.let { return@withContext it }
        play()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Event.CUE_FAILED
    }
}

// Only retry on the legacy route if the track could not start. Never double-play a partial cue.
private suspend fun playPcm(pcm: ShortArray, rate: Int): Event? {
    var track: AudioTrack? = null
    var started = false
    try {
        val output = AudioTrack.Builder()
            .setAudioAttributes(voiceCueAttributes())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        track = output
        if (output.write(pcm, 0, pcm.size) != pcm.size) return null
        output.play()
        started = true
        val deadline = SystemClock.elapsedRealtime() + pcm.size * 1000L / rate + 800L
        while (output.playbackHeadPosition < pcm.size) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                return if (output.playbackHeadPosition == 0) null else Event.CUE_FAILED
            }
            delay(20L)
        }
        return Event.CUE_PLAYED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        return if (started) Event.CUE_FAILED else null
    } finally {
        track?.release()
    }
}

private suspend fun legacyTone(): Event {
    val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 75)
    return try {
        if (!tone.startTone(ToneGenerator.TONE_PROP_ACK, 320)) return Event.CUE_FAILED
        delay(380L)
        Event.CUE_STARTED
    } finally {
        tone.release()
    }
}
