package com.yzddmr6.prismspace.prism.compose.vm

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability

/**
 * Presentation for space-dependent action entries (open, clone uninstall, pending-install continue,
 * file send / open / share), gated on the one space-usability source. When the space is not usable
 * the entry renders disabled and tapping it surfaces [failure] through the failure presenter instead
 * of firing any request — the gate fails closed and nothing is queued, removed, or launched. Every
 * entry gets the same reason for the same state, so the user reads one sentence everywhere.
 */
data class SpaceActionGate(val enabled: Boolean, val failure: Failure?)

/** Total: every unusable state names its reason; a usable space has none. */
fun spaceUsabilityReason(usability: SpaceUsability): FailureReason? = when (usability) {
    SpaceUsability.Usable -> null
    SpaceUsability.NotProvisioned -> FailureReason.SpaceMissing
    SpaceUsability.Suspended -> FailureReason.SpacePaused
    SpaceUsability.LockedNeedsUnlock -> FailureReason.SpaceLocked
    SpaceUsability.BridgeNotReady -> FailureReason.SpaceDisconnected
    SpaceUsability.Incomplete -> FailureReason.SpaceIncomplete
    SpaceUsability.Unknown -> FailureReason.SpaceStateUnknown
}

/** [operation] names the entry that was gated (diagnostics only). */
fun spaceActionGate(usability: SpaceUsability, operation: String): SpaceActionGate {
    val reason = spaceUsabilityReason(usability) ?: return SpaceActionGate(enabled = true, failure = null)
    return SpaceActionGate(false, Failure(reason, operation, "gate usability=$usability"))
}
