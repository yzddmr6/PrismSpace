package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.space.SpaceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** B4: the deletion prompt is a one-shot consumed exactly once and cleared on every exit path. */
class SpaceDeletionFlowTest {

    private val target = KnownSpace(
        userId = 25, category = SpaceCategory.Mine, kind = UserKind.Managed, owner = OwnerFact.Package("com.yzddmr6.prismspace"),
        prismInstalled = true, parentIsCurrent = true, disabled = false, partial = false, visible = true,
        entryLaunchable = true, state = SpaceState.Inactive(25), scope = DeletionScope.InScope,
    )
    private val privileged = DeletionPrompt(target, DeletionRoute.Privileged, recreateAfter = true)
    private val inside = DeletionPrompt(target, DeletionRoute.InsideSpace, recreateAfter = false)

    private fun DeletionFlow.run(vararg events: DeletionEvent) = events.fold(this) { flow, event -> flow.reduce(event) }

    @Test fun `confirming consumes the prompt and finishing always returns to idle`() {
        val deleting = DeletionFlow.Idle.run(DeletionEvent.Planned(privileged), DeletionEvent.Continue, DeletionEvent.Confirm)
        assertEquals(DeletionFlow(deleting = true), deleting)
        assertNull("a confirmed prompt is never shown again", deleting.prompt)
        assertEquals(DeletionFlow.Idle, deleting.reduce(DeletionEvent.Finished))
    }

    @Test fun `cancel at either confirmation clears the prompt`() {
        assertEquals(DeletionFlow.Idle, DeletionFlow.Idle.run(DeletionEvent.Planned(privileged), DeletionEvent.Dismiss))
        assertEquals(DeletionFlow.Idle, DeletionFlow.Idle.run(DeletionEvent.Planned(privileged), DeletionEvent.Continue, DeletionEvent.Dismiss))
    }

    @Test fun `a running deletion ignores new plans, dismissals and second confirmations`() {
        val deleting = DeletionFlow(deleting = true)
        assertEquals(deleting, deleting.run(DeletionEvent.Planned(privileged), DeletionEvent.Dismiss, DeletionEvent.Continue, DeletionEvent.Confirm))
    }

    @Test fun `the first request after a finished deletion is planned at once`() {
        // The old model lost this to a snapshot rebuild that restored deleting=true (the stuck row).
        val after = DeletionFlow(deleting = true).run(DeletionEvent.Finished, DeletionEvent.Planned(privileged))
        assertEquals(DeletionFlow(prompt = privileged), after)
    }

    @Test fun `confirming without the final step or without a prompt does nothing`() {
        assertEquals(DeletionFlow(prompt = privileged), DeletionFlow.Idle.run(DeletionEvent.Planned(privileged), DeletionEvent.Confirm))
        assertEquals(DeletionFlow.Idle, DeletionFlow.Idle.run(DeletionEvent.Continue, DeletionEvent.Confirm))
    }

    @Test fun `a route that does not delete on confirmation has no final step`() {
        val flow = DeletionFlow.Idle.run(DeletionEvent.Planned(inside), DeletionEvent.Continue)
        assertFalse(flow.finalStep)
        assertFalse(flow.run(DeletionEvent.Confirm).deleting)
    }

    @Test fun `a fallback presentation after the ladder is a fresh plan`() {
        val flow = DeletionFlow(deleting = true).run(DeletionEvent.Finished, DeletionEvent.Planned(inside))
        assertEquals(inside, flow.prompt)
        assertTrue(!flow.deleting && !flow.finalStep)
    }
}
