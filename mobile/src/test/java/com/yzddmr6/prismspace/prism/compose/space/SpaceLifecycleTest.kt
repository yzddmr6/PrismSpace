package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The state → primary action table and the action executor (space-lifecycle spec, design D1). */
class SpaceLifecycleTest {

    @Test fun `every state maps to exactly the spec table's primary action`() {
        val table = mapOf(
            SpaceState.NoProfile to SpaceAction.Create,
            SpaceState.ForeignProfile(999, null) to SpaceAction.Create,
            SpaceState.Provisioning(25) to SpaceAction.None,
            SpaceState.HalfProvisioned(25, resumable = true, prismIsOwner = true) to SpaceAction.ContinueSetup,
            SpaceState.HalfProvisioned(25, resumable = false, prismIsOwner = true) to SpaceAction.ContinueSetup,
            // Owner unknown (no bridge, no inventory): continue, whose failure points to deletion.
            SpaceState.HalfProvisioned(25, resumable = false, prismIsOwner = null) to SpaceAction.ContinueSetup,
            SpaceState.HalfProvisioned(25, resumable = false, prismIsOwner = false) to SpaceAction.DeleteAndRecreate,
            SpaceState.OrphanProfile(25) to SpaceAction.DeleteAndRecreate,
            SpaceState.Inactive(25) to SpaceAction.Resume,
            SpaceState.Locked(25) to SpaceAction.Unlock,
            SpaceState.BridgeDown(25, SpaceBridgeCause.ProviderUnavailable) to SpaceAction.Reconnect,
            SpaceState.Healthy(25) to SpaceAction.None,
        )
        table.forEach { (state, action) -> assertEquals("action of $state", action, primaryAction(state)) }
        assertEquals(SpaceAction.Retry, primaryAction(SpacePresentation(SpacePresentationKind.Unavailable, state = null)))
        assertEquals(SpaceAction.None, primaryAction(SpacePresentation(SpacePresentationKind.Checking, state = null)))
    }

    @Test fun `every not-healthy state has its own catalogue reason`() {
        assertEquals(FailureReason.SpaceStateUnknown, stateFailureReason(null))
        assertEquals(FailureReason.SpaceMissing, stateFailureReason(SpaceState.NoProfile))
        assertEquals(FailureReason.SpaceIncomplete, stateFailureReason(SpaceState.HalfProvisioned(25, false)))
        assertEquals(FailureReason.SpacePaused, stateFailureReason(SpaceState.Inactive(25)))
        assertEquals(FailureReason.SpaceLocked, stateFailureReason(SpaceState.Locked(25)))
        assertEquals(FailureReason.SpaceDisconnected, stateFailureReason(SpaceState.BridgeDown(25, SpaceBridgeCause.Failed)))
        assertNull(stateFailureReason(SpaceState.Healthy(25)))
    }

    /** A scripted space: [states] are returned by successive classifications (the last one repeats). */
    private class Script(vararg states: SpaceState?, private val step: ActionStep = ActionStep.Started) {
        private val queue = ArrayDeque(states.toList())
        val clock = ManualClock()
        val performed = ArrayList<SpaceAction>()
        val steps = SpaceActionSteps(
            classify = { if (queue.size > 1) queue.removeFirst() else queue.first() },
            perform = { action, _ -> performed += action; step },
            clock = clock,
        )
        fun run(requested: SpaceAction?) = runBlocking { runSpaceAction(requested, steps, capMs = 2_000, pollMs = 500) }
    }

    @Test fun `continuing creation past the cap is still in progress, never incomplete and never deletion`() {
        val half = SpaceState.HalfProvisioned(25, resumable = false, prismIsOwner = null)
        val script = Script(half, half)
        val outcome = script.run(SpaceAction.ContinueSetup)
        assertEquals(listOf(SpaceAction.ContinueSetup), script.performed)
        // V1: the wait ended without the healthy fact — that is "not yet", not space_incomplete.
        assertEquals(SpaceActionOutcome.Pending(SpaceAction.ContinueSetup, half), outcome)
        assertTrue("the wait ran its whole cap", script.clock.now >= 2_000)
    }

    @Test fun `creation that converges after a while is reported healthy`() {
        val half = SpaceState.HalfProvisioned(25, resumable = true, prismIsOwner = true)
        val outcome = Script(half, half, half, SpaceState.Healthy(25)).run(SpaceAction.ContinueSetup)
        assertEquals(SpaceActionOutcome.Healthy(SpaceAction.ContinueSetup, SpaceState.Healthy(25)), outcome)
    }

    @Test fun `an answered refusal of an unknown-owner continue still points to the deletion ladder`() {
        val half = SpaceState.HalfProvisioned(25, resumable = true, prismIsOwner = null)
        val refused = ActionStep.Failed(Failure(FailureReason.SpaceIncomplete, SPACE_ACTION_OPERATION, "repair declined"))
        val outcome = Script(half, step = refused).run(SpaceAction.ContinueSetup) as SpaceActionOutcome.Failed
        assertEquals(FailureAction.DeleteSpace, nextStepAfter(outcome))
        val known = Script(half.copy(prismIsOwner = true), step = refused).run(SpaceAction.ContinueSetup) as SpaceActionOutcome.Failed
        assertNull(nextStepAfter(known))
    }

    @Test fun `a space that disappears during the wait is a fact, reported as missing`() {
        val outcome = Script(SpaceState.HalfProvisioned(25, false, true), SpaceState.NoProfile).run(SpaceAction.ContinueSetup)
        assertEquals(FailureReason.SpaceMissing, (outcome as SpaceActionOutcome.Failed).failure.reason)
    }

    @Test fun `success is reported only when the re-classified space is healthy`() {
        val outcome = Script(SpaceState.Inactive(25), SpaceState.Inactive(25), SpaceState.Healthy(25)).run(SpaceAction.Resume)
        assertEquals(SpaceActionOutcome.Healthy(SpaceAction.Resume, SpaceState.Healthy(25)), outcome)
    }

    @Test fun `a resumed space still unlocking or connecting is in progress, not locked or disconnected`() {
        // V2: the second window after a resume no longer turns "not ready yet" into a failure.
        val connecting = Script(SpaceState.Inactive(25), SpaceState.BridgeDown(25, SpaceBridgeCause.TimedOut)).run(SpaceAction.Resume)
        assertEquals(SpaceActionOutcome.Pending(SpaceAction.Resume, SpaceState.BridgeDown(25, SpaceBridgeCause.TimedOut)), connecting)
        val locked = Script(SpaceState.Inactive(25), SpaceState.Locked(25)).run(SpaceAction.Resume)
        assertTrue(locked is SpaceActionOutcome.Pending)
    }

    @Test fun `a refused step is reported with its own reason and nothing is awaited`() {
        val refused = ActionStep.Failed(Failure(FailureReason.SpaceActivationDeclined, SPACE_ACTION_OPERATION))
        val script = Script(SpaceState.Inactive(25), step = refused)
        val outcome = script.run(SpaceAction.Resume)
        assertEquals(FailureReason.SpaceActivationDeclined, (outcome as SpaceActionOutcome.Failed).failure.reason)
        assertEquals(0L, script.clock.now)
    }

    @Test fun `a hand-off ends without a verdict`() {
        val script = Script(SpaceState.Locked(25), step = ActionStep.HandedOff)
        assertEquals(SpaceActionOutcome.HandedOff(SpaceAction.Unlock), script.run(SpaceAction.Unlock))
    }

    @Test fun `changed facts supersede the requested action and nothing is performed`() {
        val script = Script(SpaceState.BridgeDown(25, SpaceBridgeCause.Failed))
        assertEquals(SpaceActionOutcome.Superseded(SpaceAction.Reconnect, SpaceAction.Resume), script.run(SpaceAction.Resume))
        assertTrue(script.performed.isEmpty())
    }

    @Test fun `a failure card's next step runs the fresh state's action`() {
        val script = Script(SpaceState.Locked(25), step = ActionStep.HandedOff)
        script.run(requested = null)
        assertEquals(listOf(SpaceAction.Unlock), script.performed)
    }

    @Test fun `an unreadable state is reported as such and retry on a healthy space does nothing`() {
        val unreadable = Script(null).run(SpaceAction.Retry)
        assertEquals(FailureReason.SpaceStateUnknown, (unreadable as SpaceActionOutcome.Failed).failure.reason)
        val healthy = Script(SpaceState.Healthy(25))
        assertEquals(SpaceActionOutcome.NothingToDo(SpaceAction.None, SpaceState.Healthy(25)), healthy.run(SpaceAction.Retry))
        assertTrue(healthy.performed.isEmpty())
    }
}
