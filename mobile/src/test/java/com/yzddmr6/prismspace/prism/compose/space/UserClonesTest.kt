package com.yzddmr6.prismspace.prism.compose.space

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserClonesTest {

    @Test fun thirdPartyPackagesAreAlwaysUserClones() {
        assertTrue(isUserClone(isSystem = false, policyEnabled = false))
        assertTrue(isUserClone(isSystem = false, policyEnabled = true))
    }

    @Test fun systemPackagesCountOnlyWhenThePolicyEnablesThemByChoice() {
        assertTrue(isUserClone(isSystem = true, policyEnabled = true))
        assertFalse(isUserClone(isSystem = true, policyEnabled = false))
    }

    private data class Pkg(val installed: Boolean = true, val self: Boolean = false, val system: Boolean = false,
                           val enabled: Boolean = true, val policyEnabled: Boolean = false, val policyHidden: Boolean = false)

    private fun Pkg.counted() = isCountedClone(installed, self, system, enabled, policyEnabled, policyHidden)

    /** B8: the in-space deletion statement counts with the main space's 分身 rule, not "every non-system package". */
    @Test fun theCountedRuleMatchesTheMainSpaceOverview() {
        val space = listOf(
            Pkg(),                                              // a clone
            Pkg(),                                              // another clone
            Pkg(system = true, policyEnabled = true),           // camera the user brought in
            Pkg(system = true),                                 // provisioned infrastructure: not a clone
            Pkg(system = true, policyHidden = true),            // kept out by the policy
            Pkg(self = true),                                   // PrismSpace itself
            Pkg(enabled = false),                               // disabled: not shown as a clone
            Pkg(installed = false),                             // uninstalled for this user
        )
        assertEquals(3, space.count { it.counted() })
    }
}
