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
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.prism.service.ProfileRecoveryService
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.util.UserHandles
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the deletion ladder ended with. */
sealed interface DeletionOutcome {
    /** The main space confirmed the user no longer exists. */
    data object Deleted : DeletionOutcome
    /** A removal was attempted and not confirmed (nothing is retried elsewhere), or the target is out of scope. */
    data class Failed(val failure: Failure) : DeletionOutcome
    /** Route 3: the user deletes inside the dual space. [previous] is why an earlier route did not delete. */
    data class InsideSpace(val previous: Failure?) : DeletionOutcome
    /** Route 4: the user removes it in system settings. */
    data class SystemSettings(val previous: Failure?) : DeletionOutcome
}

/** One executing route's result. */
sealed interface RemovalRun {
    data object Removed : RemovalRun
    /** Nothing was removed (unreachable, refused by the verification): the ladder goes on. */
    data class NotSent(val failure: Failure) : RemovalRun
    /** A removal command was sent and its effect was not confirmed: the ladder stops here. */
    data class SentFailed(val failure: Failure) : RemovalRun
}

/** The side-effecting steps behind the executing routes; tests fake them. */
internal class DeletionRoutes(
    val resolve: suspend () -> PrivilegedResolution,
    val bridge: suspend () -> RemovalRun,
    val privileged: suspend (PrivilegedShell) -> RemovalRun,
)

/** Runs the deletion ladder for a target whose plan the user already confirmed or was shown. */
object SpaceDeletionCoordinator {
    suspend fun delete(
        context: Context,
        target: KnownSpace,
        mode: PrismMode,
        executor: PrivilegedExecutor = PrivilegedExecutorProvider.get(context),
    ): DeletionOutcome = withContext(Dispatchers.IO) {
        deleteSpace(
            target,
            mode,
            DeletionRoutes(
                // The user just confirmed: the selected mode's channel is resolved live (may prompt).
                resolve = { executor.resolve(ChannelSource.SelectedMode) },
                bridge = { deleteViaBridge(context, target.userId) },
                privileged = { shell -> SpaceProvisioningEngine.deleteSpace(context, target.userId, target.visible, shell) },
            ),
            log = { DiagnosticLog.i(TAG, it) },
        ).also { if (it == DeletionOutcome.Deleted) SpaceInventoryStore.forget(target.userId) }
    }

    private suspend fun deleteViaBridge(context: Context, userId: Int): RemovalRun {
        val profile = UserHandles.of(userId)
        val health = runCatching { BridgeHealthRepository(context).refreshHealth(profile) }.getOrNull()
        if (health?.available != true) return RemovalRun.NotSent(
            Failure(FailureReason.SpaceDisconnected, DELETE_OPERATION, "route=bridge check: ${health?.ping?.diagnosticValue() ?: "no_answer"}", userId),
        )
        val request = ProfileRecoveryService.remove(context, profile)
        if (request is ShuttleOutcome.Value && request.value != true) return RemovalRun.NotSent(
            Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "route=bridge not profile owner", userId),
        )
        // wipeData() removes the profile asynchronously and may kill the remote process before the
        // bridge can return. Confirm the parent-side user list instead of trusting dispatch/IPC; the
        // removal stops the user first, so a stopped, not-paused user after our own wipe is being removed.
        val handle = UserHandles.of(userId)
        val stopped = {
            runCatching { !Users.isProfileRunning(context, handle) && context.getSystemService(UserManager::class.java)?.isQuietModeEnabled(handle) == false }
                .getOrNull()
        }
        return if (awaitProfileRemoval(context, userId) { if (stopped() == true) RemovalFact.Removing else null }) RemovalRun.Removed
        else RemovalRun.SentFailed(Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "route=bridge removal not confirmed (${request.diagnosticValue()})", userId))
    }

    /** The dual space deleting itself (its own entry screen): the profile owner's local wipe, no bridge, no privilege. */
    @JvmStatic fun deleteCurrentProfile(context: Context): DeleteSpaceResult = try {
        if (ProfileWipe.wipeSelf(context)) DeleteSpaceResult.Success
        else DeleteSpaceResult.Failed(
            Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "route=self not profile owner", Users.currentId()),
            routeToSystemRemoval = true,
        )
    } catch (e: RuntimeException) {
        DeleteSpaceResult.Failed(Failure(FailureReason.Unexpected, DELETE_OPERATION, "route=self " + e.failureDetail()), routeToSystemRemoval = false)
    }

    /**
     * Waits (at most [REMOVAL_CAP_MS]) until the system accepted the removal ([removalAccepted]): the
     * user is gone from the public profile list and from the full list when [listed] can read it, or
     * [listed] says the system is removing it. [listed] returning null means unreadable.
     */
    internal suspend fun awaitProfileRemoval(context: Context, userId: Int, requireListed: Boolean = false, listed: () -> RemovalFact?): Boolean {
        val userManager = context.getSystemService(UserManager::class.java) ?: return false
        val accepted = awaitFact(
            read = {
                val publicGone = runCatching { userManager.userProfiles.orEmpty().none { it.toId() == userId } }.getOrNull()
                removalAccepted(publicGone, listed(), requireListed)
            },
            isSeen = { it },
            capMs = REMOVAL_CAP_MS,
            pollMs = REMOVAL_POLL_MS,
        )
        DiagnosticLog.i(TAG, "removal user=$userId accepted=${accepted is FactWait.Seen}")
        return accepted is FactWait.Seen
    }

    private const val TAG = "Prism.SpaceDelete"
    private const val REMOVAL_CAP_MS = 10_000L
    private const val REMOVAL_POLL_MS = 250L
}

/** What a full user listing says about one user after a removal was sent. */
enum class RemovalFact { Listed, Removing, Gone }

/**
 * Whether the system has accepted a removal (verdicts spec, 删除后系统移除用户较慢): a user the system
 * is removing counts — HyperOS keeps a `<removing>` user listed for minutes. Otherwise the user must
 * be gone from the public profile list, and from the full listing when [requireListed] (a user that
 * was never in the public list) or whenever the listing says it is still there.
 */
internal fun removalAccepted(publicGone: Boolean?, listed: RemovalFact?, requireListed: Boolean): Boolean = when {
    listed == RemovalFact.Removing -> true
    publicGone != true -> false
    requireListed -> listed == RemovalFact.Gone
    else -> listed != RemovalFact.Listed
}

/**
 * The deletion ladder (space-lifecycle spec): bridge-self → privileged → inside the space → system
 * settings, each applying by [deletionRouteApplies] — the predicate [planDeletion] used to build
 * the confirmation, so the ladder walks the plan the user saw. A route that sent a removal ends
 * the ladder with its own result; a route that removed nothing (bridge unreachable, channel
 * unobtainable, in-shell verification refused) falls through, and the next route that applies is
 * the re-plan: inside the space or system settings are presentations, never removals.
 */
internal suspend fun deleteSpace(
    target: KnownSpace,
    mode: PrismMode,
    routes: DeletionRoutes,
    log: (String) -> Unit,
): DeletionOutcome {
    if (target.scope == DeletionScope.OutOfScope) {
        log("op=$DELETE_OPERATION route=none refused=out_of_scope user=${target.userId}")
        return DeletionOutcome.Failed(Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "out of scope kind=${target.kind} owner=${target.owner}", target.userId))
    }
    var previous: Failure? = null
    fun applies(route: DeletionRoute) = deletionRouteApplies(route, target, mode)
    fun executed(run: RemovalRun): RouteResult<DeletionOutcome> = when (run) {
        RemovalRun.Removed -> RouteResult.Done(DeletionOutcome.Deleted)
        is RemovalRun.SentFailed -> RouteResult.Done(DeletionOutcome.Failed(run.failure))
        is RemovalRun.NotSent -> RouteResult.Fail(run.failure.also { previous = it }, next = true)
    }
    val outcome = runLadder(
        DELETE_OPERATION,
        listOf(
            Route("bridge") {
                if (!applies(DeletionRoute.BridgeSelf)) RouteResult.Skip("not_healthy_primary") else executed(routes.bridge())
            },
            Route("privileged") {
                if (!applies(DeletionRoute.Privileged)) return@Route RouteResult.Skip("normal_mode")
                when (val resolution = routes.resolve()) {
                    is PrivilegedResolution.Ready -> executed(routes.privileged(resolution.shell))
                    PrivilegedResolution.NotApplicable -> RouteResult.Skip("normal_mode")
                    is PrivilegedResolution.Unavailable -> RouteResult.Fail(
                        Failure(resolution.reason.failure, DELETE_OPERATION, "route=privileged ${resolution.reason}", target.userId).also { previous = it },
                        next = true,
                    )
                }
            },
            Route("inside") {
                if (applies(DeletionRoute.InsideSpace)) RouteResult.Done(DeletionOutcome.InsideSpace(previous)) else RouteResult.Skip("entry_not_launchable")
            },
            Route("system") { RouteResult.Done(DeletionOutcome.SystemSettings(previous)) },
        ),
        exhausted = Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "no route", target.userId),
        log = log,
    )
    return when (outcome) {
        is LadderOutcome.Value -> outcome.value
        is LadderOutcome.Failed -> DeletionOutcome.Failed(outcome.failure)
    }
}
