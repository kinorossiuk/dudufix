package com.dudufix.cockpit

import com.dudufix.cockpit.ui.canJudgeDiagnosticResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticTestPanelTest {

    @Test
    fun requiresBothAFreeformSessionAndSatisfiedCommandPreconditions() {
        assertTrue(canJudgeDiagnosticResult(inFreeformSession = true, preconditionMissing = false))
        assertFalse(canJudgeDiagnosticResult(inFreeformSession = true, preconditionMissing = true))
        assertFalse(canJudgeDiagnosticResult(inFreeformSession = false, preconditionMissing = false))
        assertFalse(canJudgeDiagnosticResult(inFreeformSession = false, preconditionMissing = true))
    }
}
