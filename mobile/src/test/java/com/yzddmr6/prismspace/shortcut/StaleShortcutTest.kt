package com.yzddmr6.prismspace.shortcut

import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A clone shortcut whose user is not the current dual space is a stale shortcut, not a missing space. */
class StaleShortcutTest {

    @Test fun aShortcutForAStaleUserWhileASpaceExistsIsInvalid() {
        val failure = PrismAppShortcut.staleShortcutFailure("com.google.android.gm", targetUserId = 30, dualUserId = 20)!!
        assertEquals(FailureReason.ShortcutInvalid, failure.reason)
        assertEquals(FailureAction.None, failure.reason.defaultAction)    // never "create space"
        assertEquals(30, failure.targetUser)
    }

    @Test fun aShortcutForAStaleUserWithNoSpaceIsInvalid() {
        val failure = PrismAppShortcut.staleShortcutFailure("com.google.android.gm", targetUserId = 30, dualUserId = null)!!
        assertEquals(FailureReason.ShortcutInvalid, failure.reason)
    }

    @Test fun aShortcutForTheCurrentSpaceGoesToTheOpener() {
        assertNull(PrismAppShortcut.staleShortcutFailure("com.google.android.gm", targetUserId = 20, dualUserId = 20))
    }
}
