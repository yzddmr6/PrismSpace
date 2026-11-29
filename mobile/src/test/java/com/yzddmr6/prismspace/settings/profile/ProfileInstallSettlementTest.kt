package com.yzddmr6.prismspace.settings.profile

import android.content.pm.PackageInstaller
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the dual-space install entry does with each verdict, and the lifecycle of its install button. */
class ProfileInstallSettlementTest {

    private class Recorder : InstallSettlement {
        val installed = mutableListOf<String>()
        val refused = mutableListOf<ProfileInstallOutcome.Refused>()
        val failed = mutableListOf<Failure>()
        override fun installed(pkg: String) { installed += pkg }
        override fun refused(outcome: ProfileInstallOutcome.Refused, detail: String) { refused += outcome }
        override fun failed(failure: Failure) { failed += failure }
    }

    private fun finished(status: Int, installed: Long?, expected: Long? = 7, elapsedMs: Long? = 5_000, pkg: String? = "com.x") =
        FinishedInstall(pkg, status, "msg", installed, expected, elapsedMs, apkCount = 2, installerLabel = null)

    @Test fun aVerifiedSuccessClosesThePreparationOfExactlyThatPackage() {
        val to = Recorder()
        settleInstall(finished(PackageInstaller.STATUS_SUCCESS, installed = 7), to)
        assertEquals(listOf("com.x"), to.installed)
        assertTrue(to.failed.isEmpty())
    }

    @Test fun anAbortedSessionThatInstalledTheAppTakesTheSameCompletionPath() {
        val to = Recorder()
        settleInstall(finished(PackageInstaller.STATUS_FAILURE_ABORTED, installed = 7, elapsedMs = 100), to)
        assertEquals(listOf("com.x"), to.installed)
    }

    @Test fun aSuccessStatusWithoutThePackageIsReportedAsRejectedAndNeverCompletes() {
        val to = Recorder()
        settleInstall(finished(PackageInstaller.STATUS_SUCCESS, installed = null), to)
        assertTrue(to.installed.isEmpty())
        assertEquals(FailureReason.InstallRejectedBySystem, to.failed.single().reason)
    }

    @Test fun aUserCancelIsInstallCancelledAndKeepsTheItemPending() {
        val to = Recorder()
        settleInstall(finished(PackageInstaller.STATUS_FAILURE_ABORTED, installed = null), to)
        assertTrue(to.installed.isEmpty())
        assertEquals(FailureReason.InstallCancelled, to.failed.single().reason)
    }

    @Test fun anInstallerRefusalGoesToTheRefusalDialog() {
        val to = Recorder()
        settleInstall(finished(PackageInstaller.STATUS_FAILURE_ABORTED, installed = null, elapsedMs = 200), to)
        assertEquals(listOf(ProfileInstallOutcome.Refused(null, singleApk = false)), to.refused)
        assertTrue(to.failed.isEmpty())
    }

    // Install button lifecycle -----------------------------------------------------------------

    @Test fun aSecondTapWhileTheSessionRunsDoesNotReplaceIt() {
        val sessions = InstallSessions()
        val first = sessions.begin("com.x", "X")!!
        first.sessionId = 11

        assertNull(sessions.begin("com.x", "X"))
        assertTrue(sessions["com.x"] === first)
        assertEquals(setOf("com.x"), sessions.busy.value)

        sessions.finish("com.x")
        assertEquals(emptySet<String>(), sessions.busy.value)
        assertTrue(sessions.begin("com.x", "X") != null)
    }

    @Test fun aSessionTheSystemDroppedAfterItsConfirmationIsStale() {
        val sessions = InstallSessions()
        sessions.begin("writing", "W")!!.apply { sessionId = 1 }
        sessions.begin("confirming", "C")!!.apply { sessionId = 2; pendingAt = 10 }
        sessions.begin("dropped", "D")!!.apply { sessionId = 3; pendingAt = 10 }

        assertEquals(listOf("dropped"), sessions.stale { id -> id != 3 })
    }

    // Back from "install unknown apps" ---------------------------------------------------------

    @Test fun aGrantedPermissionContinuesTheWaitingInstallWithoutAnotherTap() {
        val resume = UnknownSourcesResume()
        resume.await("com.x", "X")
        assertEquals(UnknownSourcesResume.Step.Continue("com.x", "X"), resume.onResume(granted = true))
        assertNull("continued once", resume.onResume(granted = true))
    }

    @Test fun aMissingPermissionIsExplainedOnceThenContinuesWhenGranted() {
        val resume = UnknownSourcesResume()
        resume.await("com.x", "X")
        assertEquals(UnknownSourcesResume.Step.Remind("com.x", "X"), resume.onResume(granted = false))
        assertNull(resume.onResume(granted = false))
        assertEquals(UnknownSourcesResume.Step.Continue("com.x", "X"), resume.onResume(granted = true))
    }

    @Test fun nothingWaitingDoesNothing() {
        assertNull(UnknownSourcesResume().onResume(granted = true))
    }
}
