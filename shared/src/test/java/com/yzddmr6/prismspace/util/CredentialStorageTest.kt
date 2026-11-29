package com.yzddmr6.prismspace.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialStorageTest {

    @Test fun lockedOnlyWhenTheSystemSaysSo() {
        assertTrue(CredentialStorage.resolveUnlocked(true))
        assertFalse(CredentialStorage.resolveUnlocked(false))
        // Unreadable state keeps the pre-existing behaviour instead of disabling the feature.
        assertTrue(CredentialStorage.resolveUnlocked(null))
    }
}
