package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.space.SpaceState

sealed class CreateSpaceResult {
    data class Success(val userId: Int) : CreateSpaceResult()
    data class CapReached(val max: Int) : CreateSpaceResult()
    object ManagedProfileLimitReached : CreateSpaceResult()
    object StateRefreshFailed : CreateSpaceResult()
    data class BlockedByState(val state: SpaceState) : CreateSpaceResult()
    /** The profile exists and profile-side provisioning has not converged within the cap yet: still
     *  in progress, never "incomplete" (the state flow shows when it is ready). */
    data class ConvergencePending(val userId: Int) : CreateSpaceResult()
    /** [reason] is decided where the transaction failed; [detail] is its evidence (log only). */
    data class Failed(val reason: FailureReason, val detail: String?, val analyticsPhase: Int = 2) : CreateSpaceResult()
}

sealed class DeleteSpaceResult {
    object Success : DeleteSpaceResult()
    /** [routeToSystemRemoval]: the existing hand-off to system settings follows the failure. */
    data class Failed(val failure: Failure, val routeToSystemRemoval: Boolean) : DeleteSpaceResult()
}

sealed class SpaceCapProbe {
    /** max = device user ceiling; current = 1(main)+#managed. */
    data class Known(val max: Int, val current: Int) : SpaceCapProbe()
    object Unknown : SpaceCapProbe()
}

enum class RootSetupUiOutcome { Success, Pending, ExistingProfile, Error }

data class RootSetupPresentation(val outcome: RootSetupUiOutcome, val analyticsPhase: Int?)

/** Stable mapping used by the legacy Activity shell around the single provisioning engine. */
object RootSetupResultMapping {
    @JvmStatic fun presentation(result: CreateSpaceResult): RootSetupPresentation = when (result) {
        is CreateSpaceResult.Success -> RootSetupPresentation(RootSetupUiOutcome.Success, null)
        is CreateSpaceResult.BlockedByState -> RootSetupPresentation(RootSetupUiOutcome.ExistingProfile, null)
        is CreateSpaceResult.CapReached,
        CreateSpaceResult.ManagedProfileLimitReached,
        CreateSpaceResult.StateRefreshFailed -> RootSetupPresentation(RootSetupUiOutcome.Error, 1)
        is CreateSpaceResult.ConvergencePending -> RootSetupPresentation(RootSetupUiOutcome.Pending, null)
        is CreateSpaceResult.Failed -> RootSetupPresentation(RootSetupUiOutcome.Error, result.analyticsPhase)
    }
}
