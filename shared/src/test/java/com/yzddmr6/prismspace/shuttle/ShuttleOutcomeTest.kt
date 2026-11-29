package com.yzddmr6.prismspace.shuttle

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShuttleOutcomeTest {

    @Test fun availableTargetPassesTheGate() =
        assertEquals(null, availabilityFailureReason(isCurrent = false, running = true, quiet = false, unlocked = true))

    @Test fun gateNamesTheBoundaryItHit() {
        assertEquals(FailureReason.SpacePaused, availabilityFailureReason(isCurrent = false, running = true, quiet = true, unlocked = true))
        assertEquals(FailureReason.SpacePaused, availabilityFailureReason(isCurrent = false, running = false, quiet = false, unlocked = true))
        assertEquals(FailureReason.SpaceLocked, availabilityFailureReason(isCurrent = false, running = true, quiet = false, unlocked = false))
        assertEquals(FailureReason.SpacePaused, availabilityFailureReason(isCurrent = false, running = false, quiet = true, unlocked = false))
    }

    @Test fun currentUserIsNeverGated() =
        assertEquals(null, availabilityFailureReason(isCurrent = true, running = false, quiet = true, unlocked = false))

    @Test fun securityExceptionWithoutGrantIsPermissionDenied() {
        val cause = classifyShuttleNotReadyCause(SecurityException("Permission Denial"), permissionGranted = false)
        assertEquals(ShuttleNotReadyCause.PermissionDenied, cause)
    }

    @Test fun unknownAuthorityIsClassifiedSeparately() {
        val cause = classifyShuttleNotReadyCause(
            IllegalArgumentException("Unknown authority 10@com.yzddmr6.prismspace.shuttle"),
            permissionGranted = true,
        )
        assertEquals(ShuttleNotReadyCause.UnknownAuthority, cause)
    }

    @Test fun protocolIllegalArgumentIsNotMisclassifiedAsRepairable() {
        val cause = classifyShuttleNotReadyCause(IllegalArgumentException("bad call"), permissionGranted = true)
        assertEquals(null, cause)
    }

    @Test fun boundedOutcomeKeepsLegitimateNullDistinctFromTimeout() {
        val value = runBoundedOutcome(2_000L, "op", 10) { ShuttleOutcome.Value<String>(null) }
        assertTrue(value is ShuttleOutcome.Value)
        assertEquals(null, (value as ShuttleOutcome.Value).value)

        val timeout = runBoundedOutcome(100L, "op", 10) {
            Thread.sleep(1_000L)
            ShuttleOutcome.Value("late")
        }
        val failure = (timeout as ShuttleOutcome.Failed).failure
        assertEquals(FailureReason.SpaceNotResponding, failure.reason)
        assertEquals("op", failure.operation)
        assertEquals(10, failure.targetUser)
    }

    @Test fun boundedOutcomeCrashIsUnexpectedWithEvidence() {
        val crashed = runBoundedOutcome<String>(2_000L, "op", 10) { throw IllegalStateException("boom") }
        val failure = (crashed as ShuttleOutcome.Failed).failure
        assertEquals(FailureReason.Unexpected, failure.reason)
        assertTrue(failure.detail!!.startsWith("java.lang.IllegalStateException: boom"))
    }

    @Test fun onlyServedOrTransportFailuresOfAnAvailableProfileAreTransient() {
        fun health(ping: ShuttleOutcome<Boolean>, running: Boolean = true) =
            ShuttleHealth(10, running, quietMode = false, unlocked = true, forwardGrant = true, backwardGrant = true, ping = ping)
        fun failed(reason: FailureReason, notReady: ShuttleNotReadyCause? = null) =
            ShuttleOutcome.Failed(Failure(reason, "profile.ping"), notReady)

        assertTrue(health(failed(FailureReason.SpaceNotResponding)).isTransientBridgeFailure())
        assertTrue(health(failed(FailureReason.Unexpected)).isTransientBridgeFailure())
        assertFalse(health(failed(FailureReason.SpaceDisconnected, ShuttleNotReadyCause.PermissionDenied)).isTransientBridgeFailure())
        assertFalse(health(failed(FailureReason.SpaceLocked)).isTransientBridgeFailure())
        assertFalse(health(failed(FailureReason.Unexpected), running = false).isTransientBridgeFailure())
        assertFalse(health(ShuttleOutcome.Value(true)).isTransientBridgeFailure())
    }

    @Test fun healthDiagnosticIncludesRawPermissionChecks() {
        val line = ShuttleHealth(
            profileId = 10,
            running = true,
            quietMode = false,
            unlocked = true,
            forwardGrant = false,
            backwardGrant = true,
            ping = ShuttleOutcome.Failed(Failure(FailureReason.SpaceDisconnected, "profile.ping"), ShuttleNotReadyCause.PermissionDenied),
            forwardGrantCheck = -1,
            backwardGrantCheck = 0,
        ).diagnosticLine()

        assertTrue(line.contains("forwardGrantCheck=-1"))
        assertTrue(line.contains("backwardGrantCheck=0"))
        assertTrue(line.contains("ping=failed:space_disconnected:PermissionDenied"))
    }

    @Test fun healthDiagnosticIncludesPackageState() {
        val line = ShuttleHealth(
            profileId = 10,
            running = true,
            quietMode = false,
            unlocked = true,
            forwardGrant = true,
            backwardGrant = true,
            ping = ShuttleOutcome.Failed(Failure(FailureReason.SpaceDisconnected, "profile.ping"), ShuttleNotReadyCause.UnknownAuthority),
            packageEnabled = true,
            packageSuspended = false,
        ).diagnosticLine()
        assertTrue(line.contains("pkgEnabled=true"))
        assertTrue(line.contains("pkgSuspended=false"))

        val unknown = ShuttleHealth(
            profileId = 10,
            running = true,
            quietMode = false,
            unlocked = true,
            forwardGrant = true,
            backwardGrant = true,
            ping = ShuttleOutcome.Failed(Failure(FailureReason.SpaceNotResponding, "profile.ping")),
        ).diagnosticLine()
        assertTrue(unknown.contains("pkgEnabled=-"))
        assertTrue(unknown.contains("pkgSuspended=-"))
    }
}
