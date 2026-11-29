package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.data.PrismAppInfo
import com.yzddmr6.prismspace.data.ProfileAppsSnapshot
import com.yzddmr6.prismspace.space.SpaceState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

enum class PrismSpaceKind { Main, Dual }

/** Canonical, repo-owned space descriptor. Carries the raw userId (UserHandle resolved inside the impl). */
data class PrismSpace(
    val id: String,
    val userId: Int,
    val kind: PrismSpaceKind,
    val displayName: String,
)

/** Fixed segment ids: there is exactly one main space and at most one dual space. */
const val MAIN_SPACE_ID = "main"
const val DUAL_SPACE_ID = "dual"

/** The space list: main plus, when one exists, the single dual space; never more than two. */
internal fun prismSpaces(main: PrismSpace, dual: PrismSpace?): List<PrismSpace> = listOfNotNull(main, dual)

/** The dual space's user id: the ownership primary, or the classified profile while it is still
 *  being provisioned (the primary snapshot can lag that one profile). Never a second profile. */
internal fun dualSpaceUserId(primaryUserId: Int?, state: SpaceState?): Int? =
    primaryUserId ?: state?.takeIf { it is SpaceState.HalfProvisioned || it is SpaceState.Provisioning }?.userId

/** Single source of truth for "which spaces exist" + per-space app listing.
 *  The ONLY abstraction VMs may depend on (no direct Users/AppListProvider elsewhere). */
interface SpaceRepository {
    /** [mainSpace] followed by [dualSpace] when present: at most two entries. */
    fun spaces(): List<PrismSpace>
    fun mainSpace(): PrismSpace
    /** The one dual space (the ownership primary), or null when PrismSpace owns none. */
    fun dualSpace(): PrismSpace?
    /** Cheap CE-unlock-aware usability of the given space; bridge state comes from cache only. */
    fun usabilityOf(space: PrismSpace): SpaceUsability
    fun installedApps(space: PrismSpace): Collection<PrismAppInfo>
    /** [installedApps] with its completeness: counts, "added" marks and batch scopes conclude only
     *  from a complete snapshot. */
    fun appsSnapshot(space: PrismSpace): ProfileAppsSnapshot
    /** Package and label changes, grouped by Android user; no polling. */
    fun appChanges(): Flow<Set<Int>> = emptyFlow()
}
