package com.yzddmr6.prismspace.failure

import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.util.Users

/** The single rolling-log line of one failure. Pure, so its shape is testable. */
fun failureLogLine(failure: Failure, fromUser: Int): String =
    "op=${failure.operation} reason=${failure.reason.code} from=$fromUser " +
        "target=${failure.targetUser?.toString() ?: "-"} detail=${failure.detail?.replace('\n', ' ') ?: "-"}"

/**
 * Writes the one record a failure gets and marks it [Failure.recorded]. Idempotent: a failure that
 * already has its record (the bridge records every cross-space failure it returns) is passed through.
 */
fun Failure.record(): Failure {
    if (recorded) return this
    DiagnosticLog.w(FAILURE_TAG, failureLogLine(this, runCatching { Users.currentId() }.getOrDefault(-1)))
    return copy(recorded = true)
}

const val FAILURE_TAG = "Prism.Failure"
