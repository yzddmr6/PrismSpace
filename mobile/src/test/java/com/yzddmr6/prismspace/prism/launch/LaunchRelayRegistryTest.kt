package com.yzddmr6.prismspace.prism.launch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchRelayRegistryTest {
    private var clock = 1_000L
    private val registry = LaunchRelayRegistry(now = { clock }, ttlMs = 60_000L)

    @Test fun aRegisteredNonceIsAcceptedExactlyOnce() {
        assertTrue(registry.register(NONCE, PKG, null))
        assertEquals(RelayClaim.Accept(RelayRequest(PKG, null)), registry.claim(NONCE))
        assertEquals(RelayClaim.Ignore("used"), registry.claim(NONCE))
    }

    @Test fun aForgedOrMissingNonceStartsNothing() {
        registry.register(NONCE, PKG, null)
        assertEquals(RelayClaim.Ignore("unknown"), registry.claim("ffffffffffffffffffffffffffffffff"))
        assertEquals(RelayClaim.Ignore("missing"), registry.claim(null))
        assertEquals(RelayClaim.Ignore("missing"), registry.claim(""))
    }

    @Test fun anExpiredNonceStartsNothing() {
        registry.register(NONCE, PKG, null)
        clock += 60_001L
        assertEquals(RelayClaim.Ignore("expired"), registry.claim(NONCE))
        assertEquals(RelayClaim.Ignore("used"), registry.claim(NONCE))
        assertEquals(RelayStatus.NOT_REACHED, registry.settle(NONCE, withdraw = false))
    }

    @Test fun aWithdrawnRequestCanNeverStartLater() {
        registry.register(NONCE, PKG, null)
        assertEquals(RelayStatus.NOT_REACHED, registry.settle(NONCE, withdraw = true))
        assertEquals(RelayClaim.Ignore("used"), registry.claim(NONCE))
    }

    @Test fun malformedOrDuplicateRegistrationsAreRefused() {
        assertFalse(registry.register("short", PKG, null))
        assertFalse(registry.register(NONCE.uppercase(), PKG, null))
        assertFalse(registry.register(NONCE, "com.example/.Evil", null))
        assertFalse(registry.register(NONCE, PKG, "action; reboot"))
        assertTrue(registry.register(NONCE, PKG, "android.settings.SETTINGS"))
        assertFalse(registry.register(NONCE, "com.other", null))
        assertEquals(RelayClaim.Accept(RelayRequest(PKG, "android.settings.SETTINGS")), registry.claim(NONCE))
    }

    @Test fun theRelayResultIsWhatTheMainSideReads() {
        registry.register(NONCE, PKG, null)
        assertEquals(RelayStatus.PENDING, registry.settle(NONCE, withdraw = false))
        registry.claim(NONCE)
        assertEquals(RelayStatus.CLAIMED, registry.settle(NONCE, withdraw = true))
        registry.complete(NONCE, started = false, detail = "no_entry")
        assertEquals(RelayStatus.FAILED_PREFIX + "no_entry", registry.settle(NONCE, withdraw = false))
        assertEquals(RelayStatus.UNKNOWN, registry.settle("ffffffffffffffffffffffffffffffff", withdraw = true))
    }

    @Test fun awaitReturnsAsSoonAsTheRelayStarted() {
        registry.register(NONCE, PKG, null)
        var slept = 0
        val status = registry.awaitSettled(NONCE, waitMs = 1_000L, graceMs = 500L) {
            slept++
            clock += it
            if (slept == 2) {
                registry.claim(NONCE)
                registry.complete(NONCE, started = true, detail = null)
            }
        }
        assertEquals(RelayStatus.STARTED, status)
        assertEquals(2, slept)
    }

    @Test fun awaitWithdrawsAnUnreachedRequestAtTheDeadline() {
        registry.register(NONCE, PKG, null)
        val status = registry.awaitSettled(NONCE, waitMs = 1_000L, graceMs = 500L) { clock += it }
        assertEquals(RelayStatus.NOT_REACHED, status)
        assertEquals(RelayClaim.Ignore("used"), registry.claim(NONCE))
    }

    @Test fun awaitGivesAClaimedRequestAGraceThenReportsItUnconfirmed() {
        registry.register(NONCE, PKG, null)
        registry.claim(NONCE)
        var waited = 0L
        val status = registry.awaitSettled(NONCE, waitMs = 1_000L, graceMs = 500L) { clock += it; waited += it }
        assertEquals(RelayStatus.UNCONFIRMED, status)
        assertTrue(waited in 1_500L..1_600L)
    }

    @Test fun aRequestWithNeitherNonceNorConnectDoesNothing() {
        assertEquals(RelayRequestKind.Nothing, relayRequestKind(null, connect = false))
        assertEquals(RelayRequestKind.Nothing, relayRequestKind("", connect = false))
    }

    @Test fun theConnectFlagAloneConnects() {
        assertEquals(RelayRequestKind.Connect, relayRequestKind(null, connect = true))
        assertEquals(RelayRequestKind.Connect, relayRequestKind("", connect = true))
    }

    @Test fun aNonceIsALaunchRequestWhateverTheFlag() {
        assertEquals(RelayRequestKind.Launch(NONCE), relayRequestKind(NONCE, connect = false))
        assertEquals(RelayRequestKind.Launch(NONCE), relayRequestKind(NONCE, connect = true))
    }

    private companion object {
        const val NONCE = "0123456789abcdef0123456789abcdef"
        const val PKG = "com.example.app"
    }
}
