package com.yzddmr6.prismspace.prism.failure

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.record
import com.yzddmr6.prismspace.prism.compose.vm.prismResolver
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import com.yzddmr6.prismspace.prism.compose.nav.startShell
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** One failure waiting for the user. [retry] wires [FailureAction.Retry] to the operation that failed. */
data class PendingFailure(
    val id: Long,
    val failure: Failure,
    val subject: String? = null,
    val action: FailureAction? = null,
    val retry: (() -> Unit)? = null,
)

/** A card's retry and the job it belongs to (a view model's scope): the retry ends with its owner. */
class FailureRetry(val owner: Job, val run: () -> Unit)

/** At most [limit] failures wait; the oldest gives way (it already has its log record). */
internal fun enqueueFailure(queue: List<PendingFailure>, next: PendingFailure, limit: Int = MAX_PENDING_FAILURES): List<PendingFailure> =
    (queue + next).takeLast(limit)

internal const val MAX_PENDING_FAILURES = 3

/** Where one reported failure is shown. */
enum class FailureCarrierKind {
    /** A visible PrismSpace screen renders it in its failure card. */
    Card,
    /** No screen shows it, but its next step is one the main shell runs: the shell is brought to the
     *  front and shows it there, with the action button. */
    Handoff,
    /** Only the "what happened" sentence can be shown: a long toast. */
    Toast,
}

/** The next steps the main shell's failure card can run (see [failureDispatch] for [FailureHostKind.MainShell]). */
internal val SHELL_ACTIONS: Set<FailureAction> = setOf(
    FailureAction.CreateSpace, FailureAction.ResumeSpace, FailureAction.UnlockSpace, FailureAction.ReconnectSpace,
    FailureAction.RepairSpace, FailureAction.OpenSpaceSettings, FailureAction.ExportDiagnostics, FailureAction.OpenShizuku,
    FailureAction.OpenInstallEntry, FailureAction.AllowUnknownSources, FailureAction.ChangeCloneMode, FailureAction.DeleteSpace,
)

/**
 * The carrier rule, decided by what the user can see now. A started (visible) host shows the card.
 * Otherwise a failure whose next step the shell can run is handed to the shell, but only in the main
 * user and only when reported from a foreground activity (anything else could not start the shell
 * under background-activity-start rules). Everything else is a long toast now: a host that is merely
 * attached (an app screen left in the background) is invisible, so queueing there would make the
 * failure wait unseen until the user happens to come back.
 */
internal fun chooseFailureCarrier(
    visibleHost: Boolean,
    action: FailureAction,
    mainUser: Boolean,
    foregroundCaller: Boolean,
): FailureCarrierKind = when {
    visibleHost -> FailureCarrierKind.Card
    action in SHELL_ACTIONS && mainUser && foregroundCaller -> FailureCarrierKind.Handoff
    else -> FailureCarrierKind.Toast
}

/**
 * The space state whose presence a space reason reports, or null for a reason that is not about the
 * space's state (those are never dismissed on their own). A card with such a reason stays exactly as
 * long as the classified space state still maps to it.
 */
internal fun spaceCauseOf(reason: FailureReason): SpaceUsability? = when (reason) {
    FailureReason.SpaceMissing -> SpaceUsability.NotProvisioned
    FailureReason.SpacePaused, FailureReason.SpaceActivationDeclined -> SpaceUsability.Suspended
    FailureReason.SpaceLocked -> SpaceUsability.LockedNeedsUnlock
    FailureReason.SpaceDisconnected -> SpaceUsability.BridgeNotReady
    FailureReason.SpaceIncomplete -> SpaceUsability.Incomplete
    FailureReason.SpaceStateUnknown -> SpaceUsability.Unknown
    else -> null
}

/**
 * Whether [item]'s cause is gone in [usability] of the dual space [dualUserId]. An unknown state proves
 * nothing and resolves nothing; a failure about another user (a shortcut to a deleted space) is not
 * answered by this space's state.
 */
internal fun isCauseResolved(item: PendingFailure, usability: SpaceUsability, dualUserId: Int? = null): Boolean {
    if (usability == SpaceUsability.Unknown) return false
    val cause = spaceCauseOf(item.failure.reason) ?: return false
    val target = item.failure.targetUser
    if (target != null && dualUserId != null && target != dualUserId) return false
    return cause != usability
}

/** The Android side effects of delivering one failure; faked on the JVM. */
internal interface FailureCarrierPort {
    val mainUser: Boolean
    val foregroundCaller: Boolean
    /** Brings the main shell's task to the front; false when it could not be started. */
    fun bringShellToFront(): Boolean
    fun toast(item: PendingFailure)
}

/**
 * The one entry through which a failure reaches the user. Every failure gets its single
 * rolling-log record here unless the bridge already wrote it. While a PrismSpace screen shows the
 * failure carrier, failures queue there (shown one at a time, until the user acts or closes them, or
 * their space cause is gone: [onSpaceUsability]). With no screen in front (a launcher shortcut, a background receiver), a failure the main shell can act on is
 * handed to the shell when that is allowed ([chooseFailureCarrier]); otherwise the "what happened"
 * sentence is shown as a long toast.
 */
object FailureCenter {
    private val ids = AtomicLong()
    private val visibleHosts = AtomicInteger()
    private val _pending = MutableStateFlow<List<PendingFailure>>(emptyList())
    val pending: StateFlow<List<PendingFailure>> = _pending

    fun report(
        context: Context,
        failure: Failure,
        subject: String? = null,
        action: FailureAction? = null,
        retry: FailureRetry? = null,
    ) {
        deliverOwned(PendingFailure(ids.incrementAndGet(), failure.record(), subject, action), retry, AndroidFailureCarrier(context))
    }

    /**
     * The card's retry runs on [retry]'s owner: it is offered only while that owner is alive, and an
     * owner that ends (its screen's view model cleared) takes the retry off the card for good.
     */
    internal fun deliverOwned(item: PendingFailure, retry: FailureRetry?, port: FailureCarrierPort): FailureCarrierKind {
        val owned = if (retry != null && retry.owner.isActive) item.copy(retry = retry.run) else item.copy(retry = null)
        val carrier = deliver(owned, port)
        if (owned.retry != null) retry?.owner?.invokeOnCompletion { dropRetry(owned.id) }
        return carrier
    }

    private fun dropRetry(id: Long) = _pending.update { queue -> queue.map { if (it.id == id) it.copy(retry = null) else it } }

    /** Exactly one carrier per failure: queued once (card / handoff) or toasted once, never both. */
    internal fun deliver(item: PendingFailure, port: FailureCarrierPort): FailureCarrierKind {
        val carrier = chooseFailureCarrier(
            visibleHost = visibleHosts.get() > 0,
            action = item.action ?: item.failure.reason.defaultAction,
            mainUser = port.mainUser,
            foregroundCaller = port.foregroundCaller,
        )
        when (carrier) {
            FailureCarrierKind.Card -> _pending.update { enqueueFailure(it, item) }
            FailureCarrierKind.Handoff -> {
                // Queued first: the shell's host renders the queue as soon as it attaches, so the
                // failure can neither be lost in between nor shown twice.
                _pending.update { enqueueFailure(it, item) }
                if (!port.bringShellToFront()) {
                    dismiss(item.id)
                    port.toast(item)
                    return FailureCarrierKind.Toast
                }
            }
            FailureCarrierKind.Toast -> port.toast(item)
        }
        return carrier
    }

    fun dismiss(id: Long) = _pending.update { queue -> queue.filterNot { it.id == id } }

    /**
     * The classified dual-space state changed: every card whose cause it no longer is leaves the
     * queue for good (a resumed space drops "space paused"), so it can never come back later.
     */
    fun onSpaceUsability(usability: SpaceUsability, dualUserId: Int? = null) =
        _pending.update { queue -> queue.filterNot { isCauseResolved(it, usability, dualUserId) } }

    /** That screen is visible (started); returns the call for when it stops. */
    fun markHostVisible(): () -> Unit {
        visibleHosts.incrementAndGet()
        return { visibleHosts.decrementAndGet() }
    }

    @VisibleForTesting fun reset() {
        _pending.value = emptyList()
        visibleHosts.set(0)
    }
}

/** The real carrier: the reporting [context] decides whether the shell may be started from it. */
private class AndroidFailureCarrier(private val context: Context) : FailureCarrierPort {
    private val appContext = context.applicationContext ?: context

    override val mainUser: Boolean get() = runCatching { Users.isParentProfile() }.getOrDefault(false)

    /** Only a started activity may start another one; receivers, services and the application cannot. */
    override val foregroundCaller: Boolean get() {
        val activity = context.findActivity() ?: return false
        if (activity.isFinishing || activity.isDestroyed) return false
        return (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
    }

    override fun bringShellToFront(): Boolean = startShell(context, openSettings = false)

    override fun toast(item: PendingFailure) {
        val body = presentFailure(item.failure, item.subject, item.action, prismResolver(appContext)).body
        Handler(Looper.getMainLooper()).post { Toast.makeText(appContext, body, Toast.LENGTH_LONG).show() }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
