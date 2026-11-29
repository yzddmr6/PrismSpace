package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.LadderOutcome
import com.yzddmr6.prismspace.prism.compose.space.SpaceBridgeAutoRecovery.Action
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import com.yzddmr6.prismspace.util.StringResourceFiles
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SpaceBridgeAutoRecoveryTest {

    private val down = SpaceState.BridgeDown(11, SpaceBridgeCause.ProviderUnavailable)

    @Before @After fun clean() = SpaceBridgeAutoRecovery.reset()

    @Test fun `a recoverable cause triggers while the main UI is in front`() {
        assertEquals(Action.Trigger, SpaceBridgeAutoRecovery.decide(down, attemptedInInterval = false, mainUiResumed = true))
        assertEquals(Action.Trigger, SpaceBridgeAutoRecovery.decide(SpaceState.BridgeDown(11, SpaceBridgeCause.PermissionDenied), false, true))
    }

    @Test fun `not in front never triggers`() {
        assertEquals(Action.NotInFront, SpaceBridgeAutoRecovery.decide(down, attemptedInInterval = false, mainUiResumed = false))
    }

    @Test fun `one attempt per interval`() {
        assertEquals(Action.AlreadyAttempted, SpaceBridgeAutoRecovery.decide(down, attemptedInInterval = true, mainUiResumed = true))
    }

    @Test fun `environmental and unknown causes never trigger`() {
        for (cause in listOf(SpaceBridgeCause.NotChecked, SpaceBridgeCause.ProfileUnavailable, SpaceBridgeCause.TimedOut, SpaceBridgeCause.Failed)) {
            assertEquals("cause=$cause", Action.Irrecoverable, SpaceBridgeAutoRecovery.decide(SpaceState.BridgeDown(11, cause), false, true))
        }
    }

    @Test fun `non-bridge-down states never trigger`() {
        for (state in listOf(SpaceState.Healthy(11), SpaceState.Inactive(11), SpaceState.Locked(11),
            SpaceState.HalfProvisioned(11, resumable = true), SpaceState.NoProfile)) {
            assertEquals("state=$state", Action.NotBridgeDown, SpaceBridgeAutoRecovery.decide(state, false, true))
        }
    }

    @Test fun `the interval gets exactly one attempt, and leaving bridge-down starts a new interval`() {
        val calls = AtomicInteger()
        val done = CountDownLatch(2)
        val connect: suspend (Int) -> LadderOutcome<ConnectRoute>? = { _ -> calls.incrementAndGet(); done.countDown(); null }
        SpaceBridgeAutoRecovery.maybeRecover(down, mainUiResumed = { false }, record = { _, _ -> }, log = {}, connect = connect)
        SpaceBridgeAutoRecovery.maybeRecover(down, mainUiResumed = { true }, record = { _, _ -> }, log = {}, connect = connect)
        SpaceBridgeAutoRecovery.maybeRecover(down, mainUiResumed = { true }, record = { _, _ -> }, log = {}, connect = connect)
        SpaceBridgeAutoRecovery.maybeRecover(SpaceState.Healthy(11), mainUiResumed = { true }, record = { _, _ -> }, log = {}, connect = connect)
        SpaceBridgeAutoRecovery.maybeRecover(down, mainUiResumed = { true }, record = { _, _ -> }, log = {}, connect = connect)
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(2, calls.get())
    }

    @Test fun `the automatic attempt asks for the no-UI route only`() {
        val source = StringResourceFiles.file("mobile/src/main/java/com/yzddmr6/prismspace/prism/compose/space/SpaceBridgeAutoRecovery.kt").readText()
        assertTrue(source.contains("connectSpace(context, profile, allowPage = false)"))
        assertFalse(source.contains("allowPage = true"))
        assertFalse(source.contains("ProfileEntryLauncher"))
    }
}
