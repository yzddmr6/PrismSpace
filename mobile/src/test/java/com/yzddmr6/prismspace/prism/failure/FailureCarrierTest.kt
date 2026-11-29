package com.yzddmr6.prismspace.prism.failure

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import org.junit.Test

class FailureCarrierTest {

    private class FakeCarrier(
        override val mainUser: Boolean = true,
        override val foregroundCaller: Boolean = true,
        private val shellStarts: Boolean = true,
    ) : FailureCarrierPort {
        var shellStartsRequested = 0
        val toasts = mutableListOf<Long>()
        override fun bringShellToFront() = shellStarts.also { shellStartsRequested++ }
        override fun toast(item: PendingFailure) { toasts += item.id }
    }

    private var nextId = 0L
    private fun item(reason: FailureReason, action: FailureAction? = null) =
        PendingFailure(++nextId, Failure(reason, "app.launch", recorded = true), action = action)

    @After fun tearDown() = FailureCenter.reset()

    @Test fun decisionTable() {
        fun choose(visible: Boolean = false, action: FailureAction = FailureAction.ResumeSpace,
                   main: Boolean = true, foreground: Boolean = true) = chooseFailureCarrier(visible, action, main, foreground)
        assertEquals(FailureCarrierKind.Card, choose(visible = true))
        assertEquals(FailureCarrierKind.Card, choose(visible = true, action = FailureAction.None, main = false, foreground = false))
        assertEquals(FailureCarrierKind.Handoff, choose())
        assertEquals(FailureCarrierKind.Toast, choose(action = FailureAction.None))
        assertEquals(FailureCarrierKind.Toast, choose(action = FailureAction.Retry))
        assertEquals(FailureCarrierKind.Toast, choose(action = FailureAction.OpenSystemProfileSettings))
        assertEquals(FailureCarrierKind.Toast, choose(main = false))
        assertEquals(FailureCarrierKind.Toast, choose(foreground = false))
    }

    /** B2 carrier: the main screen alive in the background is not a place the user can see. */
    @Test fun aHostLeftInTheBackgroundDoesNotSwallowAShortcutFailure() {
        val hide = FailureCenter.markHostVisible()
        hide()    // The main screen was started once and is now stopped (still attached).
        val carrier = FakeCarrier()
        val noEntry = item(FailureReason.AppNoLauncherEntry)
        assertEquals(FailureCarrierKind.Toast, FailureCenter.deliver(noEntry, carrier))
        assertEquals(listOf(noEntry.id), carrier.toasts)
        assertTrue(FailureCenter.pending.value.isEmpty())
        // An actionable one from the tapped (foreground) shortcut brings the shell forward.
        val paused = item(FailureReason.SpacePaused)
        assertEquals(FailureCarrierKind.Handoff, FailureCenter.deliver(paused, carrier))
        assertEquals(1, carrier.shellStartsRequested)
        assertEquals(listOf(paused), FailureCenter.pending.value)
    }

    @Test fun spaceCardsLeaveTheQueueWhenTheirCauseIsGone() {
        FailureCenter.markHostVisible()
        val carrier = FakeCarrier()
        val paused = item(FailureReason.SpacePaused)
        val declined = item(FailureReason.SpaceActivationDeclined)
        val generic = item(FailureReason.LaunchDeniedBySystem)
        listOf(paused, declined, generic).forEach { FailureCenter.deliver(it, carrier) }
        // Still paused: nothing is resolved; an unknown state resolves nothing either.
        FailureCenter.onSpaceUsability(SpaceUsability.Suspended)
        FailureCenter.onSpaceUsability(SpaceUsability.Unknown)
        assertEquals(listOf(paused, declined, generic), FailureCenter.pending.value)
        // Resumed: both space cards go for good, the unrelated failure stays.
        FailureCenter.onSpaceUsability(SpaceUsability.Usable)
        assertEquals(listOf(generic), FailureCenter.pending.value)
        // A later pause does not resurrect them.
        FailureCenter.onSpaceUsability(SpaceUsability.Suspended)
        assertEquals(listOf(generic), FailureCenter.pending.value)
    }

    @Test fun everySpaceReasonMapsToTheStateItReports() {
        assertEquals(SpaceUsability.NotProvisioned, spaceCauseOf(FailureReason.SpaceMissing))
        assertEquals(SpaceUsability.LockedNeedsUnlock, spaceCauseOf(FailureReason.SpaceLocked))
        assertEquals(SpaceUsability.BridgeNotReady, spaceCauseOf(FailureReason.SpaceDisconnected))
        assertEquals(SpaceUsability.Incomplete, spaceCauseOf(FailureReason.SpaceIncomplete))
        val locked = PendingFailure(1, Failure(FailureReason.SpaceLocked, "x"))
        assertFalse(isCauseResolved(locked, SpaceUsability.LockedNeedsUnlock))
        assertTrue(isCauseResolved(locked, SpaceUsability.Usable))
        val unknown = PendingFailure(2, Failure(FailureReason.SpaceStateUnknown, "x"))
        assertTrue(isCauseResolved(unknown, SpaceUsability.Suspended))
        // A failure about another user (a shortcut to a deleted space) is not answered by this space.
        val staleShortcut = PendingFailure(4, Failure(FailureReason.SpaceMissing, "shortcut.launch", targetUser = 30))
        assertFalse(isCauseResolved(staleShortcut, SpaceUsability.Usable, dualUserId = 20))
        assertTrue(isCauseResolved(PendingFailure(5, Failure(FailureReason.SpacePaused, "x", targetUser = 20)),
            SpaceUsability.Usable, dualUserId = 20))
        // Generic reasons are never auto-dismissed.
        assertFalse(isCauseResolved(PendingFailure(3, Failure(FailureReason.Unexpected, "x")), SpaceUsability.Usable))
    }

    @Test fun everyInAppActionIsAShellAction() {
        val shell = setOf(
            FailureAction.CreateSpace, FailureAction.ResumeSpace, FailureAction.UnlockSpace, FailureAction.ReconnectSpace,
            FailureAction.RepairSpace, FailureAction.OpenSpaceSettings, FailureAction.ExportDiagnostics, FailureAction.OpenShizuku,
            FailureAction.OpenInstallEntry, FailureAction.AllowUnknownSources, FailureAction.ChangeCloneMode,
            // The deletion plan: the shell opens the Settings space section, which plans before confirming.
            FailureAction.DeleteSpace,
        )
        assertEquals(shell, SHELL_ACTIONS)
    }

    @Test fun visibleHostGetsTheCardAndNoToastOrShellStart() {
        FailureCenter.markHostVisible()
        val carrier = FakeCarrier()
        val failure = item(FailureReason.SpacePaused)
        assertEquals(FailureCarrierKind.Card, FailureCenter.deliver(failure, carrier))
        assertEquals(listOf(failure), FailureCenter.pending.value)
        assertEquals(0, carrier.shellStartsRequested)
        assertTrue(carrier.toasts.isEmpty())
    }

    @Test fun pausedSpaceFromAForegroundHostlessCallerIsHandedToTheShellOnce() {
        val carrier = FakeCarrier()
        val failure = item(FailureReason.SpacePaused)    // default action: ResumeSpace
        assertEquals(FailureCarrierKind.Handoff, FailureCenter.deliver(failure, carrier))
        assertEquals(listOf(failure), FailureCenter.pending.value)
        assertEquals(1, carrier.shellStartsRequested)
        assertTrue(carrier.toasts.isEmpty())
    }

    @Test fun aShellThatCannotBeStartedFallsBackToTheToastWithoutLeavingTheFailureQueued() {
        val carrier = FakeCarrier(shellStarts = false)
        val failure = item(FailureReason.SpaceLocked)
        assertEquals(FailureCarrierKind.Toast, FailureCenter.deliver(failure, carrier))
        assertTrue(FailureCenter.pending.value.isEmpty())
        assertEquals(listOf(failure.id), carrier.toasts)
    }

    @Test fun nonActionableFailuresKeepTheToast() {
        val carrier = FakeCarrier()
        assertEquals(FailureCarrierKind.Toast, FailureCenter.deliver(item(FailureReason.AppNoLauncherEntry), carrier))
        assertEquals(FailureCarrierKind.Toast, FailureCenter.deliver(item(FailureReason.SpacePaused, FailureAction.None), carrier))
        assertEquals(0, carrier.shellStartsRequested)
        assertEquals(2, carrier.toasts.size)
        assertTrue(FailureCenter.pending.value.isEmpty())
    }

    @Test fun theDualSpaceProcessAndBackgroundCallersKeepTheToast() {
        val dual = FakeCarrier(mainUser = false)
        assertEquals(FailureCarrierKind.Toast, FailureCenter.deliver(item(FailureReason.SpaceDisconnected), dual))
        val receiver = FakeCarrier(foregroundCaller = false)
        assertEquals(FailureCarrierKind.Toast, FailureCenter.deliver(item(FailureReason.SpaceMissing), receiver))
        assertEquals(0, dual.shellStartsRequested + receiver.shellStartsRequested)
    }

    @Test fun handoffsKeepTheQueueLimit() {
        val carrier = FakeCarrier()
        val items = (1..MAX_PENDING_FAILURES + 2).map { item(FailureReason.SpacePaused) }
        items.forEach { FailureCenter.deliver(it, carrier) }
        assertEquals(items.takeLast(MAX_PENDING_FAILURES), FailureCenter.pending.value)
    }

    // U15: a card's retry runs on its owner; it leaves the card when the owner ends.
    @Test fun retryLeavesTheCardWhenItsOwnerEnds() {
        FailureCenter.markHostVisible()
        val owner = kotlinx.coroutines.Job()
        var runs = 0
        FailureCenter.deliverOwned(item(FailureReason.UpdateCheckFailed), FailureRetry(owner) { runs++ }, FakeCarrier())
        val shown = FailureCenter.pending.value.single()
        assertTrue("offered while the owner lives", shown.retry != null)
        owner.cancel()
        assertEquals(null, FailureCenter.pending.value.single().retry)
        assertEquals(0, runs)
    }

    @Test fun retryOfAnOwnerAlreadyEndedIsNeverOffered() {
        FailureCenter.markHostVisible()
        val owner = kotlinx.coroutines.Job().apply { cancel() }
        FailureCenter.deliverOwned(item(FailureReason.UpdateCheckFailed), FailureRetry(owner) {}, FakeCarrier())
        assertEquals(null, FailureCenter.pending.value.single().retry)
    }
}
