package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution.Unavailable.Reason
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.prism.compose.vm.RootReadiness
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** design D3, one assertion per row. */
class SpaceDeletionRouteTest {

    private fun facts(current: Int = 0, owned: Boolean = true, healthy: Boolean = true) =
        SpaceDeletionFacts(currentUserId = current, targetUserId = 22, ownedByPrism = owned, bridgeHealthy = healthy)

    private val su = PrivilegedResolution.Ready(FakePrivilegedShell(PrivilegedTransport.SU))
    private val shizuku = PrivilegedResolution.Ready(FakePrivilegedShell(PrivilegedTransport.SHIZUKU))

    @Test fun `deleting the current profile is self deletion and resolves no channel`() {
        assertEquals(SpaceDeletionRoute.Self, deletionRoute(facts(current = 22), su))
        assertFalse(deletionResolvesPrivilege(facts(current = 22)))
    }

    @Test fun `unconfirmed ownership refuses before any channel is resolved`() {
        assertEquals(
            SpaceDeletionRoute.Refuse(DeletionRefusal.OwnershipUnconfirmed),
            deletionRoute(facts(owned = false), su),
        )
        assertFalse(deletionResolvesPrivilege(facts(owned = false)))
        assertTrue(deletionResolvesPrivilege(facts(healthy = false)))
    }

    @Test fun `a ready channel deletes through the privileged transaction, Root or Shizuku alike`() {
        for (healthy in listOf(true, false)) {
            assertEquals(SpaceDeletionRoute.Privileged(su.shell), deletionRoute(facts(healthy = healthy), su))
            assertEquals(SpaceDeletionRoute.Privileged(shizuku.shell), deletionRoute(facts(healthy = healthy), shizuku))
        }
    }

    @Test fun `an unavailable channel uses the healthy bridge`() {
        for (reason in Reason.values()) {
            assertEquals(SpaceDeletionRoute.Bridge, deletionRoute(facts(), PrivilegedResolution.Unavailable(reason)))
        }
    }

    @Test fun `an unavailable channel with the bridge down refuses with the privilege reason`() {
        for (reason in Reason.values()) {
            assertEquals(
                SpaceDeletionRoute.Refuse(DeletionRefusal.PrivilegeUnavailable(reason)),
                deletionRoute(facts(healthy = false), PrivilegedResolution.Unavailable(reason)),
            )
        }
    }

    @Test fun `normal mode uses the healthy bridge and otherwise refuses as disconnected`() {
        assertEquals(SpaceDeletionRoute.Bridge, deletionRoute(facts(), PrivilegedResolution.NotApplicable))
        assertEquals(
            SpaceDeletionRoute.Refuse(DeletionRefusal.BridgeDisconnected),
            deletionRoute(facts(healthy = false), PrivilegedResolution.NotApplicable),
        )
    }

    @Test fun `refusal reasons stay distinguishable`() {
        val messages = listOf(
            DeletionRefusal.OwnershipUnconfirmed,
            DeletionRefusal.BridgeDisconnected,
            DeletionRefusal.PrivilegeUnavailable(Reason.RootDenied),
            DeletionRefusal.PrivilegeUnavailable(Reason.ShizukuNotRunning),
            DeletionRefusal.PrivilegeUnavailable(Reason.ShizukuNotAuthorized),
        ).map { it.message }
        assertEquals(messages.size, messages.toSet().size)
    }

    @Test fun `root mode with unknown readiness deletes a disconnected space through su once resolved`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Root)
        assertEquals(RootReadiness.Unknown, device.capabilities.runtimeSnapshot().rootReadiness)
        val disconnected = facts(healthy = false)

        val route = deletionRoute(disconnected, device.executor().resolve(ChannelSource.SelectedMode))

        assertEquals(PrivilegedTransport.SU, (route as SpaceDeletionRoute.Privileged).shell.transport)
    }

    @Test fun `shizuku mode deletes a disconnected space through shizuku`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Shizuku, shizukuAuthorized = true)

        val route = deletionRoute(facts(healthy = false), device.executor().resolve(ChannelSource.SelectedMode))

        assertEquals(PrivilegedTransport.SHIZUKU, (route as SpaceDeletionRoute.Privileged).shell.transport)
        assertTrue(device.suShells.isEmpty())
    }
}
