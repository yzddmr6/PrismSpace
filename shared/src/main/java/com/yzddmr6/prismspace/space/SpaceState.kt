package com.yzddmr6.prismspace.space

/**
 * Android-free facts for one profile in the current profile group. Every fact read from the system
 * is three-valued: `null` means the read failed (exception, cross-user refusal, API level), never
 * "no". No field has a default, so a collector cannot silently turn "not collected" into an answer.
 * [provisioningActive] is this process's own hand-off tracker, always known.
 */
data class SpaceProfileFacts(
    val userId: Int,
    val prismPackagePresent: Boolean?,
    /** PrismSpace's profile-side entry is enabled there. It proves "PrismSpace is (was) the owner and
     *  the entry is reachable"; it does NOT prove that provisioning completed (see [provisionComplete]). */
    val ownershipMarkerPresent: Boolean?,
    val provisioningActive: Boolean,
    val running: Boolean?,
    val unlocked: Boolean?,
    val quietMode: Boolean?,
    /** null: not checked (foreign, paused, locked) or unreadable. */
    val bridgeReady: Boolean?,
    val bridgeCause: SpaceBridgeCause,
    val profileOwner: Boolean?,
    /** The profile's own named fact "provisioning finished and the profile is enabled"
     *  ([com.yzddmr6.prismspace.provisioning.ProvisionProgress]); null when it could not be asked. */
    val provisionComplete: Boolean?,
    val profileOwnerPackage: String?,
    val vendorProfileType: VendorProfileType,
)

/** Platform user type of a profile, as read from the public API (API 35+); [Unknown] below it or
 *  when unreadable. Only [Clone] and [Private] change classification: they are never PrismSpace's. */
enum class VendorProfileType { Unknown, Managed, Clone, Private, Other }

/**
 * The single ownership partition of the visible non-parent profiles produced by
 * [SpaceStateClassifier.ownership]: mutually exclusive, together covering every input profile.
 * [primary] is the one dual space every consumer targets; [leftover] holds every other profile
 * with PrismSpace evidence (marked or not), in rank order, never a target; [foreign] by user id;
 * [undetermined]: profiles whose ownership evidence could not be read (no positive evidence and at
 * least one unknown) — never a target, never a leftover, never "foreign".
 */
data class ProfileOwnership(
    val primary: Int?,
    val leftover: List<Int>,
    val foreign: List<Int>,
    val undetermined: List<Int>,
) {
    fun diagnosticLine(): String =
        "primary=${primary ?: "-"} leftover=$leftover foreign=$foreign" +
            if (undetermined.isEmpty()) "" else " undetermined=$undetermined"

    companion object {
        val EMPTY = ProfileOwnership(null, emptyList(), emptyList(), emptyList())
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
     *  honest system managed-profile cap instead of a false repair loop.
     *  Only definite answers count: an unreadable fact is never evidence either way. */
    fun hasPrismOwnershipEvidence(profile: SpaceProfileFacts, prismPackage: String): Boolean =
        profile.prismPackagePresent == true || profile.ownershipMarkerPresent == true ||
            profile.profileOwnerPackage == prismPackage

    /** True when no PrismSpace-owned profile exists: nothing at all, or only foreign profiles
     *  (vendor clone users, other DPCs). Creation is allowed and no repair applies. An unreadable
     *  state (null) is never "absent". */
    fun ownProfileAbsent(state: SpaceState?): Boolean =
        state == SpaceState.NoProfile || state is SpaceState.ForeignProfile

    /** Clone / private profiles are never PrismSpace's, whatever is installed in them. */
    private fun isVendorForeign(profile: SpaceProfileFacts): Boolean =
        profile.vendorProfileType == VendorProfileType.Clone || profile.vendorProfileType == VendorProfileType.Private

    /** The owner is definitely another package (public API or privileged inventory): another DPC's
     *  work profile, whatever is installed in it. An unknown owner (null) proves nothing. */
    private fun ownedByAnother(profile: SpaceProfileFacts, prismPackage: String): Boolean =
        profile.profileOwnerPackage != null && profile.profileOwnerPackage != prismPackage

    /** Foreign only on definite facts: a clone / private type, a known other owner, or both evidence
     *  reads answered "no". Not a ranking rule: foreign profiles never enter [rank]. */
    fun isForeign(profile: SpaceProfileFacts, prismPackage: String): Boolean =
        isVendorForeign(profile) || ownedByAnother(profile, prismPackage) ||
            (!hasPrismOwnershipEvidence(profile, prismPackage) &&
                profile.prismPackagePresent == false && profile.ownershipMarkerPresent == false)

    /** No positive evidence, but an evidence read failed: whose profile this is cannot be decided. */
    fun isUndetermined(profile: SpaceProfileFacts, prismPackage: String): Boolean =
        !isForeign(profile, prismPackage) && !hasPrismOwnershipEvidence(profile, prismPackage)

    /**
     * The only ownership ranking. Foreign and undetermined profiles are dropped first. Ownership
     * evidence outranks every other signal, a marker is the strongest per-Prism evidence, package
     * presence is the recovery evidence, and user id is only a stable tie-breaker. An unknown fact
     * never counts as the stronger evidence. Android's profile enumeration order is never trusted.
     */
    fun rank(facts: SpaceFacts, prismPackage: String): List<SpaceProfileFacts> =
        facts.profiles.filter { !isForeign(it, prismPackage) && hasPrismOwnershipEvidence(it, prismPackage) }.sortedWith(
            compareByDescending<SpaceProfileFacts> { hasPrismOwnershipEvidence(it, prismPackage) }
                .thenByDescending { it.ownershipMarkerPresent == true }
                .thenByDescending { it.prismPackagePresent == true }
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

    fun undetermined(facts: SpaceFacts, prismPackage: String): List<SpaceProfileFacts> =
        facts.profiles.filter { isUndetermined(it, prismPackage) }.sortedBy { it.userId }

    fun ownership(facts: SpaceFacts, prismPackage: String): ProfileOwnership = ProfileOwnership(
        primary = primary(facts, prismPackage)?.userId,
        leftover = leftover(facts, prismPackage).map { it.userId },
        foreign = foreign(facts, prismPackage).map { it.userId },
        undetermined = undetermined(facts, prismPackage).map { it.userId },
    )

    /**
     * Classify the [primary] candidate by its first failed invariant. Without any candidate the
     * state is [SpaceState.ForeignProfile] for the lowest foreign id, or [SpaceState.NoProfile].
     * The returned state's userId always equals [primary]'s.
     *
     * Returns null — "the state cannot be determined" (the store's existing unreadable branch, whose
     * primary action is retry) — whenever the invariant that decides the state is unknown: without a
     * candidate while some profile's ownership is undetermined (never "not created"), or when the
     * candidate's package, marker, running / quiet / unlocked or provisioning-complete fact needed at
     * that step is unknown (never "orphan", "paused" or "healthy" on a guess).
     *
     * Healthy requires the named provisioning-complete fact: the marker proves the entry is
     * reachable, not that provisioning finished (any app update re-enables it). A marker that is
     * definitely absent still means "not complete": completion enables the entry before it is recorded.
     */
    fun classify(facts: SpaceFacts, prismPackage: String): SpaceState? {
        val profile = rank(facts, prismPackage).firstOrNull()
        if (profile == null) {
            if (undetermined(facts, prismPackage).isNotEmpty()) return null
            return foreign(facts, prismPackage).firstOrNull()
                ?.let { SpaceState.ForeignProfile(it.userId, it.profileOwnerPackage) }
                ?: SpaceState.NoProfile
        }

        when (profile.prismPackagePresent) {
            null -> return null
            false -> return SpaceState.OrphanProfile(profile.userId)
            true -> Unit
        }
        if (profile.provisioningActive) return SpaceState.Provisioning(profile.userId)
        val prismIsOwner = profile.profileOwner ?: profile.profileOwnerPackage?.let { it == prismPackage }
        when (profile.ownershipMarkerPresent) {
            null -> return null
            false -> {
                val resumable = profile.bridgeReady == true && profile.profileOwner == true
                return SpaceState.HalfProvisioned(profile.userId, resumable, prismIsOwner)
            }
            true -> Unit
        }
        if (profile.quietMode == true || profile.running == false) return SpaceState.Inactive(profile.userId)
        if (profile.quietMode == null || profile.running == null) return null
        when (profile.unlocked) {
            null -> return null
            false -> return SpaceState.Locked(profile.userId)
            true -> Unit
        }
        if (profile.bridgeReady != true) return SpaceState.BridgeDown(profile.userId, profile.bridgeCause)
        return when (profile.provisionComplete) {
            true -> SpaceState.Healthy(profile.userId)
            false -> SpaceState.HalfProvisioned(profile.userId, resumable = profile.profileOwner == true, prismIsOwner = prismIsOwner)
            null -> null
        }
    }
}
