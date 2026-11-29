package com.yzddmr6.prismspace

import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
import com.yzddmr6.prismspace.ConvergeTrampolineRetirement.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ConvergeTrampolineRetirementTest {

    @Test fun onlyDisabledCountsAsRetired() {
        assertFalse(ConvergeTrampolineRetirement.needsDisable(COMPONENT_ENABLED_STATE_DISABLED))
        assertTrue(ConvergeTrampolineRetirement.needsDisable(COMPONENT_ENABLED_STATE_DEFAULT))
        assertTrue(ConvergeTrampolineRetirement.needsDisable(COMPONENT_ENABLED_STATE_ENABLED))
    }

    @Test fun alreadyDisabledNeverWritesAgain() {
        var disables = 0
        val outcome = ConvergeTrampolineRetirement.run({ COMPONENT_ENABLED_STATE_DISABLED }, { disables++ })
        assertSame(Outcome.AlreadyRetired, outcome)
        assertEquals(0, disables)
    }

    @Test fun defaultOrEnabledIsDisabledExactlyOnce() {
        listOf(COMPONENT_ENABLED_STATE_DEFAULT, COMPONENT_ENABLED_STATE_ENABLED).forEach { state ->
            var disables = 0
            val outcome = ConvergeTrampolineRetirement.run({ state }, { disables++ })
            assertSame(Outcome.Retired, outcome)
            assertEquals(1, disables)
        }
    }

    @Test fun unreadableStateIsCaughtWithoutWriting() {
        var disables = 0
        val error = IllegalArgumentException("Unknown component")
        val outcome = ConvergeTrampolineRetirement.run({ throw error }, { disables++ })
        assertEquals(Outcome.Failed(error), outcome)
        assertEquals(0, disables)
    }

    @Test fun failedDisableIsCaught() {
        val error = SecurityException("denied")
        val outcome = ConvergeTrampolineRetirement.run({ COMPONENT_ENABLED_STATE_DEFAULT }, { throw error })
        assertEquals(Outcome.Failed(error), outcome)
    }
}
