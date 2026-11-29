package com.yzddmr6.prismspace.prism.compose.space

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.os.UserManager
import android.view.ViewTreeObserver
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.util.Activities
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** What the activation wait observes. */
enum class ActivationEvent {
    /** The platform reported a work profile became available. */
    ProfileAvailable,
    /** PrismSpace lost the foreground or its window focus: a system surface is in front. */
    AppLeft,
    /** PrismSpace is in front again (resumed, or its window regained focus). */
    AppReturned,
}

enum class ActivationVerdict {
    RequestFailed,
    /** Observed: nothing took PrismSpace's focus and the profile did not change (design D7). */
    NotShown,
    Resumed,
    /** Observed: the user is back in PrismSpace and, after [ACTIVATION_SETTLE_MS], the profile is still paused. */
    NotResumed,
    /** Not seen yet: the profile may still come up; never a failure. */
    Pending,
}

/** What an activation is judged on. [quiet] null = unreadable. */
data class ActivationFacts(val available: Boolean, val quiet: Boolean?)

/** How long the platform may take to report availability once the user is back in PrismSpace. */
const val ACTIVATION_SETTLE_MS = 3_000L
/** A system surface takes PrismSpace's focus within this, or the profile starts changing (design D7). */
const val ACTIVATION_SHOWN_MS = 5_000L
/** Safety net only: a user who stays on the system surface. The verdict is still read from facts. */
const val ACTIVATION_CAP_MS = 180_000L

/**
 * Requests activation, then judges it from facts and events, never from a timer running while the user
 * is on the system surface. First (design D7): within [shownMs] a system surface must take PrismSpace's
 * focus, or the profile must start changing — otherwise the system showed nothing ([ActivationVerdict.NotShown]).
 * Then the wait for availability runs on [awaitFact]; its cap ([settleMs]) counts only from the user's
 * return. [events] is subscribed before [request] so no event is missed.
 */
suspend fun awaitActivation(
    request: suspend () -> Boolean,
    facts: suspend () -> ActivationFacts,
    events: Flow<ActivationEvent>,
    settleMs: Long = ACTIVATION_SETTLE_MS,
    shownMs: Long = ACTIVATION_SHOWN_MS,
    capMs: Long = ACTIVATION_CAP_MS,
    clock: WaitClock = WaitClock.System,
): ActivationVerdict = coroutineScope {
    if (facts().available) return@coroutineScope ActivationVerdict.Resumed
    // Presence is a fact the events establish; the waits below only re-read on them.
    var left = false
    var returned = false
    val signals = Channel<WaitEvent>(Channel.UNLIMITED)
    val pump = launch(start = CoroutineStart.UNDISPATCHED) {
        events.collect { event ->
            when (event) {
                ActivationEvent.AppLeft -> left = true
                ActivationEvent.AppReturned -> if (left) returned = true
                ActivationEvent.ProfileAvailable -> Unit
            }
            signals.send(if (returned) WaitEvent.ClockStart else WaitEvent.Recheck)
        }
    }
    try {
        if (!request()) return@coroutineScope ActivationVerdict.RequestFailed
        val shown = awaitFact(
            read = { facts().let { it.available || left || it.quiet == false } },
            isSeen = { it },
            capMs = shownMs,
            events = signals.receiveAsFlow(),
            clock = clock,
        )
        if (shown is FactWait.NotYet) return@coroutineScope if (facts().available) ActivationVerdict.Resumed else ActivationVerdict.NotShown
        val available = awaitFact(
            read = { facts().available },
            isSeen = { it },
            capMs = settleMs,
            events = signals.receiveAsFlow(),
            // The system changes the profile without asking (nothing took the focus): nothing to wait out.
            capStart = if (returned || !left) CapStart.Now else CapStart.OnEvent(capMs),
            clock = clock,
        )
        when {
            available is FactWait.Seen -> ActivationVerdict.Resumed
            returned -> ActivationVerdict.NotResumed
            else -> ActivationVerdict.Pending
        }
    } finally {
        pump.cancel()
    }
}

/** Android wiring of [awaitActivation] for [profile]: Users' profile broadcasts and this app's presence. */
suspend fun activateProfile(context: Context, profile: UserHandle): ActivationVerdict {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return ActivationVerdict.RequestFailed
    val app = context.applicationContext as Application
    val verdict = awaitActivation(
        request = { runCatching { Users.requestQuietModeDisabled(context, profile) }.getOrDefault(false) },
        facts = {
            ActivationFacts(
                // Running and not paused; unlocking is the next state, judged by the action's own wait.
                available = runCatching { Users.isProfileAvailable(context, profile) }.getOrDefault(false),
                quiet = runCatching { app.getSystemService(UserManager::class.java)!!.isQuietModeEnabled(profile) }.getOrNull(),
            )
        },
        events = merge(profileAvailableEvents(), appPresenceEvents(app, Activities.findActivityFrom(context))),
    )
    DiagnosticLog.i("Prism.SpaceAction", "activation user=${profile.toId()} verdict=$verdict")
    return verdict
}

private fun profileAvailableEvents(): Flow<ActivationEvent> = callbackFlow {
    val listener: (String) -> Unit = { action ->
        if (action == Intent.ACTION_MANAGED_PROFILE_AVAILABLE || action == Intent.ACTION_MANAGED_PROFILE_UNLOCKED)
            trySend(ActivationEvent.ProfileAvailable)
    }
    Users.addChangeListener(listener)
    awaitClose { Users.removeChangeListener(listener) }
}

/**
 * PrismSpace leaving and coming back: activity pause / resume, and — because a system confirmation may
 * be a window over [tapped] rather than an activity — that window's focus (V11).
 */
private fun appPresenceEvents(app: Application, tapped: Activity?): Flow<ActivationEvent> = callbackFlow {
    val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) { trySend(ActivationEvent.AppReturned) }
        override fun onActivityPaused(activity: Activity) { trySend(ActivationEvent.AppLeft) }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
    app.registerActivityLifecycleCallbacks(callbacks)
    val observer = tapped?.window?.decorView?.viewTreeObserver?.takeIf { it.isAlive }
    val focus = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
        trySend(if (hasFocus) ActivationEvent.AppReturned else ActivationEvent.AppLeft)
    }
    runCatching { observer?.addOnWindowFocusChangeListener(focus) }
    awaitClose {
        app.unregisterActivityLifecycleCallbacks(callbacks)
        runCatching { observer?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focus) }
    }
}
