package com.yzddmr6.prismspace.prism.compose.space

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one wait primitive: its only results are "seen" and "not yet" (verdicts spec, 超时不是否定结论). */
class FactWaitTest {

    @Test fun `a fact already true is seen without starting anything`() = runBlocking {
        var started = false
        val result = awaitFact(read = { 1 }, isSeen = { it == 1 }, capMs = 1_000, clock = ManualClock(), start = { started = true; true })
        assertEquals(FactWait.Seen(1), result)
        assertFalse(started)
    }

    @Test fun `the cap ending yields not yet with the last reading, never a failure`() = runBlocking {
        val clock = ManualClock(stepMs = 100)
        val result = awaitFact(read = { "paused" }, isSeen = { it == "ready" }, capMs = 1_000, pollMs = 100, clock = clock)
        assertEquals(FactWait.NotYet("paused"), result)
        assertEquals(1_000L, clock.now)
    }

    @Test fun `a fact that became true without any event is still seen by polling or by the final read`() = runBlocking {
        var value = "paused"
        val clock = ManualClock(stepMs = 250) { now -> if (now >= 750) value = "ready" }
        assertEquals(FactWait.Seen("ready"), awaitFact(read = { value }, isSeen = { it == "ready" }, capMs = 1_000, pollMs = 250, clock = clock))
        value = "paused"
        val noPoll = ManualClock { value = "ready" }   // changes exactly when the cap ends
        assertEquals(FactWait.Seen("ready"), awaitFact(read = { value }, isSeen = { it == "ready" }, capMs = 1_000, clock = noPoll))
    }

    @Test fun `an unreadable fact keeps the last reading and never counts as seen`() = runBlocking {
        val readings = ArrayDeque(listOf<String?>("paused", null, null))
        val result = awaitFact(read = { if (readings.size > 1) readings.removeFirst() else readings.first() },
            isSeen = { it == "ready" }, capMs = 500, pollMs = 100, clock = ManualClock(stepMs = 100))
        assertEquals(FactWait.NotYet("paused"), result)
        val never = awaitFact<String>(read = { null }, isSeen = { true }, capMs = 100, clock = ManualClock())
        assertEquals(FactWait.NotYet<String>(null), never)
    }

    @Test fun `with an event-started cap no time counts before the event`() = runBlocking {
        val events = Channel<WaitEvent>(Channel.UNLIMITED)
        var ready = false
        val result = async {
            awaitFact(read = { ready }, isSeen = { it }, capMs = 50, events = events.receiveAsFlow(), capStart = CapStart.OnEvent(safetyMs = 10_000))
        }
        delay(300)   // six caps long: the user is still on the system surface
        assertFalse(result.isCompleted)
        events.send(WaitEvent.ClockStart)
        assertEquals(FactWait.NotYet(false), result.await())
    }

    @Test fun `an event makes the wait re-read at once`() = runBlocking {
        val events = Channel<WaitEvent>(Channel.UNLIMITED)
        var ready = false
        val result = async { awaitFact(read = { ready }, isSeen = { it }, capMs = 10_000, events = events.receiveAsFlow()) }
        delay(20)
        ready = true
        events.send(WaitEvent.Recheck)
        assertEquals(FactWait.Seen(true), result.await())
    }

    @Test fun `an undelivered start ends the wait at once as not yet`() = runBlocking {
        val clock = ManualClock()
        assertEquals(FactWait.NotYet(false), awaitFact(read = { false }, isSeen = { it }, capMs = 1_000, clock = clock, start = { false }))
        assertEquals(0L, clock.now)
    }
}
