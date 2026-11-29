package com.yzddmr6.prismspace.settings.profile

import android.content.pm.PackageInstaller
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.space.HandoffEvidence
import com.yzddmr6.prismspace.space.HandoffVerdict
import com.yzddmr6.prismspace.space.classifyHandoff

/**
 * What actually happened to a profile-side PackageInstaller session, once the raw status code has
 * been read together with the real package state.
 */
sealed class ProfileInstallOutcome {
    /** The app is installed in this profile at the copied set's version, whatever the session reported. */
    object Succeeded : ProfileInstallOutcome()

    /**
     * The session was aborted and the app is not there. `STATUS_FAILURE_ABORTED` is what a user's
     * cancel and a vendor installer's own refusal both report (HyperOS 3: 214 ms after the
     * confirmation), so it names no one: "the installation did not finish" (V10).
     */
    object NotCompleted : ProfileInstallOutcome()

    /** Any other failure; [message] is the untruncated system status message. */
    data class Failed(val message: String) : ProfileInstallOutcome()
}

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
 * package is not there is a failure. An abort without the app is [ProfileInstallOutcome.NotCompleted]:
 * the code cannot tell a user's cancel from the installer's own refusal, and time is no evidence.
 *
 * @param installedVersion the version installed for this user now; null = not installed.
 * @param expectedVersion the version of the copied set; null = unreadable.
 */
fun installVerdict(
    status: Int,
    installedVersion: Long?,
    expectedVersion: Long?,
    message: String? = null,
): ProfileInstallOutcome {
    val verdict = classifyHandoff(
        HandoffEvidence(
            codeSignalsCancel = status == PackageInstaller.STATUS_FAILURE_ABORTED,
            goalReached = installReached(installedVersion, expectedVersion),
        )
    )
    return when (verdict) {
        HandoffVerdict.Succeeded -> ProfileInstallOutcome.Succeeded
        HandoffVerdict.NotCompleted, HandoffVerdict.SystemRefused -> ProfileInstallOutcome.NotCompleted
        HandoffVerdict.Pending -> ProfileInstallOutcome.Failed(message ?: "status=$status")
    }
}

/** The facts of one finished session, read when its result arrives. [installerLabel] is diagnostics only. */
internal data class FinishedInstall(
    val pkg: String?,
    val status: Int,
    val message: String?,
    val installedVersion: Long?,
    val expectedVersion: Long?,
    val installerLabel: String?,
)

/** What the entry does with a verdict. Production: [ProfileApkInstaller]; tests fake it. */
internal interface InstallSettlement {
    /** Verified installed: shown here, and the main space closes the pending preparation of exactly [pkg]. */
    fun installed(pkg: String)
    /** Any other result, through the failure carrier. */
    fun failed(failure: Failure)
}

/** Settles one finished session through [to] by its [installVerdict]; returns the verdict. */
internal fun settleInstall(finished: FinishedInstall, to: InstallSettlement): ProfileInstallOutcome {
    val outcome = installVerdict(finished.status, finished.installedVersion, finished.expectedVersion, finished.message)
    val facts = "pkg=${finished.pkg} status=${finished.status} installed=${finished.installedVersion} " +
        "expected=${finished.expectedVersion} installer=${finished.installerLabel ?: "-"}"
    when (outcome) {
        ProfileInstallOutcome.Succeeded -> finished.pkg?.takeIf { it.isNotBlank() }?.let(to::installed)
        // install_cancelled keeps its code and its next step (去安装); its copy names no one.
        ProfileInstallOutcome.NotCompleted -> to.failed(Failure(FailureReason.InstallCancelled, INSTALL_OPERATION, "$facts message=${finished.message}"))
        is ProfileInstallOutcome.Failed ->
            to.failed(Failure(FailureReason.InstallRejectedBySystem, INSTALL_OPERATION, "$facts message=${outcome.message}"))
    }
    return outcome
}

internal const val INSTALL_OPERATION = "install.session"
