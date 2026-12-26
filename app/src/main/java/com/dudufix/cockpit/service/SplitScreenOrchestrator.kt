package com.dudufix.cockpit.service

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import com.dudufix.cockpit.MainActivity
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.PipLaunchMode
import com.dudufix.cockpit.data.SplitRatioPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SPLIT_ENTER_TIMEOUT_MILLIS = 3000L
private const val SPLIT_ENTER_API29_TIMEOUT_MILLIS = 6000L
private const val SPLIT_ENTER_API29_CORRECTED_TIMEOUT_MILLIS = 12_000L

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

    fun isLaunching(): Boolean = launching

    fun canStartAutomatic(now: Long): Boolean = !launching && now >= nextAutomaticLaunchMillis

    fun finish(now: Long) {
        launching = false
        nextAutomaticLaunchMillis = now + automaticCooldownMillis
    }

    /**
     * Releases the gate without starting (and without keeping) an automatic
     * cooldown. Used when an automatic recovery is canceled by the driver
     * leaving PIP, and before running a wake/boot launch that was queued while
     * a relayout was in progress: neither may be ignored by the cooldown
     * window that belonged to the previous launch.
     */
    fun abort() {
        launching = false
        nextAutomaticLaunchMillis = 0L
    }
}

/**
 * Orchestrates launching Left (YouTube Music) and Right (Naver Map) apps into Android 10 split-screen.
 */
object SplitScreenOrchestrator {
    private const val FOREGROUND_POLL_MILLIS = 80L
    private const val LEFT_FOREGROUND_TIMEOUT_MILLIS = 5000L
    private const val SPLIT_RETRY_EXIT_TIMEOUT_MILLIS = 6000L
    private const val SPLIT_EXIT_SETTLE_MILLIS = 480L
    private const val SPLIT_SETTLE_DELAY_MILLIS = 260L
    private const val SPLIT_ADJACENT_SETTLE_MILLIS = 300L
    private const val SPLIT_SECOND_PANE_TIMEOUT_MILLIS = 7000L
    private const val SPLIT_SECOND_RETRY_DELAY_MILLIS = 2200L
    private const val BIND_POLL_MILLIS = 400L
    private const val INITIAL_BIND_POLL_ATTEMPTS = 6
    private const val REBIND_POLL_ATTEMPTS = 14
    private const val BOOT_SYSTEMUI_SETTLE_MILLIS = 1200L
    private const val FREEFORM_PANE_TIMEOUT_MILLIS = 5000L
    private const val FREEFORM_COLD_START_TIMEOUT_MILLIS = 10_000L
    private const val FREEFORM_TOP_BAR_TIMEOUT_MILLIS = 5000L
    private const val RECOVERY_LEAVE_GRACE_MILLIS = 1500L
    private const val TAG = "DudufixPip"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val launchGate = SplitLaunchGate(4000L)
    private val wakeRecovery = FreeformWakeRecovery()

    internal fun beginFreeformWake(): Boolean = wakeRecovery.arm(SystemClock.elapsedRealtime())

    internal fun onScreenOff() {
        wakeRecovery.sleep()
        if (pendingWakeLaunch?.automatic == true) {
            pendingWakeLaunch = null
            pendingWakeContext = null
        }
        if (currentLaunchWakeLike || currentLaunchCancellable) launchJob?.cancel()
    }

    internal fun restoreMissingWakePanes(
        context: Context, snapshot: FreeformWindowSnapshot,
        expected: Map<String, FreeformWindowRect>, home: Boolean
    ): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!wakeRecovery.shouldRestore(
                now, snapshot.focusedPackage, expected.keys, home,
                doesSnapshotMatchFreeformLayout(snapshot, expected), launchGate.canStartAutomatic(now)
            )
        ) return false
        Log.i(TAG, "Restoring missing panes after wake: home=$home visible=${snapshot.visibleBoundsByPackage.keys}")
        launchDualSplit(context, automatic = true, forceResize = true, queueIfBusy = true)
        return true
    }

    @Volatile
    private var cockpitInMultiWindow: Boolean = false
    @Volatile
    private var exitingSplitForCockpit: Boolean = false

    /**
     * True only while this app owns a freeform PIP pair that is still the
     * driver's active layout. It is cleared as soon as the driver leaves the
     * pair (home screen, another app) or a new launch starts, so a later
     * single-app launch is never forced back into PIP.
     */
    private val _freeformPipSessionActive = MutableStateFlow(false)
    val freeformPipSessionActiveFlow: StateFlow<Boolean> = _freeformPipSessionActive.asStateFlow()
    @Volatile
    private var retainedLayout: RetainedFreeformLayout? = null

    internal fun activeFreeformWeight(context: Context, cfg: CockpitConfig): Float {
        val retained = retainedLayout ?: return cfg.splitRatio.leftWeight
        val left = resolveInstalledLeftPackage(context, cfg.leftPackage)
        val right = resolveInstalledRightPackage(context, cfg.rightPackage)
        if (cfg.pipLaunchMode != PipLaunchMode.FREEFORM_PIP ||
            !retained.matches(
                left, right, cfg.splitRatio,
                computeActiveFreeformPipLayout(context, cfg.splitRatio.leftWeight)
            )
        ) {
            retainedLayout = null
            return cfg.splitRatio.leftWeight
        }
        return retained.ratio.leftWeight
    }

    private var launchJob: Job? = null
    private var pipDiagnostics: PipDiagnostics? = null
    @Volatile
    private var currentLaunchCancellable: Boolean = false
    @Volatile
    private var currentLaunchWakeLike: Boolean = false
    @Volatile
    private var automaticLaunchCanceled: Boolean = false
    @Volatile
    private var recoveryLeavePending: Boolean = false

    /**
     * True only after this app itself finished a system split launch. Used to
     * decide whether side-by-side windows may be treated as an already-open
     * system split instead of the app's own freeform PIP pair.
     */
    @Volatile
    private var lastLaunchWasSystemSplit: Boolean = false
    private var pendingRecoveryCancelJob: Job? = null
    /**
     * A queued boot/wake launch is stored as data, not as a lambda. A boot
     * request must keep [PendingWakeLaunch.waitForBootBinding] even when a
     * screen-on signal that does not need the binding arrives afterwards.
     */
    private var pendingWakeLaunch: PendingWakeLaunch? = null
    @SuppressLint("StaticFieldLeak")
    private var pendingWakeContext: Context? = null

    fun isFreeformPipSessionActive(): Boolean = _freeformPipSessionActive.value

    internal fun canMoveCockpitForExistingFreeform(context: Context, cfg: CockpitConfig): Boolean {
        val settings = readFreeformDeviceSettings(context)
        val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        val restartPending = bootCount >= 0 && CockpitPreferences(context).freeformSettingsChangedOnBoot(bootCount)
        val supportReadyWithoutChanges = settings.support(restartPending) == FreeformSupport.READY &&
            (!AccessibilitySelfHealer.hasWriteSecureSettings(context) || settings.changesNeeded().isEmpty())
        return canMoveCockpitForFreeform(
            serviceConnected = DudufixSplitAccessibilityService.currentInstance() != null,
            leftPackage = resolveInstalledLeftPackage(context, cfg.leftPackage),
            rightPackage = resolveInstalledRightPackage(context, cfg.rightPackage),
            overlayAllowed = Settings.canDrawOverlays(context),
            supportReadyWithoutChanges = supportReadyWithoutChanges,
            launchInProgress = launchGate.isLaunching()
        )
    }

    fun clearFreeformPipSession() {
        _freeformPipSessionActive.value = false
        retainedLayout = null
    }

    /**
     * The driver left the pair. Drop the session and stop an in-flight drift
     * recovery, otherwise it keeps moving windows and can open the failure
     * screen on top of the home screen.
     *
     * Boot and wake auto launches are deliberately not cancellable: during
     * ignition or sleep wake the launcher can briefly get focus before the two
     * apps appear, and canceling there would drop the scheduled PIP restore.
     *
     * [homeFocus] is true only when the outside focus is the home launcher.
     * The relayout itself can flash the launcher while it closes and reopens
     * the two windows, so only that case gets a short grace before the cancel.
     * Switching to any other app cancels immediately, otherwise a recovery
     * that is reopening the windows could cover the new screen.
     */
    fun leaveFreeformPipSession(homeFocus: Boolean) {
        _freeformPipSessionActive.value = false
        val job = launchJob
        if (job == null || !currentLaunchCancellable || !job.isActive) {
            retainedLayout = null
            return
        }
        if (!homeFocus) {
            retainedLayout = null
            pendingRecoveryCancelJob?.cancel()
            pendingRecoveryCancelJob = null
            recoveryLeavePending = true
            automaticLaunchCanceled = true
            job.cancel()
            return
        }
        recoveryLeavePending = true
        if (pendingRecoveryCancelJob?.isActive == true) return
        pendingRecoveryCancelJob = scope.launch {
            delay(RECOVERY_LEAVE_GRACE_MILLIS)
            if (job.isActive) {
                retainedLayout = null
                automaticLaunchCanceled = true
                job.cancel()
            }
            recoveryLeavePending = false
        }
    }

    /**
     * Focus returned to one of the PIP apps. A leave-cancellation that was only
     * caused by the relayout's transient launcher focus is dropped.
     */
    fun onFreeformPairFocused() {
        recoveryLeavePending = false
        pendingRecoveryCancelJob?.cancel()
        pendingRecoveryCancelJob = null
    }

    private val _launchResult = MutableStateFlow<SplitLaunchResult>(SplitLaunchResult.Idle)
    val launchResult: StateFlow<SplitLaunchResult> = _launchResult.asStateFlow()

    fun setCockpitInMultiWindow(inMultiWindow: Boolean) {
        cockpitInMultiWindow = inMultiWindow
    }

    fun clearStatus(prefs: CockpitPreferences? = null) {
        clearFreeformPipSession()
        lastLaunchWasSystemSplit = false
        prefs?.setLastLaunchWasSystemSplit(false)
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
        val resolver = context.contentResolver
        val service = ComponentName(context, DudufixSplitAccessibilityService::class.java)
        return runCatching {
            Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 &&
                Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                    .orEmpty()
                    .split(':')
                    .any { ComponentName.unflattenFromString(it.trim()) == service }
        }.getOrDefault(false)
    }

    fun resolveInstalledLeftPackage(context: Context, preferred: String): String? =
        resolveInstalledSplitPackage(preferred) { isLaunchable(context, it) }

    fun resolveInstalledRightPackage(context: Context, preferred: String): String? =
        resolveInstalledSplitPackage(preferred) { isLaunchable(context, it) }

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
        forceResize: Boolean = false,
        cancellableRecovery: Boolean = false,
        queueIfBusy: Boolean = false,
        preferExistingFreeform: Boolean = automatic,
        coldBoot: Boolean = false
    ) {
        val appContext = context.applicationContext
        if (!automatic && !preferExistingFreeform) wakeRecovery.cancel()
        if (launchGate.isLaunching()) {
            if (!automatic && currentLaunchCancellable && launchJob?.isActive == true) {
                pipDiagnostics?.record("Manual request supersedes active drift recovery")
                pendingRecoveryCancelJob?.cancel()
                pendingRecoveryCancelJob = null
                recoveryLeavePending = true
                automaticLaunchCanceled = true
                pendingWakeLaunch = PendingWakeLaunch(
                    waitForBootBinding = waitForBootBinding,
                    automatic = false,
                    forceResize = forceResize,
                    cancellableRecovery = false,
                    preferExistingFreeform = preferExistingFreeform
                )
                pendingWakeContext = appContext
                launchJob?.cancel()
                return
            }
            if (!automatic) pipDiagnostics?.record("Manual request ignored: placement already in progress")
            // A screen-on/boot broadcast is delivered to both the HUD and the
            // accessibility service, so the same wake signal can arrive twice.
            // If the running launch is itself a wake/boot launch, the duplicate
            // must be dropped instead of queued: queueing it would run the
            // split a second time and can toggle system split screen off.
            if (shouldQueueWakeLaunch(queueIfBusy, currentLaunchWakeLike)) {
                // A wake/boot signal that arrives while a relayout is closing
                // and reopening the windows must run once that relayout ends,
                // instead of being dropped by the launch gate. Merging keeps a
                // boot binding request even when a screen-on signal follows.
                pendingWakeLaunch = mergePendingWakeLaunch(
                    pendingWakeLaunch,
                    PendingWakeLaunch(
                        waitForBootBinding = waitForBootBinding,
                        automatic = automatic,
                        forceResize = forceResize,
                        cancellableRecovery = cancellableRecovery,
                        preferExistingFreeform = preferExistingFreeform,
                        coldBoot = coldBoot
                    )
                )
                pendingWakeContext = appContext
            }
            return
        }
        if (!launchGate.tryStart(automatic, SystemClock.elapsedRealtime())) return
        currentLaunchCancellable = cancellableRecovery
        currentLaunchWakeLike = queueIfBusy
        automaticLaunchCanceled = false
        recoveryLeavePending = false
        pendingRecoveryCancelJob?.cancel()
        pendingRecoveryCancelJob = null
        // Start synchronously so cancellation always reaches the try/finally
        // below and the launch gate can never be left locked.
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var wasCancelled = false
            try {
                pipDiagnostics = PipDiagnostics.start(automatic)
                pipDiagnostics?.record(
                    "Launch automatic=$automatic boot=$waitForBootBinding " +
                        "wake=$queueIfBusy recovery=$cancellableRecovery forceResize=$forceResize preferExisting=$preferExistingFreeform"
                )
                requestDualSplit(appContext, waitForBootBinding, forceResize, preferExistingFreeform, coldBoot)
            } catch (cancelled: CancellationException) {
                wasCancelled = true
                throw cancelled
            } catch (error: Exception) {
                pipDiagnostics?.record("Launch exception: ${error.javaClass.simpleName}")
                _launchResult.value = SplitLaunchResult.Error("듀얼 분할 실행 오류: ${error.message ?: "알 수 없는 오류"}")
            } finally {
                pipDiagnostics?.let { diagnostics ->
                    val outcome = if (wasCancelled) "Cancelled" else _launchResult.value.javaClass.simpleName
                    diagnostics.record("Result: $outcome")
                    runCatching { diagnostics.save(appContext) }
                        .onFailure { Log.w(TAG, "Could not save PIP diagnostics", it) }
                }
                pipDiagnostics = null
                val canceled = currentLaunchCancellable && automaticLaunchCanceled
                val queued = pendingWakeLaunch
                val queuedContext = pendingWakeContext
                pendingWakeLaunch = null
                pendingWakeContext = null
                // A queued wake launch continues this work immediately, so it
                // must not be blocked by the automatic cooldown.
                if (wasCancelled || canceled || queued != null) {
                    launchGate.abort()
                } else {
                    launchGate.finish(SystemClock.elapsedRealtime())
                }
                currentLaunchCancellable = false
                currentLaunchWakeLike = false
                launchJob = null
                recoveryLeavePending = false
                pendingRecoveryCancelJob?.cancel()
                pendingRecoveryCancelJob = null
                if (_launchResult.value is SplitLaunchResult.Launching) {
                    _launchResult.value = SplitLaunchResult.Idle
                }
                if (queued != null && queuedContext != null) {
                    launchDualSplit(
                        context = queuedContext,
                        waitForBootBinding = queued.waitForBootBinding,
                        automatic = queued.automatic,
                        forceResize = queued.forceResize,
                        cancellableRecovery = queued.cancellableRecovery,
                        queueIfBusy = queued.automatic && queued.cancellableRecovery.not(),
                        preferExistingFreeform = queued.preferExistingFreeform,
                        coldBoot = queued.coldBoot
                    )
                }
            }
        }
        launchJob = job.takeIf { it.isActive }
    }

    private suspend fun requestDualSplit(
        context: Context,
        waitForBootBinding: Boolean,
        forceResize: Boolean,
        preferExistingFreeform: Boolean,
        coldBoot: Boolean
    ) {
        val appCtx = context.applicationContext
        // Any new launch starts from scratch; recovery is re-armed only after
        // the freeform pair actually reaches the finished state below.
        _freeformPipSessionActive.value = false
        val cfg = CockpitPreferences(appCtx).load()
        val leftPkg = resolveInstalledLeftPackage(appCtx, cfg.leftPackage)
        val rightPkg = resolveInstalledRightPackage(appCtx, cfg.rightPackage)
        val selfHealed = AccessibilitySelfHealer.ensureAccessibilityEnabled(appCtx)
        pipDiagnostics?.record(
            "Config mode=${cfg.pipLaunchMode} ratio=${cfg.splitRatio} " +
                "left=${cfg.leftPackage} -> $leftPkg right=${cfg.rightPackage} -> $rightPkg " +
                "accessibilitySelfHealed=$selfHealed"
        )
        pipDiagnostics?.record(
            "Accessibility switchEnabled=${isAccessibilityEnabledInSettings(appCtx)} " +
                "secureSettingsGranted=${AccessibilitySelfHealer.hasWriteSecureSettings(appCtx)}"
        )

        if (leftPkg == null || rightPkg == null) {
            val missing = buildList {
                if (leftPkg == null) add("좌측 앱(${cfg.leftPackage})")
                if (rightPkg == null) add("우측 앱(${cfg.rightPackage})")
            }.joinToString(", ")
            val errorMsg = "$missing 이(가) 기기에 설치되어 있지 않습니다."
            _launchResult.value = SplitLaunchResult.Error(errorMsg)
            if (!currentLaunchWakeLike && !currentLaunchCancellable && !DudufixHudOverlayService.isCockpitVisible()) {
                DudufixSplitAccessibilityService.currentInstance()?.let { showLaunchFailure(it, errorMsg) }
            }
            return
        }
        if (!areDistinctSplitPackages(leftPkg, rightPkg)) {
            val errorMsg = "서로 다른 좌우 앱을 지정해 주세요."
            _launchResult.value = SplitLaunchResult.Error(errorMsg)
            if (!currentLaunchWakeLike && !currentLaunchCancellable && !DudufixHudOverlayService.isCockpitVisible()) {
                DudufixSplitAccessibilityService.currentInstance()?.let { showLaunchFailure(it, errorMsg) }
            }
            return
        }

        _launchResult.value = SplitLaunchResult.Launching(leftPkg, rightPkg)

        val service = awaitAccessibilityService(appCtx, waitForBootBinding, selfHealed)
        pipDiagnostics?.record("Accessibility connected=${service != null}")
        if (service == null) return

        if (cfg.pipLaunchMode == PipLaunchMode.FREEFORM_PIP) {
            val preparation = prepareFreeformSupport(appCtx)
            pipDiagnostics?.record("Freeform configuration (not proof of placement): ${preparation.support} settingsBeforeLaunch=${preparation.settings}")
            val error = when (preparation.support) {
                FreeformSupport.READY -> null
                FreeformSupport.RESTART_REQUIRED ->
                    "자유창 설정을 적용했습니다. 헤드유닛을 완전히 재부팅한 뒤 듀얼 PIP를 다시 실행하세요."
                FreeformSupport.DISABLED ->
                    "자유창이 꺼져 있습니다. 개발자 옵션 또는 FYT용 ADB 초기 설정에서 자유창을 켠 뒤 헤드유닛을 재부팅하세요."
            }
            if (error != null) {
                showLaunchFailure(service, error)
                return
            }
        }

        if (cfg.pipLaunchMode == PipLaunchMode.FREEFORM_PIP) {
            launchFreeformDualPip(service, cfg, leftPkg, rightPkg, forceResize, preferExistingFreeform, coldBoot)
        } else {
            retainedLayout = null
            launchSystemSplit(service, cfg, leftPkg, rightPkg)
        }
    }

    suspend fun focusPackageInPlace(context: Context, packageName: String): Boolean {
        val service = DudufixSplitAccessibilityService.currentInstance() ?: return false
        val appCtx = context.applicationContext
        val bounds = withContext(Dispatchers.Default) {
            val cfg = CockpitPreferences(appCtx).load()
            val leftPkg = resolveInstalledLeftPackage(appCtx, cfg.leftPackage) ?: return@withContext null
            val rightPkg = resolveInstalledRightPackage(appCtx, cfg.rightPackage) ?: return@withContext null
            val layout = computeActiveFreeformPipLayout(service, activeFreeformWeight(service, cfg))
            val expected = mapOf(leftPkg to layout.leftBounds, rightPkg to layout.rightBounds)
            val targetBounds = expected[packageName] ?: return@withContext null
            if (!service.doVisibleWindowsMatchFreeformLayout(expected)) return@withContext null
            targetBounds
        } ?: return false
        val intent = freeformLaunchIntent(appCtx, packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            ?: return false
        return runCatching {
            service.startActivity(intent, buildFreeformActivityOptionsBundle(bounds.toAndroidRect()))
            true
        }.getOrDefault(false)
    }

    internal fun freeformOptionsForActivePane(context: Context, packageName: String?): Bundle? {
        if (packageName.isNullOrBlank()) return null
        val expected = activeFreeformExpectedBounds(context, packageName) ?: return null
        val targetBounds = expected[packageName] ?: return null
        return buildFreeformActivityOptionsBundle(targetBounds.toAndroidRect())
    }

    /**
     * True only when the target package is visible in its expected freeform
     * pane. A fullscreen window also has visible bounds, but it must still get a
     * separate task on Android 10 so the pane bounds are honored.
     */
    internal fun isTargetPlacedInActiveFreeformPane(
        context: Context,
        packageName: String,
        service: DudufixSplitAccessibilityService
    ): Boolean {
        val expected = activeFreeformExpectedBounds(context, packageName) ?: return false
        val expectedPane = expected[packageName] ?: return false
        val snapshot = service.captureFreeformWindowSnapshot(expected.keys, expected) ?: return false
        return doesSnapshotMatchExpectedBounds(snapshot, mapOf(packageName to expectedPane))
    }

    private fun activeFreeformExpectedBounds(
        context: Context,
        packageName: String
    ): Map<String, FreeformWindowRect>? {
        if (!isFreeformPipSessionActive()) return null
        val appCtx = context.applicationContext
        val cfg = CockpitPreferences(appCtx).load()
        if (cfg.pipLaunchMode != PipLaunchMode.FREEFORM_PIP) return null
        val leftPkg = resolveInstalledLeftPackage(appCtx, cfg.leftPackage) ?: return null
        val rightPkg = resolveInstalledRightPackage(appCtx, cfg.rightPackage) ?: return null
        if (packageName != leftPkg && packageName != rightPkg) return null
        val uiCtx = DudufixSplitAccessibilityService.currentInstance() ?: context
        val layout = computeActiveFreeformPipLayout(uiCtx, activeFreeformWeight(uiCtx, cfg))
        return mapOf(leftPkg to layout.leftBounds, rightPkg to layout.rightBounds)
    }

    private fun freeformLaunchIntent(context: Context, packageName: String): Intent? =
        context.packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }

    private fun naverMapMainIntent(context: Context): Intent {
        val uri = Uri.Builder()
            .scheme("nmap")
            .authority("map")
            .appendQueryParameter("appname", context.packageName)
            .build()
        return Intent(Intent.ACTION_VIEW, uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(CockpitConfig.DEFAULT_RIGHT_PACKAGE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }

    private suspend fun launchFreeformDualPip(
        service: DudufixSplitAccessibilityService,
        cfg: CockpitConfig,
        leftPkg: String,
        rightPkg: String,
        forceResize: Boolean,
        preferExisting: Boolean,
        coldBoot: Boolean
    ) {
        val leftIntent = freeformLaunchIntent(service, leftPkg)
        val rightIntent = freeformLaunchIntent(service, rightPkg)
        pipDiagnostics?.record("Freeform launcher intents: left=${leftIntent != null} right=${rightIntent != null}")
        if (leftIntent == null || rightIntent == null) {
            showLaunchFailure(service, "런처 인텐트를 생성할 수 없습니다.")
            return
        }
        if (!Settings.canDrawOverlays(service)) {
            pipDiagnostics?.record("Overlay permission denied")
            showLaunchFailure(
                service,
                "상단 설정·PIP 다시 배치 메뉴를 표시하려면 '다른 앱 위에 표시' 권한이 필요합니다. 권한을 허용한 뒤 듀얼 PIP를 다시 실행하세요."
            )
            return
        }
        runCatching { DudufixHudOverlayService.startOrUpdate(service) }
            .onFailure {
                pipDiagnostics?.record("Top bar start exception: ${it.javaClass.simpleName}")
                Log.w(TAG, "Could not start the freeform top bar", it)
            }

        val layouts = SplitRatioPreset.entries.associateWith {
            computeActiveFreeformPipLayout(service, it.leftWeight)
        }
        val expectedByRatio = layouts.mapValues { (_, geometry) ->
            mapOf(leftPkg to geometry.leftBounds, rightPkg to geometry.rightBounds)
        }
        if (preferExisting) {
            val ownFocusCleared = awaitWindowLayout(1500L) {
                withContext(Dispatchers.Default) {
                    val focused = service.captureFreeformWindowSnapshot(setOf(leftPkg, rightPkg))?.focusedPackage
                    focused != null && focused != service.packageName
                }
            }
            pipDiagnostics?.record("Existing pair check: cockpit focus cleared=$ownFocusCleared")
        }
        val retainedWeight = activeFreeformWeight(service, cfg)
        val trustedRatio = retainedLayout?.ratio
        val existingSnapshots = withContext(Dispatchers.Default) {
            expectedByRatio.mapValues { (_, panes) ->
                service.captureFreeformWindowSnapshot(panes.keys, panes)
                    ?: FreeformWindowSnapshot(null, emptyMap())
            }
        }
        val chromeByRatio = withContext(Dispatchers.Default) {
            expectedByRatio.mapValues { (_, panes) -> service.freeformWindowChromePackages(panes.keys, panes) }
        }
        val existingRatio = findExistingFreeformRatio(existingSnapshots, expectedByRatio, chromeByRatio, trustedRatio)
        val obscuredOrUnverifiedRatio = findPotentialFreeformRatio(existingSnapshots, expectedByRatio)
        if (existingRatio == null && obscuredOrUnverifiedRatio != null) {
            pipDiagnostics?.record("Existing pair protected but not verifiable: ratio=$obscuredOrUnverifiedRatio chrome=$chromeByRatio windows=$existingSnapshots")
            recordFreeformBoundsDiagnostics(service, expectedByRatio.getValue(obscuredOrUnverifiedRatio))
            clearFreeformPipSession()
            reportPreservedFreeformFailure(service, "기존 두 창의 가림 또는 자유창 여부를 확인하지 못해 배치를 변경하지 않았습니다. 다른 화면을 닫고 다시 확인하세요.")
            return
        }
        val retainedRatio = SplitRatioPreset.entries.firstOrNull { it.leftWeight == retainedWeight }
        val effectiveRatio = chooseFreeformRatio(preferExisting, cfg.splitRatio, existingRatio, retainedRatio)
        val layout = layouts.getValue(effectiveRatio)
        val expected = expectedByRatio.getValue(effectiveRatio)
        val manualRatioChange = shouldAvoidManualResizeConflict(
            Build.VERSION.SDK_INT, preferExisting, forceResize, existingRatio, effectiveRatio
        )
        val priorPanes = existingRatio?.let { existingSnapshots[it]?.visibleBoundsByPackage }.orEmpty()
        pipDiagnostics?.record("Existing ratio=$existingRatio chrome=$chromeByRatio trusted=$trustedRatio effective=$effectiveRatio preferExisting=$preferExisting")
        val naverPackage = CockpitConfig.DEFAULT_RIGHT_PACKAGE
        // A hidden task can still be navigating. VIEW nmap://map resets it to
        // the map search screen, including when sent from the relayout button.
        val naverEntry = if (coldBoot && naverPackage in expected) naverMapMainIntent(service) else null
        val naverEntryResolved = naverEntry?.resolveActivity(service.packageManager) != null
        val initialWindows = withContext(Dispatchers.Default) {
            service.captureFreeformWindowSnapshot(expected.keys, expected)?.visibleBoundsByPackage.orEmpty()
        }
        val leftMapEntry = naverEntry.takeIf { leftPkg == naverPackage && naverEntryResolved }
        val rightMapEntry = naverEntry.takeIf { rightPkg == naverPackage && naverEntryResolved }
        val leftInitial = preferredFreeformEntry(leftIntent, leftMapEntry, leftPkg in initialWindows)
        val rightInitial = preferredFreeformEntry(rightIntent, rightMapEntry, rightPkg in initialWindows)
        pipDiagnostics?.record(
            "Pane entry: left=${leftInitial.action} right=${rightInitial.action} naverEntryResolved=$naverEntryResolved"
        )
        pipDiagnostics?.record("Freeform expected=$expected cockpitInMultiWindow=$cockpitInMultiWindow")
        fun retainRatio(ratio: SplitRatioPreset) {
            retainedLayout = RetainedFreeformLayout(leftPkg, rightPkg, cfg.splitRatio, layouts.getValue(cfg.splitRatio), ratio)
        }
        DudufixHudOverlayService.setTopBarTemporarilyHidden(true)
        try {
            if (existingRatio == null && cockpitInMultiWindow && service.triggerSplitScreen()) {
                delay(SPLIT_EXIT_SETTLE_MILLIS)
            }
            var rightPlacementStarted = false
            suspend fun placePair(panes: Map<String, FreeformWindowRect>): Boolean {
                var leftNeededSeparateTask = false
                val separateBoundsRequested = mutableListOf<FreeformWindowRect>()
                val rightWasFullscreen = initialWindows[rightPkg]?.let { spansFreeformLayout(it, layout) } == true
                return placeFreeformSequentially(
                    placeLeft = {
                        placeObservedFreeformPane(service, leftPkg, leftInitial, leftIntent, leftMapEntry, panes,
                            priorWindows = priorPanes.values.takeIf { manualRatioChange },
                            isLeftPane = true,
                            onSeparateTaskRequested = { separateBoundsRequested.add(it) },
                            onSeparateTaskPlaced = { leftNeededSeparateTask = true })
                    },
                    placeRight = {
                        rightPlacementStarted = true
                        val current = withContext(Dispatchers.Default) {
                            service.captureFreeformWindowSnapshot(panes.keys, panes)
                        }
                        current?.musicDialogRoot?.let {
                            pipDiagnostics?.record("Music pane inferred from centered dialog: root=$it")
                        }
                        val firstPlaced = current != null &&
                            matchesFreeformPaneGeometry(current, leftPkg, panes.getValue(leftPkg))
                        placeObservedFreeformPane(
                            service, rightPkg, rightInitial, rightIntent, rightMapEntry, panes,
                            firstPanePlaced = firstPlaced,
                            secondWasFullscreen = rightWasFullscreen,
                            firstNeededSeparateTask = leftNeededSeparateTask,
                            priorWindows = (priorPanes.values + separateBoundsRequested).takeIf { manualRatioChange },
                            isLeftPane = false
                        )
                    },
                    verifyPair = { awaitWindowBounds(service, panes) }
                )
            }
            fun verifiedPair(panes: Map<String, FreeformWindowRect>, ratio: SplitRatioPreset): Boolean {
                val snapshot = service.captureFreeformWindowSnapshot(panes.keys, panes) ?: return false
                val chrome = service.freeformWindowChromePackages(panes.keys, panes)
                return isVerifiedFreeformPair(snapshot, panes, chrome, trustedRatio == ratio || existingRatio == ratio)
            }
            suspend fun restorePrevious(): Boolean {
                val restored = restorePreviousFreeformRatio(
                    manualResize = !preferExisting && forceResize,
                    previous = existingRatio,
                    requested = effectiveRatio,
                    place = { ratio ->
                        val oldExpected = expectedByRatio.getValue(ratio)
                        val current = withContext(Dispatchers.Default) {
                            service.captureFreeformWindowSnapshot(oldExpected.keys, oldExpected)
                        }
                        val intact = isPreviousFreeformPairIntact(current, oldExpected)
                        pipDiagnostics?.record("Previous pair intact=$intact windows=${current?.visibleBoundsByPackage} obscured=${current?.obscuredPackages}")
                        intact
                    },
                    verify = { ratio ->
                        DudufixHudOverlayService.setCockpitVisible(false)
                        DudufixHudOverlayService.setTopBarTemporarilyHidden(false)
                        awaitWindowLayout(FREEFORM_TOP_BAR_TIMEOUT_MILLIS) {
                            withContext(Dispatchers.Default) {
                                verifiedPair(expectedByRatio.getValue(ratio), ratio)
                            } && DudufixHudOverlayService.isFreeformTopBarVisible()
                        }
                    }
                )
                pipDiagnostics?.record("Previous ratio restore=$restored ratio=$existingRatio")
                if (restored) {
                    retainRatio(requireNotNull(existingRatio))
                    _freeformPipSessionActive.value = true
                    DudufixHudOverlayService.notifySeamLayoutUpdated(focusedRight = true)
                    reportPreservedFreeformFailure(service, "요청한 비율 배치에 실패하여 이전 자유창 배치를 복구했습니다.")
                    pipDiagnostics?.record("Requested ratio failed; previous pair and menu restored")
                }
                return restored
            }
            val pairPlaced = if (existingRatio == effectiveRatio) true else placePair(expected)
            // Refresh once before taking focus away. An app can settle after
            // the last placement poll has returned.
            val finalSnapshot = if (pairPlaced) null else withContext(Dispatchers.Default) {
                service.captureFreeformWindowSnapshot(expected.keys, expected)
            }
            if (!pairPlaced && (finalSnapshot == null || !doesSnapshotMatchFreeformLayout(finalSnapshot, expected))) {
                val visible = finalSnapshot
                pipDiagnostics?.record("Pair placement mismatch: rightPlacementStarted=$rightPlacementStarted windows=${visible?.visibleBoundsByPackage}")
                if (!rightPlacementStarted) {
                    pipDiagnostics?.record("Skipped $rightPkg because the first pane was not placed: $leftPkg")
                }
                Log.w(TAG, "Freeform pair placement failed: expected=$expected, visible=$visible")
                val missingApps = expected.keys.filter { packageName ->
                    visible?.visibleBoundsByPackage?.containsKey(packageName) != true
                }.joinToString(" · ") { getAppLabel(service, it) }
                val failedApps = expected.keys.filter { packageName ->
                    visible == null || !canAcceptFreeformPanePlacement(visible, packageName, expected)
                }.joinToString(" · ") { getAppLabel(service, it) }
                if (restorePrevious()) return
                val message = when {
                    visible?.visibleBoundsByPackage?.values?.any { spansFreeformLayout(it, layout) } == true ->
                        "헤드유닛이 앱을 전체화면으로 열어 자유창에 배치하지 못했습니다. 자유창·활동 크기 조정 설정을 확인하고, ADB 설정 직후라면 완전히 재부팅한 뒤 다시 시도하세요."
                    !rightPlacementStarted ->
                        "왼쪽 앱(${getAppLabel(service, leftPkg)})의 창 위치를 확인하지 못해 오른쪽 앱(${getAppLabel(service, rightPkg)}) 배치를 시작하지 못했습니다."
                    missingApps.isNotBlank() -> "앱 화면을 확인하지 못했습니다 ($missingApps)."
                    failedApps.isNotBlank() -> "자유창 배치 실패 ($failedApps)."
                    else -> "두 앱을 상단 메뉴 아래에 나란히 배치하지 못했습니다."
                }
                val last = withContext(Dispatchers.Default) {
                    service.captureFreeformWindowSnapshot(expected.keys, expected)
                }
                pipDiagnostics?.record("Before failure: windows=${last?.visibleBoundsByPackage} obscured=${last?.obscuredPackages} settings=${readFreeformDeviceSettings(service)}")
                recordFreeformBoundsDiagnostics(service, expected)
                showLaunchFailure(service, message)
                return
            }

            // The apps are launched while the bar is hidden so it cannot
            // interfere with their window placement. Reveal it before
            // reporting success, and require the final state to show both
            // panes and the actual action buttons together: either one can
            // change while the other is being awaited.
            // The cockpit is no longer in front once both freeform panes are
            // placed, but Android 10 freeform windows may leave MainActivity
            // paused instead of stopped, so release the cockpit visibility
            // explicitly or the top bar stays hidden until the timeout.
            DudufixHudOverlayService.setCockpitVisible(false)
            DudufixHudOverlayService.setTopBarTemporarilyHidden(false)
            val layoutAndMenuVisible = awaitWindowLayout(FREEFORM_TOP_BAR_TIMEOUT_MILLIS) {
                withContext(Dispatchers.Default) {
                    verifiedPair(expected, effectiveRatio)
                } && DudufixHudOverlayService.isFreeformTopBarVisible()
            }
            if (!layoutAndMenuVisible) {
                val visible = withContext(Dispatchers.Default) {
                    service.captureFreeformWindowSnapshot(expected.keys, expected)
                }
                val menuVisible = DudufixHudOverlayService.isFreeformTopBarVisible()
                pipDiagnostics?.record("Top bar check failed: visible=$menuVisible windows=${visible?.visibleBoundsByPackage}")
                pipDiagnostics?.record(DudufixHudOverlayService.freeformTopBarDiagnostics())
                Log.w(TAG, "Freeform menu check failed: expected=$expected, visible=$visible, menuVisible=$menuVisible")
                if (restorePrevious()) return
                val last = withContext(Dispatchers.Default) {
                    service.captureFreeformWindowSnapshot(expected.keys, expected)
                }
                pipDiagnostics?.record("Before menu failure: windows=${last?.visibleBoundsByPackage} obscured=${last?.obscuredPackages} settings=${readFreeformDeviceSettings(service)}")
                recordFreeformBoundsDiagnostics(service, expected)
                val message = "두 앱과 상단 설정·PIP 다시 배치 메뉴를 동시에 확인하지 못했습니다. 다른 앱 위에 표시 권한과 FYT 자유창 설정을 확인한 뒤 다시 실행하세요."
                if (last != null && doesSnapshotMatchFreeformLayout(last, expected)) {
                    clearFreeformPipSession()
                    reportPreservedFreeformFailure(service, message)
                } else {
                    showLaunchFailure(service, message)
                }
                return
            }

            val placedWindows = withContext(Dispatchers.Default) {
                service.captureFreeformWindowSnapshot(expected.keys, expected)
            }
            val focusedPackage = placedWindows?.focusedPackage
            pipDiagnostics?.record("Top bar verified: windows=${placedWindows?.visibleBoundsByPackage} musicDialogRoot=${placedWindows?.musicDialogRoot}")
            retainRatio(effectiveRatio)
            _launchResult.value = SplitLaunchResult.Requested(leftPkg, rightPkg)
            lastLaunchWasSystemSplit = false
            CockpitPreferences(service.applicationContext).setLastLaunchWasSystemSplit(false)
            // Boot/wake/user launches arm recovery even if the launcher briefly
            // holds focus right as the pair appears. Only a drift recovery,
            // which can be canceled mid-flight, re-checks the focus.
            _freeformPipSessionActive.value = !currentLaunchCancellable ||
                shouldArmFreeformPipSession(focusedPackage, leftPkg, rightPkg)
            DudufixHudOverlayService.notifySeamLayoutUpdated(focusedRight = focusedPackage != leftPkg)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            pipDiagnostics?.record("Freeform exception: ${error.javaClass.simpleName}")
            Log.w(TAG, "Freeform launch failed", error)
            showLaunchFailure(service, "자유창을 여는 중 오류가 발생했습니다. 듀얼 PIP를 다시 실행하세요.")
        } finally {
            DudufixHudOverlayService.setTopBarTemporarilyHidden(false)
        }
    }

    private fun requestPaneStart(
        service: DudufixSplitAccessibilityService,
        packageName: String,
        intent: Intent,
        bounds: FreeformWindowRect?
    ): Boolean = try {
        val options = bounds?.let { buildFreeformActivityOptionsBundle(it.toAndroidRect()) }
        Log.i(TAG, "Starting $packageName (action=${intent.action}, freeform=${bounds != null})")
        service.startActivity(intent, options)
        pipDiagnostics?.record(
            "Start requested: $packageName action=${intent.action} bounds=$bounds " +
                "separateTask=${intent.flags and Intent.FLAG_ACTIVITY_MULTIPLE_TASK != 0}"
        )
        true
    } catch (error: RuntimeException) {
        pipDiagnostics?.record("Start rejected: $packageName action=${intent.action} bounds=$bounds error=${error.javaClass.simpleName}")
        Log.w(TAG, "Could not start $packageName (freeform=${bounds != null})", error)
        false
    }

    private suspend fun placeObservedFreeformPane(
        service: DudufixSplitAccessibilityService,
        packageName: String,
        initialIntent: Intent,
        launcher: Intent,
        mapEntry: Intent?,
        expectedLayout: Map<String, FreeformWindowRect>,
        firstPanePlaced: Boolean = false,
        secondWasFullscreen: Boolean = false,
        firstNeededSeparateTask: Boolean = false,
        priorWindows: Collection<FreeformWindowRect>? = null,
        isLeftPane: Boolean = false,
        onSeparateTaskRequested: (FreeformWindowRect) -> Unit = {},
        onSeparateTaskPlaced: () -> Unit = {}
    ): Boolean {
        val bounds = expectedLayout.getValue(packageName)
        suspend fun snapshot() = withContext(Dispatchers.Default) {
            service.captureFreeformWindowSnapshot(expectedLayout.keys, expectedLayout)
        }
        fun classify(current: FreeformWindowSnapshot?): FreeformPaneObservation =
            classifyFreeformPane(current, packageName, expectedLayout, isLeftPane)
        suspend fun observe(): FreeformPaneObservation {
            val current = snapshot()
            val observation = classify(current)
            pipDiagnostics?.record("Observe $packageName: $observation expected=$bounds windows=${current?.visibleBoundsByPackage} obscured=${current?.obscuredPackages}")
            return observation
        }
        suspend fun waitForPlacement(): Boolean = awaitWindowLayout(
            if (packageName == CockpitConfig.DEFAULT_RIGHT_PACKAGE) FREEFORM_COLD_START_TIMEOUT_MILLIS
            else FREEFORM_PANE_TIMEOUT_MILLIS
        ) {
            classify(snapshot()) == FreeformPaneObservation.PLACED
        }
        val preserveMapTask = packageName == CockpitConfig.DEFAULT_RIGHT_PACKAGE && mapEntry == null
        val separateCandidate = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q && !preserveMapTask) {
            listOfNotNull(initialIntent, if (initialIntent === launcher) mapEntry else launcher)
                .distinctBy { it.resolveActivity(service.packageManager) }
                .firstOrNull { canLaunchSeparateTask(service, it) }
        } else null
        val startSeparate = shouldStartSecondPaneSeparately(
            api29OrOlder = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q,
            firstPanePlaced = firstPanePlaced,
            secondAlreadyPlaced = false,
            secondWasFullscreen = secondWasFullscreen,
            firstNeededSeparateTask = firstNeededSeparateTask,
            separateTaskAllowed = separateCandidate != null
        )
        pipDiagnostics?.record("Initial $packageName separateTask=$startSeparate firstPlaced=$firstPanePlaced priorFullscreen=$secondWasFullscreen firstSeparate=$firstNeededSeparateTask available=${separateCandidate != null}")
        suspend fun requestedBounds(): FreeformWindowRect =
            freeformPaneRequestBounds(snapshot(), packageName, expectedLayout, isLeftPane)
        suspend fun requestSeparate(): Boolean {
            val candidate = separateCandidate ?: return false
            val target = requestedBounds()
            val requestedBounds = if (priorWindows != null) {
                conflictFreeManualResizeBounds(target, priorWindows, isLeftPane)
            } else target
            if (requestedBounds == null) {
                pipDiagnostics?.record("Separate task skipped: no conflict-free bounds within tolerance for $packageName")
                return false
            }
            pipDiagnostics?.record("Separate task bounds: $packageName expected=$bounds requested=$requestedBounds previous=$priorWindows")
            val started = requestPaneStart(
                service, packageName,
                Intent(candidate).addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK), requestedBounds
            )
            if (started) onSeparateTaskRequested(requestedBounds)
            return started
        }
        return placeObservedFreeform(
            observe = { observe() },
            initialSeparate = startSeparate,
            requestInitial = {
                if (startSeparate) requestSeparate()
                else requestPaneStart(service, packageName, initialIntent, requestedBounds())
            },
            waitForPlacement = {
                val placed = waitForPlacement()
                if (placed && startSeparate) onSeparateTaskPlaced()
                placed
            },
            settleFullscreen = {
                val result = settleFreeformObservation(
                    await = { matches -> awaitWindowLayout(1500L, matches) },
                    observe = { classify(snapshot()) }
                )
                pipDiagnostics?.record("Fullscreen stability: $packageName result=$result")
                result
            },
            tryMissingEntry = {
                val alternate = if (initialIntent === launcher) mapEntry else launcher
                pipDiagnostics?.record("Recovery reason=missing alternate=${alternate?.action}")
                !startSeparate && alternate != null &&
                    requestPaneStart(service, packageName, alternate, requestedBounds()) && waitForPlacement()
            },
            trySeparateTask = {
                pipDiagnostics?.record("Recovery reason=misplaced/fullscreen separateTaskAllowed=${separateCandidate != null} alreadyRequested=$startSeparate entry=${separateCandidate?.action}")
                val placed = !startSeparate && requestSeparate() && waitForPlacement()
                if (placed) onSeparateTaskPlaced()
                placed
            }
        )
    }

    @Suppress("DEPRECATION")
    internal fun canLaunchSeparateTask(context: Context, intent: Intent): Boolean {
        val info = context.packageManager.resolveActivity(intent, 0)?.activityInfo ?: return false
        return (info.launchMode == ActivityInfo.LAUNCH_MULTIPLE || info.launchMode == ActivityInfo.LAUNCH_SINGLE_TOP) &&
            info.documentLaunchMode != ActivityInfo.DOCUMENT_LAUNCH_NEVER &&
            info.documentLaunchMode != ActivityInfo.DOCUMENT_LAUNCH_INTO_EXISTING
    }

    private suspend fun awaitWindowBounds(
        service: DudufixSplitAccessibilityService,
        expected: Map<String, FreeformWindowRect>
    ): Boolean = awaitWindowLayout(FREEFORM_PANE_TIMEOUT_MILLIS) {
        withContext(Dispatchers.Default) {
            service.doVisibleWindowsMatchFreeformLayout(expected)
        }
    }

    private suspend fun recordFreeformBoundsDiagnostics(
        service: DudufixSplitAccessibilityService,
        expected: Map<String, FreeformWindowRect>
    ) {
        val snapshot = withContext(Dispatchers.Default) {
            service.captureFreeformWindowSnapshot(expected.keys, expected, includeDiagnostics = true)
        }
        if (snapshot == null) {
            pipDiagnostics?.record("Window bounds diagnostics unavailable")
            return
        }
        expected.keys.forEach { pkg ->
            pipDiagnostics?.record("Bounds $pkg chosen=${snapshot.visibleBoundsByPackage[pkg]} obscured=${pkg in snapshot.obscuredPackages}")
            snapshot.windowBounds[pkg].orEmpty().sortedByDescending { it.layer }.take(8).forEach {
                pipDiagnostics?.record("Bounds $pkg layer=${it.layer} raw=${it.raw} root=${it.root} selected=${it.selected}")
            }
        }
    }

    private fun showLaunchFailure(service: DudufixSplitAccessibilityService, message: String) {
        // A canceled or leaving drift recovery must not reopen the Cockpit
        // error screen over whatever the driver switched to (for example home).
        if (currentLaunchCancellable && (automaticLaunchCanceled || recoveryLeavePending)) return
        clearFreeformPipSession()
        pipDiagnostics?.record("Failure shown: $message")
        _launchResult.value = SplitLaunchResult.Error(message)
        val cockpitIntent = Intent(service, MainActivity::class.java).apply {
            action = MainActivity.ACTION_SHOW_PIP_STATUS
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { service.startActivity(cockpitIntent) }
            .onFailure { Log.w(TAG, "Could not return to Cockpit after launch failure", it) }
    }

    private fun reportPreservedFreeformFailure(service: DudufixSplitAccessibilityService, message: String) {
        pipDiagnostics?.record("Failure without opening Cockpit: $message")
        _launchResult.value = SplitLaunchResult.Error(message)
        Toast.makeText(service, message, Toast.LENGTH_LONG).show()
    }

    private fun startSystemSplitSecondApp(
        service: DudufixSplitAccessibilityService,
        secondPkg: String,
        secondIntent: Intent,
        useSecondaryWindowingMode: Boolean = true
    ) {
        val startedWithOptions = if (useSecondaryWindowingMode) {
            runCatching {
                service.startActivity(secondIntent, buildSplitSecondaryActivityOptionsBundle())
                true
            }.getOrElse { error ->
                pipDiagnostics?.record("System split secondary options rejected: ${error.javaClass.simpleName}")
                service.startActivity(secondIntent)
                false
            }
        } else {
            service.startActivity(secondIntent)
            false
        }
        pipDiagnostics?.record(
            "System split second app requested: $secondPkg withSecondaryOptions=$startedWithOptions"
        )
    }

    private suspend fun launchSystemSplit(
        service: DudufixSplitAccessibilityService,
        cfg: CockpitConfig,
        leftPkg: String,
        rightPkg: String
    ) {
        val appCtx = service.applicationContext
        val prefs = CockpitPreferences(appCtx)
        val leftBaseIntent = appCtx.packageManager.getLaunchIntentForPackage(leftPkg)
        val rightBaseIntent = appCtx.packageManager.getLaunchIntentForPackage(rightPkg)
        if (leftBaseIntent == null || rightBaseIntent == null) {
            showLaunchFailure(service, "런처 인텐트를 생성할 수 없습니다.")
            return
        }
        val isLandscape = appCtx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        @Suppress("DEPRECATION")
        val rotation = (appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
            ?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        val observedDockOnRight = if (isLandscape) prefs.observedPrimaryDockOnRight(rotation) else null
        var primaryDocksOnRight = resolvePrimaryDockOnRight(observedDockOnRight, rotation, isLandscape)

        if ((cfg.hudEnabled || cfg.nightDimmerPercent > 0) && Settings.canDrawOverlays(appCtx)) {
            runCatching { DudufixHudOverlayService.startOrUpdate(appCtx) }
        }
        val (screenWidth, screenHeight) = measureFreeformScreenSize(service)
        val splitExtent = if (isLandscape) screenWidth else screenHeight
        val crossExtent = if (isLandscape) screenHeight else screenWidth
        val packages = setOf(leftPkg, rightPkg)
        fun recordFirstPaneFailure(
            firstPkg: String,
            entry: SystemSplitEntrySnapshot?,
            chrome: Boolean?,
            captureAvailable: Boolean
        ) {
            entry?.let {
                if (it.dividers.isEmpty()) pipDiagnostics?.record("System split first pane dividers=[]")
                it.dividers.forEach { divider -> pipDiagnostics?.record("System split first pane divider=$divider") }
                it.windows.forEach { window ->
                    pipDiagnostics?.record(
                        "System split first pane window=${systemSplitDiagnosticWindow(window, packages)} " +
                            "obscured=${!isEntryWindowUnobscured(window, it.windows)}"
                    )
                }
            }
            pipDiagnostics?.record(
                "System split first pane failure: first=$firstPkg " +
                    "focused=${systemSplitDiagnosticPackage(entry?.snapshot?.focusedPackage, packages)} " +
                    "selected=${entry?.snapshot?.visibleBoundsByPackage} obscured=${entry?.snapshot?.obscuredPackages} " +
                    "lastCaptureAvailable=$captureAvailable freeformChrome=$chrome " +
                    "screen=${screenWidth}x$screenHeight splitExtent=$splitExtent crossExtent=$crossExtent"
            )
        }
        suspend fun recordCurrentFirstPaneFailure(firstPkg: String) {
            val (entry, chrome) = withContext(Dispatchers.Default) {
                service.captureSystemSplitEntrySnapshot(packages, isLandscape, splitExtent, crossExtent) to
                    service.hasFreeformWindowChrome(packages)
            }
            recordFirstPaneFailure(firstPkg, entry, chrome, entry != null)
        }
        val (currentWindows, initialFreeformChrome) = withContext(Dispatchers.Default) {
            service.captureSystemSplitWindowSnapshot(packages, isLandscape, splitExtent, crossExtent) to
                service.hasFreeformWindowChrome(packages)
        }
        pipDiagnostics?.record("Initial system split windows=${currentWindows?.visibleBoundsByPackage}")
        val freeformLayout = computeActiveFreeformPipLayout(service, cfg.splitRatio.leftWeight)
        // Survives a process restart: an already-open system split from before
        // must still be recognised after the HUD/accessibility service is
        // recreated, otherwise the toggle can close it.
        val persistedSystemSplit = prefs.lastLaunchWasSystemSplit()
        if (currentWindows != null &&
            isAlreadySystemSplitLayout(
                snapshot = currentWindows,
                expectedFreeform = mapOf(
                    leftPkg to freeformLayout.leftBounds,
                    rightPkg to freeformLayout.rightBounds
                ),
                isLandscape = isLandscape,
                splitExtent = splitExtent,
                crossExtent = crossExtent,
                lastLaunchWasSystemSplit = lastLaunchWasSystemSplit || persistedSystemSplit,
                freeformChromeDetected = initialFreeformChrome
            )
        ) {
            // The pair survived sleep or was already split. Android 10's split
            // toggle would close an existing split, so accept the current
            // layout without calling it again. The app's own freeform PIP pair
            // is side-by-side too, so isAlreadySystemSplitLayout excludes it.
            DudufixHudOverlayService.setCockpitVisible(false)
            lastLaunchWasSystemSplit = true
            pipDiagnostics?.record("Existing system split layout accepted")
            prefs.setLastLaunchWasSystemSplit(true)
            _launchResult.value = SplitLaunchResult.Requested(leftPkg, rightPkg)
            return
        }
        if (initialFreeformChrome) {
            val closed = service.closeFreeformWindowsForPackages(packages)
            pipDiagnostics?.record("Closed $closed freeform windows before system split")
            delay(SPLIT_EXIT_SETTLE_MILLIS)
        }
        if (cockpitInMultiWindow) {
            service.triggerSplitScreen()
            delay(SPLIT_EXIT_SETTLE_MILLIS)
        }

        var dockSideCorrected = false
        while (true) {
            val (firstPkg, secondPkg) = resolveSplitLaunchOrder(
                leftPkg = leftPkg,
                rightPkg = rightPkg,
                primaryDocksOnRight = primaryDocksOnRight
            )
            val firstIntent = Intent(if (firstPkg == leftPkg) leftBaseIntent else rightBaseIntent).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            val secondIntent = Intent(if (secondPkg == leftPkg) leftBaseIntent else rightBaseIntent).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            pipDiagnostics?.record(
                "System split first=$firstPkg second=$secondPkg landscape=$isLandscape " +
                    "rotation=$rotation primaryOnRight=$primaryDocksOnRight observed=$observedDockOnRight"
            )
            service.startActivity(firstIntent)
            pipDiagnostics?.record("System split first app requested: $firstPkg")
            if (!awaitWindowLayout(LEFT_FOREGROUND_TIMEOUT_MILLIS) {
                    withContext(Dispatchers.Default) {
                        service.resolveFocusedApplicationPackage() == firstPkg
                    }
                }
            ) {
                recordCurrentFirstPaneFailure(firstPkg)
                showLaunchFailure(service, "첫 앱을 열지 못했습니다. 듀얼 분할을 다시 실행하세요.")
                return
            }
            delay(SPLIT_SETTLE_DELAY_MILLIS)

            if (!service.triggerSplitScreen()) {
                recordCurrentFirstPaneFailure(firstPkg)
                showLaunchFailure(
                    service,
                    "시스템 분할 화면 호출이 거부되었습니다. 기기의 멀티윈도우 설정을 확인하세요."
                )
                return
            }

            var firstPaneBounds: FreeformWindowRect? = null
            var lastEntry: SystemSplitEntrySnapshot? = null
            var lastEntryChrome: Boolean? = null
            var lastEntryCaptureAvailable = false
            val api29 = Build.VERSION.SDK_INT == Build.VERSION_CODES.Q
            if (!awaitWindowLayout(systemSplitFirstPaneTimeoutMillis(api29, dockSideCorrected)) {
                    withContext(Dispatchers.Default) {
                        val entry = service.captureSystemSplitEntrySnapshot(
                            packages, isLandscape, splitExtent, crossExtent, includeOtherWindows = api29
                        )
                        val chrome = service.hasFreeformWindowChrome(packages)
                        lastEntryCaptureAvailable = entry != null
                        if (entry != null) lastEntry = entry
                        lastEntryChrome = chrome
                        firstPaneBounds = systemSplitEntryBounds(
                            entry, firstPkg, isLandscape, splitExtent, crossExtent, chrome, api29
                        )
                        firstPaneBounds != null
                    }
                }
            ) {
                recordFirstPaneFailure(firstPkg, lastEntry, lastEntryChrome, lastEntryCaptureAvailable)
                showLaunchFailure(service, "첫 앱이 시스템 분할 화면에 들어가지 못했습니다.")
                return
            }
            if (isLandscape && firstPaneBounds != null) {
                val actualPrimaryOnRight = isSplitPaneOnRight(firstPaneBounds!!, screenWidth)
                prefs.setObservedPrimaryDockOnRight(rotation, actualPrimaryOnRight)
                pipDiagnostics?.record(
                    "System split first pane verified: $firstPkg bounds=$firstPaneBounds " +
                        "actualPrimaryOnRight=$actualPrimaryOnRight expectedPrimaryOnRight=$primaryDocksOnRight"
                )
                if (actualPrimaryOnRight != primaryDocksOnRight && !dockSideCorrected) {
                    dockSideCorrected = true
                    primaryDocksOnRight = actualPrimaryOnRight
                    pipDiagnostics?.record(
                        "System split dock side mismatch; retrying with primaryOnRight=$actualPrimaryOnRight"
                    )
                    if (api29) {
                        if (!service.triggerSplitScreen()) {
                            showLaunchFailure(service, "시스템 분할 화면 해제가 거부되었습니다.")
                            return
                        }
                        var exitEntry: SystemSplitEntrySnapshot? = null
                        var exitChrome: Boolean? = null
                        val exited = awaitStableSystemSplitExit(
                            stableMillis = SPLIT_EXIT_SETTLE_MILLIS,
                            await = { matches -> awaitWindowLayout(SPLIT_RETRY_EXIT_TIMEOUT_MILLIS, matches) },
                            now = { SystemClock.elapsedRealtime() },
                            wait = { delay(it) }
                        ) {
                            val (entry, chrome) = withContext(Dispatchers.Default) {
                                service.captureSystemSplitEntrySnapshot(packages, isLandscape, splitExtent, crossExtent) to
                                    service.hasFreeformWindowChrome(packages)
                            }
                            exitEntry = entry
                            exitChrome = chrome
                            isSystemSplitExitSettled(entry, firstPkg, isLandscape, splitExtent, crossExtent, chrome)
                        }
                        if (!exited) {
                            pipDiagnostics?.record(
                                "System split retry exit timeout: windows=${exitEntry?.windows?.map { systemSplitDiagnosticWindow(it, packages) }} " +
                                    "obscured=${exitEntry?.snapshot?.obscuredPackages} dividers=${exitEntry?.dividers} " +
                                    "freeformChrome=$exitChrome screen=${screenWidth}x$screenHeight"
                            )
                            showLaunchFailure(service, "시스템 분할 화면 해제를 확인하지 못했습니다.")
                            return
                        }
                    } else {
                        service.triggerSplitScreen()
                        delay(SPLIT_EXIT_SETTLE_MILLIS)
                    }
                    continue
                }
            } else {
                pipDiagnostics?.record("System split first pane verified: $firstPkg bounds=$firstPaneBounds")
            }

            delay(SPLIT_ADJACENT_SETTLE_MILLIS)
            startSystemSplitSecondApp(service, secondPkg, secondIntent, useSecondaryWindowingMode = true)
            val secondLaunchAt = SystemClock.elapsedRealtime()
            var retriedSecondLaunch = false
            var finalSnapshot: FreeformWindowSnapshot? = null
            var finalFreeformChrome = false
            val strictMatched = awaitWindowLayout(SPLIT_SECOND_PANE_TIMEOUT_MILLIS) {
                val (snapshot, freeformChrome) = withContext(Dispatchers.Default) {
                    service.captureSystemSplitWindowSnapshot(packages, isLandscape, splitExtent, crossExtent) to
                        service.hasFreeformWindowChrome(packages)
                }
                finalSnapshot = snapshot
                finalFreeformChrome = freeformChrome
                val windows = packages.mapNotNull { pkg ->
                    snapshot?.unobscuredSystemSplitBounds(pkg)?.let { pkg to it }
                }.toMap()
                if (isSystemSplitTransitionComplete(
                        first = windows[leftPkg],
                        second = windows[rightPkg],
                        isLandscape = isLandscape,
                        splitExtent = splitExtent,
                        crossExtent = crossExtent,
                        freeformChromeDetected = freeformChrome
                    )
                ) {
                    return@awaitWindowLayout true
                }
                if (!retriedSecondLaunch &&
                    SystemClock.elapsedRealtime() - secondLaunchAt >= SPLIT_SECOND_RETRY_DELAY_MILLIS &&
                    secondPkg !in snapshot?.visibleBoundsByPackage.orEmpty()
                ) {
                    retriedSecondLaunch = true
                    pipDiagnostics?.record("System split second app retry: $secondPkg windows=$windows")
                    startSystemSplitSecondApp(service, secondPkg, secondIntent, useSecondaryWindowingMode = false)
                }
                false
            }
            if (!strictMatched) {
                val finalWindows = packages.mapNotNull { pkg ->
                    finalSnapshot?.unobscuredSystemSplitBounds(pkg)?.let { pkg to it }
                }.toMap()
                if (shouldAcceptFallbackReversedSystemSplit(
                        first = finalWindows[leftPkg],
                        second = finalWindows[rightPkg],
                        isLandscape = isLandscape,
                        splitExtent = splitExtent,
                        crossExtent = crossExtent,
                        freeformChromeDetected = finalFreeformChrome
                    )
                ) {
                    pipDiagnostics?.record("System split accepted with reversed pane order: windows=$finalWindows")
                } else {
                    pipDiagnostics?.record(
                        "System split timeout: focused=${systemSplitDiagnosticPackage(finalSnapshot?.focusedPackage, packages)} " +
                            "windows=$finalWindows " +
                            "splitExtent=$splitExtent freeformChrome=$finalFreeformChrome"
                    )
                    showLaunchFailure(service, "두 앱을 시스템 분할 화면에 나란히 배치하지 못했습니다.")
                    return
                }
            }
            DudufixHudOverlayService.setCockpitVisible(false)
            lastLaunchWasSystemSplit = true
            pipDiagnostics?.record("System split verified: windows=${finalSnapshot?.visibleBoundsByPackage}")
            prefs.setLastLaunchWasSystemSplit(true)
            _launchResult.value = SplitLaunchResult.Requested(leftPkg, rightPkg)
            return
        }
    }

    private suspend fun awaitAccessibilityService(
        appCtx: Context,
        waitForBootBinding: Boolean,
        selfHealed: Boolean
    ): DudufixSplitAccessibilityService? {
        if (waitForBootBinding) delay(BOOT_SYSTEMUI_SETTLE_MILLIS)
        var service = DudufixSplitAccessibilityService.currentInstance()
        val shouldWaitForBind = waitForBootBinding || selfHealed || isAccessibilityEnabledInSettings(appCtx)
        if (service == null && shouldWaitForBind) {
            var attempts = 0
            while (service == null && attempts < INITIAL_BIND_POLL_ATTEMPTS) {
                delay(BIND_POLL_MILLIS)
                service = DudufixSplitAccessibilityService.currentInstance()
                attempts++
            }
            if (service != null) delay(200L)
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

    private suspend fun awaitWindowLayout(timeoutMillis: Long, matches: suspend () -> Boolean): Boolean {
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

internal fun <T : Any> preferredFreeformEntry(launcher: T, mapEntry: T?, alreadyVisible: Boolean): T =
    if (alreadyVisible) launcher else mapEntry ?: launcher

/**
 * Gives both panes a chance to settle before running cold-start and resize
 * recovery. Repair the right pane first because opening it fullscreen may
 * displace the left pane. Each recovery pass skips a pane already in place.
 */
internal suspend fun placeFreeformPair(
    requestLeft: suspend () -> Unit,
    requestRight: suspend () -> Unit,
    recoverLeft: suspend () -> Unit,
    recoverRight: suspend () -> Unit,
    awaitPair: suspend () -> Boolean
): Boolean {
    requestLeft()
    requestRight()
    if (awaitPair()) return true

    recoverRight()
    recoverLeft()
    return awaitPair()
}

/**
 * Reuses a settled pane. If the freeform request never exposes a window,
 * use the app's main-screen entry point when available, then the launcher.
 */
internal suspend fun placeFreeformPane(
    isPlaced: suspend () -> Boolean,
    isVisible: suspend () -> Boolean,
    launchFreeform: suspend () -> Boolean,
    launchMainScreen: suspend () -> Boolean = { false },
    launchNormally: suspend () -> Boolean,
    retryMisplaced: suspend () -> Boolean
): Boolean {
    if (isPlaced() || launchFreeform()) return true
    if (!isVisible()) {
        if (!launchMainScreen() && !launchNormally()) return false
        if (isPlaced() || launchFreeform()) return true
    }
    return isVisible() && retryMisplaced()
}

internal fun isPrimaryDockOnRight(rotation: Int, isLandscape: Boolean): Boolean {
    if (!isLandscape) return false
    return rotation == Surface.ROTATION_270
}

internal fun resolveInstalledSplitPackage(preferred: String, isLaunchable: (String) -> Boolean): String? {
    val candidates = when (preferred) {
        CockpitConfig.DEFAULT_LEFT_PACKAGE -> listOf(preferred, CockpitConfig.ALT_LEFT_PACKAGE)
        CockpitConfig.ALT_LEFT_PACKAGE -> listOf(preferred, CockpitConfig.DEFAULT_LEFT_PACKAGE)
        else -> listOf(preferred)
    }
    return candidates.firstOrNull(isLaunchable)
}

internal fun areDistinctSplitPackages(left: String, right: String): Boolean = left != right

internal fun resolvePrimaryDockOnRight(
    observedOnRight: Boolean?,
    rotation: Int,
    isLandscape: Boolean
): Boolean = if (!isLandscape) {
    false
} else {
    observedOnRight ?: isPrimaryDockOnRight(rotation, isLandscape = true)
}

internal fun isSplitPaneOnRight(
    bounds: FreeformWindowRect,
    screenWidthPx: Int
): Boolean = screenWidthPx > 0 && (bounds.left + bounds.right) > screenWidthPx

internal fun shouldAcceptFallbackReversedSystemSplit(
    first: FreeformWindowRect?,
    second: FreeformWindowRect?,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int,
    freeformChromeDetected: Boolean
): Boolean = !freeformChromeDetected &&
    areTwoSystemSplitPanes(first, second, isLandscape, splitExtent, crossExtent)

/**
 * A screen-on/boot broadcast reaches both the HUD and the accessibility
 * service, so the same wake signal can be delivered twice. While a wake launch
 * is already running the duplicate must be dropped; only a wake request that
 * arrives during a different launch (manual or drift recovery) is queued so it
 * runs after that launch finishes.
 */
internal fun shouldQueueWakeLaunch(queueIfBusy: Boolean, currentLaunchWakeLike: Boolean): Boolean =
    queueIfBusy && !currentLaunchWakeLike

/**
 * A finished launch arms drift recovery only when one of the two apps is
 * focused. If the driver left for the home screen (or another app) while the
 * launch was still running, the pair must not become recoverable afterwards.
 * A temporarily unknown focus is treated as success so recovery is not lost on
 * devices where the root node cannot be read.
 */
internal fun shouldArmFreeformPipSession(
    focusedPackage: String?,
    leftPackage: String,
    rightPackage: String
): Boolean = focusedPackage == null || focusedPackage == leftPackage || focusedPackage == rightPackage

/**
 * True when any visible window of [packageName] occupies its expected freeform
 * pane. [FreeformWindowSnapshot] keeps only the largest window per package, so
 * a fullscreen task of the same app must not hide the correct pane here.
 */
internal fun isAnyWindowInExpectedPane(
    windowsByPackage: Map<String, List<FreeformWindowRect>>,
    packageName: String,
    expected: FreeformWindowRect,
    tolerancePx: Int = FREEFORM_LAYOUT_TOLERANCE_PX
): Boolean = windowsByPackage[packageName].orEmpty().any { actual ->
    !intrudesTopBar(actual, menuBottomPx = expected.top) &&
        boundsRoughlyMatch(
            actualLeft = actual.left,
            actualTop = actual.top,
            actualRight = actual.right,
            actualBottom = actual.bottom,
            expected = expected,
            tolerancePx = tolerancePx
        )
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

internal fun isSystemSplitPane(
    bounds: FreeformWindowRect,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int
): Boolean {
    if (splitExtent <= 0 || crossExtent <= 0) return false
    val start = if (isLandscape) bounds.left else bounds.top
    val end = if (isLandscape) bounds.right else bounds.bottom
    val crossStart = if (isLandscape) bounds.top else bounds.left
    val crossEnd = if (isLandscape) bounds.bottom else bounds.right
    val extent = end.toLong() - start
    val crossLength = crossEnd.toLong() - crossStart
    val split = splitExtent.toLong()
    val cross = crossExtent.toLong()
    return extent in (split / 7)..(split * 6 / 7) &&
        start >= -split / 50 && end <= split + split / 50 &&
        (start <= split / 10 || end >= split * 9 / 10) &&
        crossStart >= -cross / 50 && crossEnd <= cross + cross / 50 &&
        crossStart <= cross / 5 && crossEnd >= cross * 4 / 5 &&
        crossLength >= cross * 3 / 4
}

internal fun isCollapsedSystemSplitEntryPane(
    bounds: FreeformWindowRect,
    divider: FreeformWindowRect,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int
): Boolean {
    if (splitExtent <= 0 || crossExtent <= 0) return false
    val start = (if (isLandscape) bounds.left else bounds.top).toLong()
    val end = (if (isLandscape) bounds.right else bounds.bottom).toLong()
    val crossStart = (if (isLandscape) bounds.top else bounds.left).toLong()
    val crossEnd = (if (isLandscape) bounds.bottom else bounds.right).toLong()
    val dividerStart = (if (isLandscape) divider.left else divider.top).toLong()
    val dividerEnd = (if (isLandscape) divider.right else divider.bottom).toLong()
    val dividerCrossStart = (if (isLandscape) divider.top else divider.left).toLong()
    val dividerCrossEnd = (if (isLandscape) divider.bottom else divider.right).toLong()
    val split = splitExtent.toLong()
    val cross = crossExtent.toLong()
    val edgeTolerance = split / 50
    val dividerTolerance = maxOf(1L, split / 100)
    fun fillsCrossAxis(from: Long, to: Long): Boolean =
        from >= -cross / 50 && to <= cross + cross / 50 &&
            from <= cross / 5 && to >= cross * 4 / 5 && to - from >= cross * 3 / 4
    return end - start >= maxOf(1L, split / 50) && end - start < split / 7 &&
        start >= -edgeTolerance && end <= split + edgeTolerance &&
        fillsCrossAxis(crossStart, crossEnd) &&
        dividerStart >= -edgeTolerance && dividerEnd <= split + edgeTolerance &&
        dividerEnd > dividerStart && dividerEnd - dividerStart <= split / 10 &&
        fillsCrossAxis(dividerCrossStart, dividerCrossEnd) &&
        ((start <= edgeTolerance && end in (dividerStart - dividerTolerance)..(dividerEnd + dividerTolerance)) ||
            (end >= split - edgeTolerance && start in (dividerStart - dividerTolerance)..(dividerEnd + dividerTolerance)))
}

private fun isEntryWindowUnobscured(window: LayeredWindowRect, windows: List<LayeredWindowRect>): Boolean =
    windows.none { other ->
        other.layer > window.layer &&
            minOf(window.rect.right, other.rect.right) > maxOf(window.rect.left, other.rect.left) &&
            minOf(window.rect.bottom, other.rect.bottom) > maxOf(window.rect.top, other.rect.top) &&
            (other.isApplication || coversAtLeastHalf(window.rect, other.rect))
    }

internal fun systemSplitDiagnosticPackage(packageName: String?, targets: Set<String>): String? =
    if (packageName == null || packageName in targets) packageName else "other"

internal fun systemSplitDiagnosticWindow(window: LayeredWindowRect, targets: Set<String>): LayeredWindowRect =
    window.copy(packageName = systemSplitDiagnosticPackage(window.packageName, targets))

internal fun systemSplitEntryBounds(
    entry: SystemSplitEntrySnapshot?,
    packageName: String,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int,
    freeformChromeDetected: Boolean,
    allowCollapsed: Boolean
): FreeformWindowRect? {
    if (entry == null || freeformChromeDetected) return null
    val regular = entry.snapshot.unobscuredSystemSplitBounds(packageName)
    if (regular != null && isSystemSplitPane(regular, isLandscape, splitExtent, crossExtent)) return regular
    if (!allowCollapsed) return null
    return entry.windows.asSequence()
        .filter { it.packageName == packageName && isEntryWindowUnobscured(it, entry.windows) }
        .filter { candidate ->
            entry.dividers.any {
                isCollapsedSystemSplitEntryPane(candidate.rect, it, isLandscape, splitExtent, crossExtent)
            }
        }
        .maxByOrNull { it.layer }?.rect
}

internal fun isSystemSplitExitSettled(
    entry: SystemSplitEntrySnapshot?,
    packageName: String,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int,
    freeformChromeDetected: Boolean
): Boolean {
    if (entry == null || entry.dividers.isNotEmpty() || freeformChromeDetected ||
        splitExtent <= 0 || crossExtent <= 0
    ) return false
    val split = splitExtent.toLong()
    val cross = crossExtent.toLong()
    return entry.windows.any { window ->
        if (!window.isApplication || window.packageName != packageName ||
            isSystemSplitWindowObscured(window, entry.windows)
        ) return@any false
        val bounds = window.rect
        val start = (if (isLandscape) bounds.left else bounds.top).toLong()
        val end = (if (isLandscape) bounds.right else bounds.bottom).toLong()
        val crossStart = (if (isLandscape) bounds.top else bounds.left).toLong()
        val crossEnd = (if (isLandscape) bounds.bottom else bounds.right).toLong()
        start in (-split / 50)..(split / 50) && end in (split - split / 50)..(split + split / 50) &&
            crossStart >= -cross / 50 && crossEnd <= cross + cross / 50 &&
            crossStart <= cross / 5 && crossEnd >= cross * 4 / 5 && crossEnd - crossStart >= cross * 3 / 4
    }
}

internal fun systemSplitFirstPaneTimeoutMillis(api29: Boolean, dockSideCorrected: Boolean): Long =
    when {
        api29 && dockSideCorrected -> SPLIT_ENTER_API29_CORRECTED_TIMEOUT_MILLIS
        api29 -> SPLIT_ENTER_API29_TIMEOUT_MILLIS
        else -> SPLIT_ENTER_TIMEOUT_MILLIS
    }

internal class SystemSplitExitTracker(private val stableMillis: Long) {
    private var settledSince: Long? = null

    fun observe(now: Long, settled: Boolean): Boolean {
        if (!settled) {
            settledSince = null
            return false
        }
        val since = settledSince ?: now.also { settledSince = it }
        return now - since >= stableMillis
    }

    fun remainingMillis(now: Long): Long? =
        settledSince?.let { (stableMillis - (now - it)).coerceIn(0L, stableMillis) }
}

internal suspend fun awaitStableSystemSplitExit(
    stableMillis: Long,
    await: suspend (suspend () -> Boolean) -> Boolean,
    now: () -> Long,
    wait: suspend (Long) -> Unit,
    settled: suspend () -> Boolean
): Boolean {
    val tracker = SystemSplitExitTracker(stableMillis)
    suspend fun observe(): Boolean {
        val isSettled = settled()
        return tracker.observe(now(), isSettled)
    }
    if (await { observe() }) return true
    val remaining = tracker.remainingMillis(now()) ?: return false
    if (remaining > 0) wait(remaining)
    return observe()
}

internal fun areSystemSplitPanes(
    first: FreeformWindowRect?,
    second: FreeformWindowRect?,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int
): Boolean {
    if (first == null || second == null ||
        !isSystemSplitPane(first, isLandscape, splitExtent, crossExtent) ||
        !isSystemSplitPane(second, isLandscape, splitExtent, crossExtent)
    ) return false

    val gap = if (isLandscape) second.left - first.right else second.top - first.bottom
    val totalExtent = if (isLandscape) second.right - first.left else second.bottom - first.top
    val firstCrossStart = if (isLandscape) first.top else first.left
    val firstCrossEnd = if (isLandscape) first.bottom else first.right
    val secondCrossStart = if (isLandscape) second.top else second.left
    val secondCrossEnd = if (isLandscape) second.bottom else second.right
    val overlap = minOf(firstCrossEnd, secondCrossEnd) - maxOf(firstCrossStart, secondCrossStart)
    val shorterCrossLength = minOf(firstCrossEnd - firstCrossStart, secondCrossEnd - secondCrossStart)
    return gap in -(splitExtent / 50)..(splitExtent / 10) &&
        totalExtent >= splitExtent.toLong() * 3 / 4 &&
        overlap.toLong() * 5 >= shorterCrossLength.toLong() * 4
}

/**
 * A wake/boot launch request that arrived while another launch was running.
 * Storing the flags instead of a ready-made lambda lets two signals merge
 * without losing the boot binding, which [launchDualSplit] must keep.
 */
internal data class PendingWakeLaunch(
    val waitForBootBinding: Boolean,
    val automatic: Boolean,
    val forceResize: Boolean,
    val cancellableRecovery: Boolean,
    val preferExistingFreeform: Boolean = automatic,
    val coldBoot: Boolean = false
)

/**
 * Merges a newly queued wake launch into one already waiting. Any request that
 * needs the boot binding keeps it, and optional behaviours only stay when both
 * requests asked for them so one aggressive signal cannot widen another's
 * scope.
 */
internal fun mergePendingWakeLaunch(
    existing: PendingWakeLaunch?,
    incoming: PendingWakeLaunch
): PendingWakeLaunch = if (existing == null) {
    incoming
} else {
    PendingWakeLaunch(
        waitForBootBinding = existing.waitForBootBinding || incoming.waitForBootBinding,
        automatic = existing.automatic && incoming.automatic,
        forceResize = existing.forceResize || incoming.forceResize,
        cancellableRecovery = existing.cancellableRecovery && incoming.cancellableRecovery,
        preferExistingFreeform = existing.preferExistingFreeform && incoming.preferExistingFreeform,
        coldBoot = existing.coldBoot && incoming.coldBoot
    )
}

/**
 * Final acceptance of a system split transition. Bounds alone also match the
 * app's own freeform PIP pair, so a still-open freeform caption keeps the old
 * pair from being recorded as a successful system split.
 */
internal fun isSystemSplitTransitionComplete(
    first: FreeformWindowRect?,
    second: FreeformWindowRect?,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int,
    freeformChromeDetected: Boolean
): Boolean {
    if (freeformChromeDetected) return false
    return areSystemSplitPanes(first, second, isLandscape, splitExtent, crossExtent)
}

/**
 * Order-independent check used before re-entering split screen: the system can
 * place the two apps in either physical order depending on the dock side, and
 * toggling an already-open split on Android 10 closes it.
 */
internal fun areTwoSystemSplitPanes(
    first: FreeformWindowRect?,
    second: FreeformWindowRect?,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int
): Boolean {
    if (first == null || second == null) return false
    // In portrait the panes are stacked, so the leading pane is decided by the
    // top edge; comparing left edges there would always pick the wrong order.
    val firstLeads = if (isLandscape) first.left <= second.left else first.top <= second.top
    val primary = if (firstLeads) first else second
    val secondary = if (firstLeads) second else first
    return areSystemSplitPanes(primary, secondary, isLandscape, splitExtent, crossExtent)
}

/**
 * True only when the two windows really are in an Android system split.
 *
 * Pane geometry alone cannot decide this: the app's own freeform PIP pair is
 * also side-by-side, full height and roughly half width, and it can be dragged
 * to the same top position as a split. The caller therefore supplies context:
 * [lastLaunchWasSystemSplit] (this app's last finished launch was a system
 * split) and [freeformChromeDetected] (a freeform caption is present). Freeform
 * panes also normally match the app's computed freeform bounds or keep the
 * 46 dp top-menu gap, which are rejected here as well.
 */
internal fun isAlreadySystemSplitLayout(
    snapshot: FreeformWindowSnapshot,
    expectedFreeform: Map<String, FreeformWindowRect>,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int,
    lastLaunchWasSystemSplit: Boolean = false,
    freeformChromeDetected: Boolean = false
): Boolean {
    if (!lastLaunchWasSystemSplit) return false
    if (freeformChromeDetected) return false

    val leftPkg = expectedFreeform.keys.elementAtOrNull(0) ?: return false
    val rightPkg = expectedFreeform.keys.elementAtOrNull(1) ?: return false
    val left = snapshot.unobscuredSystemSplitBounds(leftPkg) ?: return false
    val right = snapshot.unobscuredSystemSplitBounds(rightPkg) ?: return false

    if (doesSnapshotMatchFreeformLayout(snapshot, expectedFreeform)) return false
    val freeformTop = minOf(
        expectedFreeform.getValue(leftPkg).top,
        expectedFreeform.getValue(rightPkg).top
    )
    val freeformTopThreshold = freeformTop - FREEFORM_LAYOUT_TOLERANCE_PX
    // In landscape both panes share the same top edge, so both must sit above
    // the freeform PIP top line. In portrait the panes are stacked: only the
    // upper pane can clear that line, while the lower pane starts mid screen.
    val aboveFreeformTop = if (isLandscape) {
        left.top < freeformTopThreshold && right.top < freeformTopThreshold
    } else {
        minOf(left.top, right.top) < freeformTopThreshold
    }
    if (!aboveFreeformTop) return false

    return areTwoSystemSplitPanes(left, right, isLandscape, splitExtent, crossExtent)
}
