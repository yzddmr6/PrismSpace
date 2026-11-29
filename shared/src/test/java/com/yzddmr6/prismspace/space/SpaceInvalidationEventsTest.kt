package com.yzddmr6.prismspace.space

import com.yzddmr6.prismspace.space.SpaceInvalidationEvents.DeliveredTo
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Snapshot of the one invalidation table (ui-state: "该表 SHALL 由测试固定"). Adding or removing an
 * event must change this test, together with the before/after listener table of its change.
 */
class SpaceInvalidationEventsTest {

    @Test fun broadcastTableIsPinned() {
        assertEquals(
            listOf(
                "android.intent.action.MANAGED_PROFILE_ADDED" to DeliveredTo.Parent,
                "android.intent.action.MANAGED_PROFILE_REMOVED" to DeliveredTo.Parent,
                "android.intent.action.MANAGED_PROFILE_AVAILABLE" to DeliveredTo.Parent,
                "android.intent.action.MANAGED_PROFILE_UNAVAILABLE" to DeliveredTo.Parent,
                "android.intent.action.MANAGED_PROFILE_UNLOCKED" to DeliveredTo.Parent,
                "android.intent.action.USER_UNLOCKED" to DeliveredTo.OwnUser,
                "android.intent.action.MY_PACKAGE_REPLACED" to DeliveredTo.OwnUser,
                "android.app.action.PROFILE_OWNER_CHANGED" to DeliveredTo.ManagedProfile,
                "android.intent.action.PROFILE_ADDED" to DeliveredTo.Parent,
                "android.intent.action.PROFILE_REMOVED" to DeliveredTo.Parent,
            ),
            SpaceInvalidationEvents.broadcasts.map { it.action to it.deliveredTo },
        )
        assertEquals(SpaceInvalidationEvents.broadcasts.map { it.action }, SpaceInvalidationEvents.broadcastActions)
    }

    @Test fun packageAndInternalEventsArePinned() {
        assertEquals(
            listOf("Added", "Removed", "Changed", "Suspended", "Unsuspended", "Available", "Unavailable"),
            SpaceInvalidationEvents.PackageEvent.entries.map { it.name },
        )
        assertEquals(
            listOf(
                "BridgeAvailabilityChanged", "ProvisioningStarted", "ProvisioningFinished", "ProvisioningCleared",
                "ProvisioningTimedOut", "InventoryPublished", "AutoRecoverRecheck", "ScreenRequest",
            ),
            SpaceInvalidationEvents.InternalEvent.entries.map { it.name },
        )
    }
}
