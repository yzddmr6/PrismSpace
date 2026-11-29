package com.yzddmr6.prismspace.space

import android.app.admin.DevicePolicyManager
import android.content.Intent

/**
 * The one table of events that make the space state (or a fact derived from it) stale. Only the space
 * state source consumes it: `Users` registers exactly [broadcastActions] once per process and forwards
 * them, the main-space state source turns every entry into an invalidation. No other component registers
 * these events to learn about a space change; screens subscribe to the state source instead.
 *
 * Adding or removing an event is a contract change: `SpaceInvalidationEventsTest` pins this table.
 */
object SpaceInvalidationEvents {

    /** Which Android user a broadcast reaches (it is only ever registered for in-process forwarding). */
    enum class DeliveredTo {
        /** The main (parent) user only. */
        Parent,
        /** The managed profile itself only: the main-space state source never sees it. */
        ManagedProfile,
        /** Whichever user the event is about (a user's own unlock, our own package being replaced). */
        OwnUser,
    }

    data class Broadcast(val action: String, val deliveredTo: DeliveredTo)

    /**
     * System broadcasts. `ACTION_PROFILE_OWNER_CHANGED` is documented as "sent only to the user managed
     * by the new profile owner", so it reaches PrismSpace inside the dual space (where `Users` keeps its
     * own "this profile is managed by PrismSpace" fact current) and never the main space: the end of a
     * provisioning there is observed by `ACTION_MANAGED_PROFILE_ADDED`, the setup result and the
     * provisioning probe, not by this broadcast.
     */
    val broadcasts: List<Broadcast> = listOf(
        Broadcast(Intent.ACTION_MANAGED_PROFILE_ADDED, DeliveredTo.Parent),
        Broadcast(Intent.ACTION_MANAGED_PROFILE_REMOVED, DeliveredTo.Parent),
        Broadcast(Intent.ACTION_MANAGED_PROFILE_AVAILABLE, DeliveredTo.Parent),
        Broadcast(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE, DeliveredTo.Parent),
        // Sent to the parent; ACTION_USER_UNLOCKED only reaches the unlocked user itself.
        Broadcast(Intent.ACTION_MANAGED_PROFILE_UNLOCKED, DeliveredTo.Parent),
        Broadcast(Intent.ACTION_USER_UNLOCKED, DeliveredTo.OwnUser),
        Broadcast(Intent.ACTION_MY_PACKAGE_REPLACED, DeliveredTo.OwnUser),
        Broadcast(DevicePolicyManager.ACTION_PROFILE_OWNER_CHANGED, DeliveredTo.ManagedProfile),
        // Any profile type (clone, private, another app's work profile): API 31+, registered receivers only.
        Broadcast(Intent.ACTION_PROFILE_ADDED, DeliveredTo.Parent),
        Broadcast(Intent.ACTION_PROFILE_REMOVED, DeliveredTo.Parent),
    )

    val broadcastActions: List<String> get() = broadcasts.map { it.action }

    /**
     * LauncherApps callbacks for a profile other than the current user: any package of the dual space
     * added, removed, changed (including PrismSpace's own components being enabled by a repair, or its
     * package being replaced there), suspended or unsuspended.
     */
    enum class PackageEvent { Added, Removed, Changed, Suspended, Unsuspended, Available, Unavailable }

    /** Events raised inside this process. */
    enum class InternalEvent {
        /** A bridge probe observed the cross-space connection appear or disappear. */
        BridgeAvailabilityChanged,
        /** Provisioning began, ended (any observed end signal), was cleared, or hit its timer. */
        ProvisioningStarted,
        ProvisioningFinished,
        ProvisioningCleared,
        ProvisioningTimedOut,
        /** A user-triggered inventory published new owner facts. */
        InventoryPublished,
        /** The bridge auto-recovery asks for a re-verification after its exchange. */
        AutoRecoverRecheck,
        /** A screen came to the front or the user asked for a refresh: one invalidation request, never a direct read. */
        ScreenRequest,
    }
}
