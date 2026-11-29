package com.yzddmr6.prismspace.space

/** Android-free facts for one profile in the current profile group. */
data class SpaceProfileFacts(
    val userId: Int,
    val prismPackagePresent: Boolean,
    val ownershipMarkerPresent: Boolean,
    val provisioningActive: Boolean = false,
    val running: Boolean = false,
    val unlocked: Boolean = false,
    val quietMode: Boolean = false,
    val bridgeReady: Boolean? = null,
    val bridgeCause: SpaceBridgeCause = SpaceBridgeCause.NotChecked,
    val profileOwner: Boolean? = null,
    val provisionComplete: Boolean? = null,
    val profileOwnerPackage: String? = null,
    val vendorProfileType: VendorProfileType = VendorProfileType.Unknown,
)

/** Platform user type of a profile, as read from the public API (API 35+); [Unknown] below it or
 *  when unreadable. Only [Clone] and [Private] change classification: they are never PrismSpace's. */
enum class VendorProfileType { Unknown, Managed, Clone, Private, Other }

/**
 * The single ownership partition of the visible non-parent profiles produced by
 * [SpaceStateClassifier.ownership]: mutually exclusive, together covering every input profile.
 * [primary] is the one dual space every consumer targets; [leftover] holds every other profile
 * with PrismSpace evidence (marked or not), in rank order, never a target; [foreign] by user id.
 */
data class ProfileOwnership(
    val primary: Int?,
    val leftover: List<Int>,
    val foreign: List<Int>,
) {
    fun diagnosticLine(): String =
        "primary=${primary ?: "-"} leftover=$leftover foreign=$foreign"

    companion object {
        val EMPTY = ProfileOwnership(null, emptyList(), emptyList())
    }
}

data class SpaceFacts(val profiles: List<SpaceProfileFacts>)

enum class SpaceBridgeCause { NotChecked, PermissionDenied, ProfileUnavailable, ProviderUnavailable, TimedOut, Failed }

sealed interface SpaceState {
    val userId: Int?

    data object NoProfile : SpaceState { override val userId: Int? = null }
    data class OrphanProfile(override val userId: Int) : SpaceState
    /** A profile that carries no PrismSpace ownership evidence (e.g. MIUI XSpace, another DPC's
     *  work profile, Samsung Secure Folder). Never repaired, blocked or deleted by PrismSpace. */
    data class ForeignProfile(override val userId: Int, val ownerPackage: String? = null) : SpaceState
    data class Provisioning(override val userId: Int) : SpaceState
    /** [prismIsOwner]: whether PrismSpace is this profile's owner — true / false when a fact says
     *  so (the profile's own answer over the bridge, the owner component, or a privileged
     *  inventory), null when no fact is available. It decides the primary action, never the rank. */
    data class HalfProvisioned(override val userId: Int, val resumable: Boolean, val prismIsOwner: Boolean? = null) : SpaceState
    data class Locked(override val userId: Int) : SpaceState
    data class Inactive(override val userId: Int) : SpaceState
    data class BridgeDown(override val userId: Int, val cause: SpaceBridgeCause) : SpaceState
    data class Healthy(override val userId: Int) : SpaceState
}

object SpaceStateClassifier {
    /** A profile is PrismSpace's responsibility only when positive ownership evidence exists.
     *  Bare profile presence proves nothing: MIUI XSpace (user 999), OEM clone users, Secure
     *  Folder and other DPCs' work profiles all appear in the same profile group, and must
     *  never be treated as PrismSpace orphans.
     *  Profile names are deliberately NOT evidence: they are not readable without fragile
     *  hidden-API access, and vendor-generic names ("工作资料") prove nothing anyway. A root-flow
     *  leftover without any of these signals degrades to foreign — creation then surfaces the
     *  honest system managed-profile cap instead of a false repair loop. */
    fun hasPrismOwnershipEvidence(profile: SpaceProfileFacts, prismPackage: String): Boolean =
        profile.prismPackagePresent || profile.ownershipMarkerPresent ||
            profile.profileOwnerPackage == prismPackage

    /** True when no PrismSpace-owned profile exists: nothing at all, or only foreign profiles
     *  (vendor clone users, other DPCs). Creation is allowed and no repair applies. */
    fun ownProfileAbsent(state: SpaceState?): Boolean =
        state == SpaceState.NoProfile || state is SpaceState.ForeignProfile

    /** Clone / private profiles are never PrismSpace's, whatever is installed in them. */
    fun isForeign(profile: SpaceProfileFacts, prismPackage: String): Boolean =
        profile.vendorProfileType == VendorProfileType.Clone ||
            profile.vendorProfileType == VendorProfileType.Private ||
            !hasPrismOwnershipEvidence(profile, prismPackage)

    /**
     * The only ownership ranking. Foreign profiles are dropped first. Ownership evidence outranks
     * every other signal, a marker is the strongest per-Prism evidence, package presence is the
     * recovery evidence, and user id is only a stable tie-breaker. Android's profile enumeration
     * order is never trusted.
     */
    fun rank(facts: SpaceFacts, prismPackage: String): List<SpaceProfileFacts> =
        facts.profiles.filterNot { isForeign(it, prismPackage) }.sortedWith(
            compareByDescending<SpaceProfileFacts> { hasPrismOwnershipEvidence(it, prismPackage) }
                .thenByDescending { it.ownershipMarkerPresent }
                .thenByDescending { it.prismPackagePresent }
                .thenBy { it.userId },
        )

    /** The one profile every "current dual space" consumer targets; null when none is ours. */
    fun primary(facts: SpaceFacts, prismPackage: String): SpaceProfileFacts? =
        rank(facts, prismPackage).firstOrNull()

    /** Every non-primary profile with PrismSpace evidence, rank order; never an action target. */
    fun leftover(facts: SpaceFacts, prismPackage: String): List<SpaceProfileFacts> =
        rank(facts, prismPackage).drop(1)

    fun foreign(facts: SpaceFacts, prismPackage: String): List<SpaceProfileFacts> =
        facts.profiles.filter { isForeign(it, prismPackage) }.sortedBy { it.userId }

    fun ownership(facts: SpaceFacts, prismPackage: String): ProfileOwnership = ProfileOwnership(
        primary = primary(facts, prismPackage)?.userId,
        leftover = leftover(facts, prismPackage).map { it.userId },
        foreign = foreign(facts, prismPackage).map { it.userId },
    )

    /**
     * Classify the [primary] candidate by its first failed invariant. Without any candidate the
     * state is [SpaceState.ForeignProfile] for the lowest foreign id, or [SpaceState.NoProfile].
     * The returned state's userId always equals [primary]'s.
     */
    fun classify(facts: SpaceFacts, prismPackage: String): SpaceState {
        val profile = rank(facts, prismPackage).firstOrNull()
            ?: return foreign(facts, prismPackage).firstOrNull()
                ?.let { SpaceState.ForeignProfile(it.userId, it.profileOwnerPackage) }
                ?: SpaceState.NoProfile

        if (!profile.prismPackagePresent) return SpaceState.OrphanProfile(profile.userId)
        if (profile.provisioningActive) return SpaceState.Provisioning(profile.userId)
        if (!profile.ownershipMarkerPresent) {
            val resumable = profile.bridgeReady == true && profile.profileOwner == true
            val prismIsOwner = profile.profileOwner ?: profile.profileOwnerPackage?.let { it == prismPackage }
            return SpaceState.HalfProvisioned(profile.userId, resumable, prismIsOwner)
        }
        if (profile.quietMode || !profile.running) return SpaceState.Inactive(profile.userId)
        if (!profile.unlocked) return SpaceState.Locked(profile.userId)
        if (profile.bridgeReady != true) return SpaceState.BridgeDown(profile.userId, profile.bridgeCause)
        return SpaceState.Healthy(profile.userId)
    }
}
