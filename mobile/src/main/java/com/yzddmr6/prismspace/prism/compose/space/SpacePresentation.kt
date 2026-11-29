package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.space.SpaceStateClassifier

/** The one presentation kind of the space, shared by Home and Settings (status copy, level). */
enum class SpacePresentationKind {
    Checking,
    Unavailable,
    Missing,
    Orphan,
    Provisioning,
    Incomplete,
    Inactive,
    Locked,
    BridgeUnavailable,
    Ready,
}

/** One lossless semantic projection shared by all screens; copy and layout remain screen-owned.
 *  The next step of each state is [primaryAction]. */
data class SpacePresentation(
    val kind: SpacePresentationKind,
    val state: SpaceState?,
    val lastKnown: SpaceState? = null,
    val bridgeCause: SpaceBridgeCause? = null,
) {
    val isReady: Boolean get() = kind == SpacePresentationKind.Ready
    /** Whether a PrismSpace-owned profile exists. Foreign profiles belong to other apps/system
     *  features and never count. */
    val hasProfile: Boolean get() = state != null && !SpaceStateClassifier.ownProfileAbsent(state)
    val permitsStateChange: Boolean get() = state != null
}

fun presentSpace(snapshot: SpaceSnapshot): SpacePresentation = when (snapshot) {
    SpaceSnapshot.Loading -> SpacePresentation(SpacePresentationKind.Checking, state = null)
    is SpaceSnapshot.Failed -> SpacePresentation(
        SpacePresentationKind.Unavailable,
        state = null,
        lastKnown = snapshot.lastKnown,
    )
    is SpaceSnapshot.Loaded -> presentSpace(snapshot.state)
}

fun presentSpace(state: SpaceState): SpacePresentation = when (state) {
    SpaceState.NoProfile -> SpacePresentation(SpacePresentationKind.Missing, state)
    /** A foreign profile is not PrismSpace's to repair or remove; the space simply does not exist yet. */
    is SpaceState.ForeignProfile -> SpacePresentation(SpacePresentationKind.Missing, state)
    is SpaceState.OrphanProfile -> SpacePresentation(SpacePresentationKind.Orphan, state)
    is SpaceState.Provisioning -> SpacePresentation(SpacePresentationKind.Provisioning, state)
    is SpaceState.HalfProvisioned -> SpacePresentation(SpacePresentationKind.Incomplete, state)
    is SpaceState.Inactive -> SpacePresentation(SpacePresentationKind.Inactive, state)
    is SpaceState.Locked -> SpacePresentation(SpacePresentationKind.Locked, state)
    // No answer about the connection yet (no sample in this process): still checking, not "needs repair".
    is SpaceState.BridgeDown -> if (state.cause == SpaceBridgeCause.NotChecked) SpacePresentation(SpacePresentationKind.Checking, state)
        else SpacePresentation(SpacePresentationKind.BridgeUnavailable, state, bridgeCause = state.cause)
    is SpaceState.Healthy -> SpacePresentation(SpacePresentationKind.Ready, state)
}
