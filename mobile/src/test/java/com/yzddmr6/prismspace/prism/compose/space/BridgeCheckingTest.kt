package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.shuttle.ShuttleHealth
import com.yzddmr6.prismspace.shuttle.ShuttleNotReadyCause
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V3 / D2: a first probe with no answer is "checking", not "disconnected"; once a profile answered,
 * the existing debounce applies; a late answer is the event that ends checking.
 */
class BridgeCheckingTest {

    private fun health(ping: ShuttleOutcome<Boolean>) = ShuttleHealth(21, running = true, quietMode = false, unlocked = true,
        forwardGrant = true, backwardGrant = true, ping = ping)

    private val ok get() = health(ShuttleOutcome.Value(true))
    private val noAnswer get() = health(ShuttleOutcome.Failed(Failure(FailureReason.SpaceNotResponding, "profile.ping", "timeoutMs=1500")))
    private val structural get() = health(ShuttleOutcome.Failed(Failure(FailureReason.SpaceDisconnected, "profile.ping"), ShuttleNotReadyCause.PermissionDenied))

    @Test fun `no answer before any sample writes nothing`() {
        val store = SpaceBridgeHealthStore()
        val events = mutableListOf<Boolean>()
        store.addAvailabilityListener { _, available -> events += available }
        assertEquals(HealthWrite.NotASample, store.update(noAnswer, nowMs = 0))
        assertNull(store.cached(21, nowMs = 0))
        assertTrue("no 'down' reaches the state store", events.isEmpty())
    }

    @Test fun `a late answer ends checking through the availability listener`() {
        val store = SpaceBridgeHealthStore()
        val events = mutableListOf<Boolean>()
        store.addAvailabilityListener { _, available -> events += available }
        store.update(noAnswer, nowMs = 0)
        assertEquals(HealthWrite.Written, store.updateLate(ok, probeStartedAtMs = 0, nowMs = 2_000))
        assertTrue(store.cached(21, nowMs = 2_000)!!.available)
        assertEquals(listOf(true), events)
    }

    @Test fun `a late answer older than a newer measurement is ignored`() {
        val store = SpaceBridgeHealthStore()
        store.update(structural, nowMs = 5_000)
        assertNull(store.updateLate(ok, probeStartedAtMs = 1_000, nowMs = 6_000))
        assertFalse(store.cached(21, nowMs = 6_000)!!.available)
    }

    @Test fun `after the profile answered once, no answer goes through the existing debounce`() {
        val store = SpaceBridgeHealthStore()
        store.update(ok, nowMs = 0)
        assertEquals(HealthWrite.HeldLastGood, store.update(noAnswer, nowMs = 5_000))
        assertEquals(HealthWrite.Written, store.update(noAnswer, nowMs = 20_000))
        assertFalse(store.cached(21, nowMs = 20_000)!!.available)
    }

    @Test fun `an answered failure before any success is a sample and is written`() {
        val store = SpaceBridgeHealthStore()
        assertEquals(HealthWrite.Written, store.update(structural, nowMs = 0))
        assertFalse(store.cached(21, nowMs = 0)!!.available)
    }

    @Test fun `an unknown connection reads as checking, never as needs-repair or disconnected`() {
        val checking = SpaceState.BridgeDown(21, SpaceBridgeCause.NotChecked)
        assertEquals(SpacePresentationKind.Checking, presentSpace(checking).kind)
        assertEquals(SpaceAction.None, primaryAction(presentSpace(checking)))
        assertEquals(SpaceUsability.Unknown, spaceUsabilityFromState(checking, 21))
        // A connection with an answer about it keeps its meaning.
        val down = SpaceState.BridgeDown(21, SpaceBridgeCause.TimedOut)
        assertEquals(SpacePresentationKind.BridgeUnavailable, presentSpace(down).kind)
        assertEquals(SpaceUsability.BridgeNotReady, spaceUsabilityFromState(down, 21))
    }
}
