package com.dudufix.cockpit.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.PipLaunchMode
import com.dudufix.cockpit.data.ThemeMode
import com.dudufix.cockpit.domain.obd.ObdCoolantManager
import com.dudufix.cockpit.service.AccessibilitySelfHealer
import com.dudufix.cockpit.service.DudufixHudOverlayService
import com.dudufix.cockpit.service.DudufixSplitAccessibilityService
import com.dudufix.cockpit.service.HeadlightNightMonitor
import com.dudufix.cockpit.service.SplitScreenOrchestrator
import com.dudufix.cockpit.service.VoiceWakeService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Restores the top-right telemetry HUD, reconnects DUDU OBD, and optionally launches
 * the YouTube Music + Naver Map dual split-screen on ignition boot or FYT sleep wake.
 */
class BootAndWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        val action = intent?.action ?: return

        if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            CockpitPreferences(ctx).clearOtaReinstallMarker()
        }
        val isBoot = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED

        if (action == Intent.ACTION_BOOT_COMPLETED) scheduleAccessibilityRecovery(ctx)
        if (isBoot) restoreCockpit(ctx, isBoot = true, restoreHud = true,
            coldBoot = action == Intent.ACTION_BOOT_COMPLETED)
    }

    private fun scheduleAccessibilityRecovery(context: Context) {
        if (!AccessibilitySelfHealer.hasWriteSecureSettings(context)) {
            Log.i(TAG, "Boot accessibility recovery unavailable: WRITE_SECURE_SETTINGS not granted")
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                retryBootAccessibilityRecovery(repair = {
                    AccessibilitySelfHealer.ensureAccessibilityEnabled(context)
                })
                Log.i(TAG, "Boot accessibility settingsEnabled=${SplitScreenOrchestrator.isAccessibilityEnabledInSettings(context)} " +
                    "serviceConnected=${DudufixSplitAccessibilityService.currentInstance() != null} " +
                    "writeSecureSettings=${AccessibilitySelfHealer.hasWriteSecureSettings(context)}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    class FytStaticWakeReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ctx = context?.applicationContext ?: return
            val action = intent?.action ?: return
            if (action == ACTION_QUICKBOOT_POWERON || action == ACTION_FYT_WAKEUP || action == ACTION_FYT_ACCON) {
                restoreCockpit(ctx, isBoot = false, restoreHud = true)
            }
        }
    }

    companion object {
        const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
        const val ACTION_FYT_WAKEUP = "com.syu.ms.action.WAKEUP"
        const val ACTION_FYT_ACCON = "com.fyt.boot.ACCON"
        private const val TAG = "DudufixBoot"

        internal fun onScreenWake(context: Context) {
            restoreCockpit(context.applicationContext, isBoot = false, restoreHud = false)
        }

        internal fun onFytWake(context: Context) {
            restoreCockpit(context.applicationContext, isBoot = false, restoreHud = true)
        }

        private fun restoreCockpit(
            context: Context, isBoot: Boolean, restoreHud: Boolean, coldBoot: Boolean = false
        ) {
            val cfg = CockpitPreferences(context).load()
            if (isBoot) {
                // A reboot or package replacement ends any OTA permission or
                // installer screen that may have been open before the restart.
                DudufixHudOverlayService.setSystemDialogObscureBlocked(false, context)
            }
            AccessibilitySelfHealer.ensureAccessibilityEnabled(context)
            if (cfg.themeMode == ThemeMode.AUTO_HEADLIGHT ||
                cfg.syncSystemNightOnBrightness ||
                cfg.nightDimmerPercent > 0
            ) {
                HeadlightNightMonitor.init(context)
            }

            val needsOverlay = cfg.hudEnabled ||
                cfg.nightDimmerPercent > 0 ||
                cfg.pipLaunchMode == PipLaunchMode.FREEFORM_PIP
            if (restoreHud && needsOverlay && Settings.canDrawOverlays(context)) {
                runCatching { DudufixHudOverlayService.startOrUpdate(context) }
            }
            ObdCoolantManager.updateConfig(cfg)
            ObdCoolantManager.init(context)
            ObdCoolantManager.reconnectIfNeeded(context, cfg)
            val canStartVoiceWake = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q ||
                isBoot ||
                Settings.canDrawOverlays(context) ||
                DudufixSplitAccessibilityService.currentInstance() != null
            if (canStartVoiceWake) VoiceWakeService.startIfEnabled(context)

            if (!isBoot) DudufixHudOverlayService.refreshAfterWake()
            val autoLaunch = if (isBoot) cfg.autoLaunchOnBoot else cfg.autoLaunchOnWake
            if (autoLaunch) {
                // SCREEN_ON, USER_PRESENT and ACCON can describe a single resume.
                if (!isBoot && cfg.pipLaunchMode == PipLaunchMode.FREEFORM_PIP &&
                    !SplitScreenOrchestrator.beginFreeformWake()
                ) return
                SplitScreenOrchestrator.launchDualSplit(
                    context,
                    waitForBootBinding = isBoot,
                    automatic = true,
                    forceResize = true,
                    queueIfBusy = true,
                    coldBoot = coldBoot
                )
            }
        }
    }
}

internal suspend fun retryBootAccessibilityRecovery(
    repair: () -> Unit,
    wait: suspend (Long) -> Unit = { delay(it) }
) {
    // A boot-time settings rewrite can follow the receiver's initial repair.
    // Keep the retries inside the broadcast's execution window.
    for (interval in listOf(1_000L, 2_000L, 4_000L)) {
        wait(interval)
        repair()
    }
}
