package com.yzddmr6.prismspace.prism.compose

import com.yzddmr6.prismspace.controller.PrivilegedCloneReply
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.CreateSpaceResult
import com.yzddmr6.prismspace.prism.compose.vm.createSpaceFailure
import com.yzddmr6.prismspace.space.SpaceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** design D5: every creation result maps onto the catalogue; no free-text reason survives. */
class ProvisioningFailureTest {

    @Test fun successHasNoFailure() = assertNull(createSpaceFailure(CreateSpaceResult.Success(22)))

    @Test fun slotTakenByAnotherProfileIsNotADeviceLimit() {
        assertEquals(FailureReason.WorkProfileSlotOccupied, createSpaceFailure(CreateSpaceResult.ManagedProfileLimitReached)?.reason)
        assertEquals(
            FailureReason.WorkProfileSlotOccupied,
            createSpaceFailure(CreateSpaceResult.BlockedByState(SpaceState.OrphanProfile(30)))?.reason,
        )
    }

    @Test fun otherResultsMapToTheirReasons() {
        assertEquals(FailureReason.UserLimitReached, createSpaceFailure(CreateSpaceResult.CapReached(4))?.reason)
        assertEquals("max users=4", createSpaceFailure(CreateSpaceResult.CapReached(4))?.detail)
        assertEquals(FailureReason.SpaceStateUnknown, createSpaceFailure(CreateSpaceResult.StateRefreshFailed)?.reason)
        assertEquals(FailureReason.SpaceAlreadyExists, createSpaceFailure(CreateSpaceResult.BlockedByState(SpaceState.Healthy(22)))?.reason)
        // Converging past the cap is progress, not a failure (verdicts: timeout is not a negative verdict).
        assertNull(createSpaceFailure(CreateSpaceResult.ConvergencePending(22)))
    }

    @Test fun aFailedTransactionKeepsTheReasonItsFailurePointGave() {
        val failed = CreateSpaceResult.Failed(FailureReason.ProvisioningRefusedBySystem, "pm create: Error", analyticsPhase = 1)
        val failure = createSpaceFailure(failed)!!
        assertEquals(FailureReason.ProvisioningRefusedBySystem, failure.reason)
        assertEquals("pm create: Error", failure.detail)
    }

    @Test fun shizukuCloneReplyNamesWhatHappened() {
        assertEquals(FailureReason.ShizukuNoResponse, PrivilegedCloneReply(-1, "Timeout", "service_timeout", noResponse = true).failure("p", 10).reason)
        assertEquals(FailureReason.InstallRejectedBySystem, PrivilegedCloneReply(0, null, "not verified").failure("p", 10).reason)
        assertEquals(FailureReason.Unexpected, PrivilegedCloneReply(-1, "java.lang.SecurityException", "denied").failure("p", 10).reason)
    }
}
