package com.yzddmr6.prismspace.controller

import com.yzddmr6.prismspace.prism.compose.space.ChannelSource
import com.yzddmr6.prismspace.prism.compose.space.FakePrivilegedDevice
import com.yzddmr6.prismspace.prism.compose.space.FakePrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.prism.compose.vm.RootReadiness
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloneDispatchTest {

    private val suReady = PrivilegedResolution.Ready(FakePrivilegedShell(PrivilegedTransport.SU))
    private val shizukuReady = PrivilegedResolution.Ready(FakePrivilegedShell(PrivilegedTransport.SHIZUKU))
    private val rootDenied = PrivilegedResolution.Unavailable(PrivilegedResolution.Unavailable.Reason.RootDenied)
    private val shizukuDenied = PrivilegedResolution.Unavailable(PrivilegedResolution.Unavailable.Reason.ShizukuNotAuthorized)

    private fun plan(system: Boolean, mode: PrismMode,
                     resolution: PrivilegedResolution = PrivilegedResolution.NotApplicable) =
        planCloneRoute(system, mode, cloneReadiness(resolution))

    private fun route(system: Boolean, mode: PrismMode,
                      resolution: PrivilegedResolution = PrivilegedResolution.NotApplicable) =
        plan(system, mode, resolution).route

    @Test fun readinessComesOnlyFromTheResolvedChannel() {
        assertEquals(CloneRuntimeReadiness(shizukuReady = false, rootReady = true), cloneReadiness(suReady))
        assertEquals(CloneRuntimeReadiness(shizukuReady = true, rootReady = false), cloneReadiness(shizukuReady))
        assertEquals(CloneRuntimeReadiness(shizukuReady = false, rootReady = false), cloneReadiness(rootDenied))
        assertEquals(CloneRuntimeReadiness(shizukuReady = false, rootReady = false), cloneReadiness(PrivilegedResolution.NotApplicable))
    }

    @Test fun systemAppIsEnabledThroughPolicyInEveryMode() {
        assertEquals(CloneRoute.SYSTEM_ENABLE, route(system = true, mode = PrismMode.Normal))
        assertEquals(CloneRoute.SYSTEM_ENABLE, route(system = true, mode = PrismMode.Root, resolution = suReady))
    }

    @Test fun systemEnableWinsOverShizukuAndInProfile() {
        assertEquals(CloneRoute.SYSTEM_ENABLE,
            route(system = true, mode = PrismMode.Shizuku, resolution = shizukuReady))
    }

    @Test fun rootWhenModeRootAndGranted() {
        assertEquals(CloneRoute.ROOT,
            route(system = false, mode = PrismMode.Root, resolution = suReady))
    }

    @Test fun shizukuWhenModeShizukuAndGrantedAndNotSystem() {
        assertEquals(CloneRoute.SHIZUKU,
            route(system = false, mode = PrismMode.Shizuku, resolution = shizukuReady))
    }

    @Test fun fileSyncWhenShizukuModeButNotGranted() {
        // A chosen-but-unavailable privileged mode degrades to the manual file-sync path.
        assertEquals(CloneRoute.FILE_SYNC,
            route(system = false, mode = PrismMode.Shizuku, resolution = shizukuDenied))
        assertEquals(CloneRoute.SHIZUKU,
            plan(system = false, mode = PrismMode.Shizuku, resolution = shizukuDenied).requestedEnhancedRoute)
    }

    @Test fun normalModeMapsToFileSync() {
        assertEquals(CloneRoute.FILE_SYNC,
            route(system = false, mode = PrismMode.Normal))
        assertEquals(null, plan(system = false, mode = PrismMode.Normal, resolution = suReady).requestedEnhancedRoute)
    }

    @Test fun deniedRootFallsBackToNormalPreparationAndSaysSo() {
        val plan = plan(system = false, mode = PrismMode.Root, resolution = rootDenied)
        assertEquals(CloneRoute.FILE_SYNC, plan.route)
        assertEquals(CloneRoute.ROOT, plan.requestedEnhancedRoute)
        assertEquals(true, plan.usedNormalFallback)
    }

    @Test fun rootModeWithUnknownReadinessClonesThroughRootOnceResolved() = runBlocking {
        // Freshly started process: the rendering cache says Unknown; the confirmed clone resolves live.
        val device = FakePrivilegedDevice(PrismMode.Root, shizukuAuthorized = true)
        assertEquals(RootReadiness.Unknown, device.capabilities.runtimeSnapshot().rootReadiness)

        val resolution = device.executor().resolve(ChannelSource.SelectedMode)
        val plan = plan(system = false, mode = PrismMode.Root, resolution = resolution)

        assertEquals(CloneRoute.ROOT, plan.route)
        assertFalse(plan.usedNormalFallback)
        // Root selected while Shizuku is also authorized: the channel is su, Shizuku is never consulted.
        assertTrue(device.shizukuShells.isEmpty())
        assertEquals(0, device.shizukuChecks)
    }
}
