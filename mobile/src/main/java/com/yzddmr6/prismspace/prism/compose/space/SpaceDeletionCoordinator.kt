package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import android.os.UserManager
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.bridge.ProfileWipe
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.LadderOutcome
import com.yzddmr6.prismspace.failure.Route
import com.yzddmr6.prismspace.failure.RouteResult
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.failure.runLadder
import com.yzddmr6.prismspace.prism.compose.space.SpaceProvisioningEngine.DELETE_OPERATION
import com.yzddmr6.prismspace.prism.service.ProfileRecoveryService
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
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
            // Self-deletion needs no fresh facts; everything else decides on a fresh preflight.
            val facts = if (currentUserId == space.userId) SpaceDeletionFacts(currentUserId, space.userId, ownedByPrism = true, bridgeHealthy = false)
                else deletionFacts(currentUserId, space.userId, SpaceStateRepository(context).preflightDelete())
            deleteSpace(
                facts,
                DeletionRoutes(
                    // The user just confirmed a deletion: the selected mode's channel is resolved live
                    // (may prompt), and only once self/ownership allow a privileged route at all.
                    resolve = { executor.resolve(ChannelSource.SelectedMode) },
                    self = { deleteCurrentProfile(context) },
                    privileged = { shell -> SpaceProvisioningEngine.deleteSpace(context, space, shell) },
                    bridge = { deleteViaBridge(context, space) },
                ),
                log = { DiagnosticLog.i(TAG, it) },
            )
        }

    private suspend fun deleteViaBridge(context: Context, space: PrismSpace): DeleteSpaceResult {
        val profile = UserHandles.of(space.userId)
        fun manual(detail: String, reason: FailureReason = FailureReason.DeleteNeedsSystemSettings) =
            DeleteSpaceResult.Failed(Failure(reason, DELETE_OPERATION, "route=bridge $detail", space.userId), routeToSystemRemoval = true)
        val health = runCatching { BridgeHealthRepository(context).refreshHealth(profile) }.getOrNull()
        if (health?.available != true) return manual("bridge check: ${health?.ping?.diagnosticValue() ?: "failed"}", FailureReason.SpaceDisconnected)
        val request = ProfileRecoveryService.remove(context, profile)
        if (request is ShuttleOutcome.Value && request.value != true) return manual("not profile owner")
        // wipeData() removes the profile asynchronously and may kill the remote process before the
        // bridge can return. Confirm the parent-side user list instead of trusting dispatch/IPC.
        return if (awaitProfileRemoval(context, space.userId)) DeleteSpaceResult.Success
        else manual("removal not confirmed (${request.diagnosticValue()})")
    }

    /** Direct profile-side route used by the legacy confirmation Activity. */
    @JvmStatic fun deleteCurrentProfile(context: Context): DeleteSpaceResult = try {
        if (ProfileWipe.wipeSelf(context)) DeleteSpaceResult.Success
        else DeleteSpaceResult.Failed(
            Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "route=self not profile owner", Users.currentId()),
            routeToSystemRemoval = true,
        )
    } catch (e: RuntimeException) {
        DeleteSpaceResult.Failed(Failure(FailureReason.Unexpected, DELETE_OPERATION, "route=self " + e.failureDetail()), routeToSystemRemoval = false)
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

/** The side-effecting steps behind each deletion route; tests fake them. */
internal class DeletionRoutes(
    val resolve: suspend () -> PrivilegedResolution,
    val self: suspend () -> DeleteSpaceResult,
    val privileged: suspend (PrivilegedShell) -> DeleteSpaceResult,
    val bridge: suspend () -> DeleteSpaceResult,
)

/**
 * The deletion ladder: self → privileged → bridge. A route that runs its transaction is Done with
 * that transaction's result (success or a verified failure): once a removal command was sent,
 * nothing is retried elsewhere. Root and Shizuku reach the same verified-removal transaction.
 *
 * - deleting the current profile: self;
 * - unconfirmed ownership: no route applies and no channel is resolved (no prompt precedes a
 *   certain refusal) → `delete_needs_system_settings`;
 * - a ready channel: privileged, whatever the bridge;
 * - otherwise a healthy bridge: bridge;
 * - otherwise an unobtainable channel names itself (`root_denied` / `shizuku_*`), and Normal mode
 *   with the bridge down is `space_disconnected`.
 * Every refusal hands over to system settings, as before.
 */
internal suspend fun deleteSpace(
    facts: SpaceDeletionFacts,
    routes: DeletionRoutes,
    log: (String) -> Unit,
): DeleteSpaceResult {
    val isSelf = facts.currentUserId == facts.targetUserId
    fun preconditions(): String? = when {
        isSelf -> "self"
        !facts.ownedByPrism -> "ownership_unconfirmed"
        else -> null
    }
    val outcome = runLadder(
        DELETE_OPERATION,
        listOf(
            Route("self") { if (isSelf) RouteResult.Done(routes.self()) else RouteResult.Skip("other_user") },
            Route("privileged") {
                preconditions()?.let { return@Route RouteResult.Skip(it) }
                when (val resolution = routes.resolve()) {
                    is PrivilegedResolution.Ready -> RouteResult.Done(routes.privileged(resolution.shell))
                    PrivilegedResolution.NotApplicable -> RouteResult.Skip("normal_mode")
                    is PrivilegedResolution.Unavailable -> RouteResult.Fail(
                        Failure(resolution.reason.failure, DELETE_OPERATION, "route=privileged ${resolution.reason}", facts.targetUserId),
                        next = true,
                    )
                }
            },
            Route("bridge") {
                preconditions()?.let { return@Route RouteResult.Skip(it) }
                if (facts.bridgeHealthy) RouteResult.Done(routes.bridge()) else RouteResult.Skip("bridge_down")
            },
        ),
        exhausted = if (facts.ownedByPrism) Failure(FailureReason.SpaceDisconnected, DELETE_OPERATION, "normal mode, bridge down", facts.targetUserId)
            else Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "ownership unconfirmed", facts.targetUserId),
        log = log,
    )
    return when (outcome) {
        is LadderOutcome.Value -> outcome.value
        is LadderOutcome.Failed -> DeleteSpaceResult.Failed(outcome.failure, routeToSystemRemoval = true)
    }
}
