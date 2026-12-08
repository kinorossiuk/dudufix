package com.dudufix.cockpit.service

import android.Manifest
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

enum class HeadlightSource(val labelKo: String) {
    OFF_DAYTIME("미등 꺼짐 · 주간"),
    SYSTEM_UI_NIGHT("미등 켜짐 · 시스템 야간신호"),
    FYT_ILL_BRIGHTNESS("미등 켜짐 · FYT 밝기 감쇠"),
    SIMULATED_ON("미등 테스트 · 야간"),
    SIMULATED_OFF("미등 테스트 · 주간"),
    FORCED_DARK("수동 고정 · 야간"),
    FORCED_LIGHT("수동 고정 · 주간")
}

enum class SystemNightSyncStatus(val labelKo: String) {
    OFF("연동 꺼짐"),
    WAITING_FOR_SIGNAL("FYT 밝기 감지 또는 미등 테스트가 필요합니다"),
    APPLIED("감지 결과와 일치"),
    REQUESTED("변경 요청됨 · 적용 확인 전"),
    NOT_APPLIED("기기에서 Android 테마 변경이 적용되지 않음")
}

data class HeadlightState(
    val isNight: Boolean = true,
    val headlightsOn: Boolean = false,
    val source: HeadlightSource = HeadlightSource.OFF_DAYTIME,
    val currentBrightness: Int = 200,
    val isSystemNight: Boolean = false,
    val systemNightSyncStatus: SystemNightSyncStatus = SystemNightSyncStatus.OFF
)

/**
 * Pure evaluator determining day/night state from system UI night mode and FYT ILL brightness drop.
 */
object HeadlightEvaluator {
    const val BRIGHTNESS_HYSTERESIS = 10

    internal fun isBrightnessNight(brightness: Int, threshold: Int, previouslyNight: Boolean): Boolean =
        brightness <= threshold || (previouslyNight && brightness < threshold + BRIGHTNESS_HYSTERESIS)

    fun evaluate(
        themeMode: ThemeMode,
        configNight: Boolean,
        secureNightMode: Int,
        fytBrightnessDetect: Boolean,
        syncSystemNightOnBrightness: Boolean,
        currentBrightness: Int,
        threshold: Int,
        simulatedHeadlightsOn: Boolean?,
        previouslyBrightnessNight: Boolean = false
    ): HeadlightState {
        if (themeMode == ThemeMode.ALWAYS_DARK) {
            return HeadlightState(
                isNight = true,
                headlightsOn = true,
                source = HeadlightSource.FORCED_DARK,
                currentBrightness = currentBrightness
            )
        }
        if (themeMode == ThemeMode.ALWAYS_LIGHT) {
            return HeadlightState(
                isNight = false,
                headlightsOn = false,
                source = HeadlightSource.FORCED_LIGHT,
                currentBrightness = currentBrightness
            )
        }

        if (simulatedHeadlightsOn != null) {
            return HeadlightState(
                isNight = simulatedHeadlightsOn,
                headlightsOn = simulatedHeadlightsOn,
                source = if (simulatedHeadlightsOn) HeadlightSource.SIMULATED_ON else HeadlightSource.SIMULATED_OFF,
                currentBrightness = currentBrightness
            )
        }

        val brightnessNight = fytBrightnessDetect &&
            isBrightnessNight(currentBrightness, threshold, previouslyBrightnessNight)

        // Exclude the system mode Dudufix can change so turning ILL off restores daytime mode.
        if (syncSystemNightOnBrightness && fytBrightnessDetect) {
            return if (brightnessNight) {
                HeadlightState(
                    isNight = true,
                    headlightsOn = true,
                    source = HeadlightSource.FYT_ILL_BRIGHTNESS,
                    currentBrightness = currentBrightness
                )
            } else {
                HeadlightState(
                    isNight = false,
                    headlightsOn = false,
                    source = HeadlightSource.OFF_DAYTIME,
                    currentBrightness = currentBrightness
                )
            }
        }

        val systemNight = configNight || secureNightMode == 2
        return when {
            systemNight -> HeadlightState(
                isNight = true,
                headlightsOn = true,
                source = HeadlightSource.SYSTEM_UI_NIGHT,
                currentBrightness = currentBrightness
            )
            brightnessNight -> HeadlightState(
                isNight = true,
                headlightsOn = true,
                source = HeadlightSource.FYT_ILL_BRIGHTNESS,
                currentBrightness = currentBrightness
            )
            else -> HeadlightState(
                isNight = false,
                headlightsOn = false,
                source = HeadlightSource.OFF_DAYTIME,
                currentBrightness = currentBrightness
            )
        }
    }
}

internal fun desiredSystemNightMode(
    syncEnabled: Boolean,
    brightnessNight: Boolean?,
    simulatedHeadlights: Boolean?
): Boolean? = if (syncEnabled) simulatedHeadlights ?: brightnessNight else null

/**
 * Monitors vehicle tail-light (ILL+) signals via Android UI_MODE_NIGHT and FYT MCU screen brightness drops,
 * updating Compose UI, the floating HUD, optional glare dimmer, and system night mode.
 */
object HeadlightNightMonitor {
    const val ACTION_HEADLIGHT_OVERRIDE = "com.dudufix.action.HEADLIGHT_STATE"
    const val EXTRA_HEADLIGHT_ON = "headlight_on"
    private const val KEY_SECURE_UI_NIGHT_MODE = "ui_night_mode"

    private val _state = MutableStateFlow(HeadlightState())
    val state: StateFlow<HeadlightState> = _state.asStateFlow()

    private val initialized = AtomicBoolean(false)
    @Volatile
    private var simulatedOverride: Boolean? = null
    private var brightnessNight = false
    private var lastSyncAttempt: Pair<Int, Int>? = null
    private var previousSystemMode: Int? = null
    private var managedSystemMode: Int? = null

    fun init(context: Context) {
        val appCtx = context.applicationContext
        if (initialized.compareAndSet(false, true)) {
            val handler = Handler(Looper.getMainLooper())
            val observer = object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    evaluateAndPublish(appCtx, appCtx.resources.configuration)
                }
            }
            val cr = appCtx.contentResolver
            runCatching {
                cr.registerContentObserver(
                    Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
                    false,
                    observer
                )
            }
            runCatching {
                cr.registerContentObserver(
                    Settings.Secure.getUriFor(KEY_SECURE_UI_NIGHT_MODE),
                    false,
                    observer
                )
            }

            val configReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_CONFIGURATION_CHANGED) {
                        evaluateAndPublish(appCtx, appCtx.resources.configuration)
                    }
                }
            }
            appCtx.safeRegisterReceiver(
                configReceiver,
                IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED),
                exported = false
            )

            val overrideReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action != ACTION_HEADLIGHT_OVERRIDE) return
                    simulatedOverride = if (intent.hasExtra(EXTRA_HEADLIGHT_ON)) {
                        intent.getBooleanExtra(EXTRA_HEADLIGHT_ON, false)
                    } else {
                        null
                    }
                    evaluateAndPublish(appCtx, appCtx.resources.configuration)
                }
            }
            appCtx.safeRegisterReceiver(
                overrideReceiver,
                IntentFilter(ACTION_HEADLIGHT_OVERRIDE),
                exported = true,
                broadcastPermission = Manifest.permission.WRITE_SECURE_SETTINGS
            )
        }
        evaluateAndPublish(appCtx, appCtx.resources.configuration)
    }

    fun onConfigurationChanged(context: Context, newConfig: Configuration) {
        evaluateAndPublish(context.applicationContext, newConfig)
    }

    fun refreshFromPrefs(context: Context) {
        val appCtx = context.applicationContext
        lastSyncAttempt = null
        evaluateAndPublish(appCtx, appCtx.resources.configuration)
    }

    fun setSimulatedHeadlights(context: Context, on: Boolean?) {
        simulatedOverride = on
        lastSyncAttempt = null
        val appCtx = context.applicationContext
        evaluateAndPublish(appCtx, appCtx.resources.configuration)
    }

    private fun evaluateAndPublish(context: Context, config: Configuration) {
        val cfg = CockpitPreferences(context).load()
        val cr = context.contentResolver
        val observedBrightness = runCatching {
            Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, -1)
        }.getOrDefault(-1).takeIf { it in 0..255 }
        val useBrightness = cfg.fytBrightnessDetect && observedBrightness != null
        val brightness = observedBrightness ?: 200
        val previouslyBrightnessNight = brightnessNight
        brightnessNight = useBrightness &&
            HeadlightEvaluator.isBrightnessNight(brightness, cfg.illBrightnessThreshold, previouslyBrightnessNight)
        val secureNight = runCatching {
            Settings.Secure.getInt(cr, KEY_SECURE_UI_NIGHT_MODE, 0)
        }.getOrDefault(0)
        val configNight = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        val evaluated = HeadlightEvaluator.evaluate(
            themeMode = cfg.themeMode,
            configNight = configNight,
            secureNightMode = secureNight,
            fytBrightnessDetect = useBrightness,
            syncSystemNightOnBrightness = cfg.syncSystemNightOnBrightness,
            currentBrightness = brightness,
            threshold = cfg.illBrightnessThreshold,
            simulatedHeadlightsOn = simulatedOverride,
            previouslyBrightnessNight = previouslyBrightnessNight
        )

        val requestedNight = desiredSystemNightMode(
            cfg.syncSystemNightOnBrightness,
            brightnessNight.takeIf { useBrightness },
            simulatedOverride
        )
        val syncStatus = if (requestedNight == null) {
            restoreSystemNightMode(context)
            if (cfg.syncSystemNightOnBrightness) SystemNightSyncStatus.WAITING_FOR_SIGNAL else SystemNightSyncStatus.OFF
        } else {
            syncSystemNightMode(context, requestedNight, configNight)
        }
        _state.value = evaluated.copy(isSystemNight = configNight, systemNightSyncStatus = syncStatus)
    }

    private fun syncSystemNightMode(context: Context, requestedNight: Boolean, configNight: Boolean): SystemNightSyncStatus {
        if (requestedNight == configNight) {
            lastSyncAttempt = null
            return SystemNightSyncStatus.APPLIED
        }

        val manager = context.getSystemService(UiModeManager::class.java)
            ?: return SystemNightSyncStatus.NOT_APPLIED
        val requestedMode = if (requestedNight) UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
        return runCatching {
            val currentMode = manager.nightMode
            val attempt = currentMode to requestedMode
            if (currentMode != requestedMode && lastSyncAttempt != attempt) {
                lastSyncAttempt = attempt
                manager.setNightMode(requestedMode)
                if (manager.nightMode == requestedMode) {
                    if (managedSystemMode != currentMode) previousSystemMode = currentMode
                    managedSystemMode = requestedMode
                }
            }
            if (manager.nightMode == requestedMode) {
                SystemNightSyncStatus.REQUESTED
            } else {
                SystemNightSyncStatus.NOT_APPLIED
            }
        }.getOrDefault(SystemNightSyncStatus.NOT_APPLIED)
    }

    private fun restoreSystemNightMode(context: Context) {
        val previousMode = previousSystemMode
        val lastManagedMode = managedSystemMode
        previousSystemMode = null
        managedSystemMode = null
        lastSyncAttempt = null
        if (previousMode == null || lastManagedMode == null || previousMode == lastManagedMode) return

        runCatching {
            val manager = context.getSystemService(UiModeManager::class.java) ?: return
            if (manager.nightMode == lastManagedMode) manager.setNightMode(previousMode)
        }
    }
}
