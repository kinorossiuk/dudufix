package com.dudufix.cockpit.service

import com.dudufix.cockpit.data.SplitRatioPreset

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
