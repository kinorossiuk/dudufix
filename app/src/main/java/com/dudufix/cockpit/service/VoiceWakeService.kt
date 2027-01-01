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
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dudufix.cockpit.MainActivity
import com.dudufix.cockpit.R
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.domain.voice.KoreanVoiceRecognizer
import com.dudufix.cockpit.domain.voice.ManualWake
import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.VoiceCommandExecutor
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event
import com.dudufix.cockpit.domain.voice.cueProblem
import com.dudufix.cockpit.domain.voice.VoiceHistory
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
    private var feedbackTimer: Job? = null
    private var transientNotice: Toast? = null
    @Volatile private var stopping = false
    @Volatile private var foreground = false
    @Volatile private var screenInteractive = true
    private var lastStartId = 0
    private val commandAudio by lazy { VoiceAudioWindow(this) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    if (!foreground || stopping) return
                    diagnostics?.event(Event.SCREEN_OFF)
                    worker?.cancel()
                    commandAudio.end(allowResume = false)
                    publish(VoiceWakeStatus(WakePhase.PAUSED, "화면을 켜면 호출어 대기를 재개합니다."))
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
        VoiceHistory.loadGuide(this)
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
            state.value = VoiceWakeStatus(WakePhase.ERROR, "마이크 권한을 허용해 주세요.")
            stopListening(startId)
            return START_NOT_STICKY
        }
        stopping = false
        if (!foreground) {
            try {
                promoteToForeground("호출어 대기를 준비합니다.")
            } catch (_: RuntimeException) {
                diagnostics?.event(Event.SERVICE_BLOCKED)
                state.value = VoiceWakeStatus(WakePhase.ERROR, "Dudufix 화면을 열어 호출어 대기를 다시 켜 주세요.")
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
            publish(VoiceWakeStatus(WakePhase.PAUSED, "화면을 켜면 호출어 대기를 재개합니다."))
            return
        }
        publish(VoiceWakeStatus(WakePhase.STARTING))
        diagnostics?.event(Event.START)
        var taskRef: Job? = null
        val task = scope.launch(start = CoroutineStart.LAZY) {
            var wasCancelled = false
            try {
                val executor = VoiceCommandExecutor(this@VoiceWakeService, prefs)
                runVoiceWakeRetries(
                    shouldRetry = { !stopping && foreground },
                    onFailure = { commandAudio.end(allowResume = screenInteractive) },
                    onRetry = {
                        diagnostics?.event(Event.RETRY)
                        publish(VoiceWakeStatus(WakePhase.RETRYING))
                    },
                    onExhausted = {
                        diagnostics?.event(Event.RETRIES_EXHAUSTED)
                        stopTransiently("음성 호출을 시작할 수 없습니다. 마이크 연결을 확인해 주세요.")
                    },
                    listen = { onAudioRead ->
                        var cueStatus: Event? = null
                        val taps = ManualWake()
                        KoreanVoiceRecognizer(assets).listenForWakeWord(
                            diagnostics = diagnostics,
                            manualWake = taps,
                            onStandby = {
                                activeTap = taps
                                commandAudio.end(allowResume = screenInteractive)
                                publish(VoiceWakeStatus(WakePhase.STANDBY))
                            },
                            onVerifying = ::verifyCandidate,
                            onAudioRead = onAudioRead,
                            onSilenced = {
                                // A competing microphone can interrupt the eight-second input window.
                                commandAudio.finishInput()
                                publish(VoiceWakeStatus(WakePhase.BLOCKED, "다른 앱이 마이크를 사용 중입니다. 종료 후 대기합니다."))
                            },
                            onWake = {
                                publish(VoiceWakeStatus(WakePhase.DETECTED))
                                val cue = playReadyTone(this@VoiceWakeService, commandAudio.begin())
                                commandAudio.ensureQuiet()
                                cueStatus = cue
                                diagnostics?.event(cue)
                            },
                            onVolumePrompt = {
                                publish(VoiceWakeStatus(WakePhase.ASKING_VOLUME))
                                val prompt = playVolumePrompt(this@VoiceWakeService, commandAudio.begin())
                                cueStatus = prompt
                                diagnostics?.event(if (prompt == Event.CUE_PLAYED) Event.PROMPT_PLAYED else Event.PROMPT_SKIPPED)
                            },
                            onListening = { volumeReply ->
                                // Only a command that still has time remaining can resume here.
                                if (state.value.phase == WakePhase.BLOCKED && commandAudio.begin()) {
                                    commandAudio.ensureQuiet()
                                }
                                val problem = cueStatus?.let(::cueProblem)
                                val message = if (volumeReply) {
                                    "${VoiceCommand.VOLUME_PROMPT}  ·  ${problem ?: "0~100 또는 취소"}"
                                } else {
                                    val hint = problem ?: "예시 “${VoiceHistory.guide.value.suggestion}”"
                                    "지금 말씀하세요  ·  $hint"
                                }
                                publish(VoiceWakeStatus(WakePhase.LISTENING, message))
                            },
                            onLevel = { if (state.value.phase == WakePhase.LISTENING) inputLevel.value = it },
                            onProcessing = {
                                // Hold the same quiet window through a possible volume question.
                                publish(VoiceWakeStatus(WakePhase.PROCESSING))
                            },
                            onCommand = { command, miss ->
                                // Apply the new level before music resumes. Release focus before transport requests.
                                val changingVolume = command is VoiceCommand.SetVolume || command is VoiceCommand.AdjustVolume
                                if (!changingVolume) withContext(Dispatchers.Main.immediate) {
                                    commandAudio.end(command, allowResume = screenInteractive)
                                }
                                val result = if (command != null) {
                                    try {
                                        withContext(Dispatchers.IO) {
                                            val outcome = executor.executeWithOutcome(command)
                                            diagnostics?.result(outcome)
                                            voiceResult(outcome)
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (error: Exception) {
                                        diagnostics?.event(Event.COMMAND_ERROR)
                                        throw error
                                    }
                                } else {
                                    missedCommand(miss)
                                }
                                withContext(Dispatchers.Main.immediate) {
                                    if (changingVolume) commandAudio.end(command, allowResume = screenInteractive)
                                    publish(result)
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
                commandAudio.end(allowResume = screenInteractive)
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
        state.value = VoiceWakeStatus(WakePhase.ERROR, message)
        stopListening()
    }

    private fun stopTransiently(message: String) {
        state.value = VoiceWakeStatus(WakePhase.ERROR, message)
        stopListening()
    }

    private fun verifyCandidate(pending: Boolean) {
        if (!pending) {
            if (state.value.phase == WakePhase.VERIFYING) publish(VoiceWakeStatus(WakePhase.STANDBY))
            if (state.value.phase == WakePhase.STANDBY) clearTransientFeedback()
        } else if (state.value.phase == WakePhase.STANDBY && screenInteractive && !stopping) {
            // Avoid a flash for fast negative rechecks. A candidate must not take audio focus.
            feedbackTimer = scope.launch {
                delay(450L)
                publish(VoiceWakeStatus(WakePhase.VERIFYING))
            }
        }
    }

    private fun publish(next: VoiceWakeStatus) {
        if (!foreground || stopping || (!screenInteractive && next.phase != WakePhase.PAUSED)) return
        clearTransientFeedback()
        state.value = next
        if (next.temporary) {
            feedbackTimer = scope.launch {
                delay(4_000L)
                if (state.value === next) publish(VoiceWakeStatus(WakePhase.STANDBY))
            }
        }
        if ((next.phase == WakePhase.LISTENING || next.temporary) &&
            !DudufixHudOverlayService.hasVoiceSurface()
        ) {
            transientNotice = Toast.makeText(this, next.message, Toast.LENGTH_SHORT).also { it.show() }
        }
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(next.message))
    }

    private fun clearTransientFeedback() {
        inputLevel.value = 0
        feedbackTimer?.cancel()
        feedbackTimer = null
        transientNotice?.cancel()
        transientNotice = null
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
        clearTransientFeedback()
        worker?.cancel()
        commandAudio.end(allowResume = screenInteractive)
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
        clearTransientFeedback()
        foreground = false
        commandAudio.end(allowResume = screenInteractive)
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
        // Set on the main thread after the microphone is ready. The gate holds no Service or View.
        private var activeTap: ManualWake? = null
        fun requestManualWake(): Boolean = state.value.canTap && activeTap?.request() == true

        private val inputLevel = MutableStateFlow(0)
        val level = inputLevel.asStateFlow()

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
                state.value = VoiceWakeStatus(WakePhase.ERROR, "마이크 권한을 허용해 주세요.")
                return
            }
            if (!state.value.enabled) state.value = VoiceWakeStatus(WakePhase.STARTING)
            try {
                ContextCompat.startForegroundService(context, Intent(context, VoiceWakeService::class.java))
            } catch (_: RuntimeException) {
                VoiceDiagnostics.forTrial(context)?.event(Event.SERVICE_BLOCKED)
                state.value = VoiceWakeStatus(WakePhase.ERROR, "Dudufix 화면을 열어 호출어 대기를 시작해 주세요.")
            }
        }

        private fun hasMicrophonePermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
}
