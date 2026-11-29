package com.yzddmr6.prismspace.bridge

import android.content.Context
import com.yzddmr6.prismspace.failure.record
import com.yzddmr6.prismspace.shuttle.DEFAULT_SYNC_TIMEOUT_MS
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.shuttle.ShuttleProvider
import com.yzddmr6.prismspace.shuttle.runBoundedOutcome
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId

object Bridge {
    fun inProfile(context: Context, target: ProfileTarget) = ProfileBridgeEndpoint(context, target)
    fun inParent(context: Context, target: ParentTarget) = ParentBridgeEndpoint(context, target)
    fun at(context: Context, target: ProfileTarget) = DestinationBridgeEndpoint(context, target.handle)
    fun at(context: Context, target: ParentTarget) = DestinationBridgeEndpoint(context, target.handle)
    fun at(context: Context, target: BridgeTarget) = when (target) {
        is ProfileTarget -> at(context, target)
        is ParentTarget -> at(context, target)
    }
}

class ProfileBridgeEndpoint internal constructor(
    private val context: Context,
    private val target: ProfileTarget,
) {
    /** [onLateAnswer]: an answer that arrives after [timeoutMs] (the caller got `space_not_responding`). */
    @JvmOverloads
    fun <R> execute(
        command: ProfileCommand<R>,
        timeoutMs: Long? = DEFAULT_SYNC_TIMEOUT_MS,
        onLateAnswer: ((ShuttleOutcome<R>) -> Unit)? = null,
    ): ShuttleOutcome<R> =
        executeCommand(context, target.handle, command, timeoutMs, onLateAnswer)
}

class ParentBridgeEndpoint internal constructor(
    private val context: Context,
    private val target: ParentTarget,
) {
    @JvmOverloads
    fun <R> execute(command: ParentCommand<R>, timeoutMs: Long? = DEFAULT_SYNC_TIMEOUT_MS): ShuttleOutcome<R> =
        executeCommand(context, target.handle, command, timeoutMs)
}

class DestinationBridgeEndpoint internal constructor(
    private val context: Context,
    private val target: android.os.UserHandle,
) {
    @JvmOverloads
    fun <R> execute(command: DestinationCommand<R>, timeoutMs: Long? = DEFAULT_SYNC_TIMEOUT_MS): ShuttleOutcome<R> =
        executeCommand(context, target, command, timeoutMs)
}

private fun <R> executeCommand(
    context: Context,
    target: android.os.UserHandle,
    command: BridgeCommand<R>,
    timeoutMs: Long?,
    onLateAnswer: ((ShuttleOutcome<R>) -> Unit)? = null,
): ShuttleOutcome<R> {
    val targetUser = target.toId()
    val outcome = when {
        target == Users.current() -> BridgeWire.decode(command, BridgeDispatcher.dispatch(context, command))
        timeoutMs == null -> ShuttleProvider.call(context, target, command)
        else -> runBoundedOutcome(timeoutMs, command.id, targetUser, onLateAnswer) { ShuttleProvider.call(context, target, command) }
    }
    // Every cross-space failure gets its one record here, with the operation, the target user and
    // the detail the failing side gave; whoever presents it later does not record it again.
    return when (outcome) {
        is ShuttleOutcome.Value -> outcome
        is ShuttleOutcome.Failed -> outcome.copy(failure = outcome.failure.copy(targetUser = targetUser).record())
    }
}
