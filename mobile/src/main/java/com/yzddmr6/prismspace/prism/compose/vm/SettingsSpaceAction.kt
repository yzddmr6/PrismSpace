package com.yzddmr6.prismspace.prism.compose.vm

import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.space.KnownSpace
import com.yzddmr6.prismspace.prism.compose.space.OwnerFact
import com.yzddmr6.prismspace.prism.compose.space.SpaceAction
import com.yzddmr6.prismspace.prism.compose.space.SpacePresentation
import com.yzddmr6.prismspace.prism.compose.space.SpacePresentationKind
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.space.primaryAction
import com.yzddmr6.prismspace.space.SpaceBridgeCause

/** The Settings "my dual space" row: the same [SpaceAction] table as the Home main button. */
internal data class SettingsSpaceAction(
    val action: SpaceAction,
    val title: String,
    val summary: String,
    val enabled: Boolean,
)

/** The label of a primary action, shared by the Home button and the Settings row; null for [SpaceAction.None]. */
internal fun spaceActionLabelRes(action: SpaceAction): Int? = when (action) {
    SpaceAction.Create -> R.string.lz_set_create_title
    SpaceAction.ContinueSetup -> R.string.lz_set_continue_title
    SpaceAction.DeleteAndRecreate -> R.string.lz_set_recreate_title
    SpaceAction.SlotHeldByOther -> R.string.lz_set_slot_held_action
    SpaceAction.Resume -> R.string.lz_set_resume_title
    SpaceAction.Unlock -> R.string.lz_set_unlock_title
    SpaceAction.Reconnect -> R.string.lz_set_reconnect_title
    SpaceAction.Retry -> R.string.lz_set_retry_title
    SpaceAction.None -> null
}

internal fun settingsSpaceAction(
    presentation: SpacePresentation,
    res: StringResolver,
    isMiui: Boolean = false,
    primary: KnownSpace? = null,
    appLabel: (String) -> String = { it },
): SettingsSpaceAction {
    fun text(id: Int) = res(id, emptyArray())
    val action = primaryAction(presentation, primary)
    val label = spaceActionLabelRes(action)?.let(::text)
    return when (action) {
        SpaceAction.Create -> SettingsSpaceAction(action, label!!, text(R.string.lz_set_create_summary), true)
        SpaceAction.ContinueSetup -> SettingsSpaceAction(action, label!!, text(R.string.lz_set_continue_summary), true)
        SpaceAction.DeleteAndRecreate -> SettingsSpaceAction(action, label!!, text(R.string.lz_set_recreate_summary), true)
        SpaceAction.SlotHeldByOther -> SettingsSpaceAction(
            action,
            text(R.string.lz_set_slot_held_title),
            slotHeldSummary(primary?.owner, res, appLabel),
            true,
        )
        SpaceAction.Resume -> SettingsSpaceAction(action, label!!, text(R.string.lz_set_resume_summary), true)
        SpaceAction.Unlock -> SettingsSpaceAction(action, label!!, text(R.string.lz_set_unlock_summary), true)
        SpaceAction.Reconnect -> SettingsSpaceAction(
            action,
            label!!,
            // MIUI's background-launch gating is the observed top cause of bridge flapping;
            // the hint treats the soil without blocking the reconnect action.
            text(bridgeCauseSummary(presentation.bridgeCause)) +
                if (isMiui) "\n" + text(R.string.lz_set_reconnect_miui_hint) else "",
            true,
        )
        SpaceAction.Retry -> SettingsSpaceAction(action, text(R.string.lz_set_state_unavailable_title), text(R.string.lz_set_retry_summary), true)
        // No action: in progress, or healthy (the row then opens the space details).
        SpaceAction.None -> when (presentation.kind) {
            SpacePresentationKind.Ready -> SettingsSpaceAction(action, text(R.string.lz_set_ready_title), text(R.string.lz_set_ready_summary), true)
            SpacePresentationKind.Provisioning -> SettingsSpaceAction(action, text(R.string.lz_set_provisioning_title), text(R.string.lz_set_provisioning_summary), false)
            else -> SettingsSpaceAction(action, text(R.string.lz_set_checking_title), text(R.string.lz_set_checking_summary), false)
        }
    }
}

/** "这个空间由 <应用名> 管理，占用了工作资料名额…" — the same wording family as the "other spaces" rows. */
internal fun slotHeldSummary(owner: OwnerFact?, res: StringResolver, appLabel: (String) -> String): String =
    if (owner is OwnerFact.Package) res(R.string.lz_set_slot_held_summary, arrayOf(appLabel(owner.packageName)))
    else res(R.string.lz_set_slot_held_summary_unknown, emptyArray())

private fun bridgeCauseSummary(cause: SpaceBridgeCause?): Int = when (cause) {
    SpaceBridgeCause.PermissionDenied -> R.string.lz_set_reconnect_permission_denied
    SpaceBridgeCause.ProfileUnavailable -> R.string.lz_set_reconnect_profile_unavailable
    SpaceBridgeCause.ProviderUnavailable -> R.string.lz_set_reconnect_provider_unavailable
    SpaceBridgeCause.TimedOut -> R.string.lz_set_reconnect_timed_out
    SpaceBridgeCause.Failed -> R.string.lz_set_reconnect_failed
    SpaceBridgeCause.NotChecked,
    null -> R.string.lz_set_reconnect_not_checked
}

/**
 * Why an entry that needs the dual space is disabled, in the state's own words (locked, paused,
 * disconnected, unreadable); null when the space is usable or absent (then the entry is not shown).
 * The way out is the state's primary action, offered next to the reason.
 */
internal fun spaceDisabledReasonRes(usability: SpaceUsability): Int? = when (usability) {
    SpaceUsability.LockedNeedsUnlock -> R.string.lz_set_suspend_disabled_locked
    SpaceUsability.BridgeNotReady -> R.string.lz_set_suspend_disabled_bridge
    SpaceUsability.Incomplete -> R.string.lz_set_disabled_incomplete
    SpaceUsability.Suspended -> R.string.lz_set_suspend_disabled_paused
    SpaceUsability.Unknown -> R.string.lz_set_disabled_unknown
    SpaceUsability.Usable, SpaceUsability.NotProvisioned -> null
}

/** Presentation of the 冻结全部分身 switch: driven by the real aggregated freeze state; when the
 *  space cannot be used the switch is disabled with the state-specific reason. */
internal data class SuspendSwitchPresentation(
    val enabled: Boolean,
    val summaryRes: Int,
)

internal fun suspendSwitchPresentation(
    freezeState: SpaceFreezeState,
    usability: SpaceUsability,
): SuspendSwitchPresentation {
    if (usability != SpaceUsability.Usable) {
        return SuspendSwitchPresentation(
            enabled = false,
            // A paused space reads "resume it first", never "the freeze state cannot be confirmed".
            summaryRes = spaceDisabledReasonRes(usability) ?: R.string.lz_set_suspend_state_unknown,
        )
    }
    return SuspendSwitchPresentation(
        enabled = freezeState != SpaceFreezeState.Unknown,
        summaryRes = when (freezeState) {
            SpaceFreezeState.Active -> R.string.lz_set_suspend_summary
            SpaceFreezeState.Frozen -> R.string.lz_set_suspend_state_frozen
            SpaceFreezeState.Mixed -> R.string.lz_set_suspend_state_mixed
            SpaceFreezeState.Unknown -> R.string.lz_set_suspend_state_unknown
        },
    )
}
