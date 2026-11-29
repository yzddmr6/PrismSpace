package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution.Unavailable.Reason
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.prism.compose.vm.RootReadiness
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The deletion ladder (space-lifecycle spec): bridge-self → privileged → inside the space → system
 * settings. It walks the same predicate as the plan; a route that removed nothing re-plans into the
 * next one, a route that sent a removal keeps its own result.
 */
class SpaceDeletionRouteTest {

    private fun target(
        category: SpaceCategory = SpaceCategory.Mine,
        state: SpaceState? = SpaceState.Healthy(25),
        entry: Boolean = true,
        scope: DeletionScope = DeletionScope.InScope,
    ) = KnownSpace(
        userId = 25, category = category, kind = UserKind.Managed, owner = OwnerFact.Package("com.yzddmr6.prismspace"),
        prismInstalled = true, parentIsCurrent = true, disabled = false, partial = false, visible = true,
        entryLaunchable = entry, state = state, scope = scope,
    )

    private val su = PrivilegedResolution.Ready(FakePrivilegedShell(PrivilegedTransport.SU))
    private val shizuku = PrivilegedResolution.Ready(FakePrivilegedShell(PrivilegedTransport.SHIZUKU))
    private val refused = RemovalRun.NotSent(Failure(FailureReason.DeleteNeedsSystemSettings, "space.delete", "refused=owner_mismatch"))

    private class Probe(
        private val resolution: suspend () -> PrivilegedResolution,
        private val bridgeRun: RemovalRun = RemovalRun.Removed,
        private val privilegedRun: RemovalRun = RemovalRun.Removed,
    ) {
        val ran = ArrayList<String>()
        var resolved = 0
        val logs = ArrayList<String>()
        val routes = DeletionRoutes(
            resolve = { resolved++; resolution() },
            bridge = { ran += "bridge"; bridgeRun },
            privileged = { shell -> ran += "privileged:${shell.transport}"; privilegedRun },
        )
        fun run(target: KnownSpace, mode: PrismMode) = runBlocking { deleteSpace(target, mode, routes) { logs += it } }
    }

    @Test fun `a healthy primary is deleted over the connection first, whatever the mode`() {
        for (mode in PrismMode.entries) {
            val probe = Probe({ su })
            assertEquals(DeletionOutcome.Deleted, probe.run(target(), mode))
            assertEquals(listOf("bridge"), probe.ran)
            assertEquals("no channel is resolved when route 1 applies", 0, probe.resolved)
        }
    }

    @Test fun `out of scope refuses before any route or channel`() {
        val probe = Probe({ su })
        val outcome = probe.run(target(scope = DeletionScope.OutOfScope), PrismMode.Root)
        assertTrue(outcome is DeletionOutcome.Failed)
        assertEquals(emptyList<String>(), probe.ran)
        assertEquals(0, probe.resolved)
    }

    @Test fun `shizuku mode deletes a paused space through the verified privileged removal`() {
        val probe = Probe({ shizuku })
        assertEquals(DeletionOutcome.Deleted, probe.run(target(state = SpaceState.Inactive(25)), PrismMode.Shizuku))
        assertEquals(listOf("privileged:SHIZUKU"), probe.ran)
        assertEquals(1, probe.resolved)
    }

    @Test fun `a leftover never uses route 1 and is cleaned through the privileged route`() {
        val probe = Probe({ su })
        assertEquals(DeletionOutcome.Deleted, probe.run(target(category = SpaceCategory.Leftover, state = null), PrismMode.Root))
        assertEquals(listOf("privileged:SU"), probe.ran)
    }

    @Test fun `normal mode with the connection down presents the in-space deletion without deleting`() {
        val probe = Probe({ PrivilegedResolution.NotApplicable })
        val outcome = probe.run(target(state = SpaceState.BridgeDown(25, SpaceBridgeCause.TimedOut)), PrismMode.Normal)
        assertEquals(DeletionOutcome.InsideSpace(previous = null), outcome)
        assertEquals(emptyList<String>(), probe.ran)
    }

    @Test fun `normal mode without a launchable entry ends at system settings`() {
        val probe = Probe({ PrivilegedResolution.NotApplicable })
        val outcome = probe.run(target(state = SpaceState.HalfProvisioned(25, false, false), entry = false), PrismMode.Normal)
        assertEquals(DeletionOutcome.SystemSettings(previous = null), outcome)
    }

    @Test fun `an unobtainable channel re-plans into the next route and keeps why`() {
        val expected = mapOf(
            Reason.RootDenied to FailureReason.RootDenied,
            Reason.ShizukuNotRunning to FailureReason.ShizukuNotRunning,
            Reason.ShizukuNotAuthorized to FailureReason.ShizukuNotAuthorized,
        )
        for (reason in Reason.entries) {
            val probe = Probe({ PrivilegedResolution.Unavailable(reason) })
            val outcome = probe.run(target(state = SpaceState.Locked(25)), PrismMode.Root)
            assertTrue(outcome is DeletionOutcome.InsideSpace)
            assertEquals(expected.getValue(reason), (outcome as DeletionOutcome.InsideSpace).previous?.reason)
            assertEquals(emptyList<String>(), probe.ran)
        }
    }

    @Test fun `a refusal by the in-shell verification re-plans and removes nothing`() {
        val probe = Probe({ su }, privilegedRun = refused)
        val outcome = probe.run(target(state = SpaceState.Inactive(25), entry = false), PrismMode.Root)
        assertEquals(DeletionOutcome.SystemSettings(refused.failure), outcome)
    }

    @Test fun `an unreachable connection falls through to the privileged route`() {
        val down = RemovalRun.NotSent(Failure(FailureReason.SpaceDisconnected, "space.delete"))
        val probe = Probe({ su }, bridgeRun = down)
        assertEquals(DeletionOutcome.Deleted, probe.run(target(), PrismMode.Root))
        assertEquals(listOf("bridge", "privileged:SU"), probe.ran)
    }

    @Test fun `a route that sent a removal keeps its own result and nothing is retried elsewhere`() {
        val sent = RemovalRun.SentFailed(Failure(FailureReason.DeleteNeedsSystemSettings, "space.delete", "removal not confirmed"))
        val probe = Probe({ su }, bridgeRun = sent)
        assertEquals(DeletionOutcome.Failed(sent.failure), probe.run(target(), PrismMode.Root))
        assertEquals(listOf("bridge"), probe.ran)
    }

    @Test fun `the ladder logs exactly one line naming every route it tried`() {
        val probe = Probe({ PrivilegedResolution.Unavailable(Reason.RootDenied) })
        probe.run(target(state = SpaceState.Inactive(25)), PrismMode.Root)
        assertEquals(
            listOf("op=space.delete route=inside tried=[bridge:skip(not_healthy_primary),privileged:fail(root_denied),inside:ok]"),
            probe.logs,
        )
    }

    @Test fun `root mode with unknown readiness resolves su live at confirmation`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Root)
        assertEquals(RootReadiness.Unknown, device.capabilities.runtimeSnapshot().rootReadiness)
        val executor = device.executor()
        val probe = Probe({ executor.resolve(ChannelSource.SelectedMode) })

        probe.run(target(state = SpaceState.BridgeDown(25, SpaceBridgeCause.Failed)), PrismMode.Root)

        assertEquals(listOf("privileged:SU"), probe.ran)
    }

    @Test fun `shizuku mode never touches su`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Shizuku, shizukuAuthorized = true)
        val executor = device.executor()
        val probe = Probe({ executor.resolve(ChannelSource.SelectedMode) })

        probe.run(target(state = SpaceState.BridgeDown(25, SpaceBridgeCause.Failed)), PrismMode.Shizuku)

        assertEquals(listOf("privileged:SHIZUKU"), probe.ran)
        assertTrue(device.suShells.isEmpty())
    }
}
