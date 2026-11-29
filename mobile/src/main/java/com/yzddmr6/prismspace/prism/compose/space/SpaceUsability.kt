package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState

/** Single source of truth for whether the dual space is usable RIGHT NOW
 *  (CE-unlock-aware — not just profile-owner/running). */
/** [Incomplete]: our space exists but provisioning has not finished (its way out is "continue creating"). */
enum class SpaceUsability { NotProvisioned, Suspended, LockedNeedsUnlock, BridgeNotReady, Incomplete, Unknown, Usable }

/** Maps the process-wide classified snapshot to action availability without sampling a second,
 * independently expiring set of Android/bridge facts. */
fun spaceUsabilityFromState(state: SpaceState?, userId: Int): SpaceUsability {
    if (state == null) return SpaceUsability.Unknown
    // A foreign profile belongs to another app/system feature; our space is absent regardless of
    // which user id the caller is tracking.
    if (state is SpaceState.ForeignProfile) return SpaceUsability.NotProvisioned
    if (state.userId != null && state.userId != userId) return SpaceUsability.Unknown
    return when (state) {
        SpaceState.NoProfile, is SpaceState.OrphanProfile, is SpaceState.ForeignProfile ->
            SpaceUsability.NotProvisioned
        is SpaceState.Provisioning -> SpaceUsability.Unknown
        // A connection nobody has an answer about yet (the first probe got none) is not a broken one.
        is SpaceState.BridgeDown -> if (state.cause == SpaceBridgeCause.NotChecked) SpaceUsability.Unknown else SpaceUsability.BridgeNotReady
        // Not "disconnected": the gate names the same reason and way out as the primary action.
        is SpaceState.HalfProvisioned -> SpaceUsability.Incomplete
        is SpaceState.Locked -> SpaceUsability.LockedNeedsUnlock
        is SpaceState.Inactive -> SpaceUsability.Suspended
        is SpaceState.Healthy -> SpaceUsability.Usable
    }
}
