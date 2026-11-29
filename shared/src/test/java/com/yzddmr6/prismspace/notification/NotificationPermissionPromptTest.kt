package com.yzddmr6.prismspace.notification

import com.yzddmr6.prismspace.notification.NotificationPermissionPrompt.EnableRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationPermissionPromptTest {

    private fun route(sdk: Int = 33, enabled: Boolean = false, granted: Boolean = false, asked: Boolean = false, rationale: Boolean = false) =
        NotificationPermissionPrompt.route(sdk, enabled, granted, asked, rationale)

    @Test fun notificationsOnShowNoControl() {
        assertNull(route(enabled = true, granted = true))
        assertNull(route(sdk = 30, enabled = true, granted = true))
    }

    @Test fun theSystemRequestWhileTheSystemStillShowsIt() {
        assertEquals("never asked", EnableRoute.Request, route())
        assertEquals("denied once: the system shows it again", EnableRoute.Request, route(asked = true, rationale = true))
    }

    @Test fun settingsOnceTheSystemNoLongerShowsTheRequest() {
        assertEquals("denied twice", EnableRoute.OpenSettings, route(asked = true, rationale = false))
        assertEquals("granted, but switched off in settings", EnableRoute.OpenSettings, route(granted = true))
        assertEquals("no runtime permission before Android 13", EnableRoute.OpenSettings, route(sdk = 32, granted = true))
    }
}
