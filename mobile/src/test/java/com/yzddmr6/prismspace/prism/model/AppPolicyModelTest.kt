package com.yzddmr6.prismspace.prism.model

import org.junit.Assert.assertEquals
import org.junit.Test

class AppPolicyModelTest {

    @Test fun defaultPolicyKeepsFilesIsolatedAndSystemDefaults() {
        val policy = AppPolicy()

        assertEquals(FileAccessMode.Isolated, policy.fileAccess)
        assertEquals(BackgroundPolicy.SystemDefault, policy.background)
        assertEquals(NetworkPolicy.SystemDefault, policy.network)
        assertEquals(NotificationPolicy.SystemDefault, policy.notifications)
    }
}
