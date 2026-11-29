package com.yzddmr6.prismspace.prism.service

import android.content.Context
import com.yzddmr6.prismspace.bridge.Bridge
import com.yzddmr6.prismspace.bridge.BridgeCommand
import com.yzddmr6.prismspace.bridge.BridgeTarget
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.DestinationCommand
import com.yzddmr6.prismspace.bridge.ProfileCommand
import com.yzddmr6.prismspace.bridge.ProfileTarget
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.record
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome

/**
 * One cross-space call into the dual space. The bridge's own availability gate is the only
 * precondition (no separate health preflight); a missing space is `space_missing`.
 */
internal fun <R> runProfileBridgeOperation(
    context: Context,
    target: ProfileTarget? = BridgeTargets.profile(),
    timeoutMs: Long? = null,
    command: ProfileCommand<R>,
): ShuttleOutcome<R> =
    target?.let { Bridge.inProfile(context, it).execute(command, timeoutMs) } ?: spaceMissing(command)

/** One cross-space call into the user that owns a file (local dispatch when that is the current user). */
internal fun <R> runDestinationBridgeOperation(
    context: Context,
    target: BridgeTarget?,
    timeoutMs: Long? = null,
    command: DestinationCommand<R>,
): ShuttleOutcome<R> =
    target?.let { Bridge.at(context, it).execute(command, timeoutMs) } ?: spaceMissing(command)

private fun spaceMissing(command: BridgeCommand<*>): ShuttleOutcome.Failed =
    ShuttleOutcome.Failed(Failure(FailureReason.SpaceMissing, command.id, "no managed dual space").record())
