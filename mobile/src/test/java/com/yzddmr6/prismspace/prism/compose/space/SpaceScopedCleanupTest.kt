package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceFacts
import com.yzddmr6.prismspace.space.SpaceProfileFacts
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.space.VendorProfileType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ui-state: data that lives with a space dies with it, however the space went away (U12, D5). */
class SpaceScopedCleanupTest {

    private fun profile(userId: Int) = SpaceProfileFacts(
        userId = userId, prismPackagePresent = true, ownershipMarkerPresent = true, provisioningActive = false,
        running = true, unlocked = true, quietMode = false, bridgeReady = true, bridgeCause = SpaceBridgeCause.NotChecked,
        profileOwner = true, provisionComplete = true, profileOwnerPackage = null, vendorProfileType = VendorProfileType.Managed,
    )
    private fun facts(vararg users: Int) = SpaceFacts(users.map(::profile))

    @Test fun `a space removed outside the app forgets its inventory rows and its cached list`() {
        // 「检查全部空间」 ran while u23 existed; then it was removed in system settings.
        val cleanup = spaceScopedCleanup(facts(23, 31) to SpaceState.Healthy(23), facts(31) to SpaceState.NoProfile)
        assertEquals(setOf(23), cleanup.goneUsers)
        assertTrue(23 in cleanup.rereadAppLists)
    }

    @Test fun `a space that becomes usable again re-reads its package list`() {
        val cleanup = spaceScopedCleanup(facts(23) to SpaceState.Inactive(23), facts(23) to SpaceState.Healthy(23))
        assertEquals(setOf(23), cleanup.rereadAppLists)
        assertTrue(cleanup.goneUsers.isEmpty())
    }

    @Test fun `an unchanged space, pausing and the first classification do nothing`() {
        assertTrue(spaceScopedCleanup(facts(23) to SpaceState.Healthy(23), facts(23) to SpaceState.Healthy(23)).isEmpty)
        assertTrue(spaceScopedCleanup(facts(23) to SpaceState.Healthy(23), facts(23) to SpaceState.Inactive(23)).isEmpty)
        assertTrue(spaceScopedCleanup(null, facts(23) to SpaceState.Healthy(23)).isEmpty)
    }

    // Seam 1: "gone" is concluded only from two successful classifications.
    @Test fun `an undetermined or failed collection concludes nothing and is not a before`() {
        val tracker = SpaceScopedCleanupTracker()
        assertTrue(tracker.onCollected(facts(23), SpaceState.Healthy(23)).isEmpty)
        // The classification could not decide (a deciding fact unknown) — even with no profile in its facts.
        assertTrue(tracker.onCollected(facts(), null).isEmpty)
        // The collection failed outright (e.g. the profile enumeration threw): no facts, no state.
        assertTrue(tracker.onCollected(null, null).isEmpty)
        // The space is still there at the next successful classification: nothing was ever gone.
        assertTrue(tracker.onCollected(facts(23), SpaceState.Healthy(23)).isEmpty)
    }

    @Test fun `a space gone between two successful classifications is concluded once`() {
        val tracker = SpaceScopedCleanupTracker()
        tracker.onCollected(facts(23), SpaceState.Healthy(23))
        tracker.onCollected(null, null)
        assertEquals(setOf(23), tracker.onCollected(facts(), SpaceState.NoProfile).goneUsers)
        assertTrue(tracker.onCollected(facts(), SpaceState.NoProfile).isEmpty)
    }
}
