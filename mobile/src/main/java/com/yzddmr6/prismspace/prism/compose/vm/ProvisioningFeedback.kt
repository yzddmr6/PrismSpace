package com.yzddmr6.prismspace.prism.compose.vm

import android.app.Activity
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.CreateSpaceResult
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.SpaceProvisioningEngine.CREATE_OPERATION
import com.yzddmr6.prismspace.prism.failure.FailureDialog
import com.yzddmr6.prismspace.space.SpaceState

/**
 * The catalogue failure of a creation result; null for success. The slot being taken by another
 * work profile (or a vendor app-twin feature) is said as such, never as "this device allows one
 * dual space".
 */
fun createSpaceFailure(result: CreateSpaceResult): Failure? = when (result) {
    is CreateSpaceResult.Success -> null
    is CreateSpaceResult.CapReached -> Failure(FailureReason.UserLimitReached, CREATE_OPERATION, "max users=${result.max}")
    CreateSpaceResult.ManagedProfileLimitReached -> Failure(FailureReason.WorkProfileSlotOccupied, CREATE_OPERATION, "pm: managed profile limit")
    CreateSpaceResult.StateRefreshFailed -> Failure(FailureReason.SpaceStateUnknown, CREATE_OPERATION, "preflight state unreadable")
    is CreateSpaceResult.BlockedByState -> Failure(
        if (result.state is SpaceState.OrphanProfile || result.state is SpaceState.ForeignProfile) FailureReason.WorkProfileSlotOccupied
        else FailureReason.SpaceAlreadyExists,
        CREATE_OPERATION,
        "blocked by state=${result.state}",
        result.state.userId,
    )
    is CreateSpaceResult.ConvergenceTimeout -> Failure(FailureReason.SpaceIncomplete, CREATE_OPERATION, "convergence timeout", result.userId)
    is CreateSpaceResult.Failed -> Failure(result.reason, CREATE_OPERATION, result.detail)
}

/** Java bridge for the setup Activity shell: one failure dialog from the one presenter. */
object ProvisioningFeedbackBridge {
    @JvmStatic fun showCreateFailure(activity: Activity, result: CreateSpaceResult) {
        createSpaceFailure(result)?.let { FailureDialog.show(activity, it) }
    }

    /** The tapped button's channel could not be obtained: say which; never fall back to the other. */
    @JvmStatic fun showChannelUnavailable(activity: Activity, reason: PrivilegedResolution.Unavailable.Reason) =
        FailureDialog.show(activity, Failure(reason.failure, CREATE_OPERATION, "button channel $reason"))
}
