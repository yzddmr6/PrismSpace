package com.yzddmr6.prismspace.data

import android.content.pm.ApplicationInfo
import com.yzddmr6.prismspace.bridge.ProfileAppEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PrismAppListProviderTest {

    @Test fun visibleAppsRemainWhenProfileQueryReturnsEmpty() {
        val visibleTwitter = app("com.twitter.android")

        val merged = mergeAppsByPackage(emptySequence(), sequenceOf(visibleTwitter)).toList()

        assertSame(visibleTwitter, merged.single())
    }

    @Test fun profileQueryOverridesVisibleFallbackForSamePackage() {
        val visibleTwitter = app("com.twitter.android")
        val profileTwitter = app("com.twitter.android")

        val merged = mergeAppsByPackage(sequenceOf(profileTwitter), sequenceOf(visibleTwitter)).toList()

        assertSame(profileTwitter, merged.single())
    }

    @Test fun noFallbackKeepsEmptyResultEmpty() {
        assertTrue(mergeAppsByPackage(emptySequence(), emptySequence()).toList().isEmpty())
    }

    // B2: a frozen (hidden) clone is left out of launcher resolution; that absence is not "no entry".
    @Test fun aHiddenPackageMissingFromTheLauncherQueryHasAnUnknownEntryNotANegativeOne() {
        assertNull(launcherEntryFact(listed = false, hidden = true))
        assertEquals(true, launcherEntryFact(listed = true, hidden = true))
    }

    @Test fun aVisiblePackageMissingFromTheLauncherQueryDefinitelyHasNoEntry() {
        assertEquals(false, launcherEntryFact(listed = false, hidden = false))
        assertEquals(true, launcherEntryFact(listed = true, hidden = false))
    }

    @Test fun aFailedLauncherQueryAnswersNothing() {
        assertNull(launcherEntryFact(listed = null, hidden = false))
        assertNull(launcherEntryFact(listed = null, hidden = true))
    }

    @Test fun theMainSideCacheKeepsOnlyKnownFactsSoAnUnknownOneReadsAsUnknown() {
        val known = knownLauncherEntries(listOf(
            entry("com.google.android.gm", hidden = true, launcherEntry = null),
            entry("com.android.vending", hidden = false, launcherEntry = true),
            entry("com.android.providers.media", hidden = false, launcherEntry = false),
        ))
        assertEquals(mapOf("com.android.vending" to true, "com.android.providers.media" to false), known)
        assertNull(known["com.google.android.gm"])
    }

    /** F6: a frozen state that could not be read is unknown, and so is the entry fact derived from it. */
    @Test fun anUnreadableFrozenStateLeavesTheEntryUnknown() {
        assertNull(launcherEntryFact(listed = false, hidden = null))
        assertEquals(true, launcherEntryFact(listed = true, hidden = null))
    }

    /** F3 / F7: a system package without its policy facts makes the space's answer incomplete. */
    @Test fun aSystemEntryWithoutPolicyFactsMakesTheSnapshotIncomplete() {
        val system = ApplicationInfo.FLAG_SYSTEM
        assertTrue(profileEntriesComplete(listOf(entry("a", false, true), entry("s", false, true, flags = system, policy = false))))
        assertFalse(profileEntriesComplete(listOf(entry("s", false, true, flags = system, policy = null))))
        // Third-party packages never need policy facts.
        assertTrue(profileEntriesComplete(listOf(entry("a", false, true, policy = null))))
    }

    private fun entry(pkg: String, hidden: Boolean?, launcherEntry: Boolean?, flags: Int = 0, policy: Boolean? = false) = ProfileAppEntry(
        packageName = pkg, uid = 1_010_000, flags = flags, hidden = hidden, enabled = true, targetSdkVersion = 35,
        label = pkg, iconResource = 0, sourceDir = null, publicSourceDir = null, splitSourceDirs = emptyList(),
        launcherEntry = launcherEntry, policyHidden = policy, entryAction = null, policyEnabled = policy,
    )

    private fun app(pkg: String) = ApplicationInfo().apply { packageName = pkg }
}
