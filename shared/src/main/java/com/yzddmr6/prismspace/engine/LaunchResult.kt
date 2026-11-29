package com.yzddmr6.prismspace.engine

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason

/** Outcome of a launch attempt.
 *  Lives in `shared` because PrismManager returns it and shared cannot depend on mobile. */
sealed class LaunchResult {
    object Ok : LaunchResult()
    data class Failed(val failure: Failure) : LaunchResult()
}

/**
 * The launch-readiness codes [PrismManager.ensureAppFreeToLaunch] reports, as catalogue failures.
 * They are typed outcomes of our own check, not exception text: a package that is gone is
 * `app_missing`; one that stays suspended after the profile owner lifted its own suspension is
 * held by another manager; anything else is a launch failure with the code as evidence.
 */
fun launchReadinessFailure(code: String, packageName: String, targetUser: Int?): Failure? = when (code) {
    "" -> null
    "not_installed", "not_found" -> Failure(FailureReason.AppMissing, LAUNCH_OPERATION, "pkg=$packageName readiness=$code", targetUser)
    "still_suspended" -> Failure(FailureReason.AppFrozenByOther, LAUNCH_OPERATION, "pkg=$packageName readiness=$code", targetUser)
    else -> Failure(FailureReason.LaunchFailed, LAUNCH_OPERATION, "pkg=$packageName readiness=$code", targetUser)
}

const val LAUNCH_OPERATION = "app.launch"
