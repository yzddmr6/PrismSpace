package com.yzddmr6.prismspace.prism.launch

import com.yzddmr6.prismspace.engine.LAUNCH_OPERATION
import com.yzddmr6.prismspace.engine.directLaunchFailure
import com.yzddmr6.prismspace.engine.directLaunchNoEntry
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.RouteResult
import com.yzddmr6.prismspace.prism.compose.space.FakePrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppOpenerTest {

    private class FakePorts(
        var user: Int? = USER,
        var usability: SpaceUsability = SpaceUsability.Usable,
        var facts: CloneFacts = CloneFacts(installed = true, hidden = false, suspended = false, launcherEntry = true, entryAction = null),
        var freeCode: ShuttleOutcome<String> = ShuttleOutcome.Value(""),
        var suspendedAfter: Boolean? = false,
        var resolution: PrivilegedResolution = PrivilegedResolution.NotApplicable,
        var unsuspendWorks: Boolean = true,
        var direct: RouteResult<Unit> = RouteResult.Done(Unit),
        var register: ShuttleOutcome<Boolean> = ShuttleOutcome.Value(true),
        var sends: MutableList<RelaySend> = mutableListOf(RelaySend.Sent),
        var relayStatus: ShuttleOutcome<String> = ShuttleOutcome.Value(RelayStatus.STARTED),
        var component: String? = "$PKG/$PKG.Main",
        val usabilityGate: CompletableDeferred<Unit>? = null,
        /** What the flags read after the unfreeze call (whatever its answer was); null = unchanged. */
        var factsAfterFree: CloneFacts? = null,
    ) : AppOpenPorts {
        val calls = mutableListOf<String>()
        val registered = mutableListOf<Triple<String, String, String?>>()

        override fun targetUser() = user
        override suspend fun usability(): SpaceUsability { usabilityGate?.await(); return usability }
        override fun facts(pkg: String) = facts
        override fun ensureFree(pkg: String) = freeCode.also { calls += "ensureFree"; factsAfterFree?.let { facts = it } }
        override fun suspended(pkg: String) = suspendedAfter
        override suspend fun privileged() = resolution.also { calls += "resolve" }
        override fun privilegedUnsuspend(pkg: String, shell: PrivilegedShell) = unsuspendWorks.also { calls += "privilegedUnsuspend" }
        override fun startDirect(pkg: String) = direct.also { calls += "direct" }
        override fun newNonce() = NONCE
        override fun registerRelay(nonce: String, pkg: String, entryAction: String?) =
            register.also { calls += "register"; registered += Triple(nonce, pkg, entryAction) }
        override fun installRelayForwarding(): ShuttleOutcome<Boolean> = ShuttleOutcome.Value(true).also { calls += "installForwarding" }
        override fun sendRelay(nonce: String) = (if (sends.size > 1) sends.removeAt(0) else sends.single()).also { calls += "send" }
        override fun awaitRelay(nonce: String) = relayStatus.also { calls += "await" }
        override fun launcherComponent(pkg: String) = component
    }

    private val records = mutableListOf<String>()
    private val opener = AppOpener(io = Dispatchers.Unconfined, log = { records += it })

    private fun open(ports: FakePorts): OpenResult = runBlocking { opener.open(PKG, ports) }

    private fun OpenResult.reason(): FailureReason = (this as OpenResult.Failed).failure.reason

    private val denied = directLaunchFailure(SecurityException("unrelated profile"), PKG, USER)
    private fun ready(shell: FakePrivilegedShell) = PrivilegedResolution.Ready(shell)

    // --- Gate -----------------------------------------------------------------------------------

    @Test fun everyGateFailureNamesItsReasonWithoutAnySideEffect() {
        val cases = listOf(
            FakePorts(user = null) to FailureReason.SpaceMissing,
            FakePorts(usability = SpaceUsability.NotProvisioned) to FailureReason.SpaceMissing,
            FakePorts(usability = SpaceUsability.Suspended) to FailureReason.SpacePaused,
            FakePorts(usability = SpaceUsability.LockedNeedsUnlock) to FailureReason.SpaceLocked,
            FakePorts(usability = SpaceUsability.BridgeNotReady) to FailureReason.SpaceDisconnected,
            FakePorts(facts = CloneFacts(false, false, false, null, null)) to FailureReason.AppMissing,
            FakePorts(facts = CloneFacts(true, true, true, false, null)) to FailureReason.AppNoLauncherEntry,
        )
        cases.forEach { (ports, reason) ->
            val result = open(ports)
            assertEquals(reason, result.reason())
            assertEquals("$reason touched $ports", emptyList<String>(), ports.calls)
        }
        assertTrue("a gate failure is recorded when presented, not here", records.isEmpty())
    }

    @Test fun pausedSpaceSendsNoCrossSpaceCallFromAnyEntry() {
        val ports = FakePorts(usability = SpaceUsability.Suspended, facts = CloneFacts(true, true, true, true, null))
        val result = open(ports) as OpenResult.Failed
        assertEquals(FailureReason.SpacePaused, result.failure.reason)
        assertEquals(USER, result.failure.targetUser)
        assertTrue(ports.calls.isEmpty())
    }

    @Test fun unknownFactsNeverBlockAnOpen() {
        val ports = FakePorts(facts = CloneFacts(installed = null, hidden = false, suspended = false, launcherEntry = null, entryAction = null))
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_DIRECT), open(ports))
        // Unknown installation is settled by the one verified unfreeze call.
        assertEquals(listOf("ensureFree", "direct"), ports.calls)
    }

    // V3/V4: a cold process whose space state is not known yet (or whose connection is still being
    // checked) tries the open instead of refusing it with "cannot reach the dual space".
    @Test fun anUnknownSpaceStateDoesNotRefuseTheOpen() {
        val ports = FakePorts(usability = SpaceUsability.Unknown)
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_DIRECT), open(ports))
        assertEquals(listOf("direct"), ports.calls)
        assertTrue(records.single().contains("gate=unknown"))
    }

    // --- Unfreeze -------------------------------------------------------------------------------

    // V5: the unfreeze call got no answer but did happen: the flags are re-read and the app opens.
    @Test fun anUnansweredUnfreezeThatTookEffectOpensTheApp() {
        val noAnswer = Failure(FailureReason.SpaceNotResponding, "app.ensure_free_to_launch", "timeoutMs=4500", USER, recorded = true)
        val ports = FakePorts(
            facts = CloneFacts(true, hidden = true, suspended = false, launcherEntry = null, entryAction = null),
            freeCode = ShuttleOutcome.Failed(noAnswer),
            factsAfterFree = CloneFacts(true, hidden = false, suspended = false, launcherEntry = true, entryAction = null),
        )
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_DIRECT), open(ports))
        assertEquals(listOf("ensureFree", "direct"), ports.calls)
    }

    @Test fun anUnansweredUnfreezeThatDidNotTakeEffectSaysNoAnswerAndLaunchesNothing() {
        val noAnswer = Failure(FailureReason.SpaceNotResponding, "app.ensure_free_to_launch", "timeoutMs=4500", USER, recorded = true)
        val stillFrozen = FakePorts(facts = CloneFacts(true, true, false, null, null), freeCode = ShuttleOutcome.Failed(noAnswer))
        assertEquals(OpenResult.Failed(noAnswer), open(stillFrozen))
        val unreadable = FakePorts(facts = CloneFacts(true, true, false, null, null), freeCode = ShuttleOutcome.Failed(noAnswer),
            factsAfterFree = CloneFacts(null, false, false, null, null))
        assertEquals("unreadable flags are not 'free'", OpenResult.Failed(noAnswer), open(unreadable))
        assertEquals(listOf("ensureFree"), unreadable.calls)
    }

    // B2: a frozen clone's entry is unknown at the source; only a definite "no entry" blocks.
    @Test fun aFrozenCloneWithAnUnknownEntryIsUnfrozenAndOpenedButADefiniteNoBlocks() {
        val frozen = FakePorts(facts = CloneFacts(true, hidden = true, suspended = true, launcherEntry = null, entryAction = null))
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_DIRECT), open(frozen))
        assertEquals(listOf("ensureFree", "direct"), frozen.calls)
        val noEntry = FakePorts(facts = CloneFacts(true, hidden = true, suspended = true, launcherEntry = false, entryAction = null))
        val result = open(noEntry) as OpenResult.Failed
        assertEquals(FailureReason.AppNoLauncherEntry, result.failure.reason)
        assertTrue(noEntry.calls.isEmpty())
    }

    @Test fun suspendedOnlyHiddenOnlyAndBothAreFreedByOneBridgeCallThenLaunched() {
        listOf(
            CloneFacts(true, hidden = false, suspended = true, launcherEntry = true, entryAction = null),
            CloneFacts(true, hidden = true, suspended = false, launcherEntry = null, entryAction = null),
            CloneFacts(true, hidden = true, suspended = true, launcherEntry = null, entryAction = null),
        ).forEach { facts ->
            val ports = FakePorts(facts = facts)
            assertEquals(OpenResult.Opened(AppOpener.ROUTE_DIRECT), open(ports))
            assertEquals(listOf("ensureFree", "direct"), ports.calls)
        }
    }

    @Test fun aFreeAppIsNotTouchedBeforeLaunch() {
        val ports = FakePorts()
        open(ports)
        assertEquals(listOf("direct"), ports.calls)
    }

    @Test fun unfreezeOverABrokenBridgeIsReportedOnceAndNothingIsLaunched() {
        val bridgeFailure = Failure(FailureReason.SpaceDisconnected, "app.ensure_free_to_launch", "provider down", USER, recorded = true)
        val ports = FakePorts(facts = CloneFacts(true, true, false, null, null), freeCode = ShuttleOutcome.Failed(bridgeFailure))
        val result = open(ports)
        assertEquals(OpenResult.Failed(bridgeFailure), result)
        assertEquals(listOf("ensureFree"), ports.calls)
    }

    @Test fun suspensionByAnotherManagerInNormalModeIsFrozenByOtherWithoutPrivilege() {
        val ports = FakePorts(facts = CloneFacts(true, false, true, true, null), freeCode = ShuttleOutcome.Value("still_suspended"))
        assertEquals(FailureReason.AppFrozenByOther, open(ports).reason())
        assertEquals(listOf("ensureFree", "resolve"), ports.calls)
    }

    @Test fun falseSuccessIsCaughtByTheMainSideRecheck() {
        val ports = FakePorts(facts = CloneFacts(true, false, true, true, null), suspendedAfter = true)
        assertEquals(FailureReason.AppFrozenByOther, open(ports).reason())
    }

    @Test fun privilegedModeLiftsAForeignSuspensionOnceThenLaunches() {
        val shell = FakePrivilegedShell(PrivilegedTransport.SHIZUKU)
        val ports = FakePorts(facts = CloneFacts(true, false, true, true, null), freeCode = ShuttleOutcome.Value("still_suspended"), resolution = ready(shell))
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_DIRECT), open(ports))
        assertEquals(listOf("ensureFree", "resolve", "privilegedUnsuspend", "direct"), ports.calls)
    }

    @Test fun privilegedModeWithItsChannelDownNamesTheChannel() {
        val ports = FakePorts(
            facts = CloneFacts(true, false, true, true, null), freeCode = ShuttleOutcome.Value("still_suspended"),
            resolution = PrivilegedResolution.Unavailable(PrivilegedResolution.Unavailable.Reason.ShizukuNotRunning),
        )
        assertEquals(FailureReason.ShizukuNotRunning, open(ports).reason())
    }

    @Test fun readinessCodesMapToCatalogueReasons() {
        assertEquals(FailureReason.AppMissing, open(FakePorts(facts = CloneFacts(true, true, false, null, null), freeCode = ShuttleOutcome.Value("not_installed"))).reason())
        assertEquals(FailureReason.LaunchFailed, open(FakePorts(facts = CloneFacts(true, true, false, null, null), freeCode = ShuttleOutcome.Value("still_hidden"))).reason())
    }

    // --- Ladder ---------------------------------------------------------------------------------

    @Test fun directSuccessUsesNoOtherRouteAndWritesOneRecord() {
        val ports = FakePorts()
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_DIRECT), open(ports))
        assertEquals(listOf("direct"), ports.calls)
        assertEquals(1, records.size)
        assertEquals("op=$LAUNCH_OPERATION route=direct tried=[direct:ok] pkg=$PKG user=$USER", records.single())
    }

    @Test fun systemRefusalOfDirectLaunchFallsToTheProfileSide() {
        val ports = FakePorts(direct = denied)
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_PROFILE_SIDE), open(ports))
        assertEquals(listOf("direct", "register", "send", "await"), ports.calls)
        assertEquals(Triple(NONCE, PKG, null), ports.registered.single())
        assertEquals(
            "op=$LAUNCH_OPERATION route=profile_side tried=[direct:fail(launch_denied_by_system),profile_side:ok] pkg=$PKG user=$USER",
            records.single(),
        )
    }

    @Test fun bothFailingInShizukuModeLaunchThroughTheChannelAndLogAllThreeRoutes() {
        val shell = FakePrivilegedShell(PrivilegedTransport.SHIZUKU, listOf("Starting: Intent { cmp=$PKG/.Main }"))
        val ports = FakePorts(direct = denied, relayStatus = ShuttleOutcome.Value(RelayStatus.NOT_REACHED), resolution = ready(shell))
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_PRIVILEGED), open(ports))
        assertEquals(listOf("am start --user $USER -n '$PKG/$PKG.Main' 2>&1"), shell.commands)
        assertEquals(
            "op=$LAUNCH_OPERATION route=privileged tried=[direct:fail(launch_denied_by_system)," +
                "profile_side:fail(launch_denied_by_system),privileged:ok] pkg=$PKG user=$USER",
            records.single(),
        )
    }

    @Test fun normalModeWithEveryRouteRefusedIsLaunchDeniedAndRunsNoPrivilegedCommand() {
        val ports = FakePorts(direct = denied, relayStatus = ShuttleOutcome.Value(RelayStatus.FAILED_PREFIX + "no_entry"))
        val result = open(ports) as OpenResult.Failed
        assertEquals(FailureReason.LaunchDeniedBySystem, result.failure.reason)
        assertTrue(ports.calls.none { it == "privilegedUnsuspend" })
        // The one record of this open is the failure's; its detail lists every route's result.
        val detail = result.failure.detail.orEmpty()
        assertTrue(detail, detail.contains("tried=[direct:fail(launch_denied_by_system),profile_side:fail(launch_denied_by_system),privileged:skip(normal_mode)]"))
        assertTrue(detail, detail.contains("relay=failed:no_entry"))
        assertEquals(USER, result.failure.targetUser)
        assertTrue(records.isEmpty())
    }

    @Test fun anUnobtainableChannelEndsTheLadderWithItsReason() {
        val ports = FakePorts(
            direct = denied, relayStatus = ShuttleOutcome.Value(RelayStatus.NOT_REACHED),
            resolution = PrivilegedResolution.Unavailable(PrivilegedResolution.Unavailable.Reason.RootDenied),
        )
        assertEquals(FailureReason.RootDenied, open(ports).reason())
    }

    @Test fun aRefusedPrivilegedStartIsLaunchFailed() {
        val shell = FakePrivilegedShell(PrivilegedTransport.SU, listOf("Error: Activity not started, unable to resolve Intent"))
        val ports = FakePorts(direct = denied, relayStatus = ShuttleOutcome.Value(RelayStatus.NOT_REACHED), resolution = ready(shell))
        assertEquals(FailureReason.LaunchFailed, open(ports).reason())
    }

    @Test fun aNonSecurityDirectFailureEndsTheLadder() {
        val ports = FakePorts(direct = directLaunchFailure(IllegalStateException("boom"), PKG, USER))
        assertEquals(FailureReason.LaunchFailed, open(ports).reason())
        assertEquals(listOf("direct"), ports.calls)
    }

    @Test fun aMissingRelayFilterIsInstalledAtRuntimeThenTheRequestIsResent() {
        val ports = FakePorts(direct = denied, sends = mutableListOf(RelaySend.NoForwarder, RelaySend.Sent))
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_PROFILE_SIDE), open(ports))
        assertEquals(listOf("direct", "register", "send", "installForwarding", "send", "await"), ports.calls)
    }

    @Test fun anUnregistrableRequestSkipsTheProfileSide() {
        val down = Failure(FailureReason.SpaceDisconnected, "app.register_launch_relay", recorded = true)
        val ports = FakePorts(direct = denied, register = ShuttleOutcome.Failed(down))
        val result = open(ports) as OpenResult.Failed
        assertEquals(FailureReason.LaunchDeniedBySystem, result.failure.reason)
        assertTrue(result.failure.detail.orEmpty().contains("profile_side:skip(unregistered_space_disconnected)"))
        assertTrue(ports.calls.none { it == "send" })
    }

    @Test fun anActionEntryPackageSkipsDirectAndRelaysItsAction() {
        val ports = FakePorts(
            facts = CloneFacts(true, false, false, true, "android.settings.SETTINGS"),
            direct = directLaunchNoEntry(PKG, USER),
        )
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_PROFILE_SIDE), open(ports))
        assertEquals(Triple(NONCE, PKG, "android.settings.SETTINGS"), ports.registered.single())
        assertTrue(records.single().contains("direct:skip(entry_action)"))
    }

    @Test fun noLauncherActivityWithoutAnEntryActionEndsTheOpen() {
        val ports = FakePorts(direct = directLaunchNoEntry(PKG, USER))
        assertEquals(FailureReason.AppNoLauncherEntry, open(ports).reason())
        assertEquals(listOf("direct"), ports.calls)
    }

    @Test fun aRepeatedTriggerWhileTheFirstIsRunningIsIgnored() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val ports = FakePorts(usabilityGate = gate)
        val first = async(Dispatchers.Unconfined) { opener.open(PKG, ports) }
        yield()
        assertEquals(OpenResult.Ignored, opener.open(PKG, ports))
        gate.complete(Unit)
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_DIRECT), first.await())
        assertEquals(listOf("direct"), ports.calls)
        // Once settled, the next trigger opens again.
        assertEquals(OpenResult.Opened(AppOpener.ROUTE_DIRECT), opener.open(PKG, FakePorts()))
    }

    // --- Privileged command ---------------------------------------------------------------------

    @Test fun privilegedCommandQuotesValidatedTokensAndRefusesAnythingElse() {
        assertEquals("am start --user 10 -n 'a.b/a.b.Main\$Inner' 2>&1", privilegedLaunchCommand(10, "a.b", null, "a.b/a.b.Main\$Inner"))
        assertEquals("am start --user 10 -a 'android.settings.SETTINGS' -p 'a.b' 2>&1",
            privilegedLaunchCommand(10, "a.b", "android.settings.SETTINGS", null))
        assertEquals("am start --user 10 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p 'a.b' 2>&1",
            privilegedLaunchCommand(10, "a.b", null, null))
        // A component of another package is never started under this package's name.
        assertEquals("am start --user 10 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p 'a.b' 2>&1",
            privilegedLaunchCommand(10, "a.b", null, "evil/evil.Main"))
        assertEquals(null, privilegedLaunchCommand(10, "a.b; reboot", null, null))
        assertEquals(null, privilegedLaunchCommand(10, "a.b", "x' ; reboot '", null))
    }

    @Test fun privilegedStartIsJudgedByItsOutput() {
        assertTrue(privilegedLaunchSucceeded(listOf("Starting: Intent { cmp=a.b/.Main }")))
        assertTrue(privilegedLaunchSucceeded(listOf("Starting: Intent { cmp=a.b/.Main }",
            "Warning: Activity not started, intent has been delivered to currently running top-most instance.")))
        assertTrue(!privilegedLaunchSucceeded(listOf("Error: Activity not started, unable to resolve Intent")))
        assertTrue(!privilegedLaunchSucceeded(listOf("Security exception: Permission Denial")))
        assertTrue(!privilegedLaunchSucceeded(listOf("java.lang.SecurityException: blocked")))
        assertTrue(!privilegedLaunchSucceeded(null))
    }

    private companion object {
        const val PKG = "com.example.app"
        const val USER = 10
        const val NONCE = "0123456789abcdef0123456789abcdef"
    }
}
