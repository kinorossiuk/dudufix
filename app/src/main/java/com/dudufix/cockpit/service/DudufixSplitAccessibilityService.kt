package com.dudufix.cockpit.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.dudufix.cockpit.MainActivity
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.receiver.BootAndWakeReceiver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Zero-root split-screen and Freeform PIP AccessibilityService for FYT 7862S (Android 10 / DUDU OS 260210).
 * Never collects screen text or user content; triggers GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN or
 * clicks system caption close_window buttons on target Freeform windows when SplitScreenOrchestrator
 * explicitly resizes or relayouts them.
 */
class DudufixSplitAccessibilityService : AccessibilityService() {
    private var wakeReceiversRegistered = false

    private val systemWakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_SCREEN_OFF) SplitScreenOrchestrator.onScreenOff()
            if (action == Intent.ACTION_SCREEN_ON || action == Intent.ACTION_USER_PRESENT) {
                BootAndWakeReceiver.onFytWake(applicationContext)
            }
        }
    }

    private val fytWakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == BootAndWakeReceiver.ACTION_FYT_WAKEUP || action == BootAndWakeReceiver.ACTION_FYT_ACCON) {
                BootAndWakeReceiver.onFytWake(applicationContext)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
        runCatching { registerWakeReceivers() }
    }

    @SuppressLint("SwitchIntDef")
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString()
                val cls = event.className?.toString()
                if (!pkg.isNullOrBlank()) {
                    val windowType = event.source?.let { src ->
                        try {
                            src.window?.type
                        } finally {
                            @Suppress("DEPRECATION")
                            src.recycle()
                        }
                    }
                    val windowListAvailable = windowType == null && windows != null
                    val focusedAppPkg = if (windowListAvailable) resolveFocusedApplicationPackage() else null
                    if (!shouldAcceptWindowStatePackage(
                            eventPackage = pkg,
                            eventClassName = cls,
                            windowType = windowType,
                            focusedApplicationPackage = focusedAppPkg,
                            hasWindowList = windowListAvailable
                        )
                    ) {
                        return
                    }
                    if (isSecuritySensitivePackage(pkg)) {
                        _lastSystemDialogPackage.value = pkg
                        DudufixHudOverlayService.setSystemDialogObscureBlocked(true)
                        return
                    }
                    if (isSystemOverlayExemptPackage(pkg) || isActiveInputMethodPackage(pkg)) {
                        return
                    }
                    _lastSystemDialogPackage.value = null
                    DudufixHudOverlayService.updateSystemDialogObscureBlock(pkg, this)
                    _lastFocusedPackage.value = pkg
                    if (pkg == packageName) {
                        if (cls == MainActivity::class.java.name) {
                            DudufixHudOverlayService.setCockpitVisible(true)
                        }
                    } else {
                        DudufixHudOverlayService.setCockpitVisible(false)
                    }
                }
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                _windowLayoutTick.value = _windowLayoutTick.value + 1L
                val focusedPkg = resolveFocusedApplicationPackage()
                if (!focusedPkg.isNullOrBlank()) {
                    if (isSecuritySensitivePackage(focusedPkg)) {
                        _lastSystemDialogPackage.value = focusedPkg
                        DudufixHudOverlayService.setSystemDialogObscureBlocked(true)
                    } else if (!isSystemOverlayExemptPackage(focusedPkg) && !isActiveInputMethodPackage(focusedPkg)) {
                        _lastSystemDialogPackage.value = null
                        DudufixHudOverlayService.updateSystemDialogObscureBlock(focusedPkg, this)
                        _lastFocusedPackage.value = focusedPkg
                        if (focusedPkg != packageName) {
                            DudufixHudOverlayService.setCockpitVisible(false)
                        }
                    }
                }
            }
        }
    }

    private fun isActiveInputMethodPackage(pkg: String): Boolean {
        val defaultIme = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        }.getOrNull().orEmpty()
        val imePkg = ComponentName.unflattenFromString(defaultIme)?.packageName
            ?: defaultIme.substringBefore('/').takeIf { it.isNotBlank() }
        return imePkg == pkg
    }

    internal fun resolveFocusedApplicationPackage(): String? {
        return runCatching {
            val interactiveWindows = windows ?: return@runCatching null
            for (window in interactiveWindows) {
                if (window?.type == AccessibilityWindowInfo.TYPE_APPLICATION && window.isFocused) {
                    val root = window.root ?: continue
                    try {
                        return@runCatching root.packageName?.toString()
                    } finally {
                        @Suppress("DEPRECATION")
                        root.recycle()
                    }
                }
            }
            null
        }.getOrNull()
    }

    override fun onInterrupt() {
        // No continuous state to clean up
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        unregisterWakeReceivers()
        if (instance === this) {
            instance = null
            _isConnected.value = false
            _lastSystemDialogPackage.value = null
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        unregisterWakeReceivers()
        if (instance === this) {
            instance = null
            _isConnected.value = false
            _lastSystemDialogPackage.value = null
        }
        super.onDestroy()
    }

    private fun registerWakeReceivers() {
        if (wakeReceiversRegistered) return
        val systemFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        safeRegisterReceiver(systemWakeReceiver, systemFilter, exported = false)
        val fytFilter = IntentFilter().apply {
            addAction(BootAndWakeReceiver.ACTION_FYT_WAKEUP)
            addAction(BootAndWakeReceiver.ACTION_FYT_ACCON)
        }
        safeRegisterReceiver(fytWakeReceiver, fytFilter, exported = true, broadcastPermission = "android.permission.DEVICE_POWER")
        wakeReceiversRegistered = true
    }

    private fun unregisterWakeReceivers() {
        if (!wakeReceiversRegistered) return
        runCatching { unregisterReceiver(systemWakeReceiver) }
        runCatching { unregisterReceiver(fytWakeReceiver) }
        wakeReceiversRegistered = false
    }

    fun triggerSplitScreen(): Boolean {
        return performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
    }

    /**
     * Taps the system Freeform caption close button (android:id/close_window) via Accessibility
     * gesture on visible windows belonging to [targetPackages], returning how many were closed.
     */
    suspend fun closeFreeformWindowsForPackages(targetPackages: Set<String>): Int {
        if (targetPackages.isEmpty()) return 0
        val targets = runCatching {
            val interactiveWindows = windows ?: return@runCatching emptyList<Triple<Int, Float, Float>>()
            val collected = ArrayList<Triple<Int, Float, Float>>()
            val rect = Rect()
            for (window in interactiveWindows) {
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = window.root ?: continue
                try {
                    val pkg = root.packageName?.toString()
                    if (pkg == null || pkg !in targetPackages) continue
                    val closeNodes = root.findAccessibilityNodeInfosByViewId("android:id/close_window")
                        ?: emptyList()
                    if (closeNodes.isEmpty()) {
                        Log.w("DudufixA11y", "close_window button not found for $pkg")
                    }
                    var picked = false
                    for (node in closeNodes) {
                        try {
                            if (!picked) {
                                @Suppress("DEPRECATION")
                                node.getBoundsInScreen(rect)
                                if (rect.width() > 0 &&
                                    rect.height() > 0 &&
                                    rect.exactCenterX() >= 0f &&
                                    rect.exactCenterY() >= 0f
                                ) {
                                    collected.add(Triple(window.layer, rect.exactCenterX(), rect.exactCenterY()))
                                    picked = true
                                }
                            }
                        } finally {
                            @Suppress("DEPRECATION")
                            node.recycle()
                        }
                    }
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            }
            collected.sortedByDescending { it.first }
        }.getOrDefault(emptyList())

        var closedCount = 0
        targets.forEachIndexed { index, (_, x, y) ->
            if (dispatchTap(x, y)) {
                closedCount++
            }
            if (index < targets.lastIndex) {
                delay(180L)
            }
        }
        return closedCount
    }

    /**
     * True when at least one window in [targetPackages] shows a freeform
     * caption (android:id/close_window). System split panes have no such
     * caption, so this distinguishes the app's own freeform PIP pair from a
     * real split even when their screen bounds look identical.
     */
    internal fun hasFreeformWindowChrome(targetPackages: Set<String>): Boolean =
        freeformWindowChromePackages(targetPackages).isNotEmpty()

    internal fun freeformWindowChromePackages(
        targetPackages: Set<String>,
        expectedByPackage: Map<String, FreeformWindowRect>? = null
    ): Set<String> {
        if (targetPackages.isEmpty()) return emptySet()
        return runCatching {
            val interactiveWindows = windows ?: return@runCatching emptySet()
            val result = mutableSetOf<String>()
            for (window in interactiveWindows) {
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = window.root ?: continue
                try {
                    val pkg = root.packageName?.toString() ?: continue
                    if (pkg !in targetPackages) continue
                    if (expectedByPackage != null) {
                        val expected = expectedByPackage[pkg] ?: continue
                        val bounds = readFreeformWindowBounds(window, root, expected)
                        val snapshot = FreeformWindowSnapshot(
                            null,
                            mapOf(pkg to bounds.selected)
                        )
                        if (!matchesFreeformPaneGeometry(snapshot, pkg, expected)) continue
                    }
                    val closeNodes = root.findAccessibilityNodeInfosByViewId("android:id/close_window")
                    if (!closeNodes.isNullOrEmpty()) {
                        for (node in closeNodes) {
                            @Suppress("DEPRECATION")
                            node.recycle()
                        }
                        result.add(pkg)
                    }
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            }
            result
        }.getOrDefault(emptySet())
    }

    private suspend fun dispatchTap(x: Float, y: Float): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val dispatched = runCatching {
            val path = Path().apply { moveTo(x, y) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0L, 40L))
                .build()
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        deferred.complete(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        deferred.complete(false)
                    }
                },
                null
            )
        }.getOrDefault(false)
        if (!dispatched) return false
        return withTimeoutOrNull(1000L) { deferred.await() } ?: false
    }

    /**
     * Captures the focused application package and visible screen bounds for [targetPackages]
     * in a single accessibility window-list traversal.
     */
    internal fun captureFreeformWindowSnapshot(
        targetPackages: Set<String>,
        expectedByPackage: Map<String, FreeformWindowRect>? = null,
        tolerancePx: Int = FREEFORM_LAYOUT_TOLERANCE_PX,
        includeDiagnostics: Boolean = false
    ): FreeformWindowSnapshot? {
        return runCatching {
            val interactiveWindows = windows ?: return@runCatching null
            var focusedPkg: String? = null
            val allWindows = mutableListOf<LayeredWindowRect>()
            val observations = mutableMapOf<String, MutableList<FreeformWindowBounds>>()
            for (window in interactiveWindows) {
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = window.root
                if (root == null) {
                    val rect = Rect()
                    window.getBoundsInScreen(rect)
                    if (!rect.isEmpty) {
                        allWindows.add(LayeredWindowRect(window.layer, FreeformWindowRect(rect.left, rect.top, rect.right, rect.bottom)))
                    }
                    continue
                }
                try {
                    val pkg = root.packageName?.toString() ?: continue
                    if (focusedPkg == null && window.isFocused) {
                        focusedPkg = pkg
                    }
                    val expected = expectedByPackage?.get(pkg)
                    val bounds = readFreeformWindowBounds(window, root, expected)
                    if (bounds.raw.right <= bounds.raw.left || bounds.raw.bottom <= bounds.raw.top) continue
                    if (includeDiagnostics && pkg in targetPackages) {
                        observations.getOrPut(pkg) { mutableListOf() }.add(bounds.copy(layer = window.layer))
                    }
                    allWindows.add(
                        bounds.asFreeformWindow(window.layer, pkg, expected, Build.VERSION.SDK_INT, Build.DEVICE)
                    )
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            }
            buildFreeformWindowSnapshot(focusedPkg, allWindows, targetPackages, expectedByPackage, tolerancePx, observations)
        }.getOrNull()
    }

    internal fun captureSystemSplitWindowSnapshot(
        targetPackages: Set<String>,
        isLandscape: Boolean,
        splitExtent: Int,
        crossExtent: Int
    ): FreeformWindowSnapshot? =
        captureSystemSplitEntrySnapshot(targetPackages, isLandscape, splitExtent, crossExtent, false)?.snapshot

    internal fun captureSystemSplitEntrySnapshot(
        targetPackages: Set<String>,
        isLandscape: Boolean,
        splitExtent: Int,
        crossExtent: Int,
        includeOtherWindows: Boolean = true
    ): SystemSplitEntrySnapshot? {
        return runCatching {
            val interactiveWindows = windows ?: return@runCatching null
            var focusedPkg: String? = null
            val allWindows = mutableListOf<LayeredWindowRect>()
            val otherWindows = mutableListOf<LayeredWindowRect>()
            val dividers = mutableListOf<FreeformWindowRect>()
            val rect = Rect()
            for (window in interactiveWindows) {
                if (!includeOtherWindows && window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                window.getBoundsInScreen(rect)
                if (rect.isEmpty) continue
                val bounds = FreeformWindowRect(rect.left, rect.top, rect.right, rect.bottom)
                if (window.type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER) {
                    dividers.add(bounds)
                    continue
                }
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                    otherWindows.add(LayeredWindowRect(window.layer, bounds, isApplication = false))
                    continue
                }
                val root = window.root
                if (root == null) {
                    allWindows.add(LayeredWindowRect(window.layer, bounds))
                    continue
                }
                try {
                    val pkg = root.packageName?.toString()
                    if (focusedPkg == null && window.isFocused) {
                        focusedPkg = pkg
                    }
                    allWindows.add(LayeredWindowRect(window.layer, bounds, pkg))
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            }
            SystemSplitEntrySnapshot(
                snapshot = buildSystemSplitWindowSnapshot(
                    focusedPkg, targetPackages, allWindows, isLandscape, splitExtent, crossExtent
                ),
                windows = allWindows + otherWindows,
                dividers = dividers
            )
        }.getOrNull()
    }

    /**
     * Returns every TYPE_APPLICATION window rectangle for [targetPackages].
     * [captureFreeformWindowSnapshot] keeps only the largest rect per package,
     * which loses the correct pane when a fullscreen task of the same app is
     * also present.
     */
    internal fun captureAllWindowBounds(
        targetPackages: Set<String>,
        expectedByPackage: Map<String, FreeformWindowRect>? = null
    ): Map<String, List<FreeformWindowRect>> {
        return runCatching {
            val interactiveWindows = windows ?: return@runCatching emptyMap()
            val boundsByPkg = HashMap<String, MutableList<FreeformWindowRect>>()
            for (window in interactiveWindows) {
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = window.root ?: continue
                try {
                    val pkg = root.packageName?.toString() ?: continue
                    if (pkg !in targetPackages) continue
                    val bounds = readFreeformWindowBounds(window, root, expectedByPackage?.get(pkg)).selected
                    if (bounds.right <= bounds.left || bounds.bottom <= bounds.top) continue
                    boundsByPkg.getOrPut(pkg) { mutableListOf() }.add(bounds)
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            }
            boundsByPkg
        }.getOrElse { emptyMap() }
    }

    private fun readFreeformWindowBounds(
        window: AccessibilityWindowInfo,
        root: AccessibilityNodeInfo,
        expected: FreeformWindowRect?
    ): FreeformWindowBounds {
        val rawRect = Rect()
        window.getBoundsInScreen(rawRect)
        val raw = FreeformWindowRect(rawRect.left, rawRect.top, rawRect.right, rawRect.bottom)
        val rootBounds = if (expected != null) {
            runCatching {
                val rect = Rect()
                root.getBoundsInScreen(rect)
                FreeformWindowRect(rect.left, rect.top, rect.right, rect.bottom)
            }.onFailure { Log.w("DudufixA11y", "Could not read freeform root bounds", it) }.getOrNull()
        } else null
        return FreeformWindowBounds(raw, rootBounds, selectFreeformWindowBounds(raw, rootBounds, expected))
    }

    /**
     * Full freeform layout check: bounds, top-menu clearance and the seam
     * between the two panes. This is the only rule the launch, "PIP relayout"
     * and automatic recovery paths may use.
     */
    internal fun doVisibleWindowsMatchFreeformLayout(
        expectedByPackage: Map<String, FreeformWindowRect>,
        tolerancePx: Int = FREEFORM_LAYOUT_TOLERANCE_PX
    ): Boolean {
        val snapshot = captureFreeformWindowSnapshot(
            expectedByPackage.keys,
            expectedByPackage,
            tolerancePx
        ) ?: return false
        return doesSnapshotMatchFreeformLayout(snapshot, expectedByPackage, tolerancePx)
    }

    companion object {
        @Volatile
        private var instance: DudufixSplitAccessibilityService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _lastFocusedPackage = MutableStateFlow<String?>(null)
        val lastFocusedPackage: StateFlow<String?> = _lastFocusedPackage.asStateFlow()

        private val _lastSystemDialogPackage = MutableStateFlow<String?>(null)
        val lastSystemDialogPackage: StateFlow<String?> = _lastSystemDialogPackage.asStateFlow()

        private val _windowLayoutTick = MutableStateFlow(0L)
        val windowLayoutTick: StateFlow<Long> = _windowLayoutTick.asStateFlow()

        fun currentInstance(): DudufixSplitAccessibilityService? = instance
    }
}

internal data class FreeformWindowSnapshot(
    val focusedPackage: String?,
    val visibleBoundsByPackage: Map<String, FreeformWindowRect>,
    val obscuredPackages: Set<String> = emptySet(),
    val windowBounds: Map<String, List<FreeformWindowBounds>> = emptyMap(),
    val musicDialogRoot: FreeformWindowRect? = null
)

internal data class FreeformWindowBounds(
    val raw: FreeformWindowRect,
    val root: FreeformWindowRect?,
    val selected: FreeformWindowRect,
    val layer: Int = 0
)

internal fun selectFreeformWindowBounds(
    raw: FreeformWindowRect,
    root: FreeformWindowRect?,
    expected: FreeformWindowRect?
): FreeformWindowRect {
    if (root == null || expected == null) return raw
    val width = raw.right.toLong() - raw.left
    val height = raw.bottom.toLong() - raw.top
    if (width <= 0 || height <= 0 ||
        root.right.toLong() - root.left != width || root.bottom.toLong() - root.top != height
    ) return raw
    val dx = root.left.toLong() - raw.left
    val dy = root.top.toLong() - raw.top
    if (dx <= 0 || dx != dy) return raw
    // Surface offsets can translate the accessibility frame without changing its size.
    // Only prefer the root when it independently matches the requested pane.
    fun matches(rect: FreeformWindowRect) =
        !intrudesTopBar(rect, expected.top) &&
            boundsRoughlyMatch(
                rect.left, rect.top, rect.right, rect.bottom, expected,
                FREEFORM_LAYOUT_TOLERANCE_PX, FREEFORM_TOUCHABLE_INSET_TOLERANCE_PX
            )
    return if (!matches(raw) && matches(root)) root else raw
}

internal data class LayeredWindowRect @JvmOverloads constructor(
    val layer: Int,
    val rect: FreeformWindowRect,
    val packageName: String? = null,
    val isApplication: Boolean = true,
    val dialogPane: FreeformWindowRect? = null
)

/**
 * On the FYT a modal Music window can be the only accessible window for its task.
 * WindowManager showed a 40 px surface inset and a full-height root centered in
 * the task. During boot its touch region was also clipped vertically about the
 * same center. Keep the measured root separate from the inferred task bounds.
 */
internal fun FreeformWindowBounds.asFreeformWindow(
    layer: Int,
    pkg: String,
    expected: FreeformWindowRect?,
    sdk: Int,
    device: String
): LayeredWindowRect {
    if (pkg == CockpitConfig.DEFAULT_LEFT_PACKAGE && isFyt7862sAndroid10(sdk, device) &&
        expected != null && root != null && selected != root && isCenteredMusicDialog(raw, root, expected)
    ) {
        return LayeredWindowRect(layer, root, pkg, dialogPane = expected)
    }
    return LayeredWindowRect(layer, selected, pkg)
}

private fun isCenteredMusicDialog(
    raw: FreeformWindowRect,
    root: FreeformWindowRect,
    pane: FreeformWindowRect
): Boolean {
    if (root.top != pane.top || root.bottom != pane.bottom || root.bottom <= root.top) return false
    val leftInset = root.left.toLong() - pane.left
    val rightInset = pane.right.toLong() - root.right
    // Require a symmetric inset and at least 90% of the pane width. A normal
    // translated app window or a small confirmation dialog cannot stand in for it.
    if (root.left >= root.right || leftInset <= 0 || rightInset <= 0 || kotlin.math.abs(leftInset - rightInset) > 1 ||
        (root.right.toLong() - root.left) * 10 < (pane.right.toLong() - pane.left) * 9
    ) return false
    val surfaceInset = 40L
    if (raw.left + surfaceInset != root.left.toLong() || raw.right + surfaceInset != root.right.toLong() ||
        (raw.bottom.toLong() - raw.top) * 4 < root.bottom.toLong() - root.top
    ) return false
    val topClip = raw.top + surfaceInset - root.top
    val bottomClip = root.bottom - (raw.bottom + surfaceInset)
    return topClip >= 0 && bottomClip >= 0 && kotlin.math.abs(topClip - bottomClip) <= 1
}

internal fun buildFreeformWindowSnapshot(
    focusedPackage: String?,
    windows: List<LayeredWindowRect>,
    targetPackages: Set<String>,
    expectedByPackage: Map<String, FreeformWindowRect>?,
    tolerancePx: Int = FREEFORM_LAYOUT_TOLERANCE_PX,
    observations: Map<String, List<FreeformWindowBounds>> = emptyMap()
): FreeformWindowSnapshot {
    val boundsByPkg = mutableMapOf<String, FreeformWindowRect>()
    val obscured = mutableSetOf<String>()
    var musicDialogRoot: FreeformWindowRect? = null
    for (pkg in targetPackages) {
        val candidates = windows.filter { it.packageName == pkg && it.dialogPane == null }
        val expected = expectedByPackage?.get(pkg)
        val selected = selectBestLayeredWindowRect(candidates, expected, tolerancePx)
        val pane: FreeformWindowRect
        val layer: Int
        if (selected != null) {
            pane = selected
            layer = candidates.filter { it.rect == selected }.maxOf { it.layer }
        } else {
            // Never override a visible task, even when it is misplaced or fullscreen.
            if (expected == null) continue
            val dialog = windows.singleOrNull { it.packageName == pkg && it.dialogPane == expected } ?: continue
            pane = expected
            layer = dialog.layer
            musicDialogRoot = dialog.rect
        }
        boundsByPkg[pkg] = pane
        if (isFreeformPaneObscured(pane, layer, windows, pkg)) obscured.add(pkg)
    }
    return FreeformWindowSnapshot(focusedPackage, boundsByPkg, obscured, observations, musicDialogRoot)
}

internal data class SystemSplitEntrySnapshot(
    val snapshot: FreeformWindowSnapshot,
    val windows: List<LayeredWindowRect>,
    val dividers: List<FreeformWindowRect>
)

internal fun isFreeformPaneObscured(
    pane: FreeformWindowRect,
    layer: Int,
    windows: List<LayeredWindowRect>,
    packageName: String? = null
): Boolean = windows.any {
    it.layer > layer &&
        !(it.packageName == packageName && it.dialogPane != null && rectCovers(pane, it.rect)) &&
        !isContainedSmallOwnPopup(pane, packageName, it) &&
        minOf(pane.right, it.rect.right) - maxOf(pane.left, it.rect.left) > FREEFORM_LAYOUT_TOLERANCE_PX &&
        minOf(pane.bottom, it.rect.bottom) - maxOf(pane.top, it.rect.top) > FREEFORM_LAYOUT_TOLERANCE_PX
}

internal fun isContainedSmallOwnPopup(
    pane: FreeformWindowRect,
    packageName: String?,
    window: LayeredWindowRect
): Boolean {
    if (packageName == null || packageName != window.packageName || !rectCovers(pane, window.rect)) return false
    val area = (pane.right - pane.left).toLong() * (pane.bottom - pane.top)
    val popupArea = (window.rect.right - window.rect.left).toLong() * (window.rect.bottom - window.rect.top)
    return popupArea > 0 && popupArea * 2 < area
}

internal fun rectCovers(outer: FreeformWindowRect, inner: FreeformWindowRect): Boolean =
    outer.left <= inner.left &&
        outer.top <= inner.top &&
        outer.right >= inner.right &&
        outer.bottom >= inner.bottom

internal fun selectBestLayeredWindowRect(
    candidates: List<LayeredWindowRect>,
    expected: FreeformWindowRect?,
    tolerancePx: Int = FREEFORM_LAYOUT_TOLERANCE_PX
): FreeformWindowRect? {
    if (candidates.isEmpty()) return null
    if (expected != null) {
        val matching = candidates.filter { candidate ->
            !intrudesTopBar(candidate.rect, menuBottomPx = expected.top) &&
                boundsRoughlyMatch(
                    actualLeft = candidate.rect.left,
                    actualTop = candidate.rect.top,
                    actualRight = candidate.rect.right,
                    actualBottom = candidate.rect.bottom,
                    expected = expected,
                    tolerancePx = tolerancePx,
                    inwardTolerancePx = maxOf(tolerancePx, FREEFORM_TOUCHABLE_INSET_TOLERANCE_PX)
                )
        }
        val unoccluded = matching.filter { match ->
            candidates.none { other ->
                other !== match && other.layer > match.layer && rectCovers(other.rect, match.rect)
            }
        }
        if (unoccluded.isNotEmpty()) {
            val topLayer = unoccluded.maxOf { it.layer }
            return unoccluded
                .filter { it.layer == topLayer }
                .map { it.rect }
                .reduce(::selectPrimaryWindowRect)
        }
    }
    return candidates.map { it.rect }.reduce(::selectPrimaryWindowRect)
}

internal fun selectSplitWindowRect(
    candidates: List<FreeformWindowRect>,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int
): FreeformWindowRect? {
    if (candidates.isEmpty()) return null
    val splitSized = candidates.filter { isSystemSplitPane(it, isLandscape, splitExtent, crossExtent) }
    return (splitSized.ifEmpty { candidates }).reduce(::selectPrimaryWindowRect)
}

internal fun coversAtLeastHalf(pane: FreeformWindowRect, covering: FreeformWindowRect): Boolean {
    val width = pane.right.toLong() - pane.left
    val height = pane.bottom.toLong() - pane.top
    val overlapWidth = (minOf(pane.right, covering.right).toLong() -
        maxOf(pane.left, covering.left)).coerceAtLeast(0)
    val overlapHeight = (minOf(pane.bottom, covering.bottom).toLong() -
        maxOf(pane.top, covering.top)).coerceAtLeast(0)
    return width > 0 && height > 0 && overlapWidth * overlapHeight * 2 >= width * height
}

internal fun isSystemSplitWindowObscured(pane: LayeredWindowRect, windows: List<LayeredWindowRect>): Boolean =
    windows.any { other ->
        other.isApplication && other.layer > pane.layer && coversAtLeastHalf(pane.rect, other.rect)
    }

internal fun buildSystemSplitWindowSnapshot(
    focusedPackage: String?,
    targetPackages: Set<String>,
    windows: List<LayeredWindowRect>,
    isLandscape: Boolean,
    splitExtent: Int,
    crossExtent: Int
): FreeformWindowSnapshot {
    fun isObscured(pane: LayeredWindowRect): Boolean = isSystemSplitWindowObscured(pane, windows)

    val selected = targetPackages.mapNotNull { pkg ->
        val candidates = windows.filter { it.packageName == pkg }
        val visibleSplit = candidates.filter {
            isSystemSplitPane(it.rect, isLandscape, splitExtent, crossExtent) && !isObscured(it)
        }.maxWithOrNull(compareBy<LayeredWindowRect>(
            { it.layer },
            { (it.rect.right.toLong() - it.rect.left) * (it.rect.bottom.toLong() - it.rect.top) },
            { it.rect.left }, { it.rect.top }, { it.rect.right }, { it.rect.bottom }
        ))
        if (visibleSplit != null) return@mapNotNull pkg to visibleSplit
        val rect = selectSplitWindowRect(candidates.map { it.rect }, isLandscape, splitExtent, crossExtent)
            ?: return@mapNotNull null
        pkg to candidates.filter { it.rect == rect }.maxByOrNull { it.layer }!!
    }.toMap()
    val obscured = selected.filterValues(::isObscured).keys
    return FreeformWindowSnapshot(focusedPackage, selected.mapValues { it.value.rect }, obscured)
}

internal fun FreeformWindowSnapshot.unobscuredSystemSplitBounds(packageName: String): FreeformWindowRect? =
    visibleBoundsByPackage[packageName].takeIf { packageName !in obscuredPackages }

internal fun selectPrimaryWindowRect(
    existing: FreeformWindowRect?,
    candidate: FreeformWindowRect
): FreeformWindowRect {
    if (existing == null) return candidate
    val existingArea = (existing.right - existing.left).coerceAtLeast(0).toLong() *
        (existing.bottom - existing.top).coerceAtLeast(0).toLong()
    val candidateArea = (candidate.right - candidate.left).coerceAtLeast(0).toLong() *
        (candidate.bottom - candidate.top).coerceAtLeast(0).toLong()
    return if (candidateArea > existingArea) candidate else existing
}

private val SYSTEM_OVERLAY_EXEMPT_PACKAGES = setOf(
    "com.android.systemui",
    "android",
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.android.packageinstaller",
    "com.google.android.packageinstaller"
)

private val SECURITY_SENSITIVE_PACKAGES = setOf(
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.android.packageinstaller",
    "com.google.android.packageinstaller"
)

internal fun isSecuritySensitivePackage(pkg: String?): Boolean =
    !pkg.isNullOrBlank() && pkg in SECURITY_SENSITIVE_PACKAGES

// Unknown-source install permission opens Android Settings before the installer.
internal fun shouldBlockOverlayForFocusedPackage(packageName: String, alreadyBlocked: Boolean): Boolean =
    isSecuritySensitivePackage(packageName) || (alreadyBlocked && packageName == "com.android.settings")

/**
 * A service restart must not expose the HUD/dimmer over a permission or
 * unknown-sources screen that is still open, but it also must not keep the PIP
 * menu hidden after the dialog has gone. Keep the transient block only while
 * the last known focus is the security dialog or its Settings entry screen.
 */
internal fun shouldKeepOverlayBlockedOnServiceStart(
    alreadyBlocked: Boolean,
    lastFocusedPackage: String?,
    lastSystemDialogPackage: String?
): Boolean {
    if (!alreadyBlocked) return false
    return isSecuritySensitivePackage(lastFocusedPackage) ||
        isSecuritySensitivePackage(lastSystemDialogPackage) ||
        lastFocusedPackage == "com.android.settings"
}

internal fun shouldAcceptWindowStatePackage(
    eventPackage: String,
    eventClassName: String?,
    windowType: Int?,
    focusedApplicationPackage: String?,
    hasWindowList: Boolean
): Boolean {
    if (eventPackage.isBlank()) return false
    if (eventClassName?.startsWith("android.widget.Toast") == true) return false
    if (windowType != null && windowType != AccessibilityWindowInfo.TYPE_APPLICATION) return false
    if (windowType == null && hasWindowList &&
        !focusedApplicationPackage.isNullOrBlank() &&
        focusedApplicationPackage != eventPackage
    ) {
        return false
    }
    return true
}

internal fun isSystemOverlayExemptPackage(pkg: String): Boolean =
    pkg in SYSTEM_OVERLAY_EXEMPT_PACKAGES

/**
 * True when focus moved to something that is not the freeform pair, i.e. the
 * driver actually left PIP (home screen or another app). The Cockpit itself is
 * temporary UI over the pair: opening and closing Settings must not end the
 * session, otherwise the restored pair would stop drifting-recovering. System
 * dialogs and SystemUI are ignored so a notification shade or permission
 * prompt does not end the PIP session either.
 */
internal fun isOutsideFreeformPipPair(
    focusedPackage: String?,
    leftPackage: String,
    rightPackage: String,
    ownPackage: String? = null
): Boolean =
    !focusedPackage.isNullOrBlank() &&
        focusedPackage != leftPackage &&
        focusedPackage != rightPackage &&
        focusedPackage != ownPackage &&
        !isSystemOverlayExemptPackage(focusedPackage)

internal fun areAllPackagesInSnapshot(
    snapshot: FreeformWindowSnapshot,
    targetPackages: Set<String>
): Boolean = targetPackages.all { it in snapshot.visibleBoundsByPackage }

internal fun doesSnapshotMatchExpectedBounds(
    snapshot: FreeformWindowSnapshot,
    expectedByPackage: Map<String, FreeformWindowRect>,
    tolerancePx: Int = FREEFORM_LAYOUT_TOLERANCE_PX
): Boolean {
    if (expectedByPackage.isEmpty()) return true
    return expectedByPackage.all { (pkg, expected) ->
        if (pkg in snapshot.obscuredPackages) return@all false
        val actual = snapshot.visibleBoundsByPackage[pkg] ?: return@all false
        !intrudesTopBar(actual, menuBottomPx = expected.top) &&
            boundsRoughlyMatch(
                actualLeft = actual.left,
                actualTop = actual.top,
                actualRight = actual.right,
                actualBottom = actual.bottom,
                expected = expected,
                tolerancePx = tolerancePx,
                inwardTolerancePx = maxOf(tolerancePx, FREEFORM_TOUCHABLE_INSET_TOLERANCE_PX)
            )
    }
}

/**
 * The judging rule for a finished freeform layout. In addition to the per-pane
 * bounds it rejects panes that overlap each other at the middle seam, which
 * per-pane tolerance alone cannot detect.
 */
internal fun doesSnapshotMatchFreeformLayout(
    snapshot: FreeformWindowSnapshot,
    expectedByPackage: Map<String, FreeformWindowRect>,
    tolerancePx: Int = FREEFORM_LAYOUT_TOLERANCE_PX
): Boolean {
    if (!doesSnapshotMatchExpectedBounds(snapshot, expectedByPackage, tolerancePx)) return false
    if (expectedByPackage.size < 2) return true
    val panes = expectedByPackage.entries
        .mapNotNull { (pkg, expected) ->
            snapshot.visibleBoundsByPackage[pkg]?.let { expected to it }
        }
        .sortedBy { (expected, _) -> expected.left }
    for (index in 0 until panes.lastIndex) {
        val (_, leftActual) = panes[index]
        val (_, rightActual) = panes[index + 1]
        if (leftActual.right - rightActual.left > FREEFORM_SEAM_OVERLAP_TOLERANCE_PX) return false
    }
    return true
}

/**
 * True when the freeform pair is still on screen but no longer matches the
 * layout, for example when one app returned to fullscreen and covered the
 * other. Recovery is intentionally skipped when neither app is visible: the
 * driver is then in another app and must not be pulled back into the PIP pair.
 */
internal fun needsFreeformRelayout(
    snapshot: FreeformWindowSnapshot,
    expectedByPackage: Map<String, FreeformWindowRect>,
    tolerancePx: Int = FREEFORM_LAYOUT_TOLERANCE_PX
): Boolean {
    if (snapshot.visibleBoundsByPackage.isEmpty()) return false
    return !doesSnapshotMatchFreeformLayout(snapshot, expectedByPackage, tolerancePx)
}

/**
 * Decides whether one pane pass can stop and report success. The pane is
 * accepted when the whole layout is valid, when the other pane has not opened
 * yet, or when the other pane is itself out of place and will be corrected by
 * its own pass. Two individually valid panes that overlap at the seam are
 * rejected, so the caller performs a real forced relayout instead of ending in
 * a placement failure.
 */
internal fun canAcceptFreeformPanePlacement(
    snapshot: FreeformWindowSnapshot,
    packageName: String,
    expectedByPackage: Map<String, FreeformWindowRect>,
    tolerancePx: Int = FREEFORM_LAYOUT_TOLERANCE_PX
): Boolean {
    val paneExpected = expectedByPackage[packageName] ?: return false
    if (!doesSnapshotMatchExpectedBounds(snapshot, mapOf(packageName to paneExpected), tolerancePx)) {
        return false
    }
    if (doesSnapshotMatchFreeformLayout(snapshot, expectedByPackage, tolerancePx)) return true

    val visibleCounterparts = (expectedByPackage.keys - packageName)
        .filter { it in snapshot.visibleBoundsByPackage }
    if (visibleCounterparts.isEmpty()) return true
    return visibleCounterparts.any { counterpart ->
        val expected = expectedByPackage.getValue(counterpart)
        !doesSnapshotMatchExpectedBounds(snapshot, mapOf(counterpart to expected), tolerancePx)
    }
}
