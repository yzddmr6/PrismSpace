package com.yzddmr6.prismspace.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeLockPolicyTest {

    @Test fun onlyPingIsServedByALockedUser() {
        assertTrue(BridgeLockPolicy.servableWhileLocked(Ping))
        BridgeCommandCatalog.all.filterNot { it == Ping }.forEach { command ->
            assertFalse("${command.id} must be refused while locked", BridgeLockPolicy.servableWhileLocked(command))
        }
    }
}
