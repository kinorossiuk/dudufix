package com.dudufix.cockpit.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dudufix.cockpit.MainActivity
import com.dudufix.cockpit.R
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.domain.voice.KoreanVoiceRecognizer
import com.dudufix.cockpit.domain.voice.VoiceCommandExecutor
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class VoiceWakeStatus(
    val enabled: Boolean = false,
    val message: String = "호출어 대기 꺼짐",
    val isError: Boolean = false
)

internal suspend fun runVoiceWakeRetries(
    listen: suspend (onAudioRead: () -> Unit) -> Unit,
    shouldRetry: () -> Boolean,
    onFailure: () -> Unit,
    onRetry: () -> Unit,
    onExhausted: () -> Unit,
    wait: suspend (Long) -> Unit = { delay(it) }
) {
    val backoff = longArrayOf(1500L, 2500L, 4000L, 6000L)
    var attempt = 0
    while (shouldRetry()) {
        try {
            listen { attempt = 0 }
            return
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (denied: SecurityException) {
            throw denied
        } catch (_: Exception) {
            onFailure()
            if (!shouldRetry()) return
            val retryDelay = backoff.getOrNull(attempt)
            if (retryDelay == null) {
                onExhausted()
                return
            }
            attempt++
            onRetry()
            wait(retryDelay)
        }
    }
}

internal class VoiceWakeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { CockpitPreferences(this) }
    private val diagnostics by lazy { VoiceDiagnostics.forTrial(this) }
    private var worker: Job? = null
    @Volatile private var stopping = false
    @Volatile private var foreground = false
    @Volatile private var screenInteractive = true
    private var lastStartId = 0
    @Volatile private var transientFocusRequest: AudioFocusRequest? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    if (!foreground || stopping) return
                    diagnostics?.event(Event.SCREEN_OFF)
                    worker?.cancel()
                    publish("화면을 켜면 호출어 대기를 재개합니다.")
                }
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    if (foreground && !stopping) startListening()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        screenInteractive = getSystemService(PowerManager::class.java)?.isInteractive != false
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
        safeRegisterReceiver(screenReceiver, filter, exported = false)
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.voice_notification_title), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_DISABLE) prefs.setVoiceWakeEnabled(false)
        if (!prefs.isVoiceWakeEnabled()) {
            if (!foreground && intent?.action != ACTION_DISABLE) {
                runCatching { promoteToForeground("호출어 대기를 종료합니다.") }
            }
            state.value = VoiceWakeStatus()
            stopListening(startId)
            return START_NOT_STICKY
        }
        if (!hasMicrophonePermission(this)) {
            diagnostics?.event(Event.PERMISSION_DENIED)
            if (!foreground && intent?.action != ACTION_DISABLE) {
                runCatching { promoteToForeground("마이크 권한 확인 중") }
            }
            prefs.setVoiceWakeEnabled(false)
            state.value = VoiceWakeStatus(false, "마이크 권한을 허용해 주세요.", isError = true)
            stopListening(startId)
            return START_NOT_STICKY
        }
        stopping = false
        if (!foreground) {
            try {
                promoteToForeground("호출어 대기를 준비합니다.")
            } catch (_: RuntimeException) {
                diagnostics?.event(Event.SERVICE_BLOCKED)
                state.value = VoiceWakeStatus(
                    enabled = false,
                    message = "Dudufix 화면을 열어 호출어 대기를 다시 켜 주세요.",
                    isError = true
                )
                stopListening(startId)
                return START_NOT_STICKY
            }
        }
        startListening()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            START_NOT_STICKY
        } else {
            START_STICKY
        }
    }

    private fun promoteToForeground(initialMessage: String) {
        val microphoneType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(initialMessage), microphoneType)
        foreground = true
    }

    private fun startListening() {
        if (!foreground || stopping || worker != null) return
        if (!screenInteractive || getSystemService(PowerManager::class.java)?.isInteractive == false) {
            publish("화면을 켜면 호출어 대기를 재개합니다.")
            return
        }
        publish("호출어 대기를 준비합니다.")
        diagnostics?.event(Event.START)
        var taskRef: Job? = null
        val task = scope.launch(start = CoroutineStart.LAZY) {
            var wasCancelled = false
            try {
                val executor = VoiceCommandExecutor(this@VoiceWakeService, prefs)
                runVoiceWakeRetries(
                    shouldRetry = { !stopping && foreground },
                    onFailure = { abandonCommandAudioFocus() },
                    onRetry = {
                        diagnostics?.event(Event.RETRY)
                        publish("마이크 재연결을 시도하는 중입니다.")
                    },
                    onExhausted = {
                        diagnostics?.event(Event.RETRIES_EXHAUSTED)
                        stopTransiently("음성 호출을 시작할 수 없습니다. 마이크 연결을 확인해 주세요.")
                    },
                    listen = { onAudioRead ->
                        KoreanVoiceRecognizer(assets).listenForWakeWord(
                            diagnostics = diagnostics,
                            onStandby = {
                                abandonCommandAudioFocus()
                                publish("‘재미나이’ 호출 대기 중")
                            },
                            onAudioRead = onAudioRead,
                            onSilenced = {
                                publish("다른 앱이 마이크를 사용 중입니다. 종료 후 대기합니다.")
                            },
                            onWake = {
                                requestCommandAudioFocus()
                                publish("네, 말씀하세요.")
                                val started = playReadyTone()
                                diagnostics?.event(if (started) Event.CUE_STARTED else Event.CUE_FAILED)
                            },
                            onCommand = { command ->
                                val result = if (command != null) {
                                    try {
                                        withContext(Dispatchers.IO) {
                                            val outcome = executor.executeWithOutcome(command)
                                            diagnostics?.result(outcome)
                                            outcome.message
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (error: Exception) {
                                        diagnostics?.event(Event.COMMAND_ERROR)
                                        throw error
                                    }
                                } else {
                                    "명령을 듣지 못했습니다."
                                }
                                withContext(Dispatchers.Main.immediate) {
                                    try {
                                        publish("$result · 호출 대기 중")
                                    } finally {
                                        abandonCommandAudioFocus()
                                    }
                                }
                            }
                        )
                    }
                )
            } catch (cancelled: CancellationException) {
                wasCancelled = true
                throw cancelled
            } catch (_: SecurityException) {
                diagnostics?.event(Event.PERMISSION_DENIED)
                fail("마이크 권한을 허용해 주세요.")
            } catch (_: LinkageError) {
                diagnostics?.event(Event.LIBRARY_ERROR)
                fail("이 기기에서 음성 인식 라이브러리를 열 수 없습니다.")
            } finally {
                diagnostics?.event(Event.STOP)
                abandonCommandAudioFocus()
                if (worker === taskRef) worker = null
                val shouldRestart = wasCancelled && !stopping && foreground &&
                    screenInteractive && getSystemService(PowerManager::class.java)?.isInteractive != false
                if (shouldRestart) startListening()
            }
        }
        taskRef = task
        worker = task
        task.start()
    }

    private fun fail(message: String) {
        prefs.setVoiceWakeEnabled(false)
        state.value = VoiceWakeStatus(false, message, isError = true)
        stopListening()
    }

    private fun stopTransiently(message: String) {
        state.value = VoiceWakeStatus(false, message, isError = true)
        stopListening()
    }

    private fun requestCommandAudioFocus() {
        val audio = getSystemService(AudioManager::class.java) ?: return
        abandonCommandAudioFocus()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
        if (audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            transientFocusRequest = request
        }
    }

    private fun abandonCommandAudioFocus() {
        val request = transientFocusRequest ?: return
        transientFocusRequest = null
        getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(request)
    }

    private fun publish(message: String) {
        if (!foreground || stopping) return
        state.value = VoiceWakeStatus(true, message)
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(message))
    }

    private fun notification(message: String): Notification {
        val settings = PendingIntent.getActivity(this, NOTIFICATION_ID, Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_SETTINGS
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, NOTIFICATION_ID, Intent(this, VoiceWakeService::class.java).apply {
            action = ACTION_DISABLE
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cockpit_launcher)
            .setContentTitle(getString(R.string.voice_notification_title))
            .setContentText(message)
            .setContentIntent(settings)
            .addAction(0, "호출 대기 끄기", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun stopListening(startId: Int? = null) {
        stopping = true
        worker?.cancel()
        abandonCommandAudioFocus()
        if (foreground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
        }
        if (startId != null) {
            stopSelfResult(startId)
        } else if (lastStartId > 0) {
            stopSelfResult(lastStartId)
        } else {
            stopSelf()
        }
    }

    override fun onDestroy() {
        stopping = true
        foreground = false
        abandonCommandAudioFocus()
        runCatching { unregisterReceiver(screenReceiver) }
        scope.cancel()
        if (state.value.enabled) {
            state.value = VoiceWakeStatus()
        }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "dudufix_voice_wake"
        private const val NOTIFICATION_ID = 4203
        private const val ACTION_DISABLE = "com.dudufix.cockpit.action.DISABLE_VOICE_WAKE"
        private val state = MutableStateFlow(VoiceWakeStatus())
        val status = state.asStateFlow()

        fun setEnabled(context: Context, enabled: Boolean) {
            CockpitPreferences(context).setVoiceWakeEnabled(enabled)
            if (enabled) startIfEnabled(context) else {
                state.value = VoiceWakeStatus()
                context.stopService(Intent(context, VoiceWakeService::class.java))
            }
        }

        fun startIfEnabled(context: Context) {
            val preferences = CockpitPreferences(context)
            if (!preferences.isVoiceWakeEnabled()) return
            if (!hasMicrophonePermission(context)) {
                VoiceDiagnostics.forTrial(context)?.event(Event.PERMISSION_DENIED)
                preferences.setVoiceWakeEnabled(false)
                state.value = VoiceWakeStatus(false, "마이크 권한을 허용해 주세요.", isError = true)
                return
            }
            if (!state.value.enabled) state.value = VoiceWakeStatus(true, "호출어 대기를 준비합니다.")
            try {
                ContextCompat.startForegroundService(context, Intent(context, VoiceWakeService::class.java))
            } catch (_: RuntimeException) {
                VoiceDiagnostics.forTrial(context)?.event(Event.SERVICE_BLOCKED)
                state.value = VoiceWakeStatus(
                    enabled = false,
                    message = "Dudufix 화면을 열어 호출어 대기를 시작해 주세요.",
                    isError = true
                )
            }
        }

        private fun hasMicrophonePermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
}

internal suspend fun playReadyTone(): Boolean {
    val tone = runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45) }.getOrNull() ?: return false
    return try {
        val started = tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
        if (started) delay(150L)
        started
    } finally {
        tone.release()
    }
}
