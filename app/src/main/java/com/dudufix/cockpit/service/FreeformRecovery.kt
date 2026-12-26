package com.dudufix.cockpit.service

import com.dudufix.cockpit.data.SplitRatioPreset

// On the 7862S, DUDU brought its launcher back 8.85 s after screen-on,
// after both panes had already been placed. Only watch that short wake window.
internal class FreeformWakeRecovery {
    private var started: Long? = null
    private var homeSince: Long? = null
    private var finished = false

    fun arm(now: Long): Boolean {
        if (started?.let { now - it in 0L..WINDOW_MS } == true) return false
        started = now
        homeSince = null
        finished = false
        return true
    }

    fun sleep() {
        started = null
        homeSince = null
    }

    fun cancel() { finished = true }

    fun shouldRestore(
        now: Long,
        focus: String?,
        targets: Set<String>,
        home: Boolean,
        pairVisible: Boolean,
        ready: Boolean
    ): Boolean {
        val elapsed = now - (started ?: return false)
        if (finished || elapsed !in 0L..WINDOW_MS) return false
        if (!home) homeSince = null
        // The FYT Bluetooth EmptyActivity briefly takes focus during startup.
        if (elapsed < 3_000L || focus.isNullOrBlank()) return false
        if (!home && focus !in targets) {
            cancel()
            return false
        }
        if (home && homeSince == null) homeSince = now
        if (elapsed < 10_000L) return false
        if (pairVisible) {
            cancel()
            return false
        }
        if (!ready || (home && now - (homeSince ?: now) < 900L)) return false
        cancel()
        return true
    }

    private companion object {
        const val WINDOW_MS = 18_000L
    }
}

internal enum class FreeformPaneObservation {
    PLACED, FULLSCREEN, MISPLACED, MISSING
}

internal data class RetainedFreeformLayout(
    val leftPackage: String,
    val rightPackage: String,
    val configuredRatio: SplitRatioPreset,
    val configuredGeometry: FreeformLayoutGeometry,
    val ratio: SplitRatioPreset
) {
    fun matches(
        left: String?,
        right: String?,
        configured: SplitRatioPreset,
        geometry: FreeformLayoutGeometry
    ): Boolean = leftPackage == left && rightPackage == right &&
        configuredRatio == configured && configuredGeometry == geometry
}

internal fun findExistingFreeformRatio(
    snapshots: Map<SplitRatioPreset, FreeformWindowSnapshot>,
    expected: Map<SplitRatioPreset, Map<String, FreeformWindowRect>>,
    chromeByRatio: Map<SplitRatioPreset, Set<String>>,
    trustedRatio: SplitRatioPreset? = null
): SplitRatioPreset? = expected.entries.firstOrNull { (ratio, panes) ->
    snapshots[ratio]?.let {
        isVerifiedFreeformPair(it, panes, chromeByRatio[ratio].orEmpty(), ratio == trustedRatio)
    } == true
}?.key

internal fun findPotentialFreeformRatio(
    snapshots: Map<SplitRatioPreset, FreeformWindowSnapshot>,
    expected: Map<SplitRatioPreset, Map<String, FreeformWindowRect>>
): SplitRatioPreset? = expected.entries.firstOrNull { (ratio, panes) ->
    snapshots[ratio]?.copy(obscuredPackages = emptySet())
        ?.let { doesSnapshotMatchFreeformLayout(it, panes) } == true
}?.key

internal fun isVerifiedFreeformPair(
    snapshot: FreeformWindowSnapshot,
    expected: Map<String, FreeformWindowRect>,
    chromePackages: Set<String>,
    trustedSession: Boolean
): Boolean = expected.size == 2 &&
    (trustedSession || chromePackages.any { it in expected }) &&
    doesSnapshotMatchFreeformLayout(snapshot, expected)

internal fun chooseFreeformRatio(
    preferExisting: Boolean,
    configured: SplitRatioPreset,
    existing: SplitRatioPreset?,
    retained: SplitRatioPreset?
): SplitRatioPreset = if (preferExisting) existing ?: retained ?: configured else configured

internal fun shouldAvoidManualResizeConflict(
    sdk: Int,
    preferExisting: Boolean,
    forceResize: Boolean,
    existing: SplitRatioPreset?,
    requested: SplitRatioPreset
): Boolean = sdk == 29 && !preferExisting && forceResize && existing != null && existing != requested

internal fun isPreviousFreeformPairIntact(
    snapshot: FreeformWindowSnapshot?,
    expected: Map<String, FreeformWindowRect>
): Boolean = snapshot != null && doesSnapshotMatchFreeformLayout(snapshot, expected)

internal fun conflictFreeManualResizeBounds(
    target: FreeformWindowRect,
    previousWindows: Collection<FreeformWindowRect>,
    isLeftPane: Boolean
): FreeformWindowRect? {
    fun conflicts(candidate: FreeformWindowRect, old: FreeformWindowRect): Boolean =
        kotlin.math.abs(candidate.left.toLong() - old.left) < 4 &&
            kotlin.math.abs(candidate.top.toLong() - old.top) < 4 ||
        kotlin.math.abs(candidate.right.toLong() - old.right) < 4 &&
            kotlin.math.abs(candidate.top.toLong() - old.top) < 4 ||
        kotlin.math.abs(candidate.left.toLong() - old.left) < 4 &&
            kotlin.math.abs(candidate.bottom.toLong() - old.bottom) < 4 ||
        kotlin.math.abs(candidate.right.toLong() - old.right) < 4 &&
            kotlin.math.abs(candidate.bottom.toLong() - old.bottom) < 4
    // Android 10 shifts an otherwise correctly sized task when any corner conflicts.
    for (inset in 0..FREEFORM_LAYOUT_TOLERANCE_PX) {
        val candidate = if (isLeftPane) target.copy(left = target.left + inset)
        else target.copy(right = target.right - inset)
        if (candidate.left >= candidate.right) continue
        if (previousWindows.none { conflicts(candidate, it) }) return candidate
    }
    return null
}

internal fun shouldStartSecondPaneSeparately(
    api29OrOlder: Boolean,
    firstPanePlaced: Boolean,
    secondAlreadyPlaced: Boolean,
    secondWasFullscreen: Boolean,
    firstNeededSeparateTask: Boolean,
    separateTaskAllowed: Boolean
): Boolean = api29OrOlder && firstPanePlaced && !secondAlreadyPlaced &&
    (secondWasFullscreen || firstNeededSeparateTask) && separateTaskAllowed

internal fun canMoveCockpitForFreeform(
    serviceConnected: Boolean,
    leftPackage: String?,
    rightPackage: String?,
    overlayAllowed: Boolean,
    supportReadyWithoutChanges: Boolean,
    launchInProgress: Boolean
): Boolean = serviceConnected && !leftPackage.isNullOrBlank() &&
    !rightPackage.isNullOrBlank() && leftPackage != rightPackage &&
    overlayAllowed && supportReadyWithoutChanges && !launchInProgress

internal suspend fun placeFreeformSequentially(
    placeLeft: suspend () -> Boolean,
    placeRight: suspend () -> Boolean,
    verifyPair: suspend () -> Boolean
): Boolean = placeLeft() && placeRight() && verifyPair()

internal fun matchesFreeformPaneGeometry(
    snapshot: FreeformWindowSnapshot,
    packageName: String,
    expected: FreeformWindowRect
): Boolean = doesSnapshotMatchExpectedBounds(
    snapshot.copy(obscuredPackages = emptySet()), mapOf(packageName to expected)
)

internal fun classifyFreeformPane(
    snapshot: FreeformWindowSnapshot?,
    packageName: String,
    expectedLayout: Map<String, FreeformWindowRect>,
    isLeftPane: Boolean
): FreeformPaneObservation {
    val actual = snapshot?.visibleBoundsByPackage?.get(packageName)
    val expected = expectedLayout.getValue(packageName)
    val geometryMatches = snapshot != null && matchesFreeformPaneGeometry(snapshot, packageName, expected)
    val seamMatches = actual != null && expectedLayout.all { (otherPackage, otherExpected) ->
        val other = snapshot?.visibleBoundsByPackage?.get(otherPackage)
        if (otherPackage == packageName || other == null) true
        else if (otherExpected.left < expected.left) {
            other.right.toLong() - actual.left <= FREEFORM_SEAM_OVERLAP_TOLERANCE_PX
        } else {
            actual.right.toLong() - other.left <= FREEFORM_SEAM_OVERLAP_TOLERANCE_PX
        }
    }
    return when {
        geometryMatches && (isLeftPane || (packageName !in snapshot!!.obscuredPackages && seamMatches)) ->
            FreeformPaneObservation.PLACED
        actual == null -> FreeformPaneObservation.MISSING
        actual.left <= expectedLayout.values.minOf { it.left } + FREEFORM_LAYOUT_TOLERANCE_PX &&
            actual.right >= expectedLayout.values.maxOf { it.right } - FREEFORM_LAYOUT_TOLERANCE_PX ->
            FreeformPaneObservation.FULLSCREEN
        else -> FreeformPaneObservation.MISPLACED
    }
}

internal fun freeformPaneRequestBounds(
    snapshot: FreeformWindowSnapshot?,
    packageName: String,
    expectedLayout: Map<String, FreeformWindowRect>,
    isLeftPane: Boolean
): FreeformWindowRect {
    val bounds = expectedLayout.getValue(packageName)
    if (isLeftPane || snapshot == null) return bounds
    val leftEdge = expectedLayout.filter { (pkg, expected) ->
        pkg != packageName && expected.left < bounds.left
    }.keys.mapNotNull { snapshot.visibleBoundsByPackage[it]?.right }
        .maxOrNull() ?: return bounds
    val correctedLeft = maxOf(bounds.left.toLong(), leftEdge.toLong() - FREEFORM_SEAM_OVERLAP_TOLERANCE_PX)
    return if (correctedLeft <= bounds.left.toLong() + FREEFORM_TOUCHABLE_INSET_TOLERANCE_PX &&
        correctedLeft < bounds.right
    ) bounds.copy(left = correctedLeft.toInt()) else bounds
}

internal suspend fun settleFreeformObservation(
    await: suspend (suspend () -> Boolean) -> Unit,
    observe: suspend () -> FreeformPaneObservation
): FreeformPaneObservation {
    var latest = FreeformPaneObservation.FULLSCREEN
    await {
        latest = observe()
        latest == FreeformPaneObservation.PLACED
    }
    return latest
}

internal suspend fun placeObservedFreeform(
    observe: suspend () -> FreeformPaneObservation,
    initialSeparate: Boolean = false,
    requestInitial: suspend () -> Boolean,
    waitForPlacement: suspend () -> Boolean,
    settleFullscreen: suspend () -> FreeformPaneObservation,
    tryMissingEntry: suspend () -> Boolean,
    trySeparateTask: suspend () -> Boolean
): Boolean {
    val initial = observe()
    if (initial == FreeformPaneObservation.PLACED) return true
    if (initial == FreeformPaneObservation.FULLSCREEN &&
        settleFullscreen() == FreeformPaneObservation.PLACED
    ) return true
    if (!requestInitial()) return false
    if (waitForPlacement()) return true
    val observation = observe()
    if (initialSeparate) return observation == FreeformPaneObservation.PLACED
    val settled = if (observation == FreeformPaneObservation.FULLSCREEN) settleFullscreen() else observation
    if (settled == FreeformPaneObservation.PLACED) return true
    if (observation == FreeformPaneObservation.FULLSCREEN && settled != observation) return false
    return recoverObservedFreeformPane({ settled }, tryMissingEntry, trySeparateTask)
}

internal suspend fun restorePreviousFreeformRatio(
    manualResize: Boolean,
    previous: SplitRatioPreset?,
    requested: SplitRatioPreset,
    place: suspend (SplitRatioPreset) -> Boolean,
    verify: suspend (SplitRatioPreset) -> Boolean
): Boolean = manualResize && previous != null && previous != requested &&
    place(previous) && verify(previous)

/**
 * The first bounds request has already been observed for a full settle period.
 * Never repeat it for a visible misplaced task: only a distinct entry/task may
 * dislodge Android 10's fullscreen task reuse.
 */
internal suspend fun recoverObservedFreeformPane(
    observe: suspend () -> FreeformPaneObservation,
    tryMissingEntry: suspend () -> Boolean,
    trySeparateTask: suspend () -> Boolean
): Boolean = when (observe()) {
    FreeformPaneObservation.PLACED -> true
    FreeformPaneObservation.MISSING -> tryMissingEntry()
    FreeformPaneObservation.FULLSCREEN, FreeformPaneObservation.MISPLACED -> trySeparateTask()
}
