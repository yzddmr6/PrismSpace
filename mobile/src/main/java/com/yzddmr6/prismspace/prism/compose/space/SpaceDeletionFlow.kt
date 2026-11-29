package com.yzddmr6.prismspace.prism.compose.space

/** The planned deletion the user is being asked about: target, the route decided before any confirmation. */
data class DeletionPrompt(val target: KnownSpace, val route: DeletionRoute, val recreateAfter: Boolean)

/**
 * The deletion interaction of the Settings space section, owned by its one writer (the view model's
 * user-action methods) and never rebuilt from a state snapshot: a rebuild that read an older value
 * cannot bring back a consumed prompt or a finished "deleting".
 *
 * Idle → (Requested) Planning → (Planned, same request) Asking → (Continue) Asking(finalStep)
 * → (Confirm) Deleting → (Finished) Idle, or the next route's Asking;
 * Dismiss from planning or any asking step → Idle. Nothing but Finished leaves Deleting.
 * A plan is shown only for the request still being planned: a plan computed for a request that was
 * dismissed (the screen left) or replaced arrives to nothing and is dropped.
 */
data class DeletionFlow(
    val prompt: DeletionPrompt? = null,
    /** The second (final) confirmation of a route that deletes on confirmation is showing. */
    val finalStep: Boolean = false,
    val deleting: Boolean = false,
    /** The request whose plan is being computed; null when none is. */
    val planning: Long? = null,
) {
    companion object { val Idle = DeletionFlow() }
}

sealed interface DeletionEvent {
    /** The user asked to delete: request [request] is being planned; ignored while a deletion runs. */
    data class Requested(val request: Long) : DeletionEvent
    /** The plan of [request]; shown only while that request is the one being planned. */
    data class Planned(val request: Long, val prompt: DeletionPrompt) : DeletionEvent
    /** First confirmation accepted. */
    data object Continue : DeletionEvent
    /** Cancelled, sheet dismissed, or the screen left: also abandons a plan still being computed. */
    data object Dismiss : DeletionEvent
    /** Final confirmation accepted: the prompt is consumed and the deletion starts. */
    data object Confirm : DeletionEvent
    /** The deletion ladder returned, whatever the outcome; [next] is the next route's presentation when it removed nothing. */
    data class Finished(val next: DeletionPrompt? = null) : DeletionEvent
}

fun DeletionFlow.reduce(event: DeletionEvent): DeletionFlow = when (event) {
    is DeletionEvent.Requested -> if (deleting) this else DeletionFlow(planning = event.request)
    is DeletionEvent.Planned -> if (!deleting && planning == event.request) DeletionFlow(prompt = event.prompt) else this
    DeletionEvent.Continue ->
        if (!deleting && prompt != null && DeletionPlan.Use(prompt.route).deletesOnConfirm) copy(finalStep = true) else this
    DeletionEvent.Dismiss -> if (deleting) this else DeletionFlow.Idle
    DeletionEvent.Confirm ->
        if (!deleting && prompt != null && finalStep) DeletionFlow(deleting = true) else this
    is DeletionEvent.Finished -> if (deleting) DeletionFlow(prompt = event.next) else this
}
