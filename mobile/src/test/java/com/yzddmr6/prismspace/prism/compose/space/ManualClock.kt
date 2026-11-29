package com.yzddmr6.prismspace.prism.compose.space

import kotlinx.coroutines.channels.ReceiveChannel

/**
 * A wait clock the test advances: a queued event is delivered at once, otherwise the clock jumps by
 * the wait's own pause (at most [stepMs]) and [onAdvance] may change the world at that time.
 */
class ManualClock(private val stepMs: Long = Long.MAX_VALUE, private val onAdvance: (Long) -> Unit = {}) : WaitClock() {
    var now = 0L
    override fun nowMs(): Long = now
    override suspend fun <E> next(events: ReceiveChannel<E>, maxMs: Long): E? {
        events.tryReceive().getOrNull()?.let { return it }
        now += minOf(maxMs, stepMs)
        onAdvance(now)
        return null
    }
}
