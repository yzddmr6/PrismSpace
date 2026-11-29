package com.yzddmr6.prismspace.prism.compose.space

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The only two results of waiting for a fact (verdicts spec, "超时不是否定结论"): the fact was seen,
 * or it was not seen yet. There is no failure here: a caller may only report a negative result from
 * a negative fact it read ([NotYet.last]), never from the wait having ended.
 */
sealed interface FactWait<out T> {
    data class Seen<out T>(val fact: T) : FactWait<T>
    /** Not seen within the cap. [last] is the latest reading; null when every read failed. */
    data class NotYet<out T>(val last: T?) : FactWait<T>
}

/** What wakes a wait up. */
enum class WaitEvent {
    /** Something changed: read the fact again. */
    Recheck,
    /** The moment the cap starts counting (the app is in front again, the other side answered once); also a recheck. */
    ClockStart,
}

/** When the cap of a wait starts counting. */
sealed interface CapStart {
    /** At once: nothing the user does is part of the wait. */
    data object Now : CapStart
    /** At the first [WaitEvent.ClockStart]. Until then only [safetyMs] bounds the wait. */
    data class OnEvent(val safetyMs: Long) : CapStart
}

/** The clock of a wait; tests replace it with one they advance by hand. */
open class WaitClock {
    open fun nowMs(): Long = java.lang.System.nanoTime() / 1_000_000L

    /** The next event, or null once [maxMs] passed without one. */
    open suspend fun <E> next(events: ReceiveChannel<E>, maxMs: Long): E? = withTimeoutOrNull(maxMs) {
        events.receiveCatching().getOrNull() ?: run { delay(maxMs); null }
    }

    companion object { val System = WaitClock() }
}

/**
 * The one wait primitive. Reads [read] at once (a fact already true needs no [start]), subscribes to
 * [events] before calling [start], then re-reads on every event and every [pollMs] until [isSeen] holds
 * or the cap ends; the cap ends with one final read, so a fact that became true without an event is
 * still seen. [start] returning false (the request was not delivered) ends the wait at once.
 */
suspend fun <T : Any> awaitFact(
    read: suspend () -> T?,
    isSeen: (T) -> Boolean,
    capMs: Long,
    events: Flow<WaitEvent> = emptyFlow(),
    capStart: CapStart = CapStart.Now,
    pollMs: Long? = null,
    clock: WaitClock = WaitClock.System,
    start: suspend () -> Boolean = { true },
): FactWait<T> = coroutineScope {
    var last: T? = read()
    if (last != null && isSeen(last)) return@coroutineScope FactWait.Seen(last)
    val channel = events.buffer(Channel.UNLIMITED).produceIn(this)
    try {
        if (!start()) return@coroutineScope FactWait.NotYet(last)
        val begin = clock.nowMs()
        var clockAt: Long? = if (capStart == CapStart.Now) begin else null
        while (true) {
            val deadline = clockAt?.plus(capMs) ?: (begin + (capStart as CapStart.OnEvent).safetyMs)
            val now = clock.nowMs()
            if (now >= deadline) break
            val event = clock.next(channel, minOf(deadline - now, pollMs ?: Long.MAX_VALUE))
            if (event == WaitEvent.ClockStart && clockAt == null) clockAt = clock.nowMs()
            last = read() ?: last
            last?.let { if (isSeen(it)) return@coroutineScope FactWait.Seen(it) }
        }
        last = read() ?: last
        last?.takeIf(isSeen)?.let { FactWait.Seen(it) } ?: FactWait.NotYet(last)
    } finally {
        channel.cancel()
    }
}
