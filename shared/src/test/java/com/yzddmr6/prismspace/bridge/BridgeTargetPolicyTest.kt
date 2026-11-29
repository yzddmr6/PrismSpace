package com.yzddmr6.prismspace.bridge

import com.yzddmr6.prismspace.space.SpaceFacts
import com.yzddmr6.prismspace.space.SpaceProfileFacts
import com.yzddmr6.prismspace.space.SpaceStateClassifier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeTargetPolicyTest {

    /** Two provisioned profiles, a package-only one and a vendor clone: only the primary is addressable. */
    @Test fun leftoverAndForeignProfilesAreRefusedAsBridgeTargets() {
        val facts = SpaceFacts(listOf(
            SpaceProfileFacts(10, prismPackagePresent = true, ownershipMarkerPresent = true),
            SpaceProfileFacts(22, prismPackagePresent = true, ownershipMarkerPresent = true),
            SpaceProfileFacts(11, prismPackagePresent = true, ownershipMarkerPresent = false),
            SpaceProfileFacts(999, prismPackagePresent = false, ownershipMarkerPresent = false),
        ))
        val ownership = SpaceStateClassifier.ownership(facts, "com.yzddmr6.prismspace")

        assertTrue(BridgeTargets.primaryOnly(10, ownership.primary))
        assertTrue(ownership.leftover.containsAll(listOf(22, 11)))
        (ownership.leftover + ownership.foreign).forEach { userId ->
            assertFalse("user $userId must be refused", BridgeTargets.primaryOnly(userId, ownership.primary))
        }
    }

    @Test fun nothingIsATargetWithoutAPrimary() {
        assertFalse(BridgeTargets.primaryOnly(10, null))
    }
}
