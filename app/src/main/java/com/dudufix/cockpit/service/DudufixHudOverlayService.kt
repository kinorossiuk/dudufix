package com.dudufix.cockpit.service

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.dudufix.cockpit.MainActivity
import com.dudufix.cockpit.R
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.PipLaunchMode
import com.dudufix.cockpit.domain.obd.ObdCoolantManager
import com.dudufix.cockpit.domain.obd.ObdTelemetryState
import com.dudufix.cockpit.domain.weather.WeatherRepository
import com.dudufix.cockpit.domain.weather.WeatherUiState
import com.dudufix.cockpit.receiver.BootAndWakeReceiver
import com.dudufix.cockpit.ui.TRIP_RESET_DONE
import com.dudufix.cockpit.ui.TRIP_RESET_TITLE
import com.dudufix.cockpit.ui.EcoBadge
import com.dudufix.cockpit.ui.VoiceWakeBadge
import com.dudufix.cockpit.ui.averageText
import com.dudufix.cockpit.ui.resetMessage
import com.dudufix.cockpit.ui.theme.OverlayTokenColors
import com.dudufix.cockpit.ui.toWeatherHud
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val SEAM_GUARD_WIDTH_DP = 40

internal suspend fun refreshWeather(
    fetch: suspend () -> WeatherUiState,
    save: (WeatherUiState) -> Unit,
    apply: (WeatherUiState) -> Unit
) {
    val updated = fetch()
    currentCoroutineContext().ensureActive()
    if (!updated.isCached && updated.errorMessage == null && updated.tempC?.isFinite() == true) {
        save(updated)
    }
    apply(updated)
}

/**
 * Persistent foreground service hosting the Top-Right Telemetry HUD overlay
 * (time, outdoor and coolant temperatures, and OBD voltage) over split-screen YouTube Music + Naver Map.
 * Uses pure Android Views (never ComposeView) to stay crash-free in Service windows on Android 10.
 */
class DudufixHudOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var prefs: CockpitPreferences
    private lateinit var weatherRepo: WeatherRepository
    private var windowManager: WindowManager? = null
    private var overlayWindowContext: Context? = null

    private var hudContainer: LinearLayout? = null
    private var hudWindowParams: WindowManager.LayoutParams? = null
    private var hudBackground: GradientDrawable? = null
    private var attachedAsFreeformBar: Boolean? = null
    private var settingsBtnView: TextView? = null
    private var relayoutBtnView: TextView? = null
    private var telemetryGroup: LinearLayout? = null
    private var seamGuardView: View? = null
    private var seamGuardParams: WindowManager.LayoutParams? = null
    private var focusedIsRight: Boolean = true
    private var dimmerView: View? = null
    private var timeView: TextView? = null
    private var weatherCityView: TextView? = null
    private var weatherView: TextView? = null
    private var coolantView: TextView? = null
    private var voltageView: TextView? = null
    private var fuelTripView: TextView? = null
    private var ecoBadge: EcoBadge? = null
    private var voiceBadge: VoiceWakeBadge? = null
    private var freeformVoiceLayout: FreeformLayoutGeometry? = null
    private var tripDialog: AlertDialog? = null

    private var clockJob: Job? = null
    private var weatherJob: Job? = null
    private var obdCollectJob: Job? = null
    private var headlightCollectJob: Job? = null
    private var focusedPkgCollectJob: Job? = null
    private var seamSyncJob: Job? = null
    private var driftWatchJob: Job? = null
    private var driftCheckJob: Job? = null
    private var periodicGuardJob: Job? = null
    private var seamFocusJob: Job? = null

    private var cachedConfig: CockpitConfig = CockpitConfig()
    private var resolvedLeftPkg: String = CockpitConfig.DEFAULT_LEFT_PACKAGE
    private var resolvedRightPkg: String = CockpitConfig.DEFAULT_RIGHT_PACKAGE

    /**
     * All launcher packages. A resolvable single default is not enough: some
     * head units expose several home activities (or a chooser), and the
     * relayout's launcher flash must still get the grace period.
     */
    private val homePackages: Set<String> by lazy {
        runCatching {
            packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                0
            ).mapNotNull { it.activityInfo?.packageName }.toSet()
        }.getOrDefault(emptySet())
    }
    private var screenInteractive: Boolean = true
    private var latestObd: ObdTelemetryState = ObdTelemetryState()
    private var latestWeather: WeatherUiState = WeatherUiState()
    private var latestIsNight: Boolean = true

    private val clockFormat24 = DateTimeFormatter.ofPattern("HH:mm", Locale.KOREA)
    private val clockFormat12 = DateTimeFormatter.ofPattern("a h:mm", Locale.KOREA)
    private var lastBgCol: Int? = null
    private var lastBorderCol: Int? = null
    private var lastPrimaryCol: Int? = null
    private var lastSecondaryCol: Int? = null
    private var lastCoolantCol: Int? = null
    private var lastFormattedTime: String? = null
    private var lastWeatherState: WeatherUiState? = null
    private var lastCoolantText: String? = null
    private var lastVoltageText: String? = null
    private var lastFuelText: String? = null
    private var inForeground: Boolean = false
    private var locationForeground = false
    private var lastWeatherWake: Long? = null
    private var lastStartId: Int = 0
    private var keepAliveForWeatherRefresh: Boolean = false

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    tripDialog?.dismiss()
                    lastWeatherWake = null
                    SplitScreenOrchestrator.onScreenOff()
                    driftCheckJob?.cancel()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    screenInteractive = true
                    updateHudTexts()
                    BootAndWakeReceiver.onScreenWake(applicationContext)
                }
            }
        }
    }

    private fun reloadConfig() {
        val cfg = prefs.load()
        cachedConfig = cfg
        resolvedLeftPkg = SplitScreenOrchestrator.resolveInstalledLeftPackage(this, cfg.leftPackage)
            ?: cfg.leftPackage
        resolvedRightPkg = SplitScreenOrchestrator.resolveInstalledRightPackage(this, cfg.rightPackage)
            ?: cfg.rightPackage
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        ensureForeground()
        activeInstance = this
        prefs = CockpitPreferences(this)
        otaInstallBlocked.value = prefs.isOtaInstallBlocked()
        // A permission/installer dialog block is transient UI state. Keep it
        // while the OTA flow owns it, or while the last known focus is still on
        // the security dialog or the Settings screen that OTA opens; otherwise
        // a stale block would keep the PIP top bar hidden after the dialog is gone.
        systemDialogObscureBlocked.value = shouldStartWithOverlayBlocked(
            otaInstallBlocked = otaInstallBlocked.value,
            keepDialogBlock = shouldKeepOverlayBlockedOnServiceStart(
                alreadyBlocked = systemDialogObscureBlocked.value,
                lastFocusedPackage = DudufixSplitAccessibilityService.lastFocusedPackage.value,
                lastSystemDialogPackage = DudufixSplitAccessibilityService.lastSystemDialogPackage.value
            )
        )
        reloadConfig()
        screenInteractive = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        weatherRepo = WeatherRepository(this)
        latestWeather = weatherRepo.loadCachedState()
        _sharedWeather.value = latestWeather
        HeadlightNightMonitor.init(this)
        latestIsNight = HeadlightNightMonitor.state.value.isNight

        registerWakeReceiver()
        // Attach the top bar before the potentially slow binder/settings work
        // below, so a PIP launch does not wait out its menu timeout on a busy
        // head unit.
        attachOrUpdateOverlay()
        startTelemetryLoops()
        scope.launch {
            VoiceWakeService.status.collect { voiceBadge?.bind(it, latestIsNight) }
        }
        scope.launch {
            VoiceWakeService.level.collect { voiceBadge?.showLevel(it) }
        }
        scope.launch {
            combine(
                cockpitVisible,
                temporarilyHidden,
                systemDialogObscureBlocked
            ) { visible, tempHidden, dialogBlocked ->
                visible || tempHidden || dialogBlocked
            }.collect { shouldHide ->
                if (shouldHide) tripDialog?.dismiss()
                hudContainer?.visibility = if (shouldHide) View.GONE else View.VISIBLE
            }
        }
        scope.launch {
            combine(
                cockpitVisible,
                temporarilyHidden,
                systemDialogObscureBlocked,
                SplitScreenOrchestrator.freeformPipSessionActiveFlow
            ) { visible, tempHidden, dialogBlocked, pipActive ->
                !pipActive || visible || tempHidden || dialogBlocked
            }.collect { shouldHideGuard ->
                seamGuardView?.visibility = if (shouldHideGuard) View.GONE else View.VISIBLE
            }
        }
        scope.launch {
            systemDialogObscureBlocked.collect {
                updateDimmerOverlay()
            }
        }
        focusedPkgCollectJob?.cancel()
        focusedPkgCollectJob = scope.launch {
            DudufixSplitAccessibilityService.lastFocusedPackage.collect { pkg ->
                if (pkg.isNullOrBlank()) return@collect
                if (isOutsideFreeformPipPair(pkg, resolvedLeftPkg, resolvedRightPkg, packageName)) {
                    // The driver left the pair. Only the home launcher (which
                    // can flash while the relayout closes windows) gets the
                    // grace; another app cancels at once.
                    SplitScreenOrchestrator.leaveFreeformPipSession(homeFocus = pkg in homePackages)
                    return@collect
                }
                val nextFocusedRight = when (pkg) {
                    resolvedLeftPkg -> false
                    resolvedRightPkg -> true
                    else -> null
                }
                if (nextFocusedRight != null) {
                    // Focus came back to the pair; a leave caused only by the
                    // relayout's launcher flash must not cancel the recovery.
                    SplitScreenOrchestrator.onFreeformPairFocused()
                }
                if (nextFocusedRight != null && nextFocusedRight != focusedIsRight) {
                    focusedIsRight = nextFocusedRight
                    attachOrUpdateSeamGuard()
                }
            }
        }
        seamSyncJob?.cancel()
        seamSyncJob = scope.launch {
            seamSyncEvent.collect { focusedRight ->
                reloadConfig()
                focusedIsRight = focusedRight
                attachOrUpdateSeamGuard()
            }
        }
        driftWatchJob?.cancel()
        driftWatchJob = scope.launch {
            DudufixSplitAccessibilityService.windowLayoutTick.collect { tick ->
                if (tick == 0L || !screenInteractive) return@collect
                driftCheckJob?.cancel()
                driftCheckJob = scope.launch {
                    delay(450L)
                    checkFreeformFocusAndDrift()
                }
            }
        }

        // Slow initialisation last: the notification and the top bar are
        // already live, and their collectors receive the first values when
        // these managers publish them.
        ObdCoolantManager.init(this)
        ObdCoolantManager.reconnectIfNeeded(this, cachedConfig)
        AccessibilitySelfHealer.ensureAccessibilityEnabled(this)
    }

    private suspend fun checkFreeformFocusAndDrift() {
        val cfg = cachedConfig
        if (!screenInteractive ||
            cfg.pipLaunchMode != PipLaunchMode.FREEFORM_PIP ||
            cockpitVisible.value ||
            temporarilyHidden.value ||
            systemDialogObscureBlocked.value ||
            !Settings.canDrawOverlays(this)
        ) {
            return
        }
        val service = DudufixSplitAccessibilityService.currentInstance() ?: return
        val leftPkg = resolvedLeftPkg
        val rightPkg = resolvedRightPkg
        val targetPackages = setOf(leftPkg, rightPkg)

        val layout = computeActiveFreeformPipLayout(
            context = uiContext(),
            leftWeight = SplitScreenOrchestrator.activeFreeformWeight(uiContext(), cfg)
        )
        val expectedMap = mapOf(leftPkg to layout.leftBounds, rightPkg to layout.rightBounds)
        val snapshot = withContext(Dispatchers.Default) {
            service.captureFreeformWindowSnapshot(targetPackages, expectedMap)
        } ?: return
        if (cfg.autoLaunchOnWake && screenInteractive &&
            SplitScreenOrchestrator.restoreMissingWakePanes(
                applicationContext, snapshot, expectedMap,
                snapshot.focusedPackage in homePackages && snapshot.focusedPackage != packageName
            )
        ) return

        // Focus outside the pair (home or another app) means the driver left
        // PIP. End the session and stop any automatic recovery that is still
        // moving windows. The Cockpit package is not outside: Settings can be
        // opened and closed over the pair.
        if (isOutsideFreeformPipPair(snapshot.focusedPackage, leftPkg, rightPkg, packageName)) {
            SplitScreenOrchestrator.leaveFreeformPipSession(
                homeFocus = snapshot.focusedPackage?.let { it in homePackages } == true
            )
            return
        }

        val nextFocusedRight = when (snapshot.focusedPackage) {
            leftPkg -> false
            rightPkg -> true
            else -> null
        }
        if (nextFocusedRight != null) {
            SplitScreenOrchestrator.onFreeformPairFocused()
        }
        if (!SplitScreenOrchestrator.isFreeformPipSessionActive()) return

        if (nextFocusedRight != null && nextFocusedRight != focusedIsRight) {
            focusedIsRight = nextFocusedRight
            attachOrUpdateSeamGuard()
        }

        if (needsFreeformRelayout(snapshot, expectedMap)) {
            SplitScreenOrchestrator.launchDualSplit(
                applicationContext,
                automatic = true,
                forceResize = true,
                cancellableRecovery = true
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        ensureForeground()
        reloadConfig()
        when (intent?.action) {
            ACTION_HIDE_HUD -> {
                updateDimmerOverlay()
                if (cachedConfig.pipLaunchMode == PipLaunchMode.FREEFORM_PIP) {
                    attachOrUpdateOverlay()
                } else {
                    removeHudPill()
                    removeSeamGuard()
                }
                if (stopOverlayServiceIfIdle()) return START_NOT_STICKY
            }
            ACTION_REFRESH_WEATHER -> restartWeatherLoop(stopIfIdleAfterFirstFetch = true)
            else -> {
                attachOrUpdateOverlay()
                if (stopOverlayServiceIfIdle()) return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        _foregroundReady.value = false
        inForeground = false
        super.onDestroy()
        if (activeInstance === this) activeInstance = null
        runCatching { unregisterReceiver(wakeReceiver) }
        removeOverlay()
        overlayWindowContext = null
        clockJob?.cancel()
        weatherJob?.cancel()
        obdCollectJob?.cancel()
        headlightCollectJob?.cancel()
        focusedPkgCollectJob?.cancel()
        seamSyncJob?.cancel()
        driftWatchJob?.cancel()
        driftCheckJob?.cancel()
        periodicGuardJob?.cancel()
        seamFocusJob?.cancel()
        scope.cancel()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        removeHudPill()
        removeSeamGuard()
        attachOrUpdateOverlay()
    }

    private fun registerWakeReceiver() {
        val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        safeRegisterReceiver(wakeReceiver, filter, exported = false)
    }

    private fun startTelemetryLoops() {
        periodicGuardJob?.cancel()
        periodicGuardJob = scope.launch {
            while (isActive) {
                delay(1500L)
                checkFreeformFocusAndDrift()
            }
        }
        clockJob?.cancel()
        clockJob = scope.launch {
            while (isActive) {
                if (screenInteractive) updateHudTexts()
                delay(if (screenInteractive) CLOCK_TICK_MILLIS else SCREEN_OFF_CLOCK_TICK_MILLIS)
            }
        }

        restartWeatherLoop(stopIfIdleAfterFirstFetch = false)

        obdCollectJob?.cancel()
        obdCollectJob = scope.launch {
            combine(ObdCoolantManager.telemetry, ObdCoolantManager.fuelTrip) { state, _ -> state }.collect { state ->
                latestObd = state
                updateHudTexts()
            }
        }

        headlightCollectJob?.cancel()
        headlightCollectJob = scope.launch {
            HeadlightNightMonitor.state.collect { state ->
                latestIsNight = state.isNight
                updateDimmerOverlay()
                updateHudTexts()
            }
        }
    }

    private fun restartWeatherLoop(stopIfIdleAfterFirstFetch: Boolean = false) {
        weatherJob?.cancel()
        keepAliveForWeatherRefresh = stopIfIdleAfterFirstFetch
        weatherJob = scope.launch {
            var firstIteration = true
            var retries = 0
            while (isActive) {
                // The one-shot refresh after a permission grant must still run
                // with the screen off; the periodic refresh can wait.
                if (!firstIteration && !screenInteractive) {
                    delay(SCREEN_OFF_WEATHER_TICK_MILLIS)
                    continue
                }
                try {
                    refreshWeatherInternal()
                } finally {
                    if (firstIteration && weatherJob === coroutineContext.job) {
                        keepAliveForWeatherRefresh = false
                    }
                }
                if (firstIteration && stopIfIdleAfterFirstFetch && stopOverlayServiceIfIdle()) {
                    return@launch
                }
                firstIteration = false
                val retry = latestWeather.retryLocation || latestWeather.errorMessage != null
                val next = if (retry) WEATHER_RETRY_MILLIS.getOrNull(retries) else null
                retries = if (next == null) 0 else retries + 1
                delay(next ?: WEATHER_REFRESH_MILLIS)
            }
        }
    }

    private fun uiContext(): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return this
        overlayWindowContext?.let { return it }
        return runCatching {
            val display = getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
                ?: return@runCatching null
            createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        }.getOrNull()?.also { overlayWindowContext = it } ?: this
    }

    private suspend fun refreshWeatherInternal() {
        reloadConfig()
        val cfg = cachedConfig
        refreshWeather(
            fetch = { weatherRepo.fetchCurrentWeather(cfg.fallbackCityKey) },
            save = weatherRepo::saveFreshState
        ) { updated ->
            latestWeather = updated
            _sharedWeather.value = updated
            updateHudTexts()
        }
    }

    // Use the overlay's own window, leaving both navigation and music tasks in place.
    private fun confirmTripReset() {
        if (tripDialog?.isShowing == true || !screenInteractive || !Settings.canDrawOverlays(this)) return
        val totals = ObdCoolantManager.fuelTrip.value.totals
        val night = latestIsNight
        val theme = if (night) android.R.style.Theme_Material_Dialog_Alert
            else android.R.style.Theme_Material_Light_Dialog_Alert
        val dialog = AlertDialog.Builder(uiContext(), theme)
            .setTitle(TRIP_RESET_TITLE)
            .setMessage(totals.resetMessage(prefs.load().gasolineEstimate))
            .setNegativeButton("취소", null)
            .setPositiveButton("확인") { _, _ ->
                ObdCoolantManager.resetFuelTrip()
                Toast.makeText(this, TRIP_RESET_DONE, Toast.LENGTH_SHORT).show()
            }
            .create()
        dialog.window?.apply {
            setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            setBackgroundDrawable(InsetDrawable(GradientDrawable().apply {
                setColor(if (night) OverlayTokenColors.TOP_BAR_BG_DARK else OverlayTokenColors.TOP_BAR_BG_LIGHT)
                cornerRadius = dp(18).toFloat()
            }, dp(16)))
        }
        dialog.setOnShowListener {
            val textColor = if (night) OverlayTokenColors.TEXT_PRIMARY_DARK else OverlayTokenColors.TEXT_PRIMARY_LIGHT
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).apply {
                minHeight = dp(52)
                minWidth = dp(108)
                setTextColor(textColor)
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                minHeight = dp(52)
                minWidth = dp(108)
                setTextColor(Color.WHITE)
                val shape = GradientDrawable().apply {
                    setColor(OverlayTokenColors.ACTION_PRIMARY)
                    cornerRadius = dp(24).toFloat()
                }
                background = RippleDrawable(ColorStateList.valueOf(0x44FFFFFF), InsetDrawable(shape, dp(4)), null)
            }
        }
        dialog.setOnDismissListener { if (tripDialog === dialog) tripDialog = null }
        tripDialog = dialog
        runCatching { dialog.show() }.onFailure {
            tripDialog = null
            android.util.Log.w("DudufixTrip", "Could not attach the trip reset dialog", it)
            Toast.makeText(this, "설정의 OBD 화면에서 연비 수치를 눌러주세요.", Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOrUpdateOverlay() {
        val cfg = cachedConfig
        val overlayAllowed = Settings.canDrawOverlays(this)
        val wantFreeformBar = cfg.pipLaunchMode == PipLaunchMode.FREEFORM_PIP
        updateDimmerOverlay()
        if (!overlayAllowed || (!wantFreeformBar && !cfg.hudEnabled)) {
            removeHudPill()
            removeSeamGuard()
            return
        }
        if (hudContainer != null && attachedAsFreeformBar != wantFreeformBar) {
            removeHudPill()
        }
        if (hudContainer != null) {
            if (!cfg.hudEnabled) tripDialog?.dismiss()
            telemetryGroup?.visibility = if (cfg.hudEnabled) View.VISIBLE else View.GONE
            attachOrUpdateSeamGuard()
            updateHudTexts()
            return
        }

        val wm = uiContext().getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val tvTime = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (wantFreeformBar) 16f else 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
        }

        val tvCity = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(12), 0, 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // On a narrow screen shrink the city first, keeping all readings visible.
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        val tvWeather = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER_VERTICAL
            compoundDrawablePadding = dp(4)
            setPadding(dp(6), 0, 0, 0)
        }

        val tvCoolant = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            setPadding(dp(10), 0, 0, 0)
        }
        val tvVoltage = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            setPadding(dp(10), 0, 0, 0)
        }
        val tvTrip = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            minHeight = dp(if (wantFreeformBar) FREEFORM_TOP_BAR_HEIGHT_DP else 36)
            minWidth = dp(82)
            maxLines = 1
            setPadding(dp(12), 0, dp(4), 0)
            setOnClickListener { confirmTripReset() }
        }
        fuelTripView = tvTrip
        val eco = EcoBadge(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(10) }
        }
        ecoBadge = eco

        if (wantFreeformBar) {
            val barHeightPx = dp(FREEFORM_TOP_BAR_HEIGHT_DP)
            val topExtensionPx = freeformHudTopExtensionPx(
                Build.VERSION.SDK_INT, Build.DEVICE, readSystemBarDimensionPx(this, "status_bar_height")
            )
            val tvSettings = TextView(this).apply {
                text = getString(R.string.hud_action_settings)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = barHeightPx
                setPadding(dp(12), 0, dp(12), 0)
                setOnClickListener {
                    val openSettings = Intent(this@DudufixHudOverlayService, MainActivity::class.java).apply {
                        action = MainActivity.ACTION_OPEN_SETTINGS
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    startActivity(openSettings)
                }
            }

            val tvRelayout = TextView(this).apply {
                text = getString(R.string.hud_action_relayout_pip)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = barHeightPx
                setPadding(dp(12), 0, dp(12), 0)
                setOnClickListener {
                    SplitScreenOrchestrator.launchDualSplit(applicationContext, forceResize = true)
                }
            }

            val badge = VoiceWakeBadge(this)
            voiceBadge = badge
            val voiceSpace = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, barHeightPx, 1f)
                addOnLayoutChangeListener { slot, _, _, _, _, _, _, _, _ ->
                    updateVoiceSlotInsets(slot)
                }
                addView(badge, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER
                ))
            }

            val telemetryRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = if (cfg.hudEnabled) View.VISIBLE else View.GONE
                addView(tvTime)
                addView(tvCity)
                addView(tvWeather)
                addView(tvCoolant)
                addView(tvVoltage)
                addView(eco)
                addView(tvTrip)
            }

            val barRoot = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), topExtensionPx, dp(16), 0)
                visibility = if (cockpitVisible.value || temporarilyHidden.value || systemDialogObscureBlocked.value) {
                    View.GONE
                } else {
                    View.VISIBLE
                }
                addView(tvSettings)
                addView(tvRelayout)
                addView(voiceSpace)
                addView(telemetryRow)
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                barHeightPx + topExtensionPx,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                if (topExtensionPx > 0) {
                    flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                }
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }

            settingsBtnView = tvSettings
            relayoutBtnView = tvRelayout
            telemetryGroup = telemetryRow
            timeView = tvTime
            weatherCityView = tvCity
            weatherView = tvWeather
            coolantView = tvCoolant
            voltageView = tvVoltage
            hudBackground = null
            attachedAsFreeformBar = true
            hudContainer = barRoot

            runCatching { wm.addView(barRoot, params) }.onFailure {
                removeHudPill()
                android.util.Log.w("DudufixPip", "Could not attach the top bar", it)
                return
            }
            hudWindowParams = params
            attachOrUpdateSeamGuard()
            updateHudTexts()
            return
        }
        removeSeamGuard()

        val backgroundDrawable = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
        }
        hudBackground = backgroundDrawable

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = backgroundDrawable
            visibility = if (cockpitVisible.value || temporarilyHidden.value || systemDialogObscureBlocked.value) {
                View.GONE
            } else {
                View.VISIBLE
            }
            setOnClickListener {
                val openSettings = Intent(this@DudufixHudOverlayService, MainActivity::class.java).apply {
                    action = MainActivity.ACTION_OPEN_SETTINGS
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openSettings)
            }
        }

        val badge = VoiceWakeBadge(this, compact = true)
        voiceBadge = badge
        root.addView(badge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) })
        root.addView(tvTime)
        root.addView(tvCity)
        root.addView(tvWeather)
        root.addView(tvCoolant)
        root.addView(tvVoltage)
        root.addView(eco)
        root.addView(tvTrip)

        val layoutType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val maxOffsetX = computeMaxHudOffsetX(resources.displayMetrics.widthPixels, dp(160))
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = clampHudOffsetX(cfg.hudOffsetX, maxOffsetX)
            y = dp(6)
        }

        var downRawX = 0f
        var startX = 0
        var moved = false

        val dragListener = View.OnTouchListener { tapped, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    startX = params.x
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    // The pill only moves horizontally. Counting vertical finger
                    // movement as a drag would turn a tap into a no-op on a
                    // vibrating head unit without moving the HUD anywhere.
                    val dx = (downRawX - event.rawX).roundToInt()
                    if (abs(dx) > dp(6)) {
                        moved = true
                        val boundX = computeMaxHudOffsetX(
                            resources.displayMetrics.widthPixels,
                            root.width.takeIf { it > 0 } ?: dp(160)
                        )
                        params.x = clampHudOffsetX(startX + dx, boundX)
                        runCatching { wm.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        prefs.setHudOffsetX(params.x)
                        cachedConfig = cachedConfig.copy(hudOffsetX = params.x)
                    } else {
                        tapped.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        root.setOnTouchListener(dragListener)
        badge.setOnTouchListener(dragListener)
        tvTrip.setOnTouchListener(dragListener)

        timeView = tvTime
        weatherCityView = tvCity
        weatherView = tvWeather
        coolantView = tvCoolant
        voltageView = tvVoltage
        settingsBtnView = null
        relayoutBtnView = null
        telemetryGroup = null
        attachedAsFreeformBar = false
        hudContainer = root

        runCatching { wm.addView(root, params) }.onFailure {
            removeHudPill()
            android.util.Log.w("DudufixPip", "Could not attach HUD pill", it)
            return
        }
        hudWindowParams = params
        updateHudTexts()
    }

    private fun updateHudTexts() {
        val root = hudContainer ?: return
        voiceBadge?.bind(VoiceWakeService.status.value, latestIsNight)
        val cfg = cachedConfig
        val formatter = if (cfg.use24Hour) clockFormat24 else clockFormat12
        // ZonedDateTime picks up a timezone change after boot, which a cached
        // SimpleDateFormat instance did not.
        val formattedTime = ZonedDateTime.now().format(formatter)

        val cText = latestObd.coolantDisplayText
        val voltageText = latestObd.voltageDisplayText
        val trip = ObdCoolantManager.fuelTrip.value
        ecoBadge?.bind(trip.eco, latestIsNight)
        val fuelText = trip.totals.averageText()

        val isFreeformBar = attachedAsFreeformBar == true
        val borderCol = when {
            isFreeformBar -> Color.TRANSPARENT
            latestIsNight -> OverlayTokenColors.HUD_BORDER_DARK
            else -> OverlayTokenColors.HUD_BORDER_LIGHT
        }
        val bgCol = when {
            isFreeformBar && latestIsNight -> OverlayTokenColors.TOP_BAR_BG_DARK
            isFreeformBar -> OverlayTokenColors.TOP_BAR_BG_LIGHT
            latestIsNight -> OverlayTokenColors.HUD_BG_DARK
            else -> OverlayTokenColors.HUD_BG_LIGHT
        }
        val primaryCol = if (latestIsNight) OverlayTokenColors.TEXT_PRIMARY_DARK else OverlayTokenColors.TEXT_PRIMARY_LIGHT
        val secondaryCol = if (latestIsNight) OverlayTokenColors.TEXT_SECONDARY_DARK else OverlayTokenColors.TEXT_SECONDARY_LIGHT
        val coolantCol = if (latestObd.coolantTempC == null) secondaryCol else primaryCol

        if (isFreeformBar) {
            if (bgCol != lastBgCol) {
                root.setBackgroundColor(bgCol)
                lastBgCol = bgCol
                lastBorderCol = borderCol
            }
        } else if (bgCol != lastBgCol || borderCol != lastBorderCol) {
            val drawable = hudBackground ?: GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
            }.also {
                hudBackground = it
                root.background = it
            }
            drawable.setColor(bgCol)
            drawable.setStroke(dp(1), borderCol)
            lastBgCol = bgCol
            lastBorderCol = borderCol
        }

        if (formattedTime != lastFormattedTime) {
            timeView?.text = formattedTime
            lastFormattedTime = formattedTime
        }
        if (primaryCol != lastPrimaryCol) {
            timeView?.setTextColor(primaryCol)
            fuelTripView?.setTextColor(primaryCol)
            weatherView?.compoundDrawableTintList = ColorStateList.valueOf(primaryCol)
            settingsBtnView?.setTextColor(primaryCol)
            relayoutBtnView?.setTextColor(primaryCol)
            lastPrimaryCol = primaryCol
        }

        if (latestWeather != lastWeatherState) {
            val weather = latestWeather.toWeatherHud()
            weatherCityView?.apply {
                text = weather.city
                visibility = if (weather.city.isEmpty()) View.GONE else View.VISIBLE
            }
            weatherView?.apply {
                text = weather.temperature
                contentDescription = weather.description
                setCompoundDrawablesRelativeWithIntrinsicBounds(weather.icon ?: 0, 0, 0, 0)
            }
            lastWeatherState = latestWeather
        }
        if (secondaryCol != lastSecondaryCol) {
            weatherCityView?.setTextColor(secondaryCol)
            weatherView?.setTextColor(secondaryCol)
            voltageView?.setTextColor(secondaryCol)
            lastSecondaryCol = secondaryCol
        }

        if (cText != lastCoolantText) {
            coolantView?.apply {
                text = cText
                contentDescription = "냉각수 온도 $cText"
            }
            lastCoolantText = cText
        }
        if (voltageText != lastVoltageText) {
            voltageView?.apply {
                text = voltageText
                contentDescription = "OBD 입력 전압 $voltageText"
            }
            lastVoltageText = voltageText
        }
        if (fuelText != lastFuelText) {
            fuelTripView?.apply {
                text = fuelText
                contentDescription = "평균연비 $fuelText, 트립 초기화"
            }
            lastFuelText = fuelText
        }
        if (coolantCol != lastCoolantCol) {
            coolantView?.setTextColor(coolantCol)
            lastCoolantCol = coolantCol
        }
    }

    private fun updateDimmerOverlay() {
        val cfg = cachedConfig
        val wm = windowManager ?: (uiContext().getSystemService(Context.WINDOW_SERVICE) as? WindowManager) ?: return
        windowManager = wm
        val shouldDim = latestIsNight &&
            cfg.nightDimmerPercent > 0 &&
            !systemDialogObscureBlocked.value &&
            Settings.canDrawOverlays(this)
        if (!shouldDim) {
            removeDimmerOverlay()
            return
        }
        val alphaInt = ((cfg.nightDimmerPercent.coerceIn(0, 45) / 100f) * 255f).roundToInt()
        val scrimColor = Color.argb(alphaInt, 0, 0, 0)
        val existing = dimmerView
        if (existing != null) {
            existing.setBackgroundColor(scrimColor)
            return
        }
        val view = View(this).apply { setBackgroundColor(scrimColor) }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        val added = runCatching { wm.addView(view, params) }
        if (added.isSuccess) {
            dimmerView = view
            raiseHudAboveDimmer()
        }
    }

    private fun updateVoiceSlotInsets(slot: View) {
        val layout = freeformVoiceLayout ?: return
        if (slot.width <= 0) return
        val insets = computeVoiceSlotInsets(
            layout, slot.left, slot.width, slot.height, dp(SEAM_GUARD_WIDTH_DP)
        )
        if (slot.paddingLeft != insets.left || slot.paddingTop != insets.top ||
            slot.paddingRight != insets.right
        ) {
            slot.setPadding(insets.left, insets.top, insets.right, 0)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOrUpdateSeamGuard() {
        val cfg = cachedConfig
        if (!Settings.canDrawOverlays(this) || cfg.pipLaunchMode != PipLaunchMode.FREEFORM_PIP) {
            removeSeamGuard()
            return
        }
        val wm = windowManager ?: (uiContext().getSystemService(Context.WINDOW_SERVICE) as? WindowManager) ?: return
        windowManager = wm

        val layout = computeActiveFreeformPipLayout(
            context = uiContext(),
            leftWeight = SplitScreenOrchestrator.activeFreeformWeight(uiContext(), cfg)
        )
        freeformVoiceLayout = layout
        (voiceBadge?.parent as? FrameLayout)?.let(::updateVoiceSlotInsets)
        val guardRect = computeSeamGuardRect(
            leftBounds = layout.leftBounds,
            rightBounds = layout.rightBounds,
            topBarHeightPx = dp(FREEFORM_TOP_BAR_HEIGHT_DP),
            statusBarHeightPx = layout.statusBarHeightPx,
            focusedIsRight = focusedIsRight,
            guardWidthPx = dp(SEAM_GUARD_WIDTH_DP),
            overlapPx = dp(4),
            screenWidthPx = layout.screenWidthPx,
            leftInsetPx = layout.leftInsetPx,
            rightInsetPx = layout.rightInsetPx
        )

        val desiredVisibility = if (
            !SplitScreenOrchestrator.isFreeformPipSessionActive() ||
            cockpitVisible.value ||
            temporarilyHidden.value ||
            systemDialogObscureBlocked.value
        ) {
            View.GONE
        } else {
            View.VISIBLE
        }
        val existingView = seamGuardView
        val existingParams = seamGuardParams
        if (existingView != null && existingParams != null) {
            val changed = existingParams.x != guardRect.x ||
                existingParams.y != guardRect.y ||
                existingParams.width != guardRect.width ||
                existingParams.height != guardRect.height
            if (changed) {
                existingParams.x = guardRect.x
                existingParams.y = guardRect.y
                existingParams.width = guardRect.width
                existingParams.height = guardRect.height
                runCatching { wm.updateViewLayout(existingView, existingParams) }
            }
            if (existingView.visibility != desiredVisibility) {
                existingView.visibility = desiredVisibility
            }
            return
        }

        var downX = 0f
        var downY = 0f
        var moved = false
        val touchSlop = dp(10)

        val view = View(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            visibility = desiredVisibility
            setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (abs(event.rawX - downX) > touchSlop || abs(event.rawY - downY) > touchSlop) {
                            moved = true
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved && seamFocusJob?.isActive != true) {
                            val targetPkg = if (focusedIsRight) resolvedLeftPkg else resolvedRightPkg
                            seamFocusJob = scope.launch {
                                if (SplitScreenOrchestrator.focusPackageInPlace(applicationContext, targetPkg)) {
                                    focusedIsRight = !focusedIsRight
                                    attachOrUpdateSeamGuard()
                                }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> true
                    else -> true
                }
            }
        }

        val params = WindowManager.LayoutParams(
            guardRect.width,
            guardRect.height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = guardRect.x
            y = guardRect.y
        }

        runCatching {
            wm.addView(view, params)
            seamGuardView = view
            seamGuardParams = params
        }
    }

    private fun removeSeamGuard() {
        seamGuardView?.let { runCatching { windowManager?.removeView(it) } }
        seamGuardView = null
        seamGuardParams = null
    }

    private fun removeDimmerOverlay() {
        dimmerView?.let { runCatching { windowManager?.removeView(it) } }
        dimmerView = null
    }

    private fun removeHudPill() {
        tripDialog?.dismiss()
        val root = hudContainer ?: return
        runCatching { windowManager?.removeView(root) }
        hudContainer = null
        hudWindowParams = null
        hudBackground = null
        attachedAsFreeformBar = null
        settingsBtnView = null
        relayoutBtnView = null
        telemetryGroup = null
        timeView = null
        weatherCityView = null
        weatherView = null
        coolantView = null
        voltageView = null
        fuelTripView = null
        ecoBadge = null
        voiceBadge = null
        freeformVoiceLayout = null
        lastBgCol = null
        lastBorderCol = null
        lastPrimaryCol = null
        lastSecondaryCol = null
        lastCoolantCol = null
        lastFormattedTime = null
        lastWeatherState = null
        lastCoolantText = null
        lastVoltageText = null
        lastFuelText = null
    }

    /**
     * Overlay windows of the same type are stacked in insertion order. The night
     * dimmer is a full-screen overlay; when it is created after the HUD it would
     * sit on top and darken the top bar and telemetry. Re-attach the HUD so the
     * driver's controls stay above the dimmer regardless of the event order.
     */
    private fun raiseHudAboveDimmer() {
        val root = hudContainer ?: return
        val params = hudWindowParams ?: return
        val wm = windowManager ?: return
        runCatching {
            wm.removeView(root)
            wm.addView(root, params)
        }.onFailure {
            android.util.Log.w("DudufixPip", "Could not raise the HUD above the night dimmer", it)
            removeHudPill()
        }
    }

    private fun removeOverlay() {
        removeDimmerOverlay()
        removeHudPill()
        removeSeamGuard()
    }

    private fun ensureForeground() {
        val useLocation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            WeatherRepository.hasLocationPermission(this) &&
            (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q || cockpitVisible.value || locationForeground)
        if (inForeground && useLocation == locationForeground) return
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hud = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            val type = if (useLocation) hud or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else hud
            try {
                startForeground(NOTIFICATION_ID, notification, type)
                locationForeground = useLocation
            } catch (e: SecurityException) {
                if (!useLocation) throw e
                // A while-in-use grant can expire between permission check and promotion.
                startForeground(NOTIFICATION_ID, notification, hud)
                locationForeground = false
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        inForeground = true
        _foregroundReady.value = true
    }

    private fun stopOverlayServiceIfIdle(): Boolean {
        if (keepAliveForWeatherRefresh) return false
        val overlayAllowed = Settings.canDrawOverlays(this)
        val shouldRun = overlayAllowed && (
            cachedConfig.hudEnabled ||
                cachedConfig.nightDimmerPercent > 0 ||
                cachedConfig.pipLaunchMode == PipLaunchMode.FREEFORM_PIP
            )
        if (shouldRun) return false
        val stopped = if (lastStartId > 0) stopSelfResult(lastStartId) else {
            stopSelf()
            true
        }
        if (stopped) {
            removeOverlay()
            stopForeground(STOP_FOREGROUND_REMOVE)
            inForeground = false
            _foregroundReady.value = false
        }
        return stopped
    }

    private fun createNotificationChannel() {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Dudufix 상단 HUD 서비스",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "시간, 날씨 및 DUDU OBD 수온 HUD 표시를 유지합니다."
            setShowBadge(false)
        }
        mgr.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_SETTINGS
        }
        val pending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cockpit_launcher)
            .setContentTitle("${getString(R.string.app_name)} 실행 중")
            .setContentText("우측 상단에 시간, 날씨, OBD 수온과 전압을 표시합니다.")
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).roundToInt()

    companion object {
        private const val CHANNEL_ID = "dudufix_hud_channel"
        private const val NOTIFICATION_ID = 7862
        private const val WEATHER_REFRESH_MILLIS = 15 * 60 * 1000L
        private val WEATHER_RETRY_MILLIS = longArrayOf(15_000L, 45_000L, 90_000L)
        private const val CLOCK_TICK_MILLIS = 1000L
        private const val SCREEN_OFF_CLOCK_TICK_MILLIS = 30 * 1000L
        private const val SCREEN_OFF_WEATHER_TICK_MILLIS = 60 * 1000L

        const val ACTION_SHOW_HUD = "com.dudufix.cockpit.SHOW_HUD"
        const val ACTION_HIDE_HUD = "com.dudufix.cockpit.HIDE_HUD"
        const val ACTION_REFRESH_WEATHER = "com.dudufix.cockpit.REFRESH_WEATHER"

        private val cockpitVisible = MutableStateFlow(false)
        private val temporarilyHidden = MutableStateFlow(false)
        private val systemDialogObscureBlocked = MutableStateFlow(false)
        // Set explicitly by the OTA flow. It must survive a HUD service restart
        // even when accessibility focus is unavailable, because the unknown-apps
        // and installer screens are full activities that the dimmer can cover.
        private val otaInstallBlocked = MutableStateFlow(false)
        // Cleared in onDestroy(). The service owns the overlay views and the
        // orchestrator queries this instance for the top-bar visibility.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var activeInstance: DudufixHudOverlayService? = null
        private val seamSyncEvent = MutableSharedFlow<Boolean>(extraBufferCapacity = 1)
        private val _sharedWeather = MutableStateFlow(WeatherUiState())
        val sharedWeather: StateFlow<WeatherUiState> = _sharedWeather.asStateFlow()
        private val _foregroundReady = MutableStateFlow(false)
        val foregroundReady: StateFlow<Boolean> = _foregroundReady.asStateFlow()

        fun setCockpitVisible(visible: Boolean) {
            cockpitVisible.value = visible
        }

        internal fun isCockpitVisible(): Boolean = cockpitVisible.value

        internal fun hasVoiceSurface(): Boolean =
            cockpitVisible.value || activeInstance?.hudContainer?.isShown == true

        internal fun refreshAfterWake() {
            activeInstance?.run {
                val now = android.os.SystemClock.elapsedRealtime()
                if (lastWeatherWake?.let { now - it < 15_000L } == true) return
                if (getSystemService(PowerManager::class.java)?.isInteractive == false) return
                screenInteractive = true
                lastWeatherWake = now
                if (!keepAliveForWeatherRefresh) restartWeatherLoop()
            }
        }

        fun setTopBarTemporarilyHidden(hidden: Boolean) {
            temporarilyHidden.value = hidden
        }

        fun setSystemDialogObscureBlocked(blocked: Boolean, context: Context? = null) {
            systemDialogObscureBlocked.value = blocked
            if (!blocked) clearOtaInstallBlock(context)
        }

        fun blockOverlayForOtaInstall(context: Context) {
            otaInstallBlocked.value = true
            systemDialogObscureBlocked.value = true
            CockpitPreferences(context).setOtaInstallBlocked(true)
        }

        private fun clearOtaInstallBlock(context: Context?) {
            otaInstallBlocked.value = false
            if (context != null) {
                CockpitPreferences(context).setOtaInstallBlocked(false)
            }
        }

        internal fun updateSystemDialogObscureBlock(focusedPackage: String, context: Context? = null) {
            val blocked = shouldBlockOverlayForFocusedPackage(
                focusedPackage,
                alreadyBlocked = systemDialogObscureBlocked.value
            )
            systemDialogObscureBlocked.value = blocked
            if (!blocked) clearOtaInstallBlock(context)
        }

        fun notifySeamLayoutUpdated(focusedRight: Boolean = true) {
            seamSyncEvent.tryEmit(focusedRight)
        }

        /**
         * True only when the freeform top bar and both action buttons are
         * attached and visible. Window positions alone are not a successful
         * PIP launch because the menu is part of the user-facing layout.
         */
        fun isFreeformTopBarVisible(): Boolean =
            activeInstance?.isFreeformTopBarVisibleOnMainThread() == true

        internal fun freeformTopBarDiagnostics(): String {
            val service = activeInstance
            fun describe(view: View?): String =
                view?.let { "shown=${it.isShown} size=${it.width}x${it.height}" } ?: "missing"
            return "serviceActive=${service != null} cockpitVisible=${cockpitVisible.value} " +
                "temporarilyHidden=${temporarilyHidden.value} freeform=${service?.attachedAsFreeformBar} " +
                "bar=[${describe(service?.hudContainer)}] settings=[${describe(service?.settingsBtnView)}] " +
                "relayout=[${describe(service?.relayoutBtnView)}]"
        }

        fun startOrUpdate(context: Context, action: String = ACTION_SHOW_HUD) {
            val intent = Intent(context, DudufixHudOverlayService::class.java).apply {
                this.action = action
            }
            context.startForegroundService(intent)
        }

        internal fun stopIfIdle() {
            activeInstance?.run {
                reloadConfig()
                stopOverlayServiceIfIdle()
            }
        }
    }

    private fun isFreeformTopBarVisibleOnMainThread(): Boolean {
        val root = hudContainer ?: return false
        val settings = settingsBtnView
        val relayout = relayoutBtnView
        return isFreeformTopBarReady(
            attachedAsFreeformBar = attachedAsFreeformBar,
            barShown = root.isShown,
            barWidthPx = root.width,
            barHeightPx = root.height,
            settingsButtonShown = settings?.isShown == true && settings.width > 0 && settings.height > 0,
            relayoutButtonShown = relayout?.isShown == true && relayout.width > 0 && relayout.height > 0
        )
    }
}

/**
 * A freeform PIP launch is only complete when the overlay menu is really on
 * screen, including the Settings and PIP relayout buttons. A window layout
 * alone is not enough: a missing "display over other apps" permission or a
 * failed overlay attach leaves the driver without any way back to Settings.
 */
internal fun isFreeformTopBarReady(
    attachedAsFreeformBar: Boolean?,
    barShown: Boolean,
    barWidthPx: Int,
    barHeightPx: Int,
    settingsButtonShown: Boolean,
    relayoutButtonShown: Boolean
): Boolean = attachedAsFreeformBar == true &&
    barShown &&
    barWidthPx > 0 &&
    barHeightPx > 0 &&
    settingsButtonShown &&
    relayoutButtonShown

internal fun computeMaxHudOffsetX(screenWidthPx: Int, hudWidthPx: Int): Int =
    (screenWidthPx - hudWidthPx).coerceAtLeast(0)

internal fun clampHudOffsetX(offsetX: Int, maxOffsetX: Int): Int =
    offsetX.coerceIn(0, maxOffsetX.coerceAtLeast(0))

/**
 * An explicit OTA block must survive a service restart even when accessibility
 * focus is unavailable. The focus-based guard is only the fallback for dialog
 * blocks that were not created by the OTA flow.
 */
internal fun shouldStartWithOverlayBlocked(
    otaInstallBlocked: Boolean,
    keepDialogBlock: Boolean
): Boolean = otaInstallBlocked || keepDialogBlock
