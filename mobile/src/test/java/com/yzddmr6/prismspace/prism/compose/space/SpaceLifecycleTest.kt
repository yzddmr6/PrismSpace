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
        var clock = 0L
        val performed = ArrayList<SpaceAction>()
        val steps = SpaceActionSteps(
            classify = { if (queue.size > 1) queue.removeFirst() else queue.first() },
            perform = { action, _ -> performed += action; step },
            nowMs = { clock },
            sleep = { clock += it },
        )
        fun run(requested: SpaceAction?) = runBlocking { runSpaceAction(requested, steps, waitMs = 2_000, pollMs = 500) }
    }

    @Test fun `continuing creation that ends still incomplete reports space_incomplete, never repaired`() {
        val half = SpaceState.HalfProvisioned(25, resumable = false, prismIsOwner = null)
        val script = Script(half, half)
        val outcome = script.run(SpaceAction.ContinueSetup)
        assertEquals(listOf(SpaceAction.ContinueSetup), script.performed)
        assertTrue(outcome is SpaceActionOutcome.Failed)
        outcome as SpaceActionOutcome.Failed
        assertEquals(FailureReason.SpaceIncomplete, outcome.failure.reason)
        assertEquals(half, outcome.state)
        // The owner is not known to be PrismSpace: the next step is the deletion ladder (design D1).
        assertEquals(FailureAction.DeleteSpace, nextStepAfter(outcome))
    }

    @Test fun `a known-owner incomplete space keeps the reason's own next step`() {
        val half = SpaceState.HalfProvisioned(25, resumable = true, prismIsOwner = true)
        val outcome = Script(half).run(SpaceAction.ContinueSetup) as SpaceActionOutcome.Failed
        assertNull(nextStepAfter(outcome))
    }

    @Test fun `success is reported only when the re-classified space is healthy`() {
        val outcome = Script(SpaceState.Inactive(25), SpaceState.Inactive(25), SpaceState.Healthy(25)).run(SpaceAction.Resume)
        assertEquals(SpaceActionOutcome.Healthy(SpaceAction.Resume, SpaceState.Healthy(25)), outcome)
    }

    @Test fun `a resumed space whose connection stays down is reported as disconnected`() {
        val outcome = Script(SpaceState.Inactive(25), SpaceState.BridgeDown(25, SpaceBridgeCause.TimedOut)).run(SpaceAction.Resume)
        assertEquals(FailureReason.SpaceDisconnected, (outcome as SpaceActionOutcome.Failed).failure.reason)
    }

    @Test fun `a refused step is reported with its own reason and nothing is awaited`() {
        val refused = ActionStep.Failed(Failure(FailureReason.SpaceActivationDeclined, SPACE_ACTION_OPERATION))
        val script = Script(SpaceState.Inactive(25), step = refused)
        val outcome = script.run(SpaceAction.Resume)
        assertEquals(FailureReason.SpaceActivationDeclined, (outcome as SpaceActionOutcome.Failed).failure.reason)
        assertEquals(0L, script.clock)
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
