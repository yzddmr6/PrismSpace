package com.yzddmr6.prismspace.controller

import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import org.junit.Assert.assertEquals
import org.junit.Test

class CloneDispatchTest {

    private fun plan(system: Boolean, mode: PrismMode,
                     shizukuReady: Boolean = true,
                     rootReady: Boolean = false) =
        planCloneRoute(system, mode, CloneRuntimeReadiness(shizukuReady, rootReady))

    private fun route(system: Boolean, mode: PrismMode,
                      shizukuReady: Boolean = true,
                      rootReady: Boolean = false) =
        plan(system, mode, shizukuReady, rootReady).route

    @Test fun systemAppIsEnabledThroughPolicyInEveryMode() {
        assertEquals(CloneRoute.SYSTEM_ENABLE, route(system = true, mode = PrismMode.Normal))
        assertEquals(CloneRoute.SYSTEM_ENABLE, route(system = true, mode = PrismMode.Root, rootReady = true))
    }

    @Test fun systemEnableWinsOverShizukuAndInProfile() {
        assertEquals(CloneRoute.SYSTEM_ENABLE,
            route(system = true, mode = PrismMode.Shizuku, shizukuReady = true))
    }

    @Test fun rootWhenModeRootAndGranted() {
        assertEquals(CloneRoute.ROOT,
            route(system = false, mode = PrismMode.Root, rootReady = true))
    }

    @Test fun shizukuWhenModeShizukuAndGrantedAndNotSystem() {
        assertEquals(CloneRoute.SHIZUKU,
            route(system = false, mode = PrismMode.Shizuku, shizukuReady = true))
    }

    @Test fun fileSyncWhenShizukuModeButNotGranted() {
        // A chosen-but-unavailable privileged mode degrades to the manual file-sync path.
        assertEquals(CloneRoute.FILE_SYNC,
            route(system = false, mode = PrismMode.Shizuku, shizukuReady = false))
        assertEquals(CloneRoute.SHIZUKU,
            plan(system = false, mode = PrismMode.Shizuku, shizukuReady = false).requestedEnhancedRoute)
    }

    @Test fun normalModeMapsToFileSync() {
        assertEquals(CloneRoute.FILE_SYNC,
            route(system = false, mode = PrismMode.Normal))
        assertEquals(null, plan(system = false, mode = PrismMode.Normal, rootReady = true).requestedEnhancedRoute)
    }

    @Test fun staleRootPreferenceFallsBackToNormalPreparation() {
        val plan = plan(system = false, mode = PrismMode.Root, rootReady = false)
        assertEquals(CloneRoute.FILE_SYNC, plan.route)
        assertEquals(CloneRoute.ROOT, plan.requestedEnhancedRoute)
        assertEquals(true, plan.usedNormalFallback)
    }
}
