package com.yzddmr6.prismspace.provisioning

import com.yzddmr6.prismspace.provisioning.ManualProvisioningDecision.Verdict
import com.yzddmr6.prismspace.provisioning.ManualProvisioningDecision.decide
import org.junit.Assert.assertEquals
import org.junit.Test

class ManualProvisioningDecisionTest {

    /** B1 regression: the system flow makes us owner of a still-disabled profile before USER_INITIALIZE. */
    @Test fun ownedButNotEnabledProfileIsTheSystemFlowAndIsLeftAlone() {
        assertEquals(Verdict.SystemProvisioningInProgress,
            decide(inParentProfile = false, profileEnabled = false, profileOwner = true))
    }

    @Test fun notEnabledAndNotOwnedIsAlsoLeftToTheSystem() {
        assertEquals(Verdict.SystemProvisioningInProgress,
            decide(inParentProfile = false, profileEnabled = false, profileOwner = false))
    }

    /** Privileged creation: enabled profile, we are owner, no system flow will ever complete it. */
    @Test fun enabledOwnedProfileRunsManualProvisioning() {
        assertEquals(Verdict.StartManualProvisioning,
            decide(inParentProfile = false, profileEnabled = true, profileOwner = true))
    }

    @Test fun enabledProfileOfAnotherOwnerIsNotProvisioned() {
        assertEquals(Verdict.NotProfileOwner,
            decide(inParentProfile = false, profileEnabled = true, profileOwner = false))
    }

    @Test fun parentProfileNeverProvisions() {
        assertEquals(Verdict.NotInProfile, decide(inParentProfile = true, profileEnabled = true, profileOwner = true))
    }
}
