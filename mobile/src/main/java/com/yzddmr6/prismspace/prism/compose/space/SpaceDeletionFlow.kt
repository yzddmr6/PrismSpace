package com.yzddmr6.prismspace.prism.compose.space

/** The planned deletion the user is being asked about: target, the route decided before any confirmation. */
data class DeletionPrompt(val target: KnownSpace, val route: DeletionRoute, val recreateAfter: Boolean)

/**
 * The deletion interaction of the Settings space section, owned by its one writer (the view model's
 * user-action methods) and never rebuilt from a state snapshot: a rebuild that read an older value
 * cannot bring back a consumed prompt or a finished "deleting".
 *
 * Idle → (Planned) Asking → (Continue) Asking(finalStep) → (Confirm) Deleting → (Finished) Idle;
 * Dismiss from any asking step → Idle. Nothing but Finished leaves Deleting.
 */
data class DeletionFlow(
    val prompt: DeletionPrompt? = null,
    /** The second (final) confirmation of a route that deletes on confirmation is showing. */
    val finalStep: Boolean = false,
    val deleting: Boolean = false,
) {
    companion object { val Idle = DeletionFlow() }
}

sealed interface DeletionEvent {
    /** A fresh plan for a user request; ignored while a deletion runs. */
    data class Planned(val prompt: DeletionPrompt) : DeletionEvent
    /** First confirmation accepted. */
    data object Continue : DeletionEvent
    /** Cancelled, sheet dismissed, or the screen left. */
    data object Dismiss : DeletionEvent
    /** Final confirmation accepted: the prompt is consumed and the deletion starts. */
    data object Confirm : DeletionEvent
    /** The deletion ladder returned, whatever the outcome. */
    data object Finished : DeletionEvent
}

fun DeletionFlow.reduce(event: DeletionEvent): DeletionFlow = when (event) {
    is DeletionEvent.Planned -> if (deleting) this else DeletionFlow(prompt = event.prompt)
    DeletionEvent.Continue ->
        if (!deleting && prompt != null && DeletionPlan.Use(prompt.route).deletesOnConfirm) copy(finalStep = true) else this
    DeletionEvent.Dismiss -> if (deleting) this else DeletionFlow.Idle
    DeletionEvent.Confirm ->
        if (!deleting && prompt != null && finalStep) DeletionFlow(deleting = true) else this
    DeletionEvent.Finished -> DeletionFlow.Idle
}
