package com.yzddmr6.prismspace.provisioning

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one interpretation of `provision.state` (tri-state-facts D3). */
class ProvisionProgressTest {

    @Test fun startedAndTheNeverWrittenValue2AreNotCompleted() {
        // The bridge used to read 2 as complete (> 1) while the engine read it as running (< 3).
        for (state in listOf(ProvisionProgress.NONE, ProvisionProgress.STARTED, 2)) {
            assertFalse("state=$state", ProvisionProgress.isCompleted(state))
            assertFalse("state=$state", ProvisionProgress.provisioningComplete(state, profileEnabled = true))
        }
    }

    @Test fun completedNeedsAnEnabledProfile() {
        assertTrue(ProvisionProgress.provisioningComplete(15, profileEnabled = true))
        assertFalse(ProvisionProgress.provisioningComplete(15, profileEnabled = false))
    }

    /** v0.2.1 recorded revision 13 for its healthy spaces: after the upgrade they stay complete while
     *  the one-time migration to the current revision is pending. */
    @Test fun aSpaceCompletedByThePublishedReleaseStaysCompleteAcrossTheUpgrade() {
        val publishedRevision = 13
        val currentRevision = 15
        assertTrue(ProvisionProgress.provisioningComplete(publishedRevision, profileEnabled = true))
        assertTrue(ProvisionProgress.needsMigration(publishedRevision, currentRevision))
        assertFalse(ProvisionProgress.needsMigration(currentRevision, currentRevision))
        assertFalse(ProvisionProgress.needsMigration(ProvisionProgress.STARTED, currentRevision))
    }
}
