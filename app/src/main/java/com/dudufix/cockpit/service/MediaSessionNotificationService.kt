package com.dudufix.cockpit.service

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.domain.voice.VoiceCommand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ActiveMediaInfo(
    val packageName: String = "",
    val title: String = "재생 중인 음악 없음",
    val artist: String = "YouTube Music을 실행해 주세요",
    val isPlaying: Boolean = false,
    val hasActiveSession: Boolean = false
)

/**
 * NotificationListenerService enabling MediaSessionManager access for live YouTube Music control
 * on the left cockpit pane without root.
 */
class MediaSessionNotificationService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        _listenerEnabled.value = true
        refreshActiveSessions(this)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        _listenerEnabled.value = false
    }

    companion object {
        private val _listenerEnabled = MutableStateFlow(false)
        val listenerEnabled: StateFlow<Boolean> = _listenerEnabled.asStateFlow()

        private val _mediaInfo = MutableStateFlow(ActiveMediaInfo())
        val mediaInfo: StateFlow<ActiveMediaInfo> = _mediaInfo.asStateFlow()

        @Volatile
        private var currentController: MediaController? = null

        private fun activeSessions(context: Context): List<MediaController>? {
            val mgr = context.getSystemService(MediaSessionManager::class.java) ?: return null
            val comp = ComponentName(context, MediaSessionNotificationService::class.java)
            return runCatching { mgr.getActiveSessions(comp) }.getOrNull()
        }

        fun refreshActiveSessions(context: Context) {
            val controllers = activeSessions(context)
            if (controllers == null) {
                _listenerEnabled.value = false
                currentController = null
                _mediaInfo.value = ActiveMediaInfo()
                return
            }
            _listenerEnabled.value = true

            val preferred = controllers.firstOrNull {
                it.packageName.contains("youtube.music")
            } ?: controllers.firstOrNull()

            currentController = preferred
            if (preferred == null) {
                _mediaInfo.value = ActiveMediaInfo()
                return
            }
            val meta = preferred.metadata
            val state = preferred.playbackState
            _mediaInfo.value = ActiveMediaInfo(
                packageName = preferred.packageName,
                title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "YouTube Music",
                artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "미디어 연결됨",
                isPlaying = state?.state == PlaybackState.STATE_PLAYING,
                hasActiveSession = true
            )
        }

        fun togglePlayPause() {
            val ctrl = currentController ?: return
            if (_mediaInfo.value.isPlaying) {
                ctrl.transportControls.pause()
            } else {
                ctrl.transportControls.play()
            }
        }

        fun skipNext() {
            currentController?.transportControls?.skipToNext()
        }

        fun skipPrevious() {
            currentController?.transportControls?.skipToPrevious()
        }

        internal fun requestYouTubeMusic(context: Context, command: VoiceCommand.Music): Boolean {
            val controllers = activeSessions(context) ?: return false
            val controller = controllers.firstOrNull {
                it.packageName == CockpitConfig.DEFAULT_LEFT_PACKAGE || it.packageName == CockpitConfig.ALT_LEFT_PACKAGE
            } ?: return false
            return runCatching {
                val controls = controller.transportControls
                when (command) {
                    VoiceCommand.Music.PLAY -> controls.play()
                    VoiceCommand.Music.PAUSE -> controls.pause()
                    VoiceCommand.Music.NEXT -> controls.skipToNext()
                    VoiceCommand.Music.PREVIOUS -> controls.skipToPrevious()
                }
            }.isSuccess
        }
    }
}
