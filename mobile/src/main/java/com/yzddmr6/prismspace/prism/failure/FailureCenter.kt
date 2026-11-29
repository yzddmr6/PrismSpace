package com.yzddmr6.prismspace.prism.failure

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.record
import com.yzddmr6.prismspace.prism.compose.vm.prismResolver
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

/**
 * The one entry through which a failure reaches the user. Every failure gets its single
 * rolling-log record here unless the bridge already wrote it. While a PrismSpace screen hosts the
 * failure carrier, failures queue there (shown one at a time, never auto-dismissed); with no
 * PrismSpace screen in front (a launcher shortcut, a background receiver) the "what happened"
 * sentence is shown as a long toast.
 */
object FailureCenter {
    private val ids = AtomicLong()
    private val hosts = AtomicInteger()
    private val _pending = MutableStateFlow<List<PendingFailure>>(emptyList())
    val pending: StateFlow<List<PendingFailure>> = _pending

    fun report(
        context: Context,
        failure: Failure,
        subject: String? = null,
        action: FailureAction? = null,
        retry: (() -> Unit)? = null,
    ) {
        val recorded = failure.record()
        if (hosts.get() > 0) {
            val item = PendingFailure(ids.incrementAndGet(), recorded, subject, action, retry)
            _pending.update { enqueueFailure(it, item) }
            return
        }
        val appContext = context.applicationContext ?: context
        val body = presentFailure(recorded, subject, action, prismResolver(appContext)).body
        Handler(Looper.getMainLooper()).post { Toast.makeText(appContext, body, Toast.LENGTH_LONG).show() }
    }

    fun dismiss(id: Long) = _pending.update { queue -> queue.filterNot { it.id == id } }

    /** A screen that renders [pending]; returns the detach call. */
    fun attachHost(): () -> Unit {
        hosts.incrementAndGet()
        return { hosts.decrementAndGet() }
    }

    @VisibleForTesting fun reset() { _pending.value = emptyList() }
}
