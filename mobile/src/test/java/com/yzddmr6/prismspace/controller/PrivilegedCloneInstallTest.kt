package com.yzddmr6.prismspace.controller

import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.FakePrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.ManualClock
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one privileged install: the su command and the one-shot Shizuku worker lifecycle. */
class PrivilegedCloneInstallTest {

    private fun verdict(attempt: com.yzddmr6.prismspace.failure.Failure?, vararg readings: Boolean?) = runBlocking {
        val queue = ArrayDeque(readings.toList())
        verifyInstall("com.x", 22, attempt, installed = { if (queue.size > 1) queue.removeFirst() else queue.first() },
            clock = ManualClock(stepMs = 250))
    }

    // V16: the package being there decides, not the words pm printed.
    @Test fun suOutputWithoutTheExpectedWordsIsAddedWhenThePackageIsThere() {
        val shell = FakePrivilegedShell(PrivilegedTransport.SU, output = listOf("Package com.x installed for user 22 (vendor wording)"))
        val attempt = suInstallExisting("com.x", 22, shell)
        assertEquals(listOf("pm install-existing --user 22 com.x"), shell.commands)
        assertNull(verdict(attempt, true))
    }

    @Test fun suThatAnsweredAndThePackageIsAbsentIsTheSystemRefusing() {
        val shell = FakePrivilegedShell(PrivilegedTransport.SU, output = listOf("Package com.x installed for user: 22"))
        assertEquals(FailureReason.InstallRejectedBySystem, verdict(suInstallExisting("com.x", 22, shell), false)?.reason)
    }

    @Test fun suWithNoOutputIsRootDeniedUnlessThePackageIsThere() {
        val denied = suInstallExisting("com.x", 22, FakePrivilegedShell(PrivilegedTransport.SU, output = null))
        assertEquals(FailureReason.RootDenied, verdict(denied, false)?.reason)
        assertNull(verdict(denied, true))
    }

    // V7: a Shizuku worker that dispatched without seeing the install yet is not a refusal.
    @Test fun aSlowShizukuInstallSeenAfterTheWorkerAnsweredIsAdded() {
        val dispatched = PrivilegedCloneReply(0, null, "install dispatched, not yet seen").failure("com.x", 22)
        assertNull(verdict(dispatched, false, false, false, true))
        assertEquals(FailureReason.InstallRejectedBySystem, verdict(dispatched, false)?.reason)
    }

    @Test fun aReportedInstallThatIsNotThereIsNotAddedAndAnUnreadableOneIsNotClaimed() {
        assertEquals(FailureReason.InstallRejectedBySystem, verdict(null, false)?.reason)
        assertEquals(FailureReason.Unexpected, verdict(null, null)?.reason)
    }

    private class FakeServices(val connect: ((String) -> Unit, () -> Unit) -> Unit) : OneShotServices<String> {
        val bound = mutableListOf<String>()
        val removed = mutableListOf<String>()
        override fun bind(tag: String, onConnected: (String) -> Unit, onDisconnected: () -> Unit) {
            bound += tag
            connect(onConnected, onDisconnected)
        }
        override fun remove(tag: String) { removed += tag }
    }

    private fun <T> run(services: FakeServices, timeoutMs: Long = 1_000, use: suspend (String) -> T, noResponse: (String) -> T) =
        runBlocking { withOneShotService(services, "clone-p-1", timeoutMs, noResponse, use) }

    @Test fun anAnsweredWorkerIsRemovedAfterUse() {
        val services = FakeServices { connected, _ -> connected("binder") }
        assertEquals("used binder", run(services, use = { "used $it" }, noResponse = { "none $it" }))
        assertEquals(listOf("clone-p-1"), services.bound)
        assertEquals(listOf("clone-p-1"), services.removed)
    }

    @Test fun aDisconnectBeforeAnswerIsNoResponseAndRemoved() {
        val services = FakeServices { _, disconnected -> disconnected() }
        assertEquals("none service_disconnected", run(services, use = { "used $it" }, noResponse = { "none $it" }))
        assertEquals(listOf("clone-p-1"), services.removed)
    }

    @Test fun aWorkerThatNeverConnectsTimesOutAndIsRemoved() {
        val services = FakeServices { _, _ -> }
        assertEquals("none service_timeout", run(services, timeoutMs = 50, use = { "used $it" }, noResponse = { "none $it" }))
        assertEquals(listOf("clone-p-1"), services.removed)
    }

    @Test fun aBindFailureIsNoResponseAndStillRemoved() {
        val services = FakeServices { _, _ -> throw IllegalStateException("binder dead") }
        assertTrue(run(services, use = { "used $it" }, noResponse = { "none $it" }).startsWith("none bind_failed"))
        assertEquals(listOf("clone-p-1"), services.removed)
    }

    @Test fun aThrowingTransactionStillRemovesTheWorker() {
        val services = FakeServices { connected, _ -> connected("binder") }
        val thrown = runCatching { run<String>(services, use = { error("transact blew up") }, noResponse = { "none" }) }.exceptionOrNull()
        assertEquals("transact blew up", thrown?.message)
        assertEquals(listOf("clone-p-1"), services.removed)
    }

    @Test fun aSilentWorkerIsShizukuNotRespondingAndAVerifiedRefusalIsTheSystem() {
        assertEquals(FailureReason.ShizukuNoResponse, PrivilegedCloneReply(-1, "service_timeout", "service_timeout", noResponse = true).failure("p", 10).reason)
        assertEquals(FailureReason.InstallRejectedBySystem, PrivilegedCloneReply(0, null, "not verified").failure("p", 10).reason)
    }
}
