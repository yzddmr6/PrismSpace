package com.yzddmr6.prismspace.prism.compose.nav

import com.yzddmr6.prismspace.analytics.DiagnosticLog
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * The lifetime of a UI that can act on cross-page requests: the main shell, from its creation to its
 * final destruction (a configuration change keeps the same session). Requests belong to the session
 * that was live when they were issued and end with it.
 */
class UiSession(internal val log: (String) -> Unit = { DiagnosticLog.i("Prism.Signal", it) }) {
    private var live = 0
    /** Between a destruction for a configuration change and the recreated instance: still the same session. */
    private var recreating = false
    private val signals = CopyOnWriteArraySet<OneShotSignal<*>>()

    val isLive: Boolean @Synchronized get() = live > 0 || recreating

    @Synchronized fun begin() {
        live++
        recreating = false
    }

    /** [changingConfigurations]: the instance is recreated at once, so the session (and its requests) continue. */
    fun end(changingConfigurations: Boolean) {
        val over = synchronized(this) {
            live = (live - 1).coerceAtLeast(0)
            recreating = changingConfigurations
            live == 0 && !changingConfigurations
        }
        // Whatever the session was still to show is gone with it, never shown by a later unrelated start.
        if (over) signals.forEach { it.discardPending() }
    }

    internal fun register(signal: OneShotSignal<*>) { signals += signal }
}

/** The main shell's session (MainActivity in the main space). */
val ShellSession = UiSession()

/**
 * A request delivered to exactly one collection and then gone. Unlike a StateFlow it is never replayed
 * to a collector started later (e.g. after the Activity is recreated in the same process), so an old
 * request can never act again. Within its [session] a request emitted while nobody collects waits for
 * the next collector (a newer request replaces it); with no live session it is dropped, and a session's
 * pending request is discarded when the session ends.
 */
class OneShotSignal<T : Any>(private val session: UiSession = ShellSession) {
    private val channel = Channel<T>(Channel.CONFLATED)
    val requests: Flow<T> = channel.receiveAsFlow()

    init { session.register(this) }

    /** False when no session could act on it: the request is dropped, never kept for a later start. */
    fun emit(value: T): Boolean {
        if (!session.isLive) {
            session.log("request_dropped reason=no_session value=${value.javaClass.simpleName}")
            return false
        }
        channel.trySend(value)
        return true
    }

    internal fun discardPending() {
        while (channel.tryReceive().isSuccess) Unit
    }

}
