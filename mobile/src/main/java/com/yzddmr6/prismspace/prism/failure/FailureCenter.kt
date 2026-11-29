package com.yzddmr6.prismspace.prism.failure

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.yzddmr6.prismspace.MainActivity
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FAILURE_TAG
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.record
import com.yzddmr6.prismspace.prism.compose.vm.prismResolver
import com.yzddmr6.prismspace.util.Users
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
 * The carrier rule. A visible card wins. Otherwise a failure whose next step the shell can run is
 * handed to the shell, but only in the main user and only when reported from a foreground activity
 * (anything else could not start the shell under background-activity-start rules). Otherwise a host
 * that exists but is not visible keeps it for when the user returns; with no host at all, a toast.
 */
internal fun chooseFailureCarrier(
    visibleHost: Boolean,
    attachedHost: Boolean,
    action: FailureAction,
    mainUser: Boolean,
    foregroundCaller: Boolean,
): FailureCarrierKind = when {
    visibleHost -> FailureCarrierKind.Card
    action in SHELL_ACTIONS && mainUser && foregroundCaller -> FailureCarrierKind.Handoff
    attachedHost -> FailureCarrierKind.Card
    else -> FailureCarrierKind.Toast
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
 * failure carrier, failures queue there (shown one at a time, never auto-dismissed). With no screen
 * in front (a launcher shortcut, a background receiver), a failure the main shell can act on is
 * handed to the shell when that is allowed ([chooseFailureCarrier]); otherwise the "what happened"
 * sentence is shown as a long toast.
 */
object FailureCenter {
    private val ids = AtomicLong()
    private val hosts = AtomicInteger()
    private val visibleHosts = AtomicInteger()
    private val _pending = MutableStateFlow<List<PendingFailure>>(emptyList())
    val pending: StateFlow<List<PendingFailure>> = _pending

    fun report(
        context: Context,
        failure: Failure,
        subject: String? = null,
        action: FailureAction? = null,
        retry: (() -> Unit)? = null,
    ) {
        val item = PendingFailure(ids.incrementAndGet(), failure.record(), subject, action, retry)
        deliver(item, AndroidFailureCarrier(context))
    }

    /** Exactly one carrier per failure: queued once (card / handoff) or toasted once, never both. */
    internal fun deliver(item: PendingFailure, port: FailureCarrierPort): FailureCarrierKind {
        val carrier = chooseFailureCarrier(
            visibleHost = visibleHosts.get() > 0,
            attachedHost = hosts.get() > 0,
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

    /** A screen that renders [pending]; returns the detach call. */
    fun attachHost(): () -> Unit {
        hosts.incrementAndGet()
        return { hosts.decrementAndGet() }
    }

    /** That screen is visible (started); returns the call for when it stops. */
    fun markHostVisible(): () -> Unit {
        visibleHosts.incrementAndGet()
        return { visibleHosts.decrementAndGet() }
    }

    @VisibleForTesting fun reset() {
        _pending.value = emptyList()
        hosts.set(0)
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

    override fun bringShellToFront(): Boolean = try {
        val intent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
            ?: Intent(appContext, MainActivity::class.java)
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        true
    } catch (e: RuntimeException) {
        DiagnosticLog.w(FAILURE_TAG, "failure handoff to the shell failed: ${e.javaClass.simpleName}")
        false
    }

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
