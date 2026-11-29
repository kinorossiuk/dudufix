package com.dudufix.cockpit.service

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import com.dudufix.cockpit.MainActivity
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.PipLaunchMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
    private const val LEFT_FOREGROUND_TIMEOUT_MILLIS = 5000L
    private const val SPLIT_ENTER_TIMEOUT_MILLIS = 3000L
    private const val SPLIT_EXIT_SETTLE_MILLIS = 480L
    private const val SPLIT_SETTLE_DELAY_MILLIS = 260L
    private const val BIND_POLL_MILLIS = 400L
    private const val INITIAL_BIND_POLL_ATTEMPTS = 6
    private const val REBIND_POLL_ATTEMPTS = 14
    private const val BOOT_SYSTEMUI_SETTLE_MILLIS = 1200L
    private const val FREEFORM_PANE_TIMEOUT_MILLIS = 5000L
    private const val TAG = "DudufixPip"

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

    fun clearStatusIfAccessibilityConnected() {
        if (_launchResult.value is SplitLaunchResult.NeedsAccessibilityPermission &&
            DudufixSplitAccessibilityService.currentInstance() != null
        ) {
            _launchResult.value = SplitLaunchResult.Idle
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
                    action = if (openSettings) MainActivity.ACTION_OPEN_SETTINGS else MainActivity.ACTION_SHOW_PIP_STATUS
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
            val error = when (prepareFreeformSupport(appCtx)) {
                FreeformSupport.READY -> null
                FreeformSupport.RESTART_REQUIRED ->
                    "자유창 설정을 적용했습니다. 헤드유닛을 완전히 재부팅한 뒤 듀얼 PIP를 다시 실행하세요."
                FreeformSupport.DISABLED ->
                    "자유창이 꺼져 있습니다. 개발자 옵션 또는 FYT용 ADB 초기 설정에서 자유창을 켠 뒤 헤드유닛을 재부팅하세요."
            }
            if (error != null) {
                _launchResult.value = SplitLaunchResult.Error(error)
                return
            }
        }

        val service = awaitAccessibilityService(appCtx, waitForBootBinding, selfHealed) ?: return
        if (cfg.pipLaunchMode == PipLaunchMode.FREEFORM_PIP) {
            launchFreeformDualPip(service, cfg, leftPkg, rightPkg, forceResize)
        } else {
            launchSystemSplit(service, cfg, leftPkg, rightPkg)
        }
    }

    fun focusPackageInPlace(context: Context, packageName: String) {
        val service = DudufixSplitAccessibilityService.currentInstance() ?: return
        val cfg = CockpitPreferences(context).load()
        val leftPkg = resolveInstalledLeftPackage(context, cfg.leftPackage) ?: return
        val rightPkg = resolveInstalledRightPackage(context, cfg.rightPackage) ?: return
        val layout = computeActiveFreeformPipLayout(context, cfg.splitRatio.leftWeight)
        val expected = mapOf(leftPkg to layout.leftBounds, rightPkg to layout.rightBounds)
        val bounds = expected[packageName] ?: return
        if (!service.doVisibleWindowsMatchBounds(expected)) return
        val intent = freeformLaunchIntent(context, packageName) ?: return
        runCatching { service.startActivity(intent, buildFreeformActivityOptionsBundle(bounds.toAndroidRect())) }
    }

    private fun freeformLaunchIntent(context: Context, packageName: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }

    private suspend fun launchFreeformDualPip(
        service: DudufixSplitAccessibilityService,
        cfg: CockpitConfig,
        leftPkg: String,
        rightPkg: String,
        forceResize: Boolean
    ) {
        val leftIntent = freeformLaunchIntent(service, leftPkg)
        val rightIntent = freeformLaunchIntent(service, rightPkg)
        if (leftIntent == null || rightIntent == null) {
            _launchResult.value = SplitLaunchResult.Error("런처 인텐트를 생성할 수 없습니다.")
            return
        }
        if (Settings.canDrawOverlays(service)) {
            runCatching { DudufixHudOverlayService.startOrUpdate(service) }
        }

        val layout = computeActiveFreeformPipLayout(service.applicationContext, cfg.splitRatio.leftWeight)
        val expected = mapOf(leftPkg to layout.leftBounds, rightPkg to layout.rightBounds)
        DudufixHudOverlayService.setTopBarTemporarilyHidden(true)
        try {
            if (cockpitInMultiWindow && service.triggerSplitScreen()) {
                delay(SPLIT_EXIT_SETTLE_MILLIS)
            }
            if (!ensureFreeformPane(service, leftPkg, leftIntent, layout.leftBounds, forceResize)) {
                showLaunchFailure(service, "좌측 앱이 지정된 자유창에 열리지 않았습니다. FYT 자유창 설정과 재부팅 여부를 확인하세요.")
                return
            }
            if (!ensureFreeformPane(service, rightPkg, rightIntent, layout.rightBounds, forceResize) ||
                !awaitWindowBounds(service, expected)
            ) {
                showLaunchFailure(service, "두 앱을 상단 메뉴 아래에 나란히 배치하지 못했습니다. FYT 자유창 설정을 확인하세요.")
                return
            }

            _launchResult.value = SplitLaunchResult.Requested(leftPkg, rightPkg)
            val focusedPackage = service.captureFreeformWindowSnapshot(expected.keys)?.focusedPackage
            DudufixHudOverlayService.notifySeamLayoutUpdated(focusedRight = focusedPackage != leftPkg)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Freeform launch failed", error)
            showLaunchFailure(service, "자유창을 여는 중 오류가 발생했습니다. 듀얼 PIP를 다시 실행하세요.")
        } finally {
            DudufixHudOverlayService.setTopBarTemporarilyHidden(false)
        }
    }

    private suspend fun ensureFreeformPane(
        service: DudufixSplitAccessibilityService,
        packageName: String,
        intent: Intent,
        bounds: FreeformWindowRect,
        forceResize: Boolean
    ): Boolean {
        val expected = mapOf(packageName to bounds)
        if (service.doVisibleWindowsMatchBounds(expected)) return true

        val options = buildFreeformActivityOptionsBundle(bounds.toAndroidRect())
        service.startActivity(intent, options)
        if (awaitWindowBounds(service, expected)) return true

        val snapshot = service.captureFreeformWindowSnapshot(expected.keys)
        val actual = snapshot?.visibleBoundsByPackage?.get(packageName) ?: return false
        Log.w(TAG, "Unexpected window for ${packageName}: expected=${bounds}, actual=${actual}")

        if (forceResize && service.closeFreeformWindowsForPackages(expected.keys) > 0) {
            delay(SPLIT_EXIT_SETTLE_MILLIS)
            service.startActivity(intent, options)
        } else {
            if (Build.VERSION.SDK_INT > Build.VERSION_CODES.Q || !canLaunchSeparateTask(service, intent)) {
                return false
            }
            // Android 10 may bring the existing fullscreen task forward despite the requested bounds.
            service.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK), options)
        }
        return awaitWindowBounds(service, expected)
    }

    @Suppress("DEPRECATION")
    private fun canLaunchSeparateTask(context: Context, intent: Intent): Boolean {
        val info = context.packageManager.resolveActivity(intent, 0)?.activityInfo ?: return false
        return (info.launchMode == ActivityInfo.LAUNCH_MULTIPLE || info.launchMode == ActivityInfo.LAUNCH_SINGLE_TOP) &&
            info.documentLaunchMode != ActivityInfo.DOCUMENT_LAUNCH_NEVER &&
            info.documentLaunchMode != ActivityInfo.DOCUMENT_LAUNCH_INTO_EXISTING
    }

    private suspend fun awaitWindowBounds(
        service: DudufixSplitAccessibilityService,
        expected: Map<String, FreeformWindowRect>
    ): Boolean = awaitWindowLayout(FREEFORM_PANE_TIMEOUT_MILLIS) {
        service.doVisibleWindowsMatchBounds(expected)
    }

    private fun showLaunchFailure(service: DudufixSplitAccessibilityService, message: String) {
        _launchResult.value = SplitLaunchResult.Error(message)
        val cockpitIntent = Intent(service, MainActivity::class.java).apply {
            action = MainActivity.ACTION_SHOW_PIP_STATUS
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { service.startActivity(cockpitIntent) }
            .onFailure { Log.w(TAG, "Could not return to Cockpit after launch failure", it) }
    }

    private suspend fun launchSystemSplit(
        service: DudufixSplitAccessibilityService,
        cfg: CockpitConfig,
        leftPkg: String,
        rightPkg: String
    ) {
        val appCtx = service.applicationContext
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
        if (cfg.hudEnabled && Settings.canDrawOverlays(appCtx)) {
            runCatching { DudufixHudOverlayService.startOrUpdate(appCtx) }
        }
        if (cockpitInMultiWindow) {
            service.triggerSplitScreen()
            delay(SPLIT_EXIT_SETTLE_MILLIS)
        }
        val (screenWidth, screenHeight) = measureFreeformScreenSize(appCtx)
        val splitExtent = if (isLandscape) screenWidth else screenHeight
        val packages = setOf(leftPkg, rightPkg)
        service.startActivity(firstIntent)
        if (!awaitWindowLayout(LEFT_FOREGROUND_TIMEOUT_MILLIS) {
                service.resolveFocusedApplicationPackage() == firstPkg
            }
        ) {
            showLaunchFailure(service, "첫 앱을 열지 못했습니다. 듀얼 분할을 다시 실행하세요.")
            return
        }
        delay(SPLIT_SETTLE_DELAY_MILLIS)

        if (!service.triggerSplitScreen()) {
            showLaunchFailure(service,
                "시스템 분할 화면 호출이 거부되었습니다. 기기의 멀티윈도우 설정을 확인하세요."
            )
            return
        }

        if (!awaitWindowLayout(SPLIT_ENTER_TIMEOUT_MILLIS) {
                val bounds = service.captureFreeformWindowSnapshot(packages)?.visibleBoundsByPackage?.get(firstPkg)
                bounds != null && isSystemSplitPane(bounds, isLandscape, splitExtent)
            }
        ) {
            showLaunchFailure(service, "첫 앱이 시스템 분할 화면에 들어가지 못했습니다.")
            return
        }
        service.startActivity(secondIntent)
        if (!awaitWindowLayout(LEFT_FOREGROUND_TIMEOUT_MILLIS) {
                val windows = service.captureFreeformWindowSnapshot(packages)?.visibleBoundsByPackage.orEmpty()
                areSystemSplitPanes(windows[leftPkg], windows[rightPkg], isLandscape, splitExtent)
            }
        ) {
            showLaunchFailure(service, "두 앱을 시스템 분할 화면에 나란히 배치하지 못했습니다.")
            return
        }
        _launchResult.value = SplitLaunchResult.Requested(leftPkg, rightPkg)
    }

    private suspend fun awaitAccessibilityService(
        appCtx: Context,
        waitForBootBinding: Boolean,
        selfHealed: Boolean
    ): DudufixSplitAccessibilityService? {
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
                    action = MainActivity.ACTION_SHOW_PIP_STATUS
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                runCatching { appCtx.startActivity(cockpitIntent) }
            }
            return null
        }
        return service
    }

    private suspend fun awaitWindowLayout(timeoutMillis: Long, matches: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (matches()) return true
            delay(FOREGROUND_POLL_MILLIS)
        }
        return matches()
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

internal fun isSystemSplitPane(bounds: FreeformWindowRect, isLandscape: Boolean, splitExtent: Int): Boolean {
    val extent = if (isLandscape) bounds.right - bounds.left else bounds.bottom - bounds.top
    return extent in (splitExtent / 7)..(splitExtent * 6 / 7)
}

internal fun areSystemSplitPanes(
    first: FreeformWindowRect?,
    second: FreeformWindowRect?,
    isLandscape: Boolean,
    splitExtent: Int
): Boolean {
    if (first == null || second == null ||
        !isSystemSplitPane(first, isLandscape, splitExtent) ||
        !isSystemSplitPane(second, isLandscape, splitExtent)
    ) return false

    val gap = if (isLandscape) second.left - first.right else second.top - first.bottom
    val totalExtent = if (isLandscape) second.right - first.left else second.bottom - first.top
    return gap in -(splitExtent / 50)..(splitExtent / 10) && totalExtent >= splitExtent * 3 / 4
}
