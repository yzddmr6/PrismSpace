package com.yzddmr6.prismspace.prism.compose

import com.yzddmr6.prismspace.prism.compose.space.DUAL_SPACE_ID
import com.yzddmr6.prismspace.prism.compose.space.MAIN_SPACE_ID
import com.yzddmr6.prismspace.prism.compose.space.PrismSpace
import com.yzddmr6.prismspace.prism.compose.space.PrismSpaceKind
import com.yzddmr6.prismspace.prism.compose.space.dualSpaceUserId
import com.yzddmr6.prismspace.prism.compose.space.prismSpaces
import com.yzddmr6.prismspace.space.SpaceFacts
import com.yzddmr6.prismspace.space.ProfileOwnershipEvidence
import com.yzddmr6.prismspace.space.VendorProfileType
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.space.SpaceStateClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The space list DefaultSpaceRepository builds: main plus at most the one dual space (the primary). */
class SpaceRepositoryTest {
    private val main = PrismSpace(MAIN_SPACE_ID, 0, PrismSpaceKind.Main, "主空间")
    private fun dual(userId: Int) = PrismSpace(DUAL_SPACE_ID, userId, PrismSpaceKind.Dual, "双开空间")

    @Test fun `without a dual space only main is listed`() {
        assertEquals(listOf(main), prismSpaces(main, null))
        assertNull(dualSpaceUserId(primaryUserId = null, state = SpaceState.NoProfile))
        assertNull(dualSpaceUserId(primaryUserId = null, state = SpaceState.ForeignProfile(999)))
    }

    /** Two provisioned profiles (10 and 22): only the primary becomes the dual space; 22 is nowhere. */
    @Test fun `a second marked profile never becomes a second space`() {
        val facts = SpaceFacts(listOf(
            ProfileOwnershipEvidence(true, true, null, VendorProfileType.Unknown).toFacts(22),
            ProfileOwnershipEvidence(true, true, null, VendorProfileType.Unknown).toFacts(10),
        ))
        val primary = SpaceStateClassifier.ownership(facts, "com.yzddmr6.prismspace").primary
        val userId = dualSpaceUserId(primary, SpaceState.Healthy(10))

        val spaces = prismSpaces(main, userId?.let(::dual))
        assertEquals(listOf(MAIN_SPACE_ID to 0, DUAL_SPACE_ID to 10), spaces.map { it.id to it.userId })
    }

    @Test fun `the primary wins over any classified state`() {
        assertEquals(10, dualSpaceUserId(primaryUserId = 10, state = SpaceState.HalfProvisioned(10, resumable = false)))
        assertEquals(10, dualSpaceUserId(primaryUserId = 10, state = null))
    }

    /** A profile still being provisioned is shown before the primary snapshot catches up with it. */
    @Test fun `a profile being provisioned is the dual space before the primary snapshot has it`() {
        assertEquals(12, dualSpaceUserId(primaryUserId = null, state = SpaceState.Provisioning(12)))
        assertEquals(12, dualSpaceUserId(primaryUserId = null, state = SpaceState.HalfProvisioned(12, resumable = true)))
        assertNull(dualSpaceUserId(primaryUserId = null, state = SpaceState.Healthy(12)))
    }
}
