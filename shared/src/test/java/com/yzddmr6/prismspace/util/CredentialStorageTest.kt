package com.yzddmr6.prismspace.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialStorageTest {

    private var probes = 0
    private val probeOk: () -> Unit = { probes++ }
    private val probeLocked: () -> Unit = {
        probes++
        throw IllegalStateException("SharedPreferences in credential encrypted storage are not available until after user (id 10) is unlocked")
    }

    @Test fun unlockedIsAvailableWithoutProbing() {
        assertTrue(CredentialStorage.resolveUnlocked(true, probeLocked))
        assertEquals(0, probes)
    }

    @Test fun unlockingWindowIsAvailable() {
        // isUserUnlocked() is still false in RUNNING_UNLOCKING, but the platform already admits CE preferences.
        assertTrue(CredentialStorage.resolveUnlocked(false, probeOk))
        assertEquals(1, probes)
    }

    @Test fun refusedByThePlatformGateIsLocked() {
        assertFalse(CredentialStorage.resolveUnlocked(false, probeLocked))
        assertEquals(1, probes)
    }

    @Test fun unreadableUserManagerDoesNotBlock() {
        assertTrue(CredentialStorage.resolveUnlocked(null, probeLocked))
        assertEquals(0, probes)
    }

    @Test fun unexpectedProbeFailureDoesNotBlock() {
        assertTrue(CredentialStorage.resolveUnlocked(false) { throw SecurityException("unexpected") })
    }
}
