package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.prism.compose.vm.RootReadiness
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution.Unavailable.Reason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegedExecutorTest {

    // selectTransport: every row of the spec table -------------------------------------------

    @Test fun `selected mode decides the channel and Normal uses none`() {
        assertEquals(PrivilegedTransport.SU, selectTransport(PrismMode.Root, ChannelSource.SelectedMode))
        assertEquals(PrivilegedTransport.SHIZUKU, selectTransport(PrismMode.Shizuku, ChannelSource.SelectedMode))
        assertEquals(null, selectTransport(PrismMode.Normal, ChannelSource.SelectedMode))
    }

    @Test fun `a button that names its channel wins over every selected mode`() {
        for (mode in PrismMode.values()) {
            for (transport in PrivilegedTransport.values()) {
                assertEquals(transport, selectTransport(mode, ChannelSource.Button(transport)))
            }
        }
    }

    // probeRoot: the single Root criterion ----------------------------------------------------

    @Test fun `root needs uid 0 in the id output`() {
        assertFalse(probeRoot(FakePrivilegedShell(PrivilegedTransport.SU, output = null)))
        assertFalse(probeRoot(FakePrivilegedShell(PrivilegedTransport.SU, output = emptyList())))
        assertFalse(probeRoot(FakePrivilegedShell(PrivilegedTransport.SU, output = listOf("uid=2000(shell) gid=2000(shell)"))))
        assertTrue(probeRoot(FakePrivilegedShell(PrivilegedTransport.SU, output = listOf("uid=0(root) gid=0(root) context=u:r:magisk:s0"))))
    }

    // resolve ---------------------------------------------------------------------------------

    @Test fun `normal mode touches no privileged channel even when Shizuku and su are both available`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Normal, shizukuAuthorized = true)

        assertEquals(PrivilegedResolution.NotApplicable, device.executor().resolve(ChannelSource.SelectedMode))
        assertEquals(0, device.privilegedTouches)
    }

    @Test fun `root mode with unknown readiness probes su live and marks it ready`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Root, shizukuAuthorized = true)
        assertEquals(RootReadiness.Unknown, device.capabilities.runtimeSnapshot().rootReadiness)

        val resolution = device.executor().resolve(ChannelSource.SelectedMode)

        assertEquals(PrivilegedTransport.SU, (resolution as PrivilegedResolution.Ready).shell.transport)
        assertEquals(listOf("id"), device.suShells.single().commands)
        assertEquals(0, device.shizukuChecks)   // Shizuku being authorized is irrelevant in Root mode
        assertTrue(device.capabilities.runtimeSnapshot().rootReadiness is RootReadiness.ReadyUntil)
    }

    @Test fun `su without uid 0 is denied and never falls back to Shizuku`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Root, suOutput = listOf("uid=2000(shell)"), shizukuAuthorized = true)

        assertEquals(
            PrivilegedResolution.Unavailable(Reason.RootDenied),
            device.executor().resolve(ChannelSource.SelectedMode),
        )
        assertEquals(0, device.shizukuChecks + device.shizukuShells.size + device.permissionRequests)
        assertEquals(RootReadiness.Unavailable, device.capabilities.runtimeSnapshot().rootReadiness)
    }

    @Test fun `shizuku mode reports a stopped service without asking for permission`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Shizuku, shizukuRunning = false)

        assertEquals(
            PrivilegedResolution.Unavailable(Reason.ShizukuNotRunning),
            device.executor().resolve(ChannelSource.SelectedMode),
        )
        assertEquals(0, device.permissionRequests)
        assertTrue(device.suShells.isEmpty())
    }

    @Test fun `unauthorized shizuku asks once and continues when granted`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Shizuku, shizukuAuthorized = false, grantOnRequest = true)

        val resolution = device.executor().resolve(ChannelSource.SelectedMode)

        assertEquals(PrivilegedTransport.SHIZUKU, (resolution as PrivilegedResolution.Ready).shell.transport)
        assertEquals(1, device.permissionRequests)
        assertTrue(device.suShells.isEmpty())
    }

    @Test fun `a refused shizuku permission is reported and su is not tried`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Shizuku, shizukuAuthorized = false, grantOnRequest = false)

        assertEquals(
            PrivilegedResolution.Unavailable(Reason.ShizukuNotAuthorized),
            device.executor().resolve(ChannelSource.SelectedMode),
        )
        assertTrue(device.suShells.isEmpty())
        assertFalse(device.capabilities.runtimeSnapshot().shizukuReady)
    }

    @Test fun `the root button resolves su even in normal mode and the shizuku button never probes su`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Normal)
        val executor = device.executor()

        assertEquals(
            PrivilegedTransport.SU,
            (executor.resolve(ChannelSource.Button(PrivilegedTransport.SU)) as PrivilegedResolution.Ready).shell.transport,
        )
        assertEquals(
            PrivilegedTransport.SHIZUKU,
            (executor.resolve(ChannelSource.Button(PrivilegedTransport.SHIZUKU)) as PrivilegedResolution.Ready).shell.transport,
        )
        assertEquals(1, device.suShells.size)
    }

    @Test fun `resolution runs on the io dispatcher, not on the caller's thread`() = runBlocking {
        val device = FakePrivilegedDevice(PrismMode.Root)
        device.executor().resolve(ChannelSource.SelectedMode)
        assertTrue(device.dispatches >= 1)
    }
}
