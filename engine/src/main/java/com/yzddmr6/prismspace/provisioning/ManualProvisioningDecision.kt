package com.yzddmr6.prismspace.provisioning

/**
 * What [ManualProvisioningReceiver] does on `USER_INITIALIZE` (or the null-action resume) inside a profile,
 * decided from named facts only.
 *
 * The system ManagedProvisioning flow creates the profile disabled, makes us profile owner and starts the
 * user (so `USER_INITIALIZE` arrives) *before* it hands over with `PROVISIONING_SUCCESSFUL`; our completion
 * then enables the profile. A profile that is not enabled yet is therefore the system flow in progress and
 * must be left alone: running manual provisioning there marks it manual, skips `setProfileEnabled` and
 * replaces the system wizard. Privileged (manual) creation produces an enabled profile.
 */
object ManualProvisioningDecision {

    enum class Verdict {
        /** Running in the parent profile: nothing to provision here. */
        NotInProfile,
        /** The profile is not enabled yet: the system provisioning flow owns it and will complete it. */
        SystemProvisioningInProgress,
        /** Enabled, but PrismSpace is not its profile owner. */
        NotProfileOwner,
        /** Enabled and ours, provisioned outside the system flow: run manual provisioning. */
        StartManualProvisioning,
    }

    @JvmStatic
    fun decide(inParentProfile: Boolean, profileEnabled: Boolean, profileOwner: Boolean): Verdict = when {
        inParentProfile -> Verdict.NotInProfile
        !profileEnabled -> Verdict.SystemProvisioningInProgress
        !profileOwner -> Verdict.NotProfileOwner
        else -> Verdict.StartManualProvisioning
    }
}
