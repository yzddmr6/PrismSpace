package com.yzddmr6.prismspace.engine

import com.yzddmr6.prismspace.failure.FailureReason
import org.junit.Assert.assertEquals
import org.junit.Test

class PrismManagerTest {

    @Test fun `launch readiness requires installation`() {
        assertEquals("not_installed", launchReadinessReason(installed = false, hidden = false, suspended = false))
    }

    @Test fun `launch readiness rejects either freeze mechanism`() {
        assertEquals("still_hidden", launchReadinessReason(installed = true, hidden = true, suspended = false))
        assertEquals("still_suspended", launchReadinessReason(installed = true, hidden = false, suspended = true))
    }

    @Test fun `launch readiness is empty only when app can launch`() {
        assertEquals("", launchReadinessReason(installed = true, hidden = false, suspended = false))
    }

    @Test fun `a system refusal of the direct route lets the next route try`() {
        val result = directLaunchFailure(SecurityException("Cannot retrieve activities for unrelated profile 10"), "pkg", 10)
        assertEquals(FailureReason.LaunchDeniedBySystem, result.failure.reason)
        assertEquals(true, result.next)
        assertEquals(10, result.failure.targetUser)
        assertEquals(false, result.failure.recorded)
    }

    @Test fun `any other direct failure ends the ladder`() {
        val result = directLaunchFailure(IllegalStateException("boom"), "pkg", 10)
        assertEquals(FailureReason.LaunchFailed, result.failure.reason)
        assertEquals(false, result.next)
        assertEquals(FailureReason.AppNoLauncherEntry, directLaunchNoEntry("pkg", 10).failure.reason)
        assertEquals(false, directLaunchNoEntry("pkg", 10).next)
    }

    @Test fun `launch readiness codes are catalogue failures`() {
        assertEquals(null, launchReadinessFailure("", "pkg", 10))
        assertEquals(FailureReason.AppMissing, launchReadinessFailure("not_installed", "pkg", 10)?.reason)
        assertEquals(FailureReason.AppFrozenByOther, launchReadinessFailure("still_suspended", "pkg", 10)?.reason)
        assertEquals(FailureReason.LaunchFailed, launchReadinessFailure("still_hidden", "pkg", 10)?.reason)
    }

    @Test fun `the launch relay filter forwards from the main space into the dual space`() {
        assertEquals(android.app.admin.DevicePolicyManager.FLAG_MANAGED_CAN_ACCESS_PARENT, CrossProfile.LAUNCH_RELAY_DIRECTION)
        assertEquals("com.yzddmr6.prismspace.action.LAUNCH_RELAY", CrossProfile.ACTION_LAUNCH_RELAY)
    }
}
