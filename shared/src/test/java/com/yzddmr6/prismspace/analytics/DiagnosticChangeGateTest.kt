package com.yzddmr6.prismspace.analytics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** design D8: ten unchanged state lines write one record. */
class DiagnosticChangeGateTest {

    @Test fun changeGateWritesOnlyChangedLines() {
        val gate = ChangeGate()
        assertTrue(gate.changed("space", "healthy"))
        repeat(9) { assertFalse(gate.changed("space", "healthy")) }
        assertTrue(gate.changed("space", "paused"))
        assertTrue(gate.changed("bridge", "healthy"))
    }
}
