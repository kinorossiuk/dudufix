package com.dudufix.cockpit.domain.voice

import android.app.Activity
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.service.DudufixSplitAccessibilityService
import com.dudufix.cockpit.service.MediaSessionNotificationService
import com.dudufix.cockpit.service.SplitScreenOrchestrator
import kotlin.math.roundToInt

internal enum class CommandStatus { COMPLETED, REQUESTED, PRECONDITION, BLOCKED, FAILED, UNSUPPORTED }

internal data class VoiceCommandOutcome(
    val message: String,
    val preconditionMissing: Boolean = false,
    val status: CommandStatus = if (preconditionMissing) CommandStatus.PRECONDITION else CommandStatus.COMPLETED
)

internal class VoiceCommandExecutor(private val context: Context, private val prefs: CockpitPreferences) {
    fun execute(command: VoiceCommand): String = executeWithOutcome(command).message

    fun executeWithOutcome(command: VoiceCommand): VoiceCommandOutcome = when (command) {
        VoiceCommand.Wake -> VoiceCommandOutcome("네, 말씀하세요.")
        VoiceCommand.NavigateHome -> navigateHome()
        VoiceCommand.UnsupportedDestination -> VoiceCommandOutcome("음성 길안내는 ‘집으로 안내’를 지원합니다.", status = CommandStatus.UNSUPPORTED)
        VoiceCommand.AskVolume -> VoiceCommandOutcome(VoiceCommand.VOLUME_PROMPT, status = CommandStatus.PRECONDITION)
        VoiceCommand.GetVolume -> changeVolume { current, _, _ -> current }
        is VoiceCommand.SetVolume -> changeVolume { _, minimum, maximum ->
            minimum + ((maximum - minimum) * command.percent / 100f).roundToInt()
        }
        is VoiceCommand.AdjustVolume -> changeVolume { current, minimum, maximum ->
            val step = ((maximum - minimum) / 10f).roundToInt().coerceAtLeast(1)
            current + if (command.up) step else -step
        }
        is VoiceCommand.Music -> requestMusic(command)
    }

    private fun changeVolume(targetIndex: (current: Int, minimum: Int, maximum: Int) -> Int): VoiceCommandOutcome {
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio == null || audio.isVolumeFixed) {
            return VoiceCommandOutcome("이 기기에서 미디어 볼륨을 조절할 수 없습니다.", preconditionMissing = true)
        }
        val stream = AudioManager.STREAM_MUSIC
        val min = audio.getStreamMinVolume(stream)
        val max = audio.getStreamMaxVolume(stream)
        if (max <= min) {
            return VoiceCommandOutcome("이 기기에서 미디어 볼륨을 조절할 수 없습니다.", preconditionMissing = true)
        }
        val current = audio.getStreamVolume(stream)
        val target = targetIndex(current, min, max).coerceIn(min, max)
        return try {
            if (target != current) audio.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            val actual = audio.getStreamVolume(stream)
            val percent = ((actual - min) * 100f / (max - min)).roundToInt()
            if (actual == target) {
                VoiceCommandOutcome("미디어 볼륨 ${percent}%")
            } else {
                VoiceCommandOutcome("볼륨이 적용되지 않았습니다. 현재 ${percent}%", status = CommandStatus.FAILED)
            }
        } catch (_: SecurityException) {
            VoiceCommandOutcome("볼륨을 변경할 권한이 없습니다.", status = CommandStatus.BLOCKED)
        }
    }

    private fun requestMusic(command: VoiceCommand.Music): VoiceCommandOutcome {
        if (!MediaSessionNotificationService.requestYouTubeMusic(context, command)) {
            if (command == VoiceCommand.Music.PLAY) return startYouTubeMusic()
            return VoiceCommandOutcome(
                "유튜브 뮤직을 열고 연결 상태와 알림 접근 권한을 확인해 주세요.",
                preconditionMissing = true
            )
        }
        return VoiceCommandOutcome(
            when (command) {
                VoiceCommand.Music.PLAY -> "유튜브 뮤직에 재생을 요청했습니다."
                VoiceCommand.Music.PAUSE -> "유튜브 뮤직에 일시정지를 요청했습니다."
                VoiceCommand.Music.NEXT -> "유튜브 뮤직에 다음 곡을 요청했습니다."
                VoiceCommand.Music.PREVIOUS -> "유튜브 뮤직에 이전 곡을 요청했습니다."
            },
            status = CommandStatus.REQUESTED
        )
    }

    private fun startYouTubeMusic(): VoiceCommandOutcome {
        val config = prefs.load()
        val selected = listOf(config.leftPackage, config.rightPackage).firstOrNull {
            it == CockpitConfig.DEFAULT_LEFT_PACKAGE || it == CockpitConfig.ALT_LEFT_PACKAGE
        } ?: CockpitConfig.DEFAULT_LEFT_PACKAGE
        val musicPackage = SplitScreenOrchestrator.resolveInstalledLeftPackage(context, selected)
            ?: return VoiceCommandOutcome("유튜브 뮤직 앱을 설치해 주세요.", preconditionMissing = true)
        val play = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .setPackage(musicPackage)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .putExtra(SearchManager.QUERY, "")
        return when (startActivityForVoice(play)) {
            LaunchOutcome.LAUNCHED -> VoiceCommandOutcome("유튜브 뮤직에 재생을 요청했습니다.", status = CommandStatus.REQUESTED)
            LaunchOutcome.BLOCKED -> VoiceCommandOutcome("백그라운드에서 앱을 열려면 접근성 또는 다른 앱 위에 표시 권한을 허용해 주세요.", status = CommandStatus.BLOCKED)
            LaunchOutcome.FAILED -> openYouTubeMusic(musicPackage)
        }
    }

    private fun openYouTubeMusic(packageName: String): VoiceCommandOutcome {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return VoiceCommandOutcome("유튜브 뮤직 앱을 열 수 없습니다.", preconditionMissing = true)
        return when (startActivityForVoice(intent)) {
            LaunchOutcome.LAUNCHED -> VoiceCommandOutcome("유튜브 뮤직을 열었습니다. 앱에서 곡을 선택해 주세요.", status = CommandStatus.REQUESTED)
            LaunchOutcome.BLOCKED -> VoiceCommandOutcome("백그라운드에서 앱을 열려면 접근성 또는 다른 앱 위에 표시 권한을 허용해 주세요.", status = CommandStatus.BLOCKED)
            LaunchOutcome.FAILED -> VoiceCommandOutcome("유튜브 뮤직 앱을 열 수 없습니다.", status = CommandStatus.FAILED)
        }
    }

    private fun navigateHome(): VoiceCommandOutcome {
        val map = VoiceMap.from(prefs.load())
            ?: return VoiceCommandOutcome("분할 앱에서 네이버지도 또는 Google 지도를 지정해 주세요.", preconditionMissing = true)
        val home = HomeCoordinates.parse(prefs.loadHomeCoordinates())
            ?: return VoiceCommandOutcome("설정에서 집 좌표를 저장해 주세요.", preconditionMissing = true)
        if (!map.supports(home)) {
            return VoiceCommandOutcome("네이버지도가 지원하는 범위의 집 좌표를 저장해 주세요.", preconditionMissing = true)
        }

        val uri = if (map == VoiceMap.GOOGLE) {
            Uri.parse("google.navigation:q=${home.latitude},${home.longitude}&mode=d")
        } else {
            Uri.Builder().scheme("nmap").authority("navigation")
                .appendQueryParameter("dlat", home.latitude.toString())
                .appendQueryParameter("dlng", home.longitude.toString())
                .appendQueryParameter("dname", "집")
                .appendQueryParameter("appname", context.packageName)
                .build()
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(map.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return when (startActivityForVoice(intent)) {
            LaunchOutcome.LAUNCHED -> VoiceCommandOutcome("${map.label} 앱에 집으로 가는 길안내를 요청했습니다.", status = CommandStatus.REQUESTED)
            LaunchOutcome.BLOCKED -> VoiceCommandOutcome("백그라운드에서 앱을 열려면 접근성 또는 다른 앱 위에 표시 권한을 허용해 주세요.", status = CommandStatus.BLOCKED)
            LaunchOutcome.FAILED -> VoiceCommandOutcome("${map.label} 앱을 설치하거나 업데이트해 주세요.", status = CommandStatus.FAILED)
        }
    }

    private enum class LaunchOutcome { LAUNCHED, BLOCKED, FAILED }

    private fun startActivityForVoice(intent: Intent): LaunchOutcome {
        val targetPackage = intent.`package` ?: intent.component?.packageName
        val options = SplitScreenOrchestrator.freeformOptionsForActivePane(context, targetPackage)
        Log.i("VoiceCommandExecutor", "Voice launch target=$targetPackage freeformOptions=${options != null} sessionActive=${SplitScreenOrchestrator.isFreeformPipSessionActive()}")
        if (options != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        val a11yService = DudufixSplitAccessibilityService.currentInstance()
        if (options != null && targetPackage != null && Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            // A visible fullscreen window must not suppress the separate task:
            // Android 10 would otherwise reuse that task and ignore the pane bounds.
            val targetInPane = a11yService != null &&
                SplitScreenOrchestrator.isTargetPlacedInActiveFreeformPane(context, targetPackage, a11yService)
            Log.i("VoiceCommandExecutor", "Voice targetInPane=$targetInPane")
            if (!targetInPane && SplitScreenOrchestrator.canLaunchSeparateTask(context, intent)) {
                intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            }
        }
        if (a11yService != null) {
            return try {
                a11yService.startActivity(intent, options)
                LaunchOutcome.LAUNCHED
            } catch (_: ActivityNotFoundException) {
                LaunchOutcome.FAILED
            } catch (_: SecurityException) {
                LaunchOutcome.FAILED
            }
        }
        val canLaunchDirectly = context is Activity ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            Settings.canDrawOverlays(context)
        if (!canLaunchDirectly) return LaunchOutcome.BLOCKED
        return try {
            context.startActivity(intent, options)
            LaunchOutcome.LAUNCHED
        } catch (_: ActivityNotFoundException) {
            LaunchOutcome.FAILED
        } catch (_: SecurityException) {
            LaunchOutcome.FAILED
        }
    }
}
