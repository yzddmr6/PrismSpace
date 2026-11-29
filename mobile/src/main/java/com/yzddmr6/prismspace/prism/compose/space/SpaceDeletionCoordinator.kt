package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import android.os.UserManager
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.bridge.ProfileWipe
import com.yzddmr6.prismspace.prism.service.ProfileBridgeResult
import com.yzddmr6.prismspace.prism.service.ProfileRecoveryService
import com.yzddmr6.prismspace.util.UserHandles
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import com.yzddmr6.prismspace.space.SpaceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Chooses exactly one authorized deletion route. User confirmation remains owned by the UI. */
object SpaceDeletionCoordinator {
    suspend fun delete(
        context: Context,
        space: PrismSpace,
        executor: PrivilegedExecutor = PrivilegedExecutorProvider.get(context),
    ): DeleteSpaceResult =
        withContext(Dispatchers.IO) {
            val currentUserId = Users.currentId()
            if (currentUserId == space.userId) return@withContext deleteCurrentProfile(context)

            val freshState = SpaceStateRepository(context).preflightDelete()
            val facts = deletionFacts(currentUserId, space.userId, freshState)
            // The user just confirmed a deletion: resolve the channel live (may prompt) — but only
            // once Self/ownership allow any privileged route at all.
            val resolution = if (deletionResolvesPrivilege(facts)) executor.resolve(ChannelSource.SelectedMode)
                else PrivilegedResolution.NotApplicable
            val route = deletionRoute(facts, resolution)
            DiagnosticLog.i(TAG, "delete route user=${space.userId} owned=${facts.ownedByPrism} bridgeHealthy=${facts.bridgeHealthy} route=$route")
            when (route) {
                SpaceDeletionRoute.Self -> deleteCurrentProfile(context)
                is SpaceDeletionRoute.Privileged -> SpaceProvisioningEngine.deleteSpace(context, space, route.shell)
                SpaceDeletionRoute.Bridge -> deleteViaBridge(context, space)
                is SpaceDeletionRoute.Refuse -> DeleteSpaceResult.ManualRemovalRequired(route.reason.message)
            }
        }

    private suspend fun deleteViaBridge(context: Context, space: PrismSpace): DeleteSpaceResult {
        val profile = UserHandles.of(space.userId)
        val health = runCatching { BridgeHealthRepository(context).refreshHealth(profile) }
            .onFailure { DiagnosticLog.w(TAG, "bridge check before delete failed user=${space.userId}", it) }
            .getOrNull()
        if (health?.available != true) {
            return DeleteSpaceResult.ManualRemovalRequired("cross-profile bridge unavailable")
        }
        val request = ProfileRecoveryService.remove(context, profile)
        if (request is ProfileBridgeResult.Value && request.value != true) {
            return DeleteSpaceResult.ManualRemovalRequired("PrismSpace is not profile owner")
        }
        // wipeData() removes the profile asynchronously and may kill the remote process before the
        // bridge can return. Confirm the parent-side user list instead of trusting dispatch/IPC.
        return if (awaitProfileRemoval(context, space.userId)) DeleteSpaceResult.Success
        else DeleteSpaceResult.ManualRemovalRequired("profile removal not confirmed (${request.javaClass.simpleName})")
    }

    /** Direct profile-side route used by the legacy confirmation Activity. */
    @JvmStatic fun deleteCurrentProfile(context: Context): DeleteSpaceResult = try {
        if (ProfileWipe.wipeSelf(context)) DeleteSpaceResult.Success
        else DeleteSpaceResult.ManualRemovalRequired("PrismSpace is not profile owner")
    } catch (e: RuntimeException) {
        DeleteSpaceResult.Failed(e.message)
    }

    private suspend fun awaitProfileRemoval(context: Context, userId: Int): Boolean {
        val userManager = context.getSystemService(UserManager::class.java) ?: return false
        repeat(REMOVAL_CHECKS) {
            val exists = runCatching { userManager.userProfiles.orEmpty().any { it.toId() == userId } }
                .getOrDefault(true)
            if (!exists) return true
            delay(REMOVAL_POLL_MS)
        }
        return false
    }

    private const val TAG = "Prism.SpaceDelete"
    private const val REMOVAL_CHECKS = 40
    private const val REMOVAL_POLL_MS = 250L
}

internal sealed interface SpaceDeletionRoute {
    object Self : SpaceDeletionRoute { override fun toString() = "Self" }
    data class Privileged(val shell: PrivilegedShell) : SpaceDeletionRoute {
        override fun toString() = "Privileged(${shell.name})"
    }
    object Bridge : SpaceDeletionRoute { override fun toString() = "Bridge" }
    data class Refuse(val reason: DeletionRefusal) : SpaceDeletionRoute
}

/** Why no deletion route exists; kept distinct so the presentation can name the real cause. */
internal sealed interface DeletionRefusal {
    val message: String

    object OwnershipUnconfirmed : DeletionRefusal {
        override val message get() = "fresh ownership could not be confirmed"
        override fun toString() = "OwnershipUnconfirmed"
    }

    data class PrivilegeUnavailable(val reason: PrivilegedResolution.Unavailable.Reason) : DeletionRefusal {
        override val message get() = "privileged channel unavailable ($reason) and cross-profile bridge unavailable"
    }

    /** Normal mode: the bridge is the only route and it is down. */
    object BridgeDisconnected : DeletionRefusal {
        override val message get() = "cross-profile bridge unavailable"
        override fun toString() = "BridgeDisconnected"
    }
}

internal data class SpaceDeletionFacts(
    val currentUserId: Int,
    val targetUserId: Int,
    val ownedByPrism: Boolean,
    val bridgeHealthy: Boolean,
)

private fun deletionFacts(
    currentUserId: Int,
    targetUserId: Int,
    state: SpaceState?,
): SpaceDeletionFacts {
    val targetMatches = state?.userId == targetUserId
    val owned = targetMatches &&
        state !is SpaceState.OrphanProfile && state !is SpaceState.ForeignProfile
    return SpaceDeletionFacts(
        currentUserId,
        targetUserId,
        ownedByPrism = owned,
        bridgeHealthy = targetMatches && state is SpaceState.Healthy,
    )
}

/** Whether the coordinator resolves the selected mode's channel before [deletionRoute]: never for
 *  self-deletion or an unconfirmed owner, so no su/Shizuku prompt precedes a certain refusal. */
internal fun deletionResolvesPrivilege(facts: SpaceDeletionFacts): Boolean =
    facts.currentUserId != facts.targetUserId && facts.ownedByPrism

/**
 * Pure route decision. [resolution] is the live resolution of the selected mode's channel
 * ([PrivilegedResolution.NotApplicable] in Normal mode); Root and Shizuku reach the same
 * verified-removal transaction. A failed resolution never sends the removal command, so it may
 * still use the bridge; once the privileged command was sent, nothing is retried elsewhere.
 */
internal fun deletionRoute(facts: SpaceDeletionFacts, resolution: PrivilegedResolution): SpaceDeletionRoute = when {
    facts.currentUserId == facts.targetUserId -> SpaceDeletionRoute.Self
    !facts.ownedByPrism -> SpaceDeletionRoute.Refuse(DeletionRefusal.OwnershipUnconfirmed)
    resolution is PrivilegedResolution.Ready -> SpaceDeletionRoute.Privileged(resolution.shell)
    facts.bridgeHealthy -> SpaceDeletionRoute.Bridge
    resolution is PrivilegedResolution.Unavailable ->
        SpaceDeletionRoute.Refuse(DeletionRefusal.PrivilegeUnavailable(resolution.reason))
    else -> SpaceDeletionRoute.Refuse(DeletionRefusal.BridgeDisconnected)
}
