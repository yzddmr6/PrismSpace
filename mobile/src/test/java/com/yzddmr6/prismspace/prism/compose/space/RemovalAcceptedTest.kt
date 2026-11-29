package com.yzddmr6.prismspace.prism.compose.space

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** V8: a user the system is removing counts as deleted; it may stay listed for minutes on HyperOS. */
class RemovalAcceptedTest {

    @Test fun aRemovingUserIsAcceptedEvenWhileStillListedAnywhere() {
        assertTrue(removalAccepted(publicGone = false, listed = RemovalFact.Removing, requireListed = true))
        assertTrue(removalAccepted(publicGone = null, listed = RemovalFact.Removing, requireListed = false))
    }

    @Test fun aGoneUserIsAcceptedAndAListedOneIsNot() {
        assertTrue(removalAccepted(publicGone = true, listed = RemovalFact.Gone, requireListed = true))
        assertTrue(removalAccepted(publicGone = true, listed = null, requireListed = false))
        assertFalse(removalAccepted(publicGone = true, listed = RemovalFact.Listed, requireListed = false))
        assertFalse(removalAccepted(publicGone = false, listed = null, requireListed = false))
    }

    @Test fun anInvisibleUserNeedsTheFullListingAndUnreadableFactsAreNotAcceptance() {
        assertFalse(removalAccepted(publicGone = true, listed = null, requireListed = true))
        assertFalse(removalAccepted(publicGone = null, listed = null, requireListed = false))
    }
}
