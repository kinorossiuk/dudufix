package com.dudufix.cockpit.service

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

data class HeadlightState(
    val isNight: Boolean = true,
    val headlightsOn: Boolean = false,
    val source: HeadlightSource = HeadlightSource.OFF_DAYTIME,
    val currentBrightness: Int = 200
)

/**
 * Pure evaluator determining day/night state from system UI night mode and FYT ILL brightness drop.
 */
object HeadlightEvaluator {
    const val BRIGHTNESS_HYSTERESIS = 10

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

        val brightnessNight = fytBrightnessDetect && (
            currentBrightness <= threshold ||
                (previouslyBrightnessNight && currentBrightness < threshold + BRIGHTNESS_HYSTERESIS)
            )

        // When Dudufix actively writes ui_night_mode from FYT brightness drops, avoid reading ui_night_mode
        // back as an independent trigger so turning ILL off cleanly restores daytime mode.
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
    private var lastSyncedNight: Boolean? = null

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

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_CONFIGURATION_CHANGED -> {
                            evaluateAndPublish(appCtx, appCtx.resources.configuration)
                        }
                        ACTION_HEADLIGHT_OVERRIDE -> {
                            simulatedOverride = if (intent.hasExtra(EXTRA_HEADLIGHT_ON)) {
                                intent.getBooleanExtra(EXTRA_HEADLIGHT_ON, false)
                            } else {
                                null
                            }
                            evaluateAndPublish(appCtx, appCtx.resources.configuration)
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_CONFIGURATION_CHANGED)
                addAction(ACTION_HEADLIGHT_OVERRIDE)
            }
            appCtx.safeRegisterReceiver(receiver, filter, exported = false)
        }
        evaluateAndPublish(appCtx, appCtx.resources.configuration)
    }

    fun onConfigurationChanged(context: Context, newConfig: Configuration) {
        evaluateAndPublish(context.applicationContext, newConfig)
    }

    fun refreshFromPrefs(context: Context) {
        val appCtx = context.applicationContext
        evaluateAndPublish(appCtx, appCtx.resources.configuration)
    }

    fun setSimulatedHeadlights(context: Context, on: Boolean?) {
        simulatedOverride = on
        val appCtx = context.applicationContext
        evaluateAndPublish(appCtx, appCtx.resources.configuration)
    }

    private fun evaluateAndPublish(context: Context, config: Configuration) {
        val cfg = CockpitPreferences(context).load()
        val cr = context.contentResolver
        val brightness = runCatching {
            Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 200)
        }.getOrDefault(200)
        val secureNight = runCatching {
            Settings.Secure.getInt(cr, KEY_SECURE_UI_NIGHT_MODE, 0)
        }.getOrDefault(0)
        val configNight = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        val evaluated = HeadlightEvaluator.evaluate(
            themeMode = cfg.themeMode,
            configNight = configNight,
            secureNightMode = secureNight,
            fytBrightnessDetect = cfg.fytBrightnessDetect,
            syncSystemNightOnBrightness = cfg.syncSystemNightOnBrightness,
            currentBrightness = brightness,
            threshold = cfg.illBrightnessThreshold,
            simulatedHeadlightsOn = simulatedOverride,
            previouslyBrightnessNight = (_state.value.source == HeadlightSource.FYT_ILL_BRIGHTNESS)
        )
        _state.value = evaluated

        val shouldSyncSystem = cfg.syncSystemNightOnBrightness || simulatedOverride != null
        if (shouldSyncSystem && AccessibilitySelfHealer.hasWriteSecureSettings(context)) {
            if (lastSyncedNight != evaluated.isNight) {
                lastSyncedNight = evaluated.isNight
                applySystemNightMode(context, evaluated.isNight)
            }
        } else {
            lastSyncedNight = null
        }
    }

    private fun applySystemNightMode(context: Context, isNight: Boolean) {
        val modeInt = if (isNight) 2 else 1
        runCatching {
            Settings.Secure.putInt(context.contentResolver, KEY_SECURE_UI_NIGHT_MODE, modeInt)
        }
    }
}
