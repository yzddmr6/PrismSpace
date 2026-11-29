package com.yzddmr6.prismspace.prism.compose

import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.vm.spaceActionGate
import com.yzddmr6.prismspace.prism.compose.vm.spaceUsabilityReason
import com.yzddmr6.prismspace.prism.compose.vm.testZhResolver
import com.yzddmr6.prismspace.prism.failure.presentFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One space-usability → reason function behind every space-dependent entry. */
class SpaceActionGateTest {

    @Test fun usableSpaceOpensEveryEntry() {
        listOf("app.launch", "app.uninstall", "space.open_install_entry", "xfer.send", "xfer.open", "xfer.share").forEach { op ->
            val gate = spaceActionGate(SpaceUsability.Usable, op)
            assertTrue(gate.enabled)
            assertNull(gate.failure)
        }
    }

    @Test fun everyUnusableStateNamesItsReason() {
        val expected = mapOf(
            SpaceUsability.NotProvisioned to FailureReason.SpaceMissing,
            SpaceUsability.Suspended to FailureReason.SpacePaused,
            SpaceUsability.LockedNeedsUnlock to FailureReason.SpaceLocked,
            SpaceUsability.BridgeNotReady to FailureReason.SpaceDisconnected,
            SpaceUsability.Incomplete to FailureReason.SpaceIncomplete,
            SpaceUsability.Unknown to FailureReason.SpaceStateUnknown,
        )
        SpaceUsability.entries.forEach { usability ->
            assertEquals(expected[usability], spaceUsabilityReason(usability))
            val gate = spaceActionGate(usability, "app.uninstall")
            assertEquals(usability == SpaceUsability.Usable, gate.enabled)
            assertEquals(expected[usability], gate.failure?.reason)
        }
    }

    /** spec: a paused space reads the same at launch, uninstall, send and shortcut entries. */
    @Test fun pausedSpaceGivesOneSentenceAndOneActionEverywhere() {
        val shown = listOf("app.launch", "app.uninstall", "xfer.send", "shortcut.launch").map { op ->
            presentFailure(spaceActionGate(SpaceUsability.Suspended, op).failure!!, res = testZhResolver)
        }
        assertEquals(1, shown.map { it.body }.toSet().size)
        assertEquals(setOf("需要你操作"), shown.map { it.attributionLabel }.toSet())
        assertEquals(setOf(FailureAction.ResumeSpace), shown.map { it.action }.toSet())
        assertFalse(shown.first().body.contains("权限模式"))
    }
}
