package com.yzddmr6.prismspace.prism.failure

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
        fun choose(visible: Boolean = false, attached: Boolean = false, action: FailureAction = FailureAction.ResumeSpace,
                   main: Boolean = true, foreground: Boolean = true) = chooseFailureCarrier(visible, attached, action, main, foreground)
        assertEquals(FailureCarrierKind.Card, choose(visible = true, attached = true))
        assertEquals(FailureCarrierKind.Card, choose(visible = true, attached = true, action = FailureAction.None, main = false, foreground = false))
        assertEquals(FailureCarrierKind.Handoff, choose())
        assertEquals(FailureCarrierKind.Handoff, choose(attached = true))
        assertEquals(FailureCarrierKind.Toast, choose(action = FailureAction.None))
        assertEquals(FailureCarrierKind.Toast, choose(action = FailureAction.Retry))
        assertEquals(FailureCarrierKind.Toast, choose(action = FailureAction.OpenSystemProfileSettings))
        assertEquals(FailureCarrierKind.Toast, choose(main = false))
        assertEquals(FailureCarrierKind.Toast, choose(foreground = false))
        // A host kept in the background still holds non-handoff failures for when the user returns.
        assertEquals(FailureCarrierKind.Card, choose(attached = true, foreground = false))
        assertEquals(FailureCarrierKind.Card, choose(attached = true, action = FailureAction.None))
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
        FailureCenter.attachHost(); FailureCenter.markHostVisible()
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
}
