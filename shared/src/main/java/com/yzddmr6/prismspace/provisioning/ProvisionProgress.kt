package com.yzddmr6.prismspace.provisioning

/**
 * The one interpretation of the profile-side `provision.state` preference, shared by the engine
 * (which writes it), the system app policy and the bridge (which answer from it). Values:
 *
 * - [NONE] (0): no provisioning transaction ever started in this profile.
 * - [STARTED] (1): a provisioning transaction started and has not completed — it is still running,
 *   or a step failed and the next "continue setup" must run it again.
 * - 2: never written by any published version (the historic "PrismSpace provision started"
 *   comment); read as not completed.
 * - [[FIRST_COMPLETED], revision): completed by an earlier app version; the engine's one-time
 *   migration to its current revision is pending. Still completed: an app update never makes a
 *   finished space unfinished, and the migration is retried on every profile process start.
 * - revision (the engine's `POST_PROVISION_REV`): completed and up to date.
 *
 * Completion is written only after every provisioning step succeeded and the profile was observed
 * enabled. The named fact the main space reads is [provisioningComplete]; nothing else (the
 * ownership marker, profile ownership, a threshold of its own) stands for it.
 */
object ProvisionProgress {
    const val KEY = "provision.state"
    const val NONE = 0
    const val STARTED = 1
    const val FIRST_COMPLETED = 3

    /** A provisioning transaction ran to completion once (in this or an earlier version). */
    @JvmStatic fun isCompleted(state: Int): Boolean = state >= FIRST_COMPLETED

    /** Completed by an earlier version and behind [revision]: the incremental migration applies. */
    @JvmStatic fun needsMigration(state: Int, revision: Int): Boolean = isCompleted(state) && state < revision

    /** The named fact "the dual space finished provisioning": completed, and the profile is enabled. */
    @JvmStatic fun provisioningComplete(state: Int, profileEnabled: Boolean): Boolean = isCompleted(state) && profileEnabled
}
