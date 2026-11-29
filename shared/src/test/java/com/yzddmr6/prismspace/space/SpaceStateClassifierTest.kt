package com.yzddmr6.prismspace.space

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceStateClassifierTest {
    private fun profile(
        userId: Int = 22,
        pkg: Boolean? = true,
        marker: Boolean? = true,
        provisioning: Boolean = false,
        running: Boolean? = true,
        unlocked: Boolean? = true,
        quiet: Boolean? = false,
        bridge: Boolean? = true,
        owner: Boolean? = true,
        complete: Boolean? = true,
        ownerPackage: String? = null,
        type: VendorProfileType = VendorProfileType.Unknown,
    ) = SpaceProfileFacts(userId, pkg, marker, provisioning, running, unlocked, quiet, bridge,
        bridgeCause = SpaceBridgeCause.NotChecked, profileOwner = owner, provisionComplete = complete,
        profileOwnerPackage = ownerPackage, vendorProfileType = type)

    private fun ownership(vararg profiles: SpaceProfileFacts) =
        SpaceStateClassifier.ownership(SpaceFacts(profiles.toList()), PRISM_PACKAGE)

    private fun classify(facts: SpaceFacts) = SpaceStateClassifier.classify(facts, PRISM_PACKAGE)

    @Test fun noProfile() = assertEquals(SpaceState.NoProfile, classify(SpaceFacts(emptyList())))

    @Test fun orphanRequiresOwnershipEvidence_profileOwnerPackage() = assertEquals(
        SpaceState.OrphanProfile(22),
        classify(SpaceFacts(listOf(profile(pkg = false, marker = false, ownerPackage = PRISM_PACKAGE)))),
    )

    /** A profile created by the root flow carries our package, so a genuine leftover keeps both
     *  package and owner evidence; without any of them it must degrade to foreign. */
    @Test fun rootLeftoverWithoutAnyEvidenceIsForeign() = assertEquals(
        SpaceState.ForeignProfile(13, null),
        classify(SpaceFacts(listOf(profile(userId = 13, pkg = false, marker = false)))),
    )

    @Test fun miuiXSpaceIsForeignNotOrphan() = assertEquals(
        SpaceState.ForeignProfile(999, null),
        classify(SpaceFacts(listOf(profile(userId = 999, pkg = false, marker = false)))),
    )

    @Test fun otherDpcProfileIsForeignWithItsOwnerPackage() = assertEquals(
        SpaceState.ForeignProfile(10, "com.other.dpc"),
        classify(SpaceFacts(listOf(
            profile(userId = 10, pkg = false, marker = false, ownerPackage = "com.other.dpc"),
        ))),
    )

    @Test fun foreignNeverOutranksPrismEvidence() {
        val xspace999 = profile(userId = 999, pkg = false, marker = false)
        val orphan22 = profile(userId = 22, pkg = false, marker = false, ownerPackage = PRISM_PACKAGE)
        assertEquals(SpaceState.OrphanProfile(22), classify(SpaceFacts(listOf(xspace999, orphan22))))
        assertEquals(SpaceState.ForeignProfile(999, null), classify(SpaceFacts(listOf(xspace999))))
    }

    @Test fun provisioningPrecedesIncompleteMarker() = assertEquals(
        SpaceState.Provisioning(22),
        classify(SpaceFacts(listOf(profile(marker = false, provisioning = true)))),
    )

    @Test fun halfProvisionedIsPreciselyResumableOnlyWithBridgeAndOwnership() {
        assertEquals(SpaceState.HalfProvisioned(22, true, prismIsOwner = true), classify(
            SpaceFacts(listOf(profile(marker = false, bridge = true, owner = true)))))
        assertEquals(SpaceState.HalfProvisioned(22, false, prismIsOwner = true), classify(
            SpaceFacts(listOf(profile(marker = false, bridge = false, owner = true)))))
        assertEquals(SpaceState.HalfProvisioned(22, false, prismIsOwner = false), classify(
            SpaceFacts(listOf(profile(marker = false, bridge = true, owner = false)))))
    }

    @Test fun halfProvisionedOwnerFactFallsBackToTheOwnerComponentAndIsOtherwiseUnknown() {
        assertEquals(SpaceState.HalfProvisioned(22, false, prismIsOwner = null), classify(
            SpaceFacts(listOf(profile(marker = false, bridge = false, owner = null)))))
        // A definitely other owner is now foreign (F16, see companyWorkProfile… below).
        assertEquals(SpaceState.ForeignProfile(22, "com.other.dpc"), classify(
            SpaceFacts(listOf(profile(marker = false, bridge = false, owner = null, ownerPackage = "com.other.dpc")))))
        assertEquals(SpaceState.HalfProvisioned(22, false, prismIsOwner = true), classify(
            SpaceFacts(listOf(profile(marker = false, bridge = false, owner = null, ownerPackage = PRISM_PACKAGE)))))
    }

    @Test fun quietModePrecedesItsDerivedStoppedAndLockedFacts() = assertEquals(
        SpaceState.Inactive(22),
        classify(SpaceFacts(listOf(profile(running = false, unlocked = false, quiet = true)))),
    )

    @Test fun unlockedFalseWhileRunningIsLocked() = assertEquals(
        SpaceState.Locked(22), classify(SpaceFacts(listOf(profile(unlocked = false)))),
    )

    @Test fun quietOrStoppedIsInactive() {
        assertEquals(SpaceState.Inactive(22), classify(SpaceFacts(listOf(profile(quiet = true)))))
        assertEquals(SpaceState.Inactive(22), classify(SpaceFacts(listOf(profile(running = false)))))
    }

    @Test fun missingAndFailedBridgeAreExplicit() {
        assertEquals(SpaceState.BridgeDown(22, SpaceBridgeCause.NotChecked), classify(
            SpaceFacts(listOf(profile(bridge = null)))))
        assertEquals(SpaceState.BridgeDown(22, SpaceBridgeCause.TimedOut), classify(
            SpaceFacts(listOf(profile(bridge = false).copy(bridgeCause = SpaceBridgeCause.TimedOut)))))
    }

    @Test fun healthy() = assertEquals(
        SpaceState.Healthy(22), classify(SpaceFacts(listOf(profile()))),
    )

    @Test fun multipleProfilesUseEvidenceThenStableIdNotEnumerationOrder() {
        val orphan999 = profile(userId = 999, pkg = false, marker = false, ownerPackage = PRISM_PACKAGE)
        val half100 = profile(userId = 100, marker = false)
        val managed22 = profile(userId = 22)
        assertEquals(SpaceState.Healthy(22), classify(SpaceFacts(listOf(orphan999, half100, managed22))))
        assertEquals(SpaceState.HalfProvisioned(100, true, prismIsOwner = true), classify(SpaceFacts(listOf(orphan999, half100))))
    }

    @Test fun specialUserIdsAreDataNotSentinels() {
        assertEquals(SpaceState.Healthy(999), classify(SpaceFacts(listOf(profile(userId = 999)))))
        assertEquals(SpaceState.Healthy(100), classify(SpaceFacts(listOf(profile(userId = 100)))))
    }

    @Test fun ownProfileAbsentCoversNothingAndForeignOnly() {
        assertTrue(SpaceStateClassifier.ownProfileAbsent(SpaceState.NoProfile))
        assertTrue(SpaceStateClassifier.ownProfileAbsent(SpaceState.ForeignProfile(999)))
        assertTrue(SpaceStateClassifier.ownProfileAbsent(SpaceState.ForeignProfile(999, "com.oplus.appplatform")))
        // Unknown facts are not an absence claim, and every owned state must block creation.
        assertFalse(SpaceStateClassifier.ownProfileAbsent(null))
        assertFalse(SpaceStateClassifier.ownProfileAbsent(SpaceState.OrphanProfile(22)))
        assertFalse(SpaceStateClassifier.ownProfileAbsent(SpaceState.Healthy(22)))
        assertFalse(SpaceStateClassifier.ownProfileAbsent(SpaceState.HalfProvisioned(22, resumable = true)))
    }

    // ---- Unknown facts (tri-state-facts D2 / D3) ----

    /** F1: both evidence reads failed — never "not created", never foreign, never the setup wizard. */
    @Test fun unreadableEvidenceWithoutAnyPositiveEvidenceIsUndetermined() {
        val unknown = profile(userId = 25, pkg = null, marker = null)
        assertNull(classify(SpaceFacts(listOf(unknown))))
        assertEquals(ProfileOwnership(null, emptyList(), emptyList(), listOf(25)), ownership(unknown))
        // One read failed, the other said "no": still undetermined, not foreign.
        assertNull(classify(SpaceFacts(listOf(profile(userId = 25, pkg = null, marker = false)))))
        assertNull(classify(SpaceFacts(listOf(profile(userId = 25, pkg = false, marker = null)))))
        // Next to a foreign profile the answer is still "cannot tell", not ForeignProfile.
        assertNull(classify(SpaceFacts(listOf(unknown, profile(userId = 999, pkg = false, marker = false)))))
    }

    /** F1: the package read failed while the marker was read — never an orphan (whose action deletes). */
    @Test fun markerWithUnreadablePackageIsNotAnOrphan() {
        val facts = SpaceFacts(listOf(profile(userId = 25, pkg = null, marker = true)))
        assertNull(classify(facts))
        assertEquals(25, ownership(*facts.profiles.toTypedArray()).primary)
    }

    @Test fun unreadableMarkerIsUndeterminedNotHalfProvisioned() =
        assertNull(classify(SpaceFacts(listOf(profile(marker = null)))))

    /** An unknown fact never counts as the stronger evidence: the definite marker wins the rank. */
    @Test fun unknownEvidenceDoesNotOutrankDefiniteEvidence() {
        val o = ownership(profile(userId = 10, pkg = true, marker = null), profile(userId = 11, pkg = true, marker = true))
        assertEquals(11, o.primary)
        assertEquals(listOf(10), o.leftover)
    }

    /** F2: unreadable runtime facts are neither "paused" nor "locked". */
    @Test fun unreadableRuntimeFactsAreUndetermined() {
        assertNull(classify(SpaceFacts(listOf(profile(running = null)))))
        assertNull(classify(SpaceFacts(listOf(profile(quiet = null)))))
        assertNull(classify(SpaceFacts(listOf(profile(unlocked = null)))))
        // A definite pause still wins over an unknown sibling fact.
        assertEquals(SpaceState.Inactive(22), classify(SpaceFacts(listOf(profile(quiet = true, running = null)))))
    }

    /** F13: the marker is not "provisioning complete"; healthy needs the profile's own named fact. */
    @Test fun markerWithIncompleteProvisioningIsHalfProvisionedAndResumable() {
        assertEquals(SpaceState.HalfProvisioned(22, resumable = true, prismIsOwner = true),
            classify(SpaceFacts(listOf(profile(complete = false)))))
    }

    @Test fun unknownProvisioningCompleteIsNeitherHealthyNorIncomplete() =
        assertNull(classify(SpaceFacts(listOf(profile(complete = null)))))

    /** D3: without the bridge the fact cannot be asked; the existing order says "connection down". */
    @Test fun markerWithBridgeDownIsBridgeDownNotHealthy() = assertEquals(
        SpaceState.BridgeDown(22, SpaceBridgeCause.NotChecked),
        classify(SpaceFacts(listOf(profile(bridge = null, complete = null)))),
    )

    /** F16: a company work profile with PrismSpace installed and a known other owner is foreign. */
    @Test fun companyWorkProfileWithOurPackageAndAKnownOtherOwnerIsForeign() {
        val work = profile(userId = 10, pkg = true, marker = false, owner = false, ownerPackage = "com.company.mdm")
        assertEquals(SpaceState.ForeignProfile(10, "com.company.mdm"), classify(SpaceFacts(listOf(work))))
        assertEquals(ProfileOwnership(null, emptyList(), listOf(10), emptyList()), ownership(work))
        // Next to our real space it is never the primary and never a leftover.
        val ours = profile(userId = 25)
        assertEquals(ProfileOwnership(25, emptyList(), listOf(10), emptyList()), ownership(work, ours))
        assertEquals(SpaceState.Healthy(25), classify(SpaceFacts(listOf(work, ours))))
    }

    /** F16: an unknown owner changes nothing — package evidence keeps it ours (half-created). */
    @Test fun theSameProfileWithAnUnknownOwnerKeepsTodaysBehaviour() {
        val work = profile(userId = 10, pkg = true, marker = false, owner = null, ownerPackage = null, bridge = false)
        assertEquals(SpaceState.HalfProvisioned(10, resumable = false, prismIsOwner = null), classify(SpaceFacts(listOf(work))))
    }

    /** F16: a half-created profile with no owner and our package is still ours. */
    @Test fun aHalfCreatedProfileWithNoOwnerAndOurPackageIsOurs() {
        val half = profile(userId = 26, pkg = true, marker = false, owner = false, ownerPackage = null, bridge = false)
        assertEquals(SpaceState.HalfProvisioned(26, resumable = false, prismIsOwner = false), classify(SpaceFacts(listOf(half))))
        assertEquals(26, ownership(half).primary)
    }

    /** The two unknowns stay apart: no bridge answer yet is BridgeDown(NotChecked) ("checking"),
     *  an unreadable system fact is the undetermined state (null). */
    @Test fun noBridgeAnswerYetAndUnreadableFactsAreDifferentUnknowns() {
        // Facts definite, bridge never answered.
        assertEquals(SpaceState.BridgeDown(22, SpaceBridgeCause.NotChecked),
            classify(SpaceFacts(listOf(profile(bridge = null, complete = null)))))
        // Facts unknown, bridge healthy.
        assertNull(classify(SpaceFacts(listOf(profile(running = null, bridge = true)))))
        assertNull(classify(SpaceFacts(listOf(profile(pkg = null, bridge = true)))))
        // Both unknown.
        assertNull(classify(SpaceFacts(listOf(profile(unlocked = null, bridge = null, complete = null)))))
    }

    // ---- Ownership partition (primary / leftover / foreign) ----

    @Test fun singleMarkedProfileIsPrimaryWithNoLeftover() {
        assertEquals(ProfileOwnership(10, emptyList(), emptyList(), emptyList()), ownership(profile(userId = 10)))
    }

    @Test fun singlePackageOnlyProfileIsPrimaryNotLeftover() {
        assertEquals(ProfileOwnership(11, emptyList(), emptyList(), emptyList()), ownership(profile(userId = 11, marker = false)))
    }

    /** Two provisioned profiles: the lower-ranked one is a leftover, never a second dual space. */
    @Test fun secondMarkedProfileIsLeftover() {
        val o = ownership(profile(userId = 22), profile(userId = 10))
        assertEquals(10, o.primary)
        assertEquals(listOf(22), o.leftover)
        assertEquals(emptyList<Int>(), o.foreign)
    }

    /** TCL T951K evidence: 10 provisioned, 11 and 12 carry only the package. */
    @Test fun packageOnlyProfilesBesideTheMarkedPrimaryAreLeftover() {
        val o = ownership(profile(userId = 10), profile(userId = 11, marker = false), profile(userId = 12, marker = false))
        assertEquals(10, o.primary)
        assertEquals(listOf(11, 12), o.leftover)
        assertEquals(emptyList<Int>(), o.foreign)
    }

    /** A confirmed profile owner without a marker is still only a leftover next to the primary. */
    @Test fun confirmedProfileOwnerBesideThePrimaryIsLeftover() {
        val o = ownership(profile(userId = 11, marker = false), profile(userId = 12, marker = false, ownerPackage = PRISM_PACKAGE))
        assertEquals(11, o.primary)
        assertEquals(listOf(12), o.leftover)
    }

    @Test fun cloneProfileWithOurPackageIsForeignAndNeverLeftover() {
        val clone = profile(userId = 999, marker = false, type = VendorProfileType.Clone)
        val healthy = profile(userId = 25, type = VendorProfileType.Managed)
        assertEquals(ProfileOwnership(25, emptyList(), listOf(999), emptyList()), ownership(clone, healthy))
        assertEquals(SpaceState.Healthy(25), classify(SpaceFacts(listOf(clone, healthy))))
        // Even a marker inside a clone/private profile does not make it ours.
        val privateWithMarker = profile(userId = 30, type = VendorProfileType.Private)
        assertEquals(ProfileOwnership(null, emptyList(), listOf(30), emptyList()), ownership(privateWithMarker))
        assertEquals(SpaceState.ForeignProfile(30, null), classify(SpaceFacts(listOf(privateWithMarker))))
        assertEquals(SpaceState.ForeignProfile(999, null), classify(SpaceFacts(listOf(clone))))
    }

    @Test fun partitionIsExclusiveAndCoversEveryProfile() {
        val cases = listOf(
            emptyList(),
            listOf(profile(userId = 10)),
            listOf(profile(userId = 22), profile(userId = 10), profile(userId = 11, marker = false)),
            listOf(profile(userId = 999, pkg = false, marker = false), profile(userId = 12, marker = false)),
            listOf(
                profile(userId = 150, marker = false, type = VendorProfileType.Clone),
                profile(userId = 13, pkg = false, marker = false, ownerPackage = PRISM_PACKAGE),
                profile(userId = 14, pkg = false, marker = false),
                profile(userId = 15),
            ),
            listOf(profile(userId = 16, pkg = null, marker = false), profile(userId = 17, pkg = false, marker = null), profile(userId = 18)),
        )
        cases.forEach { profiles ->
            val o = ownership(*profiles.toTypedArray())
            val parts = listOfNotNull(o.primary) + o.leftover + o.foreign + o.undetermined
            assertEquals("no id in two classes: $o", parts.size, parts.toSet().size)
            assertEquals("every input classified: $o", profiles.map { it.userId }.toSet(), parts.toSet())
        }
    }

    @Test fun partitionIgnoresEnumerationOrder() {
        val profiles = listOf(
            profile(userId = 12, marker = false),
            profile(userId = 999, pkg = false, marker = false),
            profile(userId = 10),
            profile(userId = 11, marker = false),
            profile(userId = 150, marker = false, type = VendorProfileType.Clone),
        )
        val expected = ownership(*profiles.toTypedArray())
        assertEquals(ProfileOwnership(10, listOf(11, 12), listOf(150, 999), emptyList()), expected)
        listOf(profiles.reversed(), profiles.shuffled(java.util.Random(7)), profiles.sortedBy { it.userId })
            .forEach { order -> assertEquals(expected, ownership(*order.toTypedArray())) }
    }

    @Test fun diagnosticLineNamesThePrimaryLeftoverAndForeignProfiles() {
        assertEquals("primary=10 leftover=[11, 12] foreign=[999]",
            ProfileOwnership(10, listOf(11, 12), listOf(999), emptyList()).diagnosticLine())
        assertEquals("primary=- leftover=[] foreign=[]", ProfileOwnership.EMPTY.diagnosticLine())
    }

    @Test fun classifiedStateUserIdAlwaysEqualsPrimary() {
        val cases = listOf(
            listOf(profile(userId = 10), profile(userId = 11, marker = false), profile(userId = 12, marker = false)),
            listOf(profile(userId = 12, marker = false), profile(userId = 11, marker = false)),
            listOf(profile(userId = 999, pkg = false, marker = false, ownerPackage = PRISM_PACKAGE), profile(userId = 100, marker = false)),
            listOf(profile(userId = 25, quiet = true), profile(userId = 999, type = VendorProfileType.Clone)),
        )
        cases.forEach { profiles ->
            val facts = SpaceFacts(profiles)
            assertEquals(SpaceStateClassifier.primary(facts, PRISM_PACKAGE)?.userId, classify(facts)?.userId)
        }
    }

    private companion object {
        const val PRISM_PACKAGE = "com.yzddmr6.prismspace"
    }
}
