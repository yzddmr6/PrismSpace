package com.yzddmr6.prismspace.prism.compose.space

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * B3 / V11 / D7: a resume is judged from facts and from PrismSpace's own presence, never from a timer
 * running while the user is on the system surface.
 */
class SpaceActivationTest {

    private class Space(var available: Boolean = false, var quiet: Boolean? = true) {
        val events = Channel<ActivationEvent>(Channel.UNLIMITED)
        var requested = false
        val facts = suspend { ActivationFacts(available, quiet) }
    }

    private suspend fun Space.activate(delivered: Boolean = true, settleMs: Long = 50, shownMs: Long = 200, capMs: Long = 5_000) =
        awaitActivation({ requested = true; delivered }, facts, events.receiveAsFlow(), settleMs = settleMs, shownMs = shownMs, capMs = capMs)

    @Test fun `a long stay in the system dialog that ends in resuming is reported as resumed`() = runBlocking {
        val space = Space()
        val result = async { space.activate() }
        delay(20)
        space.events.send(ActivationEvent.AppLeft)
        // Far longer than the settle and "shown" windows pass with the user still in the dialog: no verdict yet.
        delay(500)
        assertFalse(result.isCompleted)
        space.available = true
        space.events.send(ActivationEvent.ProfileAvailable)
        assertEquals(ActivationVerdict.Resumed, result.await())
    }

    @Test fun `returning to the app with the profile still paused is not resumed`() = runBlocking {
        val space = Space()
        val result = async { space.activate() }
        delay(20)
        space.events.send(ActivationEvent.AppLeft)
        space.events.send(ActivationEvent.AppReturned)
        assertEquals(ActivationVerdict.NotResumed, result.await())
    }

    @Test fun `availability reported shortly after the user returns still counts`() = runBlocking {
        val space = Space()
        val result = async { space.activate(settleMs = 2_000) }
        delay(20)
        space.events.send(ActivationEvent.AppLeft)
        space.events.send(ActivationEvent.AppReturned)
        delay(50)
        space.available = true
        space.events.send(ActivationEvent.ProfileAvailable)
        assertEquals(ActivationVerdict.Resumed, result.await())
    }

    @Test fun `a confirmation shown as a window over the app starts the clock when its focus comes back`() = runBlocking {
        // V11: no activity pause at all, only the window focus going and coming back.
        val space = Space()
        val result = async { space.activate(capMs = 60_000) }
        delay(20)
        space.events.send(ActivationEvent.AppLeft)      // focus lost
        delay(30)
        space.events.send(ActivationEvent.AppReturned)  // focus back
        assertEquals(ActivationVerdict.NotResumed, result.await())
    }

    @Test fun `nothing taking the focus and nothing changing is the system not showing a confirmation`() = runBlocking {
        // D7: observed quickly instead of holding the action for the 180 s safety cap.
        val space = Space()
        val clock = ManualClock(stepMs = 50)
        val verdict = awaitActivation({ true }, space.facts, space.events.receiveAsFlow(), shownMs = 5_000, capMs = 180_000, clock = clock)
        assertEquals(ActivationVerdict.NotShown, verdict)
        assertEquals(5_000L, clock.now)
    }

    @Test fun `a profile the system turns on without any confirmation is resumed`() = runBlocking {
        val space = Space()
        val result = async { space.activate(settleMs = 2_000) }
        delay(20)
        space.quiet = false                 // the system is starting it, no UI
        space.events.send(ActivationEvent.ProfileAvailable)
        delay(50)
        space.available = true
        space.events.send(ActivationEvent.ProfileAvailable)
        assertEquals(ActivationVerdict.Resumed, result.await())
    }

    @Test fun `a profile still starting when the settle ends is pending, not refused`() = runBlocking {
        val space = Space(quiet = false)
        val clock = ManualClock(stepMs = 100)
        val verdict = awaitActivation({ true }, space.facts, space.events.receiveAsFlow(), settleMs = 3_000, clock = clock)
        assertEquals(ActivationVerdict.Pending, verdict)
    }

    @Test fun `an undelivered request fails at once and an available profile needs no request`() = runBlocking {
        val refused = Space()
        assertEquals(ActivationVerdict.RequestFailed, refused.activate(delivered = false))
        val ready = Space(available = true)
        assertEquals(ActivationVerdict.Resumed, ready.activate())
        assertFalse(ready.requested)
    }
}
