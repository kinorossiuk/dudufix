package com.dudufix.cockpit.service

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.service.notification.NotificationListenerService
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.domain.voice.VoiceCommand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * NotificationListenerService enabling MediaSessionManager access for live YouTube Music control
 * on the left cockpit pane without root.
 *
 * Only the listener state and the voice-command transport are used; the app
 * has no media widget that would justify keeping a cached controller and a
 * duplicated playback state machine.
 */
class MediaSessionNotificationService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        _listenerEnabled.value = activeSessions(this) != null
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        _listenerEnabled.value = false
    }

    override fun onDestroy() {
        _listenerEnabled.value = false
        super.onDestroy()
    }

    companion object {
        private val _listenerEnabled = MutableStateFlow(false)
        val listenerEnabled: StateFlow<Boolean> = _listenerEnabled.asStateFlow()

        private fun activeSessions(context: Context): List<MediaController>? {
            val mgr = context.getSystemService(MediaSessionManager::class.java) ?: return null
            val comp = ComponentName(context, MediaSessionNotificationService::class.java)
            return runCatching { mgr.getActiveSessions(comp) }.getOrNull()
        }

        internal fun youTubeMusic(context: Context): MediaController? =
            activeSessions(context)?.firstOrNull {
                it.packageName == CockpitConfig.DEFAULT_LEFT_PACKAGE || it.packageName == CockpitConfig.ALT_LEFT_PACKAGE
            }

        internal fun requestYouTubeMusic(context: Context, command: VoiceCommand.Music): Boolean {
            val controller = youTubeMusic(context) ?: return false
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
