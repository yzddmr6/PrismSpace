package com.yzddmr6.prismspace.settings.profile

import android.content.pm.PackageInstaller
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.space.HandoffEvidence
import com.yzddmr6.prismspace.space.HandoffVerdict
import com.yzddmr6.prismspace.space.classifyHandoff

/**
 * What actually happened to a profile-side PackageInstaller session, once the raw status code has
 * been read together with the real package state and the time the user had to answer.
 */
sealed class ProfileInstallOutcome {
    /** The app is installed in this profile at the copied set's version, whatever the session reported. */
    object Succeeded : ProfileInstallOutcome()

    /** The system installer aborted before a human could have answered its confirmation. */
    data class Refused(val installerLabel: String?, val singleApk: Boolean) : ProfileInstallOutcome()

    /** The user answered the confirmation with "cancel". */
    object Cancelled : ProfileInstallOutcome()

    /** Any other failure; [message] is the untruncated system status message. */
    data class Failed(val message: String) : ProfileInstallOutcome()
}

/**
 * Below this a human could not have read and answered the system confirm dialog, so an abort is the
 * installer's own refusal. MIUI's InstallStart lifecycle alone is ~260 ms; the refusal observed on
 * HyperOS 3 arrived 214 ms after the confirmation was requested.
 */
internal const val INSTALL_CONFIRM_INTERACTION_MS = 1_500L

/**
 * The goal of an install, from post-install facts only: the package is installed for this user at a
 * version not below the one the copied set carries. [expectedVersion] null = the set's version could
 * not be read; being installed is then the fact.
 */
fun installReached(installedVersion: Long?, expectedVersion: Long?): Boolean =
    installedVersion != null && (expectedVersion == null || installedVersion >= expectedVersion)

/**
 * The verdict of one finished session. Pure: every Android fact is passed in. Success is decided by
 * [installReached] alone — a failure status whose package is there at the expected version is a
 * success (vendor installers install and still abort, cf. F-Droid #2837), and a success status whose
 * package is not there is a failure.
 *
 * `INSTALL_FAILED_ABORTED: User rejected permissions` is returned both by a genuine user cancel and
 * by a vendor installer refusing on its own, so the code alone is never enough: [elapsedMs] (from the
 * confirmation being shown) separates a refusal from a human tap.
 *
 * @param installedVersion the version installed for this user now; null = not installed.
 * @param expectedVersion the version of the copied set; null = unreadable.
 * @param apkCount number of files in the APK set; a split suite cannot be handed to a file manager.
 * @param installerLabel "<package>/<versionName>" of the confirmation activity, for the dialog.
 */
fun installVerdict(
    status: Int,
    installedVersion: Long?,
    expectedVersion: Long?,
    message: String? = null,
    elapsedMs: Long? = null,
    apkCount: Int = 1,
    installerLabel: String? = null,
): ProfileInstallOutcome {
    val verdict = classifyHandoff(
        HandoffEvidence(
            codeSignalsCancel = status == PackageInstaller.STATUS_FAILURE_ABORTED,
            goalReached = installReached(installedVersion, expectedVersion),
            elapsedMs = elapsedMs,
            precheckRefused = false,
            userInteractionThresholdMs = INSTALL_CONFIRM_INTERACTION_MS,
        )
    )
    return when (verdict) {
        HandoffVerdict.Succeeded -> ProfileInstallOutcome.Succeeded
        HandoffVerdict.SystemRefused -> ProfileInstallOutcome.Refused(installerLabel, singleApk = apkCount == 1)
        HandoffVerdict.UserCancelled -> ProfileInstallOutcome.Cancelled
        HandoffVerdict.Pending -> ProfileInstallOutcome.Failed(message ?: "status=$status")
    }
}

/** The facts of one finished session, read when its result arrives. */
internal data class FinishedInstall(
    val pkg: String?,
    val status: Int,
    val message: String?,
    val installedVersion: Long?,
    val expectedVersion: Long?,
    val elapsedMs: Long?,
    val apkCount: Int,
    val installerLabel: String?,
)

/** What the entry does with a verdict. Production: [ProfileApkInstaller]; tests fake it. */
internal interface InstallSettlement {
    /** Verified installed: shown here, and the main space closes the pending preparation of exactly [pkg]. */
    fun installed(pkg: String)
    /** The installer refused before a human could answer: the entry's refusal dialog. */
    fun refused(outcome: ProfileInstallOutcome.Refused, detail: String)
    /** Any other failure, through the failure carrier. */
    fun failed(failure: Failure)
}

/** Settles one finished session through [to] by its [installVerdict]; returns the verdict. */
internal fun settleInstall(finished: FinishedInstall, to: InstallSettlement): ProfileInstallOutcome {
    val outcome = installVerdict(
        finished.status, finished.installedVersion, finished.expectedVersion,
        finished.message, finished.elapsedMs, finished.apkCount, finished.installerLabel,
    )
    val facts = "pkg=${finished.pkg} status=${finished.status} installed=${finished.installedVersion} " +
        "expected=${finished.expectedVersion} elapsedMs=${finished.elapsedMs}"
    when (outcome) {
        ProfileInstallOutcome.Succeeded -> finished.pkg?.takeIf { it.isNotBlank() }?.let(to::installed)
        is ProfileInstallOutcome.Refused -> to.refused(outcome, "$facts message=${finished.message} installer=${finished.installerLabel}")
        ProfileInstallOutcome.Cancelled -> to.failed(Failure(FailureReason.InstallCancelled, INSTALL_OPERATION, facts))
        is ProfileInstallOutcome.Failed ->
            to.failed(Failure(FailureReason.InstallRejectedBySystem, INSTALL_OPERATION, "$facts message=${outcome.message}"))
    }
    return outcome
}

internal const val INSTALL_OPERATION = "install.session"
