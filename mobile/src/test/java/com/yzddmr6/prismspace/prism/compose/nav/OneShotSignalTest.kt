package com.yzddmr6.prismspace.prism.compose.nav

import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OneShotSignalTest {

    @Test fun requestIsDeliveredOnceAndNeverReplayedToALaterCollector() = runBlocking {
        val signal = OneShotSignal<String>(liveSession())
        signal.emit("u23")
        assertEquals("u23", signal.requests.first())
        // A recreated Activity starts a new collection: the consumed request must not come back.
        assertNull(withTimeoutOrNull(100) { signal.requests.first() })
    }

    @Test fun pendingRequestWaitsForTheNextCollectorAndNewerOneWins() = runBlocking {
        val signal = OneShotSignal<String>(liveSession())
        signal.emit("old")
        signal.emit("new")
        assertEquals("new", signal.requests.first())
        assertNull(withTimeoutOrNull(100) { signal.requests.first() })
    }

    @Test fun pickerSignalIsOneShotAndValidatedBeforeNavigating() {
        val signals = source("prism/compose/nav/AppLaunchSignals.kt")
        assertTrue(signals.contains("OneShotSignal<SystemAppPickerRequest>()"))
        assertFalse(signals.contains("MutableStateFlow<SystemAppPickerRequest"))

        val host = source("prism/compose/nav/PrismNavHost.kt")
        val collector = host.substringAfter("AppLaunchSignals.openSystemAppPicker.collect").substringBefore("\n    }")
        assertTrue(collector.indexOf("isManagedSpace(request.userId)") in 0 until collector.indexOf("openSystemAppPicker("))
        assertTrue(collector.indexOf("awaitGraph(navController)") in 0 until collector.indexOf("openSystemAppPicker("))
    }

    // ui-state: one-shot requests are bound to the UI session that issued them (U14).

    @Test fun requestIssuedWithNoSessionIsDroppedAndNeverReachesALaterSession() = runBlocking {
        val session = UiSession(log = {})
        val deletion = OneShotSignal<String>(session)
        assertFalse("no shell could act on it", deletion.emit("delete u23"))
        // The user opens PrismSpace later: the shell starts and Settings collects.
        session.begin()
        assertNull(withTimeoutOrNull(100) { deletion.requests.first() })
    }

    @Test fun endedSessionDiscardsItsPendingRequest() = runBlocking {
        val session = liveSession()
        val deletion = OneShotSignal<String>(session)
        assertTrue(deletion.emit("delete u23"))
        session.end(changingConfigurations = false)
        session.begin()
        assertNull(withTimeoutOrNull(100) { deletion.requests.first() })
    }

    @Test fun configurationChangeKeepsTheSessionAndItsRequest() = runBlocking {
        val session = liveSession()
        val signal = OneShotSignal<String>(session)
        session.end(changingConfigurations = true)
        assertTrue("between the destroyed and the recreated instance the session continues", signal.emit("settings"))
        session.begin()
        assertEquals("settings", signal.requests.first())
    }

    @Test fun twoShellInstancesEndTheSessionOnlyWithTheLast() = runBlocking {
        val session = liveSession()
        session.begin()
        val signal = OneShotSignal<String>(session)
        session.end(changingConfigurations = false)
        assertTrue(signal.emit("still live"))
        assertEquals("still live", signal.requests.first())
        session.end(changingConfigurations = false)
        assertFalse(signal.emit("gone"))
    }

    private fun liveSession() = UiSession(log = {}).apply { begin() }

    private fun source(path: String): String = listOf(
        File("mobile/src/main/java/com/yzddmr6/prismspace/$path"),
        File("src/main/java/com/yzddmr6/prismspace/$path"),
    ).first(File::isFile).readText()
}
