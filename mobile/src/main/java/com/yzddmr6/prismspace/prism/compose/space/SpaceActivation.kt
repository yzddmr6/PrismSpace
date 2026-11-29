package com.yzddmr6.prismspace.prism.compose.space

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeoutOrNull

/** What can end the wait for a requested profile activation. */
enum class ActivationEvent {
    /** The platform reported a work profile became available. */
    ProfileAvailable,
    /** A PrismSpace activity resumed: the system confirmation UI is gone (confirmed, cancelled or left). */
    AppReturned,
}

enum class ActivationVerdict { RequestFailed, Resumed, NotResumed }

/** How long the platform may take to report availability after the user is back in PrismSpace. */
const val ACTIVATION_SETTLE_MS = 3_000L
/** Safety net only: a user who never leaves the system dialog. The verdict is still read from facts. */
const val ACTIVATION_CAP_MS = 180_000L

/**
 * Requests activation, then judges it from facts. No timer runs while the user is inside the system
 * confirmation: the wait ends when the profile is available, or — once the user is back in the app — after
 * a bounded [settleMs]. The verdict is always [isAvailable] at that moment, so a space that did resume is
 * never reported as not resumed. [events] is subscribed before [request] so no event is missed.
 */
suspend fun awaitActivation(
    request: suspend () -> Boolean,
    isAvailable: suspend () -> Boolean,
    events: Flow<ActivationEvent>,
    settleMs: Long = ACTIVATION_SETTLE_MS,
    capMs: Long = ACTIVATION_CAP_MS,
): ActivationVerdict = coroutineScope {
    if (isAvailable()) return@coroutineScope ActivationVerdict.Resumed
    val channel = events.buffer(Channel.UNLIMITED).produceIn(this)
    try {
        if (!request()) return@coroutineScope ActivationVerdict.RequestFailed
        withTimeoutOrNull(capMs) {
            for (event in channel) {
                if (event == ActivationEvent.ProfileAvailable && isAvailable()) return@withTimeoutOrNull
                if (event == ActivationEvent.AppReturned) {
                    withTimeoutOrNull(settleMs) {
                        for (next in channel) if (next == ActivationEvent.ProfileAvailable && isAvailable()) return@withTimeoutOrNull
                    }
                    return@withTimeoutOrNull
                }
            }
        }
        if (isAvailable()) ActivationVerdict.Resumed else ActivationVerdict.NotResumed
    } finally {
        channel.cancel()
    }
}

/** Android wiring of [awaitActivation] for [profile]: Users' profile broadcasts and this app's activity resumes. */
suspend fun activateProfile(context: Context, profile: UserHandle): ActivationVerdict {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return ActivationVerdict.RequestFailed
    val app = context.applicationContext as Application
    val verdict = awaitActivation(
        request = { runCatching { Users.requestQuietModeDisabled(context, profile) }.getOrDefault(false) },
        isAvailable = { runCatching { Users.isProfileAvailable(context, profile) }.getOrDefault(false) },
        events = merge(profileAvailableEvents(), appReturnedEvents(app)),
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

private fun appReturnedEvents(app: Application): Flow<ActivationEvent> = callbackFlow {
    val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) { trySend(ActivationEvent.AppReturned) }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
    app.registerActivityLifecycleCallbacks(callbacks)
    awaitClose { app.unregisterActivityLifecycleCallbacks(callbacks) }
}
