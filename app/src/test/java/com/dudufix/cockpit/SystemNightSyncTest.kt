package com.dudufix.cockpit

import com.dudufix.cockpit.data.SystemNightRestoreState
import com.dudufix.cockpit.service.resolveSystemNightPendingState
import com.dudufix.cockpit.service.systemNightModeToRestore
import com.dudufix.cockpit.service.systemNightRestoreStateForChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SystemNightSyncTest {

    @Test
    fun firstForcedChangeRemembersTheOriginalModeAsPending() {
        val state = systemNightRestoreStateForChange(
            currentMode = MODE_NIGHT_NO,
            requestedMode = MODE_NIGHT_YES,
            existing = null
        )

        assertEquals(MODE_NIGHT_NO, state.previousMode)
        assertEquals(MODE_NIGHT_NO, state.managedMode)
        assertEquals(MODE_NIGHT_YES, state.pendingMode)
    }

    @Test
    fun anAppliedPendingChangePromotesTheRequestedMode() {
        val pending = SystemNightRestoreState(
            previousMode = MODE_NIGHT_NO,
            managedMode = MODE_NIGHT_NO,
            pendingMode = MODE_NIGHT_YES
        )

        val applied = resolveSystemNightPendingState(pending, currentMode = MODE_NIGHT_YES)

        assertEquals(MODE_NIGHT_NO, applied?.previousMode)
        assertEquals(MODE_NIGHT_YES, applied?.managedMode)
        assertNull(applied?.pendingMode)
    }

    @Test
    fun aRejectedPendingChangeKeepsTheConfirmedMode() {
        val pending = SystemNightRestoreState(
            previousMode = MODE_NIGHT_NO,
            managedMode = MODE_AUTO,
            pendingMode = MODE_NIGHT_YES
        )

        val rejected = resolveSystemNightPendingState(pending, currentMode = MODE_AUTO)

        assertEquals(MODE_NIGHT_NO, rejected?.previousMode)
        assertEquals(MODE_AUTO, rejected?.managedMode)
        assertNull(rejected?.pendingMode)
    }

    @Test
    fun aProcessDeathDuringTheDayRequestKeepsTheNightRestoreRecord() {
        // Auto -> night was applied, then night -> day was persisted as pending
        // and the process died before UiModeManager actually flipped to day.
        val original = SystemNightRestoreState(
            previousMode = MODE_AUTO,
            managedMode = MODE_NIGHT_YES
        )
        val pendingDay = systemNightRestoreStateForChange(
            currentMode = MODE_NIGHT_YES,
            requestedMode = MODE_NIGHT_NO,
            existing = original
        )

        assertEquals(MODE_NIGHT_NO, pendingDay.pendingMode)
        val afterRestart = resolveSystemNightPendingState(pendingDay, currentMode = MODE_NIGHT_YES)

        // The system is still night, so the original Auto mode must still be available.
        assertEquals(MODE_AUTO, systemNightModeToRestore(afterRestart, currentMode = MODE_NIGHT_YES))
    }

    @Test
    fun aProcessDeathAfterTheDayRequestAppliedStillRestoresTheOriginalMode() {
        val original = SystemNightRestoreState(
            previousMode = MODE_AUTO,
            managedMode = MODE_NIGHT_YES
        )
        val pendingDay = systemNightRestoreStateForChange(
            currentMode = MODE_NIGHT_YES,
            requestedMode = MODE_NIGHT_NO,
            existing = original
        )

        val afterRestart = resolveSystemNightPendingState(pendingDay, currentMode = MODE_NIGHT_NO)

        assertEquals(MODE_AUTO, afterRestart?.previousMode)
        assertEquals(MODE_NIGHT_NO, afterRestart?.managedMode)
        assertEquals(MODE_AUTO, systemNightModeToRestore(afterRestart, currentMode = MODE_NIGHT_NO))
    }

    @Test
    fun anExternalModeChangeBecomesTheNewRestoreBaseline() {
        val forcedNight = SystemNightRestoreState(
            previousMode = MODE_NIGHT_NO,
            managedMode = MODE_NIGHT_YES
        )

        val afterDriverChangedToAuto = systemNightRestoreStateForChange(
            currentMode = MODE_AUTO,
            requestedMode = MODE_NIGHT_NO,
            existing = forcedNight
        )

        assertEquals(MODE_AUTO, afterDriverChangedToAuto.previousMode)
        assertEquals(MODE_AUTO, afterDriverChangedToAuto.managedMode)
        assertEquals(MODE_NIGHT_NO, afterDriverChangedToAuto.pendingMode)
    }

    @Test
    fun anExternalChangeWhileAPendingRequestExistsDropsTheStaleRecord() {
        val pending = SystemNightRestoreState(
            previousMode = MODE_NIGHT_NO,
            managedMode = MODE_NIGHT_YES,
            pendingMode = MODE_NIGHT_NO
        )

        assertNull(resolveSystemNightPendingState(pending, currentMode = MODE_AUTO))
    }

    @Test
    fun restoresOnlyWhileTheManagedModeIsStillCurrent() {
        val state = SystemNightRestoreState(
            previousMode = MODE_NIGHT_NO,
            managedMode = MODE_NIGHT_YES
        )

        assertEquals(MODE_NIGHT_NO, systemNightModeToRestore(state, MODE_NIGHT_YES))
        assertNull(systemNightModeToRestore(state, MODE_AUTO))
        assertNull(systemNightModeToRestore(state, MODE_NIGHT_NO))
    }

    @Test
    fun doesNotRestoreWhenThereIsNothingToRestore() {
        assertNull(systemNightModeToRestore(null, MODE_NIGHT_YES))
        assertNull(
            systemNightModeToRestore(
                SystemNightRestoreState(previousMode = MODE_NIGHT_YES, managedMode = MODE_NIGHT_YES),
                MODE_NIGHT_YES
            )
        )
    }

    private companion object {
        const val MODE_AUTO = 0
        const val MODE_NIGHT_NO = 1
        const val MODE_NIGHT_YES = 2
    }
}
