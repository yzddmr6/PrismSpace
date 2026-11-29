package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.space.ProfileOwnership
import com.yzddmr6.prismspace.space.SpaceFacts
import com.yzddmr6.prismspace.space.SpaceProfileFacts
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.space.VendorProfileType

/** What kind of user a space is, from the platform user type. */
enum class UserKind { Managed, Clone, Private, OtherProfile, FullUser, Unknown }

fun userKindOf(platformType: String?): UserKind = when {
    platformType == null -> UserKind.Unknown
    platformType == "android.os.usertype.profile.MANAGED" -> UserKind.Managed
    platformType == "android.os.usertype.profile.CLONE" -> UserKind.Clone
    platformType == "android.os.usertype.profile.PRIVATE" -> UserKind.Private
    platformType.startsWith("android.os.usertype.profile.") -> UserKind.OtherProfile
    platformType.startsWith("android.os.usertype.full.") || platformType.startsWith("android.os.usertype.system.") -> UserKind.FullUser
    else -> UserKind.Unknown
}

/** The three groups of the Settings space section. */
enum class SpaceCategory { Mine, Leftover, Other }

/**
 * The hard safety boundary of in-app deletion: [InScope] = managed profile AND child of the current
 * user AND (owned by PrismSpace OR (no owner AND PrismSpace installed)). [OutOfScope] = a fact rules
 * it out (vendor clone, private space, other user kinds, another parent, another owner): such a
 * space never gets a delete affordance. [Unverified] = the facts at hand cannot decide; only the
 * privileged route (which re-verifies in its own shell) or system settings can apply.
 */
enum class DeletionScope { InScope, OutOfScope, Unverified }

fun deletionScope(kind: UserKind, parentIsCurrent: Boolean?, owner: OwnerFact, prismInstalled: Boolean?, prismPackage: String): DeletionScope = when {
    kind == UserKind.Clone || kind == UserKind.Private || kind == UserKind.OtherProfile || kind == UserKind.FullUser -> DeletionScope.OutOfScope
    parentIsCurrent == false -> DeletionScope.OutOfScope
    owner is OwnerFact.Package && owner.packageName != prismPackage -> DeletionScope.OutOfScope
    kind == UserKind.Managed && parentIsCurrent == true &&
        (owner == OwnerFact.Package(prismPackage) || (owner == OwnerFact.None && prismInstalled == true)) -> DeletionScope.InScope
    else -> DeletionScope.Unverified
}

/** The in-memory result of one user-triggered privileged inventory (never persisted). */
data class SpaceInventory(
    val users: List<InventoryUser>,
    val owners: OwnersFact,
    val prismInstalled: Map<Int, Boolean>,
)

/** The inventory without [userId] (a user confirmed deleted). */
fun SpaceInventory.withoutUser(userId: Int): SpaceInventory =
    copy(users = users.filter { it.userId != userId }, prismInstalled = prismInstalled - userId)

/** One space as the Settings section shows it; facts merge the public view and the inventory. */
data class KnownSpace(
    val userId: Int,
    val category: SpaceCategory,
    val kind: UserKind,
    val owner: OwnerFact,
    val prismInstalled: Boolean?,
    val parentIsCurrent: Boolean?,
    val disabled: Boolean?,
    val partial: Boolean,
    /** Seen by the public profile list (`UserManager.getUserProfiles`). */
    val visible: Boolean,
    /** PrismSpace's own entry is enabled inside it (the ownership marker), so it can be launched there. */
    val entryLaunchable: Boolean,
    /** The classified state; only for [SpaceCategory.Mine]. */
    val state: SpaceState?,
    val scope: DeletionScope,
)

/**
 * The three categories. The public classifier stays the only ranking: its primary is "my dual
 * space", its leftovers are leftovers (unless a fact puts one out of scope, then it is "other"), its
 * foreign profiles are "other". The inventory only adds facts (type, flags, owner, installed) and
 * users the public list cannot see: an invisible user is a leftover only when it is in scope.
 */
fun spaceCatalog(
    facts: SpaceFacts?,
    ownership: ProfileOwnership,
    primaryState: SpaceState?,
    inventory: SpaceInventory?,
    currentUserId: Int,
    prismPackage: String,
): List<KnownSpace> {
    // A user the system is removing is neither ours nor a leftover: it is going away by itself.
    val removing = inventory?.users.orEmpty().filter { it.removing }.map { it.userId }.toSet()
    val visible = facts?.profiles.orEmpty().filter { it.userId != currentUserId && it.userId !in removing }
    val visibleIds = visible.map { it.userId }.toSet()
    val listed = inventory?.users.orEmpty().associateBy { it.userId }
    val fromPublic = visible.map { profile ->
        val known = knownSpace(profile, listed[profile.userId], inventory, currentUserId, prismPackage, primaryState)
        val category = when (profile.userId) {
            ownership.primary -> SpaceCategory.Mine
            in ownership.leftover -> if (known.scope == DeletionScope.OutOfScope) SpaceCategory.Other else SpaceCategory.Leftover
            else -> SpaceCategory.Other
        }
        known.copy(category = category, state = primaryState.takeIf { category == SpaceCategory.Mine })
    }
    val invisible = inventory?.users.orEmpty()
        .filter { it.userId != currentUserId && it.userId !in visibleIds && !it.removing }
        .map { user ->
            val kind = userKindOf(user.type)
            val owner = inventory!!.owners.ownerOf(user.userId)
            val installed = inventory.prismInstalled[user.userId]
            val parentIsCurrent = user.parentId?.let { it == currentUserId }
            val scope = deletionScope(kind, parentIsCurrent, owner, installed, prismPackage)
            KnownSpace(
                userId = user.userId,
                category = if (scope == DeletionScope.InScope) SpaceCategory.Leftover else SpaceCategory.Other,
                kind = kind, owner = owner, prismInstalled = installed, parentIsCurrent = parentIsCurrent,
                disabled = user.disabled, partial = user.partial, visible = false, entryLaunchable = false,
                state = null, scope = scope,
            )
        }
    return (fromPublic + invisible).sortedWith(compareBy<KnownSpace> { it.category.ordinal }.thenBy { it.userId })
}

private fun knownSpace(
    profile: SpaceProfileFacts,
    listed: InventoryUser?,
    inventory: SpaceInventory?,
    currentUserId: Int,
    prismPackage: String,
    primaryState: SpaceState?,
): KnownSpace {
    // Only PrismSpace's own profile-owner entry enables the marker, and only a managed profile has a
    // profile owner; the owner component or the profile's own answer say the same.
    val publicOwner = profile.profileOwnerPackage?.let { OwnerFact.Package(it) }
        ?: if (profile.profileOwner == true || profile.ownershipMarkerPresent == true) OwnerFact.Package(prismPackage) else OwnerFact.Unknown
    val inventoryOwner = inventory?.owners?.ownerOf(profile.userId) ?: OwnerFact.Unknown
    val owner = if (inventoryOwner != OwnerFact.Unknown) inventoryOwner else publicOwner
    val publicKind = when (profile.vendorProfileType) {
        VendorProfileType.Managed -> UserKind.Managed
        VendorProfileType.Clone -> UserKind.Clone
        VendorProfileType.Private -> UserKind.Private
        VendorProfileType.Other -> UserKind.OtherProfile
        VendorProfileType.Unknown -> if (publicOwner == OwnerFact.Package(prismPackage)) UserKind.Managed else UserKind.Unknown
    }
    val kind = userKindOf(listed?.type).takeIf { it != UserKind.Unknown } ?: publicKind
    // The public profile list holds the current user's profile group only.
    val parentIsCurrent = listed?.parentId?.let { it == currentUserId } ?: true
    val installed = inventory?.prismInstalled?.get(profile.userId) ?: profile.prismPackagePresent
    return KnownSpace(
        userId = profile.userId,
        category = SpaceCategory.Other,
        kind = kind,
        owner = owner,
        prismInstalled = installed,
        parentIsCurrent = parentIsCurrent,
        disabled = listed?.disabled,
        partial = listed?.partial ?: false,
        visible = true,
        entryLaunchable = profile.ownershipMarkerPresent == true,
        state = primaryState,
        scope = deletionScope(kind, parentIsCurrent, owner, installed, prismPackage),
    )
}

/** Which known space most likely holds the one work-profile slot: a leftover of ours, another
 *  managed profile, then a vendor clone; null when no fact names one. */
fun slotHolder(catalog: List<KnownSpace>): KnownSpace? =
    catalog.firstOrNull { it.category == SpaceCategory.Leftover }
        ?: catalog.firstOrNull { it.category == SpaceCategory.Other && it.kind == UserKind.Managed }
        ?: catalog.firstOrNull { it.category == SpaceCategory.Other && it.kind == UserKind.Clone }

/** The deletion routes, in ladder order. */
enum class DeletionRoute { BridgeSelf, Privileged, InsideSpace, SystemSettings }

sealed interface DeletionPlan {
    /** Out of the deletable scope: no delete affordance at all. */
    data object NotOffered : DeletionPlan
    data class Use(val route: DeletionRoute) : DeletionPlan
}

/** Whether [route] applies to [target] in [mode]; the one predicate behind the plan and the ladder. */
fun deletionRouteApplies(route: DeletionRoute, target: KnownSpace, mode: PrismMode): Boolean {
    if (target.scope == DeletionScope.OutOfScope) return false
    return when (route) {
        DeletionRoute.BridgeSelf -> target.category == SpaceCategory.Mine && target.state is SpaceState.Healthy &&
            target.scope == DeletionScope.InScope
        DeletionRoute.Privileged -> mode != PrismMode.Normal
        DeletionRoute.InsideSpace -> target.scope == DeletionScope.InScope && target.entryLaunchable
        DeletionRoute.SystemSettings -> true
    }
}

/**
 * The route the confirmation is built for, decided before any confirmation is shown: the first
 * applicable of bridge-self → privileged → inside the space → system settings. Only the first two
 * delete when confirmed; the last two are presented directly as what the user has to do.
 */
fun planDeletion(target: KnownSpace, mode: PrismMode, excluded: Set<DeletionRoute> = emptySet()): DeletionPlan {
    if (target.scope == DeletionScope.OutOfScope) return DeletionPlan.NotOffered
    val route = DeletionRoute.entries.first { it !in excluded && deletionRouteApplies(it, target, mode) }
    return DeletionPlan.Use(route)
}

/** Whether confirming [plan] deletes right away (only those routes may say "delete now"). */
val DeletionPlan.deletesOnConfirm: Boolean
    get() = this is DeletionPlan.Use && (route == DeletionRoute.BridgeSelf || route == DeletionRoute.Privileged)
