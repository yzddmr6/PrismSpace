package com.yzddmr6.prismspace.shortcut

import com.yzddmr6.prismspace.failure.Attribution
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.shortcut.PrismAppShortcut.PinOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** B7: a pin request is never reported as done unless the launcher confirmed it. */
class PinFollowUpTest {

    @Test fun anUnconfirmedRequestOnAGatingRomNamesThePermissionToAllow() {
        val reason = PrismAppShortcut.pinFollowUp(PinOutcome.Unconfirmed, romGatesPinning = true)
        assertEquals(FailureReason.ShortcutNotConfirmed, reason)
        assertEquals(Attribution.NeedsActionOutsideApp, reason!!.attribution)
        assertEquals(FailureAction.OpenAppDetails, reason.defaultAction)
    }

    @Test fun elsewhereAnUnconfirmedRequestStaysJustSent() {
        assertNull(PrismAppShortcut.pinFollowUp(PinOutcome.Unconfirmed, romGatesPinning = false))
    }

    @Test fun aConfirmedOrRefusedRequestNeedsNoFollowUpFailure() {
        assertNull(PrismAppShortcut.pinFollowUp(PinOutcome.Confirmed, romGatesPinning = true))
        // A refusal was already presented as shortcut_not_supported when the request was made.
        assertNull(PrismAppShortcut.pinFollowUp(PinOutcome.Refused, romGatesPinning = true))
    }
}
