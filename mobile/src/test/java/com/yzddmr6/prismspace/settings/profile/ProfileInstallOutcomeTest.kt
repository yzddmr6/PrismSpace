package com.yzddmr6.prismspace.settings.profile

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The install verdict is a pure function of post-install facts. `INSTALL_FAILED_ABORTED: User
 * rejected permissions` is what both a vendor installer's own refusal (HyperOS 3, 214 ms after the
 * confirmation was requested) and a real user cancel report, so the status code alone decides nothing.
 */
class ProfileInstallOutcomeTest {

    private val aborted = PackageInstaller.STATUS_FAILURE_ABORTED
    private val success = PackageInstaller.STATUS_SUCCESS
    private val rejected = "INSTALL_FAILED_ABORTED: User rejected permissions"

    // The verdict table ------------------------------------------------------------------------

    @Test fun successStatusWithThePackageAtTheExpectedVersionSucceeds() {
        assertEquals(ProfileInstallOutcome.Succeeded, installVerdict(success, installedVersion = 42, expectedVersion = 42))
    }

    @Test fun successStatusButPackageMissingIsAFailure() {
        assertEquals(ProfileInstallOutcome.Failed("status=0"), installVerdict(success, installedVersion = null, expectedVersion = 42))
    }

    @Test fun failedStatusButPackageAlreadyAtTheNewVersionSucceeds() {
        // A vendor installer may take over, install the app and still abort the session.
        assertEquals(ProfileInstallOutcome.Succeeded, installVerdict(aborted, installedVersion = 43, expectedVersion = 42, message = rejected, elapsedMs = 120))
    }

    @Test fun failedStatusWithAnOlderVersionInstalledIsNotSuccess() {
        // issue #29: an abort must not read as success just because some version of the app is there.
        assertEquals(ProfileInstallOutcome.Cancelled, installVerdict(aborted, installedVersion = 41, expectedVersion = 42, message = rejected, elapsedMs = 8_000))
        assertEquals(ProfileInstallOutcome.Failed("status=0"), installVerdict(success, installedVersion = 41, expectedVersion = 42))
    }

    @Test fun anUnreadableSetVersionFallsBackToTheInstalledFact() {
        assertEquals(ProfileInstallOutcome.Succeeded, installVerdict(aborted, installedVersion = 1, expectedVersion = null, message = rejected))
        assertEquals(ProfileInstallOutcome.Cancelled, installVerdict(aborted, installedVersion = null, expectedVersion = null, message = rejected))
    }

    @Test fun abortFasterThanAHumanIsTheSystemRefusingASingleApk() {
        assertEquals(
            ProfileInstallOutcome.Refused(installerLabel = null, singleApk = true),
            installVerdict(aborted, null, 42, rejected, elapsedMs = 214, apkCount = 1),
        )
    }

    @Test fun refusedSplitSuiteCannotBeHandedToAFileManager() {
        assertEquals(
            ProfileInstallOutcome.Refused(installerLabel = null, singleApk = false),
            installVerdict(aborted, null, 42, rejected, elapsedMs = 214, apkCount = 3),
        )
    }

    @Test fun abortAfterTimeToReadTheDialogIsARealUserCancel() {
        assertEquals(ProfileInstallOutcome.Cancelled, installVerdict(aborted, null, 42, rejected, elapsedMs = 8_000))
    }

    @Test fun abortWithoutTimingIsNotBlamedOnTheSystem() {
        // No confirmation was seen launching, so nothing proves a refusal: do not accuse the ROM.
        assertEquals(ProfileInstallOutcome.Cancelled, installVerdict(aborted, null, 42, rejected, elapsedMs = null))
    }

    @Test fun otherFailuresKeepTheirFullSystemMessage() {
        val message = "INSTALL_FAILED_INSUFFICIENT_STORAGE: Failed to override installation location"
        assertEquals(
            ProfileInstallOutcome.Failed(message),
            installVerdict(PackageInstaller.STATUS_FAILURE_STORAGE, null, 42, message, elapsedMs = 30),
        )
    }

    @Test fun refusalCarriesTheInstallerForTheDialog() {
        assertEquals(
            ProfileInstallOutcome.Refused(installerLabel = "com.miui.packageinstaller/3.0.6", singleApk = true),
            installVerdict(aborted, null, 42, null, elapsedMs = 214, apkCount = 1, installerLabel = "com.miui.packageinstaller/3.0.6"),
        )
    }
}
