package com.yzddmr6.prismspace.shuttle

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

const val DEFAULT_SYNC_TIMEOUT_MS = 4_500L

enum class ShuttleNotReadyCause {
	PermissionDenied,
	UnknownAuthority,
	PermissionPresentCallFailed,
}

/**
 * The result of one cross-space call: a value, or the catalogue [Failure] that ended it.
 * [notReady] keeps the transport-level class of a [FailureReason.SpaceDisconnected] failure for
 * bridge-health classification only; it never changes what the user is told.
 */
sealed class ShuttleOutcome<out R> {
	data class Value<out R>(val value: R?) : ShuttleOutcome<R>()
	data class Failed(val failure: Failure, val notReady: ShuttleNotReadyCause? = null) : ShuttleOutcome<Nothing>()

	fun isAvailable() = this is Value<*>

	fun failureOrNull(): Failure? = (this as? Failed)?.failure

	fun diagnosticValue(): String = when (this) {
		is Value -> "ok"
		is Failed -> "failed:${failure.reason.code}" + (notReady?.let { ":$it" } ?: "")
	}
}

/** Reasons that say the target user cannot serve calls at all (as opposed to a call that failed). */
val SPACE_UNAVAILABLE: Set<FailureReason> =
	setOf(FailureReason.SpaceMissing, FailureReason.SpacePaused, FailureReason.SpaceLocked)

fun classifyShuttleNotReadyCause(error: RuntimeException, permissionGranted: Boolean): ShuttleNotReadyCause? =
	when (error) {
		is SecurityException ->
			if (permissionGranted) ShuttleNotReadyCause.PermissionPresentCallFailed
			else ShuttleNotReadyCause.PermissionDenied
		is IllegalArgumentException ->
			if (error.message?.contains("Unknown authority", ignoreCase = true) == true) {
				ShuttleNotReadyCause.UnknownAuthority
			} else null
		else -> null
	}

/** Bridge availability gate: a call to another user proceeds only when that user is running, not
 *  in quiet mode and credential-unlocked. Calls into the current user are never gated. The gate
 *  knows which boundary it hit, so it answers with the reason rather than a yes/no. */
fun availabilityFailureReason(isCurrent: Boolean, running: Boolean, quiet: Boolean, unlocked: Boolean): FailureReason? = when {
	isCurrent -> null
	!running || quiet -> FailureReason.SpacePaused
	!unlocked -> FailureReason.SpaceLocked
	else -> null
}

/**
 * Runs [block] for at most [timeoutMs]. Past it the caller gets `space_not_responding` — "no answer
 * yet", never "disconnected" — while the call goes on; an answer that still arrives is handed to
 * [onLate] (the event a waiting caller may judge on), exactly once and only when the caller did not get it.
 */
internal fun <R> runBoundedOutcome(
	timeoutMs: Long,
	operation: String,
	targetUser: Int?,
	onLate: ((ShuttleOutcome<R>) -> Unit)? = null,
	block: () -> ShuttleOutcome<R>,
): ShuttleOutcome<R> {
	val latch = CountDownLatch(1)
	val value = AtomicReference<ShuttleOutcome<R>>()
	// Whoever sets this first decides who sees the answer: the caller (in time) or [onLate] (late).
	val claimed = AtomicBoolean(false)
	Thread {
		val outcome = try {
			block()
		} catch (e: Throwable) {
			ShuttleOutcome.Failed(Failure(FailureReason.Unexpected, operation, e.failureDetail(), targetUser))
		}
		value.set(outcome)
		if (claimed.compareAndSet(false, true)) latch.countDown()
		else onLate?.let { late -> runCatching { late(outcome) } }
	}.apply { isDaemon = true; name = "Shuttle-outcome-bounded" }.start()
	if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return value.get()
	if (claimed.compareAndSet(false, true))
		return ShuttleOutcome.Failed(Failure(FailureReason.SpaceNotResponding, operation, "timeoutMs=$timeoutMs", targetUser))
	// The answer arrived between the timeout and the claim: it is in time after all.
	latch.await()
	return value.get()
}

/** Pauses between null-response retries: 2 s in total, the self-heal time recorded on HyperOS (ShuttleProvider). */
internal val BRIDGE_CALL_RETRY_DELAYS_MS = longArrayOf(200L, 300L, 500L, 1_000L)

/**
 * Calls [call] until it answers non-null: once, then once after each pause of [delaysMs]. Null when
 * every call answered null (or a pause was interrupted). [log] gets (null answers so far, recovered).
 */
internal fun <T : Any> retryNullResponses(
	delaysMs: LongArray,
	call: () -> T?,
	sleep: (Long) -> Unit,
	log: (Int, Boolean) -> Unit = { _, _ -> },
): T? {
	var nulls = 0
	while (true) {
		call()?.let { answer ->
			if (nulls > 0) log(nulls, true)
			return answer
		}
		if (nulls >= delaysMs.size) return null
		nulls++
		log(nulls, false)
		try {
			sleep(delaysMs[nulls - 1])
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			return null
		}
	}
}

data class ShuttleHealth(
	val profileId: Int,
	val running: Boolean,
	val quietMode: Boolean,
	val unlocked: Boolean,
	val forwardGrant: Boolean,
	val backwardGrant: Boolean,
	val ping: ShuttleOutcome<Boolean>,
	val forwardGrantCheck: Int = if (forwardGrant) 0 else -1,
	val backwardGrantCheck: Int = if (backwardGrant) 0 else -1,
	/** Profile-side own-package state as seen from the parent; null when the query failed. */
	val packageEnabled: Boolean? = null,
	val packageSuspended: Boolean? = null,
) {
	val available: Boolean get() = running && !quietMode && unlocked && ping is ShuttleOutcome.Value

	/** The probe was made and the other side did not answer within its bound (as opposed to an
	 *  answered failure or an environment fact): no evidence about the connection either way. */
	fun isUnanswered(): Boolean {
		val failed = ping as? ShuttleOutcome.Failed ?: return false
		return running && !quietMode && unlocked && failed.notReady == null && failed.failure.reason == FailureReason.SpaceNotResponding
	}

	/** Only a served or transport failure against a running, awake, unlocked profile is a
	 *  bridge-transient debounce candidate: grant/authority losses ([ShuttleOutcome.Failed.notReady])
	 *  are structural, and paused / locked / missing are environment facts. */
	fun isTransientBridgeFailure(): Boolean {
		val failed = ping as? ShuttleOutcome.Failed ?: return false
		return running && !quietMode && unlocked && failed.notReady == null && failed.failure.reason !in SPACE_UNAVAILABLE
	}

	fun diagnosticLine(): String =
		"shuttleHealth profile=$profileId running=$running quietMode=$quietMode unlocked=$unlocked " +
			"forwardGrant=$forwardGrant forwardGrantCheck=$forwardGrantCheck " +
			"backwardGrant=$backwardGrant backwardGrantCheck=$backwardGrantCheck " +
			"pkgEnabled=${packageEnabled?.toString() ?: "-"} pkgSuspended=${packageSuspended?.toString() ?: "-"} " +
			"ping=${ping.diagnosticValue()} available=$available"
}
