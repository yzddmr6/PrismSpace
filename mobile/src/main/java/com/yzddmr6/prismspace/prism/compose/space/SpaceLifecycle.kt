package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.space.SpaceState

/**
 * The one primary action of each space state (space-lifecycle spec table). [SlotHeldByOther] is the
 * non-destructive form of "delete and create again" for a space the deletion plan can never delete
 * (its owner is known to be another app): it explains who holds the slot and where it is removed.
 */
enum class SpaceAction { Create, ContinueSetup, DeleteAndRecreate, SlotHeldByOther, Resume, Unlock, Reconnect, Retry, None }

/**
 * The state → primary action table, shared by the Home main button and the Settings space row.
 * "Not fully created and PrismSpace is not the owner" covers an orphan (our evidence without our
 * package: it cannot be our owner) and a half-created profile whose owner fact says "not us"; an
 * unknown owner keeps "continue creating", whose failure points to the deletion ladder.
 */
fun primaryAction(state: SpaceState): SpaceAction = when (state) {
    SpaceState.NoProfile, is SpaceState.ForeignProfile -> SpaceAction.Create
    is SpaceState.Provisioning -> SpaceAction.None
    is SpaceState.OrphanProfile -> SpaceAction.DeleteAndRecreate
    is SpaceState.HalfProvisioned -> if (state.prismIsOwner == false) SpaceAction.DeleteAndRecreate else SpaceAction.ContinueSetup
    is SpaceState.Inactive -> SpaceAction.Resume
    is SpaceState.Locked -> SpaceAction.Unlock
    is SpaceState.BridgeDown -> SpaceAction.Reconnect
    is SpaceState.Healthy -> SpaceAction.None
}

/**
 * The table refined by what the deletion plan can actually do with the primary space [primary]
 * (its catalogue entry: public facts plus the latest inventory): "delete and create again" is only
 * offered when a delete route exists; out of the deletable scope it becomes [SpaceAction.SlotHeldByOther].
 */
fun primaryAction(state: SpaceState, primary: KnownSpace?): SpaceAction {
    val action = primaryAction(state)
    val undeletable = primary != null && primary.userId == state.userId && primary.scope == DeletionScope.OutOfScope
    return if (action == SpaceAction.DeleteAndRecreate && undeletable) SpaceAction.SlotHeldByOther else action
}

/** Checking (nothing read yet) shows progress; an unreadable state offers retry. */
fun primaryAction(presentation: SpacePresentation, primary: KnownSpace? = null): SpaceAction = when (presentation.kind) {
    SpacePresentationKind.Checking -> SpaceAction.None
    SpacePresentationKind.Unavailable -> SpaceAction.Retry
    else -> presentation.state?.let { primaryAction(it, primary) } ?: SpaceAction.Retry
}

/** The catalogue reason a not-healthy state is reported with after an action; null when healthy. */
fun stateFailureReason(state: SpaceState?): FailureReason? = when (state) {
    null -> FailureReason.SpaceStateUnknown
    SpaceState.NoProfile, is SpaceState.ForeignProfile -> FailureReason.SpaceMissing
    is SpaceState.OrphanProfile, is SpaceState.HalfProvisioned, is SpaceState.Provisioning -> FailureReason.SpaceIncomplete
    is SpaceState.Inactive -> FailureReason.SpacePaused
    is SpaceState.Locked -> FailureReason.SpaceLocked
    is SpaceState.BridgeDown -> FailureReason.SpaceDisconnected
    is SpaceState.Healthy -> null
}

/** What performing one action reports, before the space is re-classified. */
sealed interface ActionStep {
    /** The action started; its effect is judged by re-classifying the space. */
    data object Started : ActionStep
    /** The user continues on a system or PrismSpace surface (setup, unlock prompt, deletion plan);
     *  the state flow carries the result, nothing is judged here. */
    data object HandedOff : ActionStep
    data class Failed(val failure: Failure) : ActionStep
}

sealed interface SpaceActionOutcome {
    val action: SpaceAction
    /** The re-classified space is healthy: the only outcome that may be reported as success. */
    data class Healthy(override val action: SpaceAction, val state: SpaceState) : SpaceActionOutcome
    data class Failed(override val action: SpaceAction, val failure: Failure, val state: SpaceState?) : SpaceActionOutcome
    data class HandedOff(override val action: SpaceAction) : SpaceActionOutcome
    /** The action ran and the space is on its way but not healthy within the cap ([last]: the latest
     *  classification, null when unreadable). Presented as still in progress, never as a failure. */
    data class Pending(override val action: SpaceAction, val last: SpaceState?) : SpaceActionOutcome
    /** Nothing to perform: the fresh state's action is [SpaceAction.None] or [SpaceAction.Retry]. */
    data class NothingToDo(override val action: SpaceAction, val state: SpaceState) : SpaceActionOutcome
    /** The facts changed since the button was drawn; nothing was performed, the screen re-renders. */
    data class Superseded(override val action: SpaceAction, val requested: SpaceAction) : SpaceActionOutcome
}

/** The side-effecting steps of the executor; the Android wiring and the tests provide them. */
class SpaceActionSteps(
    /** A fresh fact collection and classification; null when it failed. */
    val classify: suspend (reason: String) -> SpaceState?,
    val perform: suspend (SpaceAction, SpaceState) -> ActionStep,
    val clock: WaitClock = WaitClock.System,
    val log: (String) -> Unit = {},
    /** The primary space's catalogue entry after the fresh classification (decides [SpaceAction.SlotHeldByOther]). */
    val primary: () -> KnownSpace? = { null },
)

const val SPACE_ACTION_OPERATION = "space.action"
/**
 * The one cap for "the space converges to healthy" after an action, the system setup flow or a
 * privileged creation (it used to be 15 s, 30 s and 45 s in three places). Reaching it means "not yet".
 */
const val SPACE_CONVERGENCE_CAP_MS = 45_000L
const val SPACE_ACTION_POLL_MS = 500L

/**
 * The one action executor: fresh facts → the primary action of that state → perform → wait for a
 * healthy classification ([awaitFact], at most [capMs]). Success is reported only for a healthy space.
 * Not healthy yet is [SpaceActionOutcome.Pending] while the space is still ours (it may be unlocking,
 * connecting, converging); only a classification that says the space is gone is a failure.
 * [requested] is the action the user saw; if the fresh state asks for another one, nothing is performed.
 */
suspend fun runSpaceAction(
    requested: SpaceAction?,
    steps: SpaceActionSteps,
    capMs: Long = SPACE_CONVERGENCE_CAP_MS,
    pollMs: Long = SPACE_ACTION_POLL_MS,
): SpaceActionOutcome {
    val fresh = steps.classify("space_action_preflight")
    if (fresh == null) {
        val action = requested ?: SpaceAction.Retry
        return SpaceActionOutcome.Failed(action, Failure(FailureReason.SpaceStateUnknown, SPACE_ACTION_OPERATION, "preflight unreadable requested=$requested"), null)
            .also { steps.log("op=$SPACE_ACTION_OPERATION requested=$requested state=unreadable") }
    }
    val action = primaryAction(fresh, steps.primary())
    if (requested != null && requested != SpaceAction.Retry && requested != action) {
        steps.log("op=$SPACE_ACTION_OPERATION requested=$requested superseded_by=$action state=$fresh")
        return SpaceActionOutcome.Superseded(action, requested)
    }
    if (action == SpaceAction.None || action == SpaceAction.Retry) {
        steps.log("op=$SPACE_ACTION_OPERATION action=$action state=$fresh nothing_to_do")
        return SpaceActionOutcome.NothingToDo(action, fresh)
    }
    when (val step = steps.perform(action, fresh)) {
        is ActionStep.Failed -> {
            steps.log("op=$SPACE_ACTION_OPERATION action=$action state=$fresh result=failed(${step.failure.reason.code})")
            return SpaceActionOutcome.Failed(action, step.failure, fresh)
        }
        ActionStep.HandedOff -> {
            steps.log("op=$SPACE_ACTION_OPERATION action=$action state=$fresh result=handed_off")
            return SpaceActionOutcome.HandedOff(action)
        }
        ActionStep.Started -> Unit
    }
    val waited = awaitFact(
        read = { steps.classify("space_action_wait:$action") },
        isSeen = { it is SpaceState.Healthy || !stillOurs(it) },
        capMs = capMs,
        pollMs = pollMs,
        clock = steps.clock,
    )
    val last = when (waited) {
        is FactWait.Seen -> waited.fact
        is FactWait.NotYet -> waited.last
    }
    steps.log("op=$SPACE_ACTION_OPERATION action=$action from=$fresh to=$last wait=${waited.javaClass.simpleName}")
    if (last is SpaceState.Healthy) return SpaceActionOutcome.Healthy(action, last)
    if (last == null || stillOurs(last)) return SpaceActionOutcome.Pending(action, last)
    val reason = stateFailureReason(last) ?: FailureReason.SpaceStateUnknown
    return SpaceActionOutcome.Failed(action, Failure(reason, SPACE_ACTION_OPERATION, "after=$action state=$last", last.userId ?: fresh.userId), last)
}

/**
 * Whether a classification after an action still shows PrismSpace's space on its way: false only when
 * a fact says it is not (no profile, someone else's, our package gone) — the one negative an action's
 * wait may report. Paused, locked, disconnected, half-created and creating are all "not yet".
 */
private fun stillOurs(state: SpaceState): Boolean = when (state) {
    SpaceState.NoProfile, is SpaceState.ForeignProfile, is SpaceState.OrphanProfile -> false
    else -> true
}
