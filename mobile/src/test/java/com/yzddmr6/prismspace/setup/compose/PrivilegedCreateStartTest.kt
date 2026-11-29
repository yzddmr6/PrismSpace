package com.yzddmr6.prismspace.setup.compose

import com.yzddmr6.prismspace.prism.compose.space.ChannelSource
import com.yzddmr6.prismspace.prism.compose.space.CreateSpaceResult
import com.yzddmr6.prismspace.prism.compose.space.FakePrivilegedDevice
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The setup wizard's privileged create: space-state precheck first, channel resolution second. */
class PrivilegedCreateStartTest {

    private class CountingStart(state: SpaceState?) {
        val device = FakePrivilegedDevice(PrismMode.Normal, shizukuAuthorized = false)
        var resolves = 0
        private val executor = device.executor()
        private val preflightState = state

        fun run(transport: PrivilegedTransport) = runBlocking {
            startPrivilegedCreate(
                preflight = { preflightState },
                resolve = { resolves++; executor.resolve(ChannelSource.Button(transport)) },
            )
        }
    }

    @Test fun `a refusing precheck never asks the executor to resolve`() {
        val refusing = listOf(
            SpaceState.Healthy(22),
            SpaceState.OrphanProfile(22),
            SpaceState.HalfProvisioned(22, resumable = true),
            SpaceState.Locked(22),
            SpaceState.Inactive(22),
            SpaceState.Provisioning(22),
            SpaceState.BridgeDown(22, SpaceBridgeCause.values().first()),
        )
        for (state in refusing) {
            for (transport in PrivilegedTransport.values()) {
                val start = CountingStart(state)
                assertEquals(PrivilegedCreateStart.Refused(CreateSpaceResult.BlockedByState(state)), start.run(transport))
                assertEquals(0, start.resolves)
                assertEquals(0, start.device.privilegedTouches)   // no su probe, no Shizuku permission request
            }
        }
    }

    @Test fun `an unreadable space state refuses without resolving`() {
        val start = CountingStart(state = null)
        assertEquals(PrivilegedCreateStart.Refused(CreateSpaceResult.StateRefreshFailed), start.run(PrivilegedTransport.SU))
        assertEquals(0, start.resolves)
        assertEquals(0, start.device.privilegedTouches)
    }

    @Test fun `creation that may proceed resolves exactly the button's channel once`() {
        for (state in listOf(SpaceState.NoProfile, SpaceState.ForeignProfile(999))) {
            val root = CountingStart(state)
            val rootStart = root.run(PrivilegedTransport.SU) as PrivilegedCreateStart.Resolved
            assertEquals(PrivilegedTransport.SU, (rootStart.resolution as PrivilegedResolution.Ready).shell.transport)
            assertEquals(1, root.resolves)
            assertTrue(root.device.shizukuShells.isEmpty())

            val shizuku = CountingStart(state).apply { device.grantOnRequest = true }
            val shizukuStart = shizuku.run(PrivilegedTransport.SHIZUKU) as PrivilegedCreateStart.Resolved
            assertEquals(PrivilegedTransport.SHIZUKU, (shizukuStart.resolution as PrivilegedResolution.Ready).shell.transport)
            assertEquals(1, shizuku.device.permissionRequests)
            assertTrue(shizuku.device.suShells.isEmpty())
        }
    }
}
