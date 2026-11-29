package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution.Unavailable.Reason
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.prism.compose.vm.RootReadiness
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The deletion ladder (design D10), one test per row of the former route table (privileged-executor
 * D3): self → privileged → bridge, the same decision expressed with runLadder.
 */
class SpaceDeletionRouteTest {

    private fun facts(current: Int = 0, owned: Boolean = true, healthy: Boolean = true) =
        SpaceDeletionFacts(currentUserId = current, targetUserId = 22, ownedByPrism = owned, bridgeHealthy = healthy)

    private val su = PrivilegedResolution.Ready(FakePrivilegedShell(PrivilegedTransport.SU))
    private val shizuku = PrivilegedResolution.Ready(FakePrivilegedShell(PrivilegedTransport.SHIZUKU))

    /** Records which route ran and whether the channel was resolved. */
    private class Probe(private val resolution: suspend () -> PrivilegedResolution) {
        val ran = ArrayList<String>()
        var resolved = 0
        val logs = ArrayList<String>()
        val routes = DeletionRoutes(
            resolve = { resolved++; resolution() },
            self = { ran += "self"; DeleteSpaceResult.Success },
            privileged = { shell -> ran += "privileged:${shell.transport}"; DeleteSpaceResult.Success },
            bridge = { ran += "bridge"; DeleteSpaceResult.Success },
        )
        fun run(facts: SpaceDeletionFacts) = runBlocking { deleteSpace(facts, routes) { logs += it } }
    }

    private fun refusal(result: DeleteSpaceResult): FailureReason {
        val failed = result as DeleteSpaceResult.Failed
        assertTrue("every refusal hands over to system settings", failed.routeToSystemRemoval)
        return failed.failure.reason
    }

    @Test fun `deleting the current profile is self deletion and resolves no channel`() {
        val probe = Probe { su }
        assertEquals(DeleteSpaceResult.Success, probe.run(facts(current = 22)))
        assertEquals(listOf("self"), probe.ran)
        assertEquals(0, probe.resolved)
    }

    @Test fun `unconfirmed ownership refuses before any channel is resolved`() {
        for (healthy in listOf(true, false)) {
            val probe = Probe { su }
            assertEquals(FailureReason.DeleteNeedsSystemSettings, refusal(probe.run(facts(owned = false, healthy = healthy))))
            assertEquals(emptyList<String>(), probe.ran)
            assertEquals(0, probe.resolved)
        }
    }

    @Test fun `a ready channel deletes through the privileged transaction, Root or Shizuku alike`() {
        for (healthy in listOf(true, false)) {
            for (ready in listOf(su, shizuku)) {
                val probe = Probe { ready }
                assertEquals(DeleteSpaceResult.Success, probe.run(facts(healthy = healthy)))
                assertEquals(listOf("privileged:${ready.shell.transport}"), probe.ran)
                assertEquals(1, probe.resolved)
            }
        }
    }

    @Test fun `an unavailable channel uses the healthy bridge`() {
        for (reason in Reason.values()) {
            val probe = Probe { PrivilegedResolution.Unavailable(reason) }
            assertEquals(DeleteSpaceResult.Success, probe.run(facts()))
            assertEquals(listOf("bridge"), probe.ran)
        }
    }

    @Test fun `an unavailable channel with the bridge down refuses with the privilege reason`() {
        val expected = mapOf(
            Reason.RootDenied to FailureReason.RootDenied,
            Reason.ShizukuNotRunning to FailureReason.ShizukuNotRunning,
            Reason.ShizukuNotAuthorized to FailureReason.ShizukuNotAuthorized,
        )
        for (reason in Reason.values()) {
            val probe = Probe { PrivilegedResolution.Unavailable(reason) }
            assertEquals(expected.getValue(reason), refusal(probe.run(facts(healthy = false))))
            assertEquals(emptyList<String>(), probe.ran)
        }
    }

    @Test fun `normal mode uses the healthy bridge and otherwise refuses as disconnected`() {
        val healthy = Probe { PrivilegedResolution.NotApplicable }
        assertEquals(DeleteSpaceResult.Success, healthy.run(facts()))
        assertEquals(listOf("bridge"), healthy.ran)

        val down = Probe { PrivilegedResolution.NotApplicable }
        assertEquals(FailureReason.SpaceDisconnected, refusal(down.run(facts(healthy = false))))
        assertEquals(emptyList<String>(), down.ran)
    }

    @Test fun `a route that ran keeps its own result and nothing is retried elsewhere`() {
        val failed = DeleteSpaceResult.Failed(
            com.yzddmr6.prismspace.failure.Failure(FailureReason.DeleteNeedsSystemSettings, "space.delete", "pm remove"),
            routeToSystemRemoval = false,
        )
        val ran = ArrayList<String>()
        val routes = DeletionRoutes(
            resolve = { su },
            self = { DeleteSpaceResult.Success },
            privileged = { ran += "privileged"; failed },
            bridge = { ran += "bridge"; DeleteSpaceResult.Success },
        )
        assertEquals(failed, runBlocking { deleteSpace(facts(), routes) {} })
        assertEquals(listOf("privileged"), ran)
    }

    @Test fun `the ladder logs exactly one line naming every route it tried`() {
        val probe = Probe { PrivilegedResolution.Unavailable(Reason.RootDenied) }
        probe.run(facts())
        assertEquals(
            listOf("op=space.delete route=bridge tried=[self:skip(other_user),privileged:fail(root_denied),bridge:ok]"),
            probe.logs,
        )
    }

    @Test fun `root mode with unknown readiness deletes a disconnected space through su once resolved`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Root)
        assertEquals(RootReadiness.Unknown, device.capabilities.runtimeSnapshot().rootReadiness)
        val executor = device.executor()
        val probe = Probe { executor.resolve(ChannelSource.SelectedMode) }

        probe.run(facts(healthy = false))

        assertEquals(listOf("privileged:SU"), probe.ran)
    }

    @Test fun `shizuku mode deletes a disconnected space through shizuku`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Shizuku, shizukuAuthorized = true)
        val executor = device.executor()
        val probe = Probe { executor.resolve(ChannelSource.SelectedMode) }

        probe.run(facts(healthy = false))

        assertEquals(listOf("privileged:SHIZUKU"), probe.ran)
        assertTrue(device.suShells.isEmpty())
    }
}
