package com.yzddmr6.prismspace.clone

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution.Unavailable.Reason
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.prism.service.FileTransferResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The add ladder: gate → system-app policy → privileged install (live channel) → normal preparation.
 * Replaces the planCloneRoute decision matrix row by row, and pins the three outcomes.
 */
class CloneExecutorTest {

    // Route 2: normal preparation ------------------------------------------------------------

    @Test fun `normal mode copies the complete apk set and ends Prepared, never Installed`() {
        val ports = FakeClonePorts()
        val steps = executor(ports, FakeChannel.normal()).steps(source("a"))

        assertEquals(listOf(CloneProgress.Checking, CloneProgress.Copying, CloneResult.Prepared(fallback = null)), steps)
        assertEquals(listOf("gate", "apks:a:2", "import:a:2", "record:a:content://media/a"), ports.events)
    }

    @Test fun `an unreadable apk set fails as source_unreadable and copies nothing`() {
        val ports = FakeClonePorts(apks = { emptyList() })
        val result = executor(ports, FakeChannel.normal()).steps(source("a")).last()

        assertEquals(FailureReason.SourceUnreadable, (result as CloneResult.Failed).failure.reason)
        assertEquals(0, ports.count("import"))
        assertEquals(0, ports.count("record"))
    }

    @Test fun `a failed copy keeps its reason and records no preparation`() {
        val ports = FakeClonePorts(import = { _, _ -> FileTransferResult.Failed(Failure(FailureReason.SpaceNotResponding, "bridge.import_apk_set")) })
        val result = executor(ports, FakeChannel.normal()).steps(source("a")).last()

        assertEquals(FailureReason.SpaceNotResponding, (result as CloneResult.Failed).failure.reason)
        assertTrue(result.failure.retryable())
        assertEquals(0, ports.count("record"))
    }

    // Route 1: privileged install -----------------------------------------------------------

    @Test fun `a ready su channel installs, then runs the post-install step through the same channel`() {
        val ports = FakeClonePorts()
        val steps = executor(ports, FakeChannel.ready(PrivilegedTransport.SU)).steps(source("a"))

        assertEquals(listOf(CloneProgress.Checking, CloneProgress.Installing(PrivilegedTransport.SU), CloneResult.Installed(PrivilegedTransport.SU)), steps)
        assertEquals(listOf("gate", "install:a:SU", "after:a:SU"), ports.events)
    }

    @Test fun `a ready Shizuku channel installs and gets the same post-install step`() {
        val ports = FakeClonePorts()
        val result = executor(ports, FakeChannel.ready(PrivilegedTransport.SHIZUKU)).steps(source("a")).last()

        assertEquals(CloneResult.Installed(PrivilegedTransport.SHIZUKU), result)
        assertEquals(listOf("gate", "install:a:SHIZUKU", "after:a:SHIZUKU"), ports.events)
    }

    @Test fun `a privileged install command that ran and failed ends Failed and never falls to the normal route`() {
        val refused = Failure(FailureReason.InstallRejectedBySystem, CLONE_OPERATION, "pm said no")
        for (transport in PrivilegedTransport.values()) {
            val ports = FakeClonePorts(install = { _, _ -> refused })
            val result = executor(ports, FakeChannel.ready(transport)).steps(source("a")).last()

            assertEquals(CloneResult.Failed(refused), result)
            assertEquals(0, ports.count("apks"))
            assertEquals(0, ports.count("import"))
            assertEquals(0, ports.count("after"))
        }
    }

    @Test fun `a channel that cannot be obtained falls to the normal route and names the reason`() {
        val cases = mapOf(
            Reason.ShizukuNotRunning to CloneFallback(PrivilegedTransport.SHIZUKU, FailureReason.ShizukuNotRunning),
            Reason.ShizukuNotAuthorized to CloneFallback(PrivilegedTransport.SHIZUKU, FailureReason.ShizukuNotAuthorized),
            Reason.RootDenied to CloneFallback(PrivilegedTransport.SU, FailureReason.RootDenied),
        )
        for ((reason, fallback) in cases) {
            val ports = FakeClonePorts()
            val log = mutableListOf<String>()
            val result = executor(ports, FakeChannel.unavailable(reason), log).steps(source("a")).last()

            assertEquals(CloneResult.Prepared(fallback), result)
            assertEquals(0, ports.count("install"))
            assertEquals(1, ports.count("import"))
            assertEquals(listOf("op=clone.add route=normal tried=[privileged:fail(${fallback.reason.code}),normal:ok]"), log)
        }
    }

    @Test fun `the channel is resolved live on every add, after the gate`() {
        val channel = FakeChannel.ready(PrivilegedTransport.SU)
        val executor = executor(FakeClonePorts(), channel)
        executor.steps(source("a"))
        executor.steps(source("b"))

        assertEquals(2, channel.resolves)
    }

    // Gate -------------------------------------------------------------------------------------

    @Test fun `an unusable space ends with the space reason and has no side effect`() {
        val expected = mapOf(
            SpaceUsability.NotProvisioned to FailureReason.SpaceMissing,
            SpaceUsability.Suspended to FailureReason.SpacePaused,
            SpaceUsability.LockedNeedsUnlock to FailureReason.SpaceLocked,
            SpaceUsability.BridgeNotReady to FailureReason.SpaceDisconnected,
            SpaceUsability.Unknown to FailureReason.SpaceStateUnknown,
        )
        for ((usability, reason) in expected) {
            val ports = FakeClonePorts(usability = usability)
            val channel = FakeChannel.ready(PrivilegedTransport.SU)
            val steps = executor(ports, channel).steps(source("a", system = usability == SpaceUsability.Unknown))

            assertEquals(reason, (steps.last() as CloneResult.Failed).failure.reason)
            assertEquals(listOf("gate"), ports.events)
            assertEquals("no channel is resolved before a certain refusal", 0, channel.resolves)
        }
    }

    // System apps ------------------------------------------------------------------------------

    @Test fun `a system app goes through the dual-space policy whatever the mode, with no channel and no copy`() {
        for (channel in listOf(FakeChannel.normal(), FakeChannel.ready(PrivilegedTransport.SU), FakeChannel.ready(PrivilegedTransport.SHIZUKU))) {
            val ports = FakeClonePorts()
            val steps = executor(ports, channel).steps(source("sys", system = true))

            assertEquals(listOf(CloneProgress.Checking, CloneProgress.EnablingSystemApp, CloneResult.Installed(transport = null)), steps)
            assertEquals(listOf("gate", "system:sys"), ports.events)
            assertEquals(0, channel.resolves)
        }
    }

    @Test fun `a system app the policy refuses ends Failed with the policy reason`() {
        val refused = Failure(FailureReason.PolicyRestricted, CLONE_OPERATION)
        val ports = FakeClonePorts(systemEnable = { refused })
        assertEquals(CloneResult.Failed(refused), executor(ports, FakeChannel.normal()).steps(source("sys", system = true)).last())
    }

    // Channel helpers --------------------------------------------------------------------------

    @Test fun `ResolveOnce asks the real executor once for any number of adds`() {
        val channel = FakeChannel.ready(PrivilegedTransport.SHIZUKU)
        val once = ResolveOnce(channel)
        val executor = executor(FakeClonePorts(), once)
        repeat(3) { executor.steps(source("p$it")) }

        assertEquals(1, channel.resolves)
    }

    @Test fun `NoPrivilege prepares even when a privileged mode would be ready`() = runBlocking {
        val ports = FakeClonePorts()
        assertEquals(CloneResult.Prepared(null), executor(ports, NoPrivilege).steps(source("a")).last())
        assertEquals(0, ports.count("install"))
    }

    // What the confirm sheet names -------------------------------------------------------------

    @Test fun `the confirm sheet names the selected mode and system apps by their policy route`() {
        assertEquals(CloneMethod.SystemEnable, cloneMethod(systemApp = true, mode = PrismMode.Root))
        assertEquals(CloneMethod.Root, cloneMethod(systemApp = false, mode = PrismMode.Root))
        assertEquals(CloneMethod.Shizuku, cloneMethod(systemApp = false, mode = PrismMode.Shizuku))
        assertEquals(CloneMethod.Normal, cloneMethod(systemApp = false, mode = PrismMode.Normal))
    }

    @Test fun `transient reasons are retryable and decisions by the user or the system are not`() {
        listOf(FailureReason.SourceUnreadable, FailureReason.SpaceNotResponding, FailureReason.ShizukuNoResponse).forEach {
            assertTrue(it.code, Failure(it, CLONE_OPERATION).retryable())
        }
        listOf(FailureReason.InstallRejectedBySystem, FailureReason.SpacePaused, FailureReason.RootDenied).forEach {
            assertEquals(it.code, false, Failure(it, CLONE_OPERATION).retryable())
        }
    }
}
