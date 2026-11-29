package com.yzddmr6.prismspace.prism.compose.space

import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** B3: the verdict of a resume is read from facts after the user is back, never from a timer in the dialog. */
class SpaceActivationTest {

    private class Space(var available: Boolean = false) {
        val events = Channel<ActivationEvent>(Channel.UNLIMITED)
        var requested = false
    }

    @Test fun `a long stay in the system dialog that ends in resuming is reported as resumed`() = runBlocking {
        val space = Space()
        val result = async {
            awaitActivation({ space.requested = true; true }, { space.available }, space.events.receiveAsFlow(),
                settleMs = 50, capMs = 5_000)
        }
        // Far longer than the settle window passes with the user still in the dialog: no verdict yet.
        kotlinx.coroutines.delay(300)
        assertFalse(result.isCompleted)
        space.available = true
        space.events.send(ActivationEvent.ProfileAvailable)
        assertEquals(ActivationVerdict.Resumed, result.await())
    }

    @Test fun `returning to the app with the profile still paused is not resumed`() = runBlocking {
        val space = Space()
        val result = async {
            awaitActivation({ true }, { space.available }, space.events.receiveAsFlow(), settleMs = 50, capMs = 5_000)
        }
        yield()
        space.events.send(ActivationEvent.AppReturned)
        assertEquals(ActivationVerdict.NotResumed, result.await())
    }

    @Test fun `availability reported shortly after the user returns still counts`() = runBlocking {
        val space = Space()
        val result = async {
            awaitActivation({ true }, { space.available }, space.events.receiveAsFlow(), settleMs = 2_000, capMs = 5_000)
        }
        yield()
        space.events.send(ActivationEvent.AppReturned)
        kotlinx.coroutines.delay(50)
        space.available = true
        space.events.send(ActivationEvent.ProfileAvailable)
        assertEquals(ActivationVerdict.Resumed, result.await())
    }

    @Test fun `the safety cap reads the facts instead of assuming failure`() = runBlocking {
        val space = Space()
        val result = async {
            awaitActivation({ true }, { space.available }, space.events.receiveAsFlow(), settleMs = 50, capMs = 100)
        }
        kotlinx.coroutines.delay(20)
        space.available = true   // resumed without the broadcast reaching us
        assertEquals(ActivationVerdict.Resumed, result.await())
    }

    @Test fun `an undelivered request fails at once and an available profile needs no request`() = runBlocking {
        val refused = Space()
        assertEquals(ActivationVerdict.RequestFailed,
            awaitActivation({ false }, { refused.available }, refused.events.receiveAsFlow()))
        val ready = Space(available = true)
        assertEquals(ActivationVerdict.Resumed,
            awaitActivation({ ready.requested = true; true }, { ready.available }, ready.events.receiveAsFlow()))
        assertFalse(ready.requested)
    }

    @Test fun `an availability event for a profile that is not yet available does not end the wait`() = runBlocking {
        val space = Space()
        val result = async {
            awaitActivation({ true }, { space.available }, space.events.receiveAsFlow(), settleMs = 50, capMs = 5_000)
        }
        yield()
        space.events.send(ActivationEvent.ProfileAvailable)   // another profile, or not yet settled
        kotlinx.coroutines.delay(100)
        assertFalse(result.isCompleted)
        space.events.send(ActivationEvent.AppReturned)
        assertEquals(ActivationVerdict.NotResumed, result.await())
    }
}
