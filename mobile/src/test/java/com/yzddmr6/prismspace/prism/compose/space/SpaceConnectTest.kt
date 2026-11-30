package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.LadderOutcome
import com.yzddmr6.prismspace.prism.launch.RelaySend
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceConnectTest {

    private class FakePorts(
        val send: RelaySend = RelaySend.Sent,
        var connectedAfterSend: Boolean? = true,
        val pageStarts: Boolean = true,
    ) : ConnectPorts {
        var sent = 0
        var pages = 0
        override fun sendConnect(): RelaySend { sent++; return send }
        override suspend fun connected(): Boolean? = if (sent > 0) connectedAfterSend else false
        override fun openEntryPage(): Boolean { pages++; return pageStarts }
    }

    private fun connect(ports: FakePorts, allowPage: Boolean): Pair<LadderOutcome<ConnectRoute>, String> {
        var line = ""
        val outcome = runBlocking { connectSpace(ports, allowPage, userId = 11, log = { line = it }, capMs = 1_000, pollMs = 100, clock = ManualClock()) }
        return outcome to line
    }

    @Test fun `the no-UI step holds once the connection is read back, and the page is never opened`() {
        val ports = FakePorts()
        val (outcome, line) = connect(ports, allowPage = true)
        assertEquals(LadderOutcome.Value(ConnectRoute.NoUi, "no_ui"), outcome)
        assertEquals(0, ports.pages)
        assertTrue(line, line.contains("route=no_ui"))
    }

    @Test fun `not seen within the cap falls through to the page only when the user asked`() {
        val ports = FakePorts(connectedAfterSend = false)
        val (outcome, line) = connect(ports, allowPage = true)
        assertEquals(LadderOutcome.Value(ConnectRoute.EntryPage, "entry_page"), outcome)
        assertEquals(1, ports.pages)
        assertTrue(line, line.contains("no_ui:fail(space_disconnected)"))
    }

    @Test fun `an automatic connect never opens the page`() {
        val ports = FakePorts(connectedAfterSend = false)
        val (outcome, line) = connect(ports, allowPage = false)
        assertTrue(outcome is LadderOutcome.Failed)
        assertEquals(FailureReason.SpaceDisconnected, (outcome as LadderOutcome.Failed).failure.reason)
        assertEquals(0, ports.pages)
        assertTrue(line, line.contains("entry_page:skip(automatic)"))
    }

    @Test fun `no forwarder skips the no-UI step`() {
        val user = FakePorts(send = RelaySend.NoForwarder, connectedAfterSend = false)
        assertEquals(ConnectRoute.EntryPage, (connect(user, allowPage = true).first as LadderOutcome.Value).value)
        val automatic = FakePorts(send = RelaySend.NoForwarder, connectedAfterSend = false)
        val (outcome, line) = connect(automatic, allowPage = false)
        assertTrue(outcome is LadderOutcome.Failed)
        assertEquals(0, automatic.pages)
        assertTrue(line, line.contains("no_ui:skip(no_forwarder)"))
    }

    @Test fun `the no-UI route gives up after its own short cap, not the action cap`() {
        val ports = FakePorts(connectedAfterSend = false)
        val clock = ManualClock()
        var pageOpenedAt = -1L
        val pagePorts = object : ConnectPorts by ports {
            override fun openEntryPage(): Boolean { pageOpenedAt = clock.now; return true }
        }
        val outcome = runBlocking { connectSpace(pagePorts, allowPage = true, userId = 11, log = {}, clock = clock) }
        assertEquals(ConnectRoute.EntryPage, (outcome as LadderOutcome.Value).value)
        assertEquals(NO_UI_CONNECT_CAP_MS, pageOpenedAt)
        assertEquals(8_000L, NO_UI_CONNECT_CAP_MS)
    }

    @Test fun `an unreadable connection is not yet, never connected`() {
        val ports = FakePorts(connectedAfterSend = null)
        val (outcome, _) = connect(ports, allowPage = false)
        assertTrue(outcome is LadderOutcome.Failed)
    }

    @Test fun `a page that does not start is reported`() {
        val ports = FakePorts(connectedAfterSend = false, pageStarts = false)
        val (outcome, _) = connect(ports, allowPage = true)
        assertEquals(FailureReason.SpaceEntryUnreachable, (outcome as LadderOutcome.Failed).failure.reason)
    }
}
