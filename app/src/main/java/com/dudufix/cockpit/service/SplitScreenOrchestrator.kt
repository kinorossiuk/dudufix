package com.dudufix.cockpit.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.SystemClock
import android.provider.Settings
import android.view.Surface
import android.view.WindowManager
import com.dudufix.cockpit.MainActivity
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.PipLaunchMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class SplitLaunchResult {
    data object Idle : SplitLaunchResult()
    data class Launching(val leftPkg: String, val rightPkg: String) : SplitLaunchResult()
    data class Requested(val leftPkg: String, val rightPkg: String) : SplitLaunchResult()
    data class NeedsAccessibilityPermission(val message: String) : SplitLaunchResult()
    data class Error(val message: String) : SplitLaunchResult()
}

internal class SplitLaunchGate(private val automaticCooldownMillis: Long) {
    private var launching = false
    private var nextAutomaticLaunchMillis = 0L

    fun tryStart(automatic: Boolean, now: Long): Boolean {
        if (launching || (automatic && now < nextAutomaticLaunchMillis)) return false
        launching = true
        return true
    }

    fun finish(now: Long) {
        launching = false
        nextAutomaticLaunchMillis = now + automaticCooldownMillis
    }
}

/**
 * Orchestrates launching Left (YouTube Music) and Right (Naver Map) apps into Android 10 split-screen.
 */
object SplitScreenOrchestrator {
    private const val FOREGROUND_POLL_MILLIS = 80L
    private const val LEFT_FOREGROUND_TIMEOUT_MILLIS = 2000L
    private const val SPLIT_ENTER_TIMEOUT_MILLIS = 1500L
    private const val SPLIT_EXIT_SETTLE_MILLIS = 480L
    private const val SPLIT_SETTLE_DELAY_MILLIS = 260L
    private const val ADJACENT_LAUNCH_DELAY_MILLIS = 300L
    private const val BIND_POLL_MILLIS = 400L
    private const val INITIAL_BIND_POLL_ATTEMPTS = 6
    private const val REBIND_POLL_ATTEMPTS = 14
    private const val BOOT_SYSTEMUI_SETTLE_MILLIS = 1200L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val launchGate = SplitLaunchGate(4000L)

    @Volatile
    private var cockpitInMultiWindow: Boolean = false
    @Volatile
    private var exitingSplitForCockpit: Boolean = false

    private val _launchResult = MutableStateFlow<SplitLaunchResult>(SplitLaunchResult.Idle)
    val launchResult: StateFlow<SplitLaunchResult> = _launchResult.asStateFlow()

    fun setCockpitInMultiWindow(inMultiWindow: Boolean) {
        cockpitInMultiWindow = inMultiWindow
    }

    fun clearStatus() {
        if (_launchResult.value !is SplitLaunchResult.Launching) {
            _launchResult.value = SplitLaunchResult.Idle
        }
    }

    fun clearStatusIfResolved(context: Context) {
        val current = _launchResult.value
        val appCtx = context.applicationContext
        when (current) {
            is SplitLaunchResult.NeedsAccessibilityPermission -> {
                if (DudufixSplitAccessibilityService.currentInstance() != null) {
                    _launchResult.value = SplitLaunchResult.Idle
                }
            }
            is SplitLaunchResult.Error -> {
                val cfg = CockpitPreferences(appCtx).load()
                val leftOk = resolveInstalledLeftPackage(appCtx, cfg.leftPackage) != null
                val rightOk = resolveInstalledRightPackage(appCtx, cfg.rightPackage) != null
                if (leftOk && rightOk && cfg.leftPackage != cfg.rightPackage) {
                    _launchResult.value = SplitLaunchResult.Idle
                }
            }
            else -> Unit
        }
    }

    fun exitSplitAndShowCockpit(context: Context, openSettings: Boolean) {
        if (exitingSplitForCockpit) return
        val service = DudufixSplitAccessibilityService.currentInstance() ?: return
        val appCtx = context.applicationContext
        exitingSplitForCockpit = true
        scope.launch {
            try {
                service.triggerSplitScreen()
                val exitDeadline = SystemClock.elapsedRealtime() + 1200L
                while (cockpitInMultiWindow && SystemClock.elapsedRealtime() < exitDeadline) {
                    delay(FOREGROUND_POLL_MILLIS)
                }
                delay(220L)
                val intent = Intent(appCtx, MainActivity::class.java).apply {
                    if (openSettings) action = MainActivity.ACTION_OPEN_SETTINGS
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                }
                runCatching { service.startActivity(intent) }
                delay(300L)
                if (DudufixSplitAccessibilityService.lastFocusedPackage.value != appCtx.packageName) {
                    runCatching { service.startActivity(intent) }
                }
                delay(250L)
            } finally {
                exitingSplitForCockpit = false
            }
        }
    }

    fun isAccessibilityEnabledInSettings(context: Context): Boolean {
        val enabled = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull().orEmpty()
        return enabled.contains(context.packageName)
    }

    fun resolveInstalledLeftPackage(context: Context, preferred: String): String? {
        val candidates = when (preferred) {
            CockpitConfig.DEFAULT_LEFT_PACKAGE -> listOf(preferred, CockpitConfig.ALT_LEFT_PACKAGE)
            CockpitConfig.ALT_LEFT_PACKAGE -> listOf(preferred, CockpitConfig.DEFAULT_LEFT_PACKAGE)
            else -> listOf(preferred)
        }
        return candidates.firstOrNull { isLaunchable(context, it) }
    }

    fun resolveInstalledRightPackage(context: Context, preferred: String): String? =
        preferred.takeIf { isLaunchable(context, it) }

    fun isLaunchable(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return context.packageManager.getLaunchIntentForPackage(packageName) != null
    }

    fun getAppLabel(context: Context, packageName: String): String {
        return runCatching {
            val info = context.packageManager.getApplicationInfo(packageName, 0)
            context.packageManager.getApplicationLabel(info).toString()
        }.getOrElse {
            when (packageName) {
                CockpitConfig.DEFAULT_LEFT_PACKAGE, CockpitConfig.ALT_LEFT_PACKAGE -> "YouTube Music"
                CockpitConfig.DEFAULT_RIGHT_PACKAGE -> "네이버지도"
                else -> packageName
            }
        }
    }

    fun launchDualSplit(
        context: Context,
        waitForBootBinding: Boolean = false,
        automatic: Boolean = false,
        forceResize: Boolean = false
    ) {
        val appContext = context.applicationContext
        scope.launch {
            if (!launchGate.tryStart(automatic, SystemClock.elapsedRealtime())) return@launch
            try {
                requestDualSplit(appContext, waitForBootBinding, forceResize)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _launchResult.value = SplitLaunchResult.Error("듀얼 분할 실행 오류: ${error.message ?: "알 수 없는 오류"}")
            } finally {
                launchGate.finish(SystemClock.elapsedRealtime())
            }
        }
    }

    private suspend fun requestDualSplit(
        context: Context,
        waitForBootBinding: Boolean,
        forceResize: Boolean
    ) {
        val appCtx = context.applicationContext
        val cfg = CockpitPreferences(appCtx).load()
        val leftPkg = resolveInstalledLeftPackage(appCtx, cfg.leftPackage)
        val rightPkg = resolveInstalledRightPackage(appCtx, cfg.rightPackage)
        val selfHealed = AccessibilitySelfHealer.ensureAccessibilityEnabled(appCtx)

        if (leftPkg == null || rightPkg == null) {
            val missing = buildList {
                if (leftPkg == null) add("좌측 앱(${cfg.leftPackage})")
                if (rightPkg == null) add("우측 앱(${cfg.rightPackage})")
            }.joinToString(", ")
            _launchResult.value = SplitLaunchResult.Error("$missing 이(가) 기기에 설치되어 있지 않습니다.")
            return
        }
        if (leftPkg == rightPkg) {
            _launchResult.value = SplitLaunchResult.Error("서로 다른 좌우 앱을 지정해 주세요.")
            return
        }

        _launchResult.value = SplitLaunchResult.Launching(leftPkg, rightPkg)

        if (cfg.pipLaunchMode == PipLaunchMode.FREEFORM_PIP) {
            if (ensureFreeformEnabledIfPermitted(appCtx)) {
                launchFreeformDualPip(appCtx, cfg, leftPkg, rightPkg, forceResize)
                return
            }
            val accessibilityReady = DudufixSplitAccessibilityService.currentInstance() != null ||
                isAccessibilityEnabledInSettings(appCtx) ||
                AccessibilitySelfHealer.hasWriteSecureSettings(appCtx)
            if (!accessibilityReady) {
                _launchResult.value = SplitLaunchResult.Error(
                    "DUDU 자유창 PIP를 사용하려면 ADB 1회 설정(enable_freeform_support=1)을 실행하거나 설정에서 'Android 시스템 분할'로 전환하세요."
                )
                return
            }
        }

        launchSystemSplit(appCtx, cfg, leftPkg, rightPkg, waitForBootBinding, selfHealed)
    }

    fun focusPackageInPlace(context: Context, packageName: String) {
        val appCtx = context.applicationContext
        val intent = appCtx.packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        } ?: return
        val starter = DudufixSplitAccessibilityService.currentInstance()
        runCatching {
            if (starter != null) {
                starter.startActivity(intent)
            } else {
                appCtx.startActivity(intent)
            }
        }
    }

    private fun startWithOptions(
        starter: DudufixSplitAccessibilityService?,
        appCtx: Context,
        intent: Intent,
        options: android.os.Bundle
    ) {
        if (starter != null) {
            starter.startActivity(intent, options)
        } else {
            appCtx.startActivity(intent, options)
        }
    }

    private suspend fun launchFreeformDualPip(
        appCtx: Context,
        cfg: CockpitConfig,
        leftPkg: String,
        rightPkg: String,
        forceResize: Boolean
    ) {
        val leftIntent = appCtx.packageManager.getLaunchIntentForPackage(leftPkg)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        val rightIntent = appCtx.packageManager.getLaunchIntentForPackage(rightPkg)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        if (leftIntent == null || rightIntent == null) {
            _launchResult.value = SplitLaunchResult.Error("런처 인텐트를 생성할 수 없습니다.")
            return
        }

        if (cockpitInMultiWindow) {
            val service = DudufixSplitAccessibilityService.currentInstance()
            if (service != null) {
                service.triggerSplitScreen()
                delay(SPLIT_EXIT_SETTLE_MILLIS)
            }
        }

        val canMaskCaption = Settings.canDrawOverlays(appCtx)
        if (canMaskCaption) {
            runCatching { DudufixHudOverlayService.startOrUpdate(appCtx) }
        }

        val layout = computeActiveFreeformPipLayout(
            context = appCtx,
            leftWeight = cfg.splitRatio.leftWeight,
            canMaskCaption = canMaskCaption
        )
        val leftBounds = layout.leftBounds
        val rightBounds = layout.rightBounds

        val starter = DudufixSplitAccessibilityService.currentInstance()
        val leftOpts = buildFreeformActivityOptionsBundle(leftBounds.toAndroidRect())
        val rightOpts = buildFreeformActivityOptionsBundle(rightBounds.toAndroidRect())
        val targetPackages = setOf(leftPkg, rightPkg)
        val expectedMap = mapOf(leftPkg to leftBounds, rightPkg to rightBounds)

        if (!forceResize || starter == null) {
            startWithOptions(starter, appCtx, leftIntent, leftOpts)
            delay(420L)
            startWithOptions(starter, appCtx, rightIntent, rightOpts)
        } else if (starter.doVisibleWindowsMatchBounds(expectedMap, tolerancePx = 8)) {
            startWithOptions(starter, appCtx, leftIntent, leftOpts)
            delay(260L)
            startWithOptions(starter, appCtx, rightIntent, rightOpts)
        } else {
            DudufixHudOverlayService.setTopBarTemporarilyHidden(true)
            try {
                delay(90L)
                val closedCount = starter.closeFreeformWindowsForPackages(targetPackages)
                if (closedCount > 0) {
                    delay(450L)
                }

                startWithOptions(starter, appCtx, leftIntent, leftOpts)
                delay(420L)
                startWithOptions(starter, appCtx, rightIntent, rightOpts)

                if (closedCount == 0) {
                    delay(450L)
                    if (!starter.doVisibleWindowsMatchBounds(expectedMap, tolerancePx = 8)) {
                        val retryClosed = starter.closeFreeformWindowsForPackages(targetPackages)
                        if (retryClosed > 0) {
                            delay(450L)
                            startWithOptions(starter, appCtx, leftIntent, leftOpts)
                            delay(420L)
                            startWithOptions(starter, appCtx, rightIntent, rightOpts)
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    delay(120L)
                    DudufixHudOverlayService.setTopBarTemporarilyHidden(false)
                }
            }
        }
        if (starter != null) {
            delay(550L)
            if (!starter.areVisiblePackagesPresent(targetPackages)) {
                focusPackageInPlace(appCtx, leftPkg)
                delay(260L)
                focusPackageInPlace(appCtx, rightPkg)
            }
        }
        DudufixHudOverlayService.notifySeamLayoutUpdated(focusedRight = true)
        DudufixHudOverlayService.setCockpitVisible(false)
        _launchResult.value = SplitLaunchResult.Requested(leftPkg, rightPkg)
    }

    private suspend fun launchSystemSplit(
        appCtx: Context,
        cfg: CockpitConfig,
        leftPkg: String,
        rightPkg: String,
        waitForBootBinding: Boolean,
        selfHealed: Boolean
    ) {
        val isLandscape = appCtx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        @Suppress("DEPRECATION")
        val rotation = (appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        val (firstPkg, secondPkg) = resolveSplitLaunchOrder(
            leftPkg = leftPkg,
            rightPkg = rightPkg,
            primaryDocksOnRight = isPrimaryDockOnRight(rotation, isLandscape)
        )

        val firstIntent = appCtx.packageManager.getLaunchIntentForPackage(firstPkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        val secondIntent = appCtx.packageManager.getLaunchIntentForPackage(secondPkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }

        if (firstIntent == null || secondIntent == null) {
            _launchResult.value = SplitLaunchResult.Error("런처 인텐트를 생성할 수 없습니다.")
            return
        }
        var service = DudufixSplitAccessibilityService.currentInstance()
        val shouldWaitForBind = waitForBootBinding || selfHealed || isAccessibilityEnabledInSettings(appCtx)
        if (service == null && shouldWaitForBind) {
            var attempts = 0
            while (service == null && attempts < INITIAL_BIND_POLL_ATTEMPTS) {
                delay(BIND_POLL_MILLIS)
                service = DudufixSplitAccessibilityService.currentInstance()
                attempts++
            }
            if (service != null) delay(if (waitForBootBinding) BOOT_SYSTEMUI_SETTLE_MILLIS else 200L)
        }

        if (service == null && AccessibilitySelfHealer.hasWriteSecureSettings(appCtx)) {
            if (AccessibilitySelfHealer.forceRebindAccessibilityService(appCtx)) {
                var attempts = 0
                while (service == null && attempts < REBIND_POLL_ATTEMPTS) {
                    delay(BIND_POLL_MILLIS)
                    service = DudufixSplitAccessibilityService.currentInstance()
                    attempts++
                }
                if (service != null) delay(200L)
            }
        }

        if (service == null) {
            val enabledInSettings = isAccessibilityEnabledInSettings(appCtx)
            val missingPermission = SplitLaunchResult.NeedsAccessibilityPermission(
                if (enabledInSettings) {
                    "접근성 스위치는 켜져 있으나 FYT 시스템이 분할 서비스를 중지했습니다. '접근성 열기'에서 스위치를 한 번 껐다가 다시 켜거나 ADB 자동복구(WRITE_SECURE_SETTINGS) 권한을 부여하세요."
                } else {
                    "원터치 듀얼 분할 실행을 위해 접근성에서 'Dudufix 듀얼 PIP 분할 실행 서비스'를 활성화하세요."
                }
            )
            _launchResult.value = missingPermission
            if (waitForBootBinding && Settings.canDrawOverlays(appCtx)) {
                val cockpitIntent = Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                runCatching { appCtx.startActivity(cockpitIntent) }
            }
            return
        }

        if (cfg.hudEnabled && Settings.canDrawOverlays(appCtx)) {
            runCatching { DudufixHudOverlayService.startOrUpdate(appCtx) }
        }
        if (cockpitInMultiWindow) {
            service.triggerSplitScreen()
            delay(SPLIT_EXIT_SETTLE_MILLIS)
        }
        service.startActivity(firstIntent)
        awaitFocusMatch(expectedPackage = firstPkg, timeoutMillis = LEFT_FOREGROUND_TIMEOUT_MILLIS)
        delay(SPLIT_SETTLE_DELAY_MILLIS)

        if (!service.triggerSplitScreen()) {
            _launchResult.value = SplitLaunchResult.Error(
                "시스템 분할 화면 호출이 거부되었습니다. 기기의 멀티윈도우 설정을 확인하세요."
            )
            return
        }

        awaitFocusChangeAwayFrom(packageName = firstPkg, timeoutMillis = SPLIT_ENTER_TIMEOUT_MILLIS)
        delay(ADJACENT_LAUNCH_DELAY_MILLIS)
        service.startActivity(secondIntent)
        _launchResult.value = SplitLaunchResult.Requested(leftPkg, rightPkg)
    }

    private suspend fun awaitFocusMatch(expectedPackage: String, timeoutMillis: Long) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (DudufixSplitAccessibilityService.lastFocusedPackage.value == expectedPackage) {
                return
            }
            delay(FOREGROUND_POLL_MILLIS)
        }
    }

    private suspend fun awaitFocusChangeAwayFrom(packageName: String, timeoutMillis: Long) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            val focused = DudufixSplitAccessibilityService.lastFocusedPackage.value
            if (!focused.isNullOrBlank() && focused != packageName) {
                return
            }
            delay(FOREGROUND_POLL_MILLIS)
        }
    }

    fun canAutoLaunchOnAppOpen(context: Context, config: CockpitConfig): Boolean {
        val appCtx = context.applicationContext
        val left = resolveInstalledLeftPackage(appCtx, config.leftPackage) ?: return false
        val right = resolveInstalledRightPackage(appCtx, config.rightPackage) ?: return false
        if (left == right) return false
        if (config.pipLaunchMode == PipLaunchMode.FREEFORM_PIP && ensureFreeformEnabledIfPermitted(appCtx)) {
            return true
        }
        return DudufixSplitAccessibilityService.currentInstance() != null ||
            isAccessibilityEnabledInSettings(appCtx) ||
            AccessibilitySelfHealer.hasWriteSecureSettings(appCtx)
    }

    fun launchSingleApp(context: Context, packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return false
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun listInstalledLaunchablePackages(context: Context): List<Pair<String, String>> {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        return resolved.map {
            it.activityInfo.packageName to it.loadLabel(pm).toString()
        }.distinctBy { it.first }.sortedBy { it.second }
    }
}

internal fun shouldTriggerAutoLaunchOnOpen(
    intentAction: String?,
    hasSavedInstanceState: Boolean,
    openSettingsAction: String = MainActivity.ACTION_OPEN_SETTINGS
): Boolean {
    if (hasSavedInstanceState) return false
    if (intentAction == openSettingsAction) return false
    return intentAction == null || intentAction == Intent.ACTION_MAIN
}

internal fun isPrimaryDockOnRight(rotation: Int, isLandscape: Boolean): Boolean {
    if (!isLandscape) return false
    return rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_270
}

internal fun resolveSplitLaunchOrder(
    leftPkg: String,
    rightPkg: String,
    primaryDocksOnRight: Boolean
): Pair<String, String> = if (primaryDocksOnRight) {
    rightPkg to leftPkg
} else {
    leftPkg to rightPkg
}
