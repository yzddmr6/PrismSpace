package com.yzddmr6.prismspace.space

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemHandoffTest {

    private fun evidence(codeSignalsCancel: Boolean, goalReached: Boolean?, precheckRefused: Boolean = false) =
        HandoffEvidence(codeSignalsCancel = codeSignalsCancel, goalReached = goalReached, precheckRefused = precheckRefused)

    @Test fun `verified goal wins over any cancel code`() {
        // Vendor ROMs are known to return a cancel code after the action actually completed.
        assertEquals(HandoffVerdict.Succeeded, classifyHandoff(evidence(codeSignalsCancel = true, goalReached = true)))
        assertEquals(HandoffVerdict.Succeeded, classifyHandoff(evidence(codeSignalsCancel = true, goalReached = true, precheckRefused = true)))
        assertEquals(HandoffVerdict.Succeeded, classifyHandoff(evidence(codeSignalsCancel = false, goalReached = true)))
    }

    @Test fun `non-cancel code without a verified goal keeps waiting`() {
        assertEquals(HandoffVerdict.Pending, classifyHandoff(evidence(codeSignalsCancel = false, goalReached = false)))
        assertEquals(HandoffVerdict.Pending, classifyHandoff(evidence(codeSignalsCancel = false, goalReached = null)))
    }

    @Test fun `cancel code with unknown facts never invents a verdict`() {
        assertEquals(HandoffVerdict.Pending, classifyHandoff(evidence(codeSignalsCancel = true, goalReached = null)))
        assertEquals(HandoffVerdict.Pending, classifyHandoff(evidence(codeSignalsCancel = true, goalReached = null, precheckRefused = true)))
    }

    @Test fun `precheck refusal classifies a cancel code as a system refusal`() {
        assertEquals(HandoffVerdict.SystemRefused, classifyHandoff(evidence(codeSignalsCancel = true, goalReached = false, precheckRefused = true)))
    }

    // V10: a fast or slow cancel is the same evidence; neither the user nor the system is named.
    @Test fun `an unattributable cancel is not completed, without naming who ended it`() {
        assertEquals(HandoffVerdict.NotCompleted, classifyHandoff(evidence(codeSignalsCancel = true, goalReached = false)))
    }
}
