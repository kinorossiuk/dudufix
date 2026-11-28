package com.dudufix.cockpit.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.dudufix.cockpit.MainActivity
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
                    _lastFocusedPackage.value = pkg
                    if (pkg == packageName) {
                        if (cls == MainActivity::class.java.name) {
                            DudufixHudOverlayService.setCockpitVisible(true)
                        }
                    } else if (!isSystemOverlayExemptPackage(pkg)) {
                        DudufixHudOverlayService.setCockpitVisible(false)
                    }
                }
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                _windowLayoutTick.value = _windowLayoutTick.value + 1L
                val focusedPkg = resolveFocusedApplicationPackage()
                if (!focusedPkg.isNullOrBlank() && !isSystemOverlayExemptPackage(focusedPkg)) {
                    _lastFocusedPackage.value = focusedPkg
                    if (focusedPkg != packageName) {
                        DudufixHudOverlayService.setCockpitVisible(false)
                    }
                }
            }
        }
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
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        unregisterWakeReceivers()
        super.onDestroy()
    }

    private fun registerWakeReceivers() {
        if (wakeReceiversRegistered) return
        val systemFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        safeRegisterReceiver(systemWakeReceiver, systemFilter, exported = false)
        val fytFilter = IntentFilter().apply {
            addAction(BootAndWakeReceiver.ACTION_FYT_WAKEUP)
            addAction(BootAndWakeReceiver.ACTION_FYT_ACCON)
        }
        safeRegisterReceiver(fytWakeReceiver, fytFilter, exported = true)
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
                val root = window?.root ?: continue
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
                                if (rect.width() > 0 && rect.height() > 0) {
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

    private suspend fun dispatchTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 40L))
            .build()
        val deferred = CompletableDeferred<Boolean>()
        val dispatched = runCatching {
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
    internal fun captureFreeformWindowSnapshot(targetPackages: Set<String>): FreeformWindowSnapshot? {
        return runCatching {
            val interactiveWindows = windows ?: return@runCatching null
            var focusedPkg: String? = null
            val boundsByPkg = HashMap<String, FreeformWindowRect>(targetPackages.size)
            val rect = Rect()
            for (window in interactiveWindows) {
                val root = window?.root ?: continue
                try {
                    val pkg = root.packageName?.toString() ?: continue
                    if (focusedPkg == null &&
                        window.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                        window.isFocused
                    ) {
                        focusedPkg = pkg
                    }
                    if (pkg in targetPackages && pkg !in boundsByPkg) {
                        @Suppress("DEPRECATION")
                        root.getBoundsInScreen(rect)
                        boundsByPkg[pkg] = FreeformWindowRect(
                            left = rect.left,
                            top = rect.top,
                            right = rect.right,
                            bottom = rect.bottom
                        )
                    }
                } finally {
                    @Suppress("DEPRECATION")
                    root.recycle()
                }
            }
            FreeformWindowSnapshot(
                focusedPackage = focusedPkg,
                visibleBoundsByPackage = boundsByPkg
            )
        }.getOrNull()
    }

    /**
     * Checks whether every package in [expectedByPackage] has a visible window matching its
     * expected screen bounds within [tolerancePx].
     */
    internal fun doVisibleWindowsMatchBounds(
        expectedByPackage: Map<String, FreeformWindowRect>,
        tolerancePx: Int = 24
    ): Boolean {
        val snapshot = captureFreeformWindowSnapshot(expectedByPackage.keys) ?: return false
        return doesSnapshotMatchExpectedBounds(snapshot, expectedByPackage, tolerancePx)
    }

    /**
     * Checks whether every package in [targetPackages] currently has a visible window.
     */
    internal fun areVisiblePackagesPresent(targetPackages: Set<String>): Boolean {
        if (targetPackages.isEmpty()) return true
        val snapshot = captureFreeformWindowSnapshot(targetPackages) ?: return false
        return areAllPackagesInSnapshot(snapshot, targetPackages)
    }

    companion object {
        @Volatile
        private var instance: DudufixSplitAccessibilityService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _lastFocusedPackage = MutableStateFlow<String?>(null)
        val lastFocusedPackage: StateFlow<String?> = _lastFocusedPackage.asStateFlow()

        private val _windowLayoutTick = MutableStateFlow(0L)
        val windowLayoutTick: StateFlow<Long> = _windowLayoutTick.asStateFlow()

        fun currentInstance(): DudufixSplitAccessibilityService? = instance
    }
}

internal data class FreeformWindowSnapshot(
    val focusedPackage: String?,
    val visibleBoundsByPackage: Map<String, FreeformWindowRect>
)

private val SYSTEM_OVERLAY_EXEMPT_PACKAGES = setOf(
    "com.android.systemui",
    "android",
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.android.packageinstaller",
    "com.google.android.packageinstaller"
)

internal fun isSystemOverlayExemptPackage(pkg: String): Boolean =
    pkg in SYSTEM_OVERLAY_EXEMPT_PACKAGES

internal fun areAllPackagesInSnapshot(
    snapshot: FreeformWindowSnapshot,
    targetPackages: Set<String>
): Boolean = targetPackages.all { it in snapshot.visibleBoundsByPackage }

internal fun doesSnapshotMatchExpectedBounds(
    snapshot: FreeformWindowSnapshot,
    expectedByPackage: Map<String, FreeformWindowRect>,
    tolerancePx: Int = 8
): Boolean {
    if (expectedByPackage.isEmpty()) return true
    return expectedByPackage.all { (pkg, expected) ->
        val actual = snapshot.visibleBoundsByPackage[pkg] ?: return@all false
        boundsRoughlyMatch(
            actualLeft = actual.left,
            actualTop = actual.top,
            actualRight = actual.right,
            actualBottom = actual.bottom,
            expected = expected,
            tolerancePx = tolerancePx
        )
    }
}
