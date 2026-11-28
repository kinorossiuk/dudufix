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

internal data class VoiceWakeStatus(val enabled: Boolean = false, val message: String = "호출어 대기 꺼짐")

internal class VoiceWakeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { CockpitPreferences(this) }
    private var worker: Job? = null
    private var stopping = false
    private var foreground = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    worker?.cancel()
                    publish("화면을 켜면 호출어 대기를 재개합니다.")
                }
                Intent.ACTION_SCREEN_ON -> startListening()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
        safeRegisterReceiver(screenReceiver, filter, exported = false)
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Dudufix 음성 호출", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISABLE) prefs.setVoiceWakeEnabled(false)
        if (!prefs.isVoiceWakeEnabled()) {
            state.value = VoiceWakeStatus()
            stopListening()
            return START_NOT_STICKY
        }
        if (!hasMicrophonePermission(this)) {
            prefs.setVoiceWakeEnabled(false)
            state.value = VoiceWakeStatus(false, "마이크 권한을 허용해 주세요.")
            stopListening()
            return START_NOT_STICKY
        }
        if (!foreground) {
            try {
                val microphoneType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else 0
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification("호출어 대기를 준비합니다."), microphoneType)
                foreground = true
            } catch (_: RuntimeException) {
                prefs.setVoiceWakeEnabled(false)
                state.value = VoiceWakeStatus(false, "Dudufix 화면을 열어 호출어 대기를 다시 켜 주세요.")
                stopListening()
                return START_NOT_STICKY
            }
        }
        startListening()
        return START_STICKY
    }

    private fun startListening() {
        if (!foreground || stopping || worker != null) return
        if (getSystemService(PowerManager::class.java)?.isInteractive == false) {
            publish("화면을 켜면 호출어 대기를 재개합니다.")
            return
        }
        publish("호출어 대기를 준비합니다.")
        val task = scope.launch(start = CoroutineStart.LAZY) {
            var restart = false
            try {
                val executor = VoiceCommandExecutor(this@VoiceWakeService, prefs)
                KoreanVoiceRecognizer(assets).listenForWakeWord(
                    onStandby = { publish("‘재미나이’ 호출 대기 중") },
                    onWake = {
                        publish("네, 말씀하세요.")
                        playReadyTone()
                        delay(60L)
                    },
                    onCommand = { command ->
                        val result = command?.let(executor::execute) ?: "명령을 듣지 못했습니다."
                        publish("$result · 호출 대기 중")
                    }
                )
            } catch (cancelled: CancellationException) {
                restart = !stopping && getSystemService(PowerManager::class.java)?.isInteractive == true
                throw cancelled
            } catch (_: SecurityException) {
                fail("마이크 권한을 허용해 주세요.")
            } catch (_: LinkageError) {
                fail("이 기기에서 음성 인식 라이브러리를 열 수 없습니다.")
            } catch (_: Exception) {
                fail("음성 호출을 시작할 수 없습니다. 마이크 연결을 확인해 주세요.")
            } finally {
                worker = null
                if (restart) startListening()
            }
        }
        worker = task
        task.start()
    }

    private fun fail(message: String) {
        prefs.setVoiceWakeEnabled(false)
        state.value = VoiceWakeStatus(false, message)
        stopListening()
    }

    private fun publish(message: String) {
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
            .setContentTitle("Dudufix 음성 호출")
            .setContentText(message)
            .setContentIntent(settings)
            .addAction(0, "호출 대기 끄기", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun stopListening() {
        stopping = true
        worker?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopping = true
        runCatching { unregisterReceiver(screenReceiver) }
        scope.cancel()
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
                preferences.setVoiceWakeEnabled(false)
                state.value = VoiceWakeStatus(false, "마이크 권한을 허용해 주세요.")
                return
            }
            if (!state.value.enabled) state.value = VoiceWakeStatus(true, "호출어 대기를 준비합니다.")
            try {
                ContextCompat.startForegroundService(context, Intent(context, VoiceWakeService::class.java))
            } catch (_: RuntimeException) {
                preferences.setVoiceWakeEnabled(false)
                state.value = VoiceWakeStatus(false, "Dudufix 화면을 열어 호출어 대기를 시작해 주세요.")
            }
        }

        private fun hasMicrophonePermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
}

internal suspend fun playReadyTone() {
    val tone = runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 45) }.getOrNull() ?: return
    try {
        if (tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)) delay(150L)
    } finally {
        tone.release()
    }
}
