package com.yzddmr6.prismspace.shuttle

import com.yzddmr6.prismspace.failure.FailureReason
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "No answer" is not "disconnected": a bounded call says not-responding and still delivers a late answer. */
class BridgeNoAnswerTest {

    @Test fun anUnansweredCallIsNotRespondingNeverDisconnected() {
        val release = CountDownLatch(1)
        val outcome = runBoundedOutcome<Boolean>(50L, "profile.ping", 10) { release.await(); ShuttleOutcome.Value(true) }
        release.countDown()
        assertEquals(FailureReason.SpaceNotResponding, (outcome as ShuttleOutcome.Failed).failure.reason)
        assertNull("no transport class: nothing is known about the connection", outcome.notReady)
    }

    @Test fun aLateAnswerReachesTheLateCallbackExactlyOnce() {
        val release = CountDownLatch(1)
        val late = AtomicReference<ShuttleOutcome<Boolean>>()
        val delivered = CountDownLatch(1)
        val outcome = runBoundedOutcome(50L, "profile.ping", 10, onLate = { late.set(it); delivered.countDown() }) {
            release.await(); ShuttleOutcome.Value(true)
        }
        assertTrue(outcome is ShuttleOutcome.Failed)
        release.countDown()
        assertTrue(delivered.await(2, TimeUnit.SECONDS))
        assertEquals(ShuttleOutcome.Value(true), late.get())
    }

    @Test fun anAnswerInTimeNeverReachesTheLateCallback() {
        var lateCalls = 0
        val outcome = runBoundedOutcome(2_000L, "profile.ping", 10, onLate = { lateCalls++ }) { ShuttleOutcome.Value(true) }
        assertEquals(ShuttleOutcome.Value(true), outcome)
        Thread.sleep(50)
        assertEquals(0, lateCalls)
    }

    @Test fun nullResponsesAreRetriedOverTheRecordedSelfHealTime() {
        // HyperOS evidence in ShuttleProvider: null responses self-heal in about 2 s.
        val delays = BRIDGE_CALL_RETRY_DELAYS_MS
        assertTrue("budget ${delays.sum()} ms covers 2 s", delays.sum() >= 2_000L)
        val slept = mutableListOf<Long>()
        var calls = 0
        // Answers on the last attempt: recovered, every pause taken in order.
        val answer = retryNullResponses(delays, call = { calls++; if (calls == delays.size + 1) "ok" else null }, sleep = { slept += it })
        assertEquals("ok", answer)
        assertEquals(delays.toList(), slept)
    }

    @Test fun anExhaustedBudgetIsNullAndAFirstAnswerIsNotRetried() {
        var calls = 0
        assertNull(retryNullResponses(longArrayOf(1, 1), call = { calls++; null }, sleep = {}))
        assertEquals(3, calls)
        var once = 0
        assertEquals("ok", retryNullResponses(longArrayOf(1, 1), call = { once++; "ok" }, sleep = { error("no pause") }))
        assertEquals(1, once)
    }
}
