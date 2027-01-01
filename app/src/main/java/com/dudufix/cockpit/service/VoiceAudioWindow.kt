package com.dudufix.cockpit.service

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.PlaybackState
import com.dudufix.cockpit.domain.voice.VoiceCommand

/** Only the player that continued through focus loss and was paused by us can be resumed. */
internal class CommandPlayback<T> {
    private var original: T? = null
    private var paused: T? = null
    val pausedByUs get() = paused != null

    fun begin(playing: T?) {
        original = playing
        paused = null
    }

    fun silenceIfNeeded(playing: T?, pause: () -> Boolean) {
        val expected = original ?: return
        original = null
        if (playing == expected && pause()) paused = expected
    }

    fun finish(command: VoiceCommand?, stillPaused: T?): Boolean {
        val ours = paused
        paused = null
        original = null
        return ours != null && ours == stillPaused &&
            command != VoiceCommand.Music.PLAY && command != VoiceCommand.Music.PAUSE
    }
}

/** Main thread only. Never change stream volume or pause anything in wake-word standby. */
internal class VoiceAudioWindow(context: Context) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val playback = CommandPlayback<android.media.session.MediaSession.Token>()
    private var request: AudioFocusRequest? = null
    private var focused = false

    private fun player(state: Int): MediaController? = runCatching {
        MediaSessionNotificationService.youTubeMusic(app)?.takeIf { it.playbackState?.state == state }
    }.getOrNull()

    fun begin(): Boolean {
        if (request != null) return focused
        focused = false
        val manager = audio ?: return false
        val before = player(PlaybackState.STATE_PLAYING)?.sessionToken
        fun requestFocus(gain: Int): AudioFocusRequest? {
            lateinit var focus: AudioFocusRequest
            focus = AudioFocusRequest.Builder(gain)
                .setAudioAttributes(voiceCueAttributes())
                .setOnAudioFocusChangeListener { change ->
                    if (request === focus) focused = change > 0
                }
                .build()
            val granted = runCatching { manager.requestAudioFocus(focus) }.getOrNull()
            return focus.takeIf { granted == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }
        }
        if (manager.mode != AudioManager.MODE_NORMAL) return false
        val focus = requestFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            ?: requestFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            ?: return false
        request = focus
        focused = true
        // A manual wake test can open a second input window for its one command.
        if (!playback.pausedByUs) playback.begin(before)
        return true
    }

    fun ensureQuiet() {
        if (request == null || !focused) return
        val current = player(PlaybackState.STATE_PLAYING) ?: return
        playback.silenceIfNeeded(current.sessionToken) {
            runCatching { current.transportControls.pause() }.isSuccess
        }
    }

    /** Never keep navigation or a cooperative player waiting for the offline decoder. */
    fun finishInput() {
        val focus = request ?: return
        request = null
        runCatching { audio?.abandonAudioFocusRequest(focus) }
    }

    fun end(command: VoiceCommand? = null, allowResume: Boolean = true) {
        // For a player that ignored focus, wait until we know if the user requested pause.
        val paused = if (playback.pausedByUs && allowResume && focused &&
            runCatching { audio?.mode == AudioManager.MODE_NORMAL }.getOrDefault(false)
        ) player(PlaybackState.STATE_PAUSED) else null
        val resume = playback.finish(command, paused?.sessionToken)
        focused = false
        finishInput()
        if (resume && paused != null) runCatching { paused.transportControls.play() }
    }
}
