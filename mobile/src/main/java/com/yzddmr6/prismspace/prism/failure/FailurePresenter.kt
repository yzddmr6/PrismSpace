package com.yzddmr6.prismspace.prism.failure

import com.yzddmr6.prismspace.failure.Attribution
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.vm.StringResolver

/**
 * What the user sees for one failure: what happened ([title], [body]), whose problem it is
 * ([attributionLabel]) and the next step ([action] / [actionLabel]). [code] is shown only for
 * [Attribution.AppDefect] and [Attribution.PlatformLimit]. The failure's diagnostic detail never
 * appears here.
 */
data class FailurePresentation(
    val title: String,
    val body: String,
    val attributionLabel: String,
    val code: String?,
    val action: FailureAction,
    val actionLabel: String?,
)

/**
 * The one mapping from a failure reason to its copy. Callers may name the affected object
 * ([subject]: an app or file name) and override the next step ([action]); they never supply a
 * description of their own.
 */
fun presentFailure(
    failure: Failure,
    subject: String? = null,
    action: FailureAction? = null,
    res: StringResolver,
): FailurePresentation {
    val copy = failureCopy(failure.reason)
    val shownSubject = subject?.takeIf { it.isNotBlank() }
        ?: copy.subject?.let { res(it, emptyArray()) }
        ?: ""
    val next = action ?: failure.reason.defaultAction
    val attribution = failure.reason.attribution
    return FailurePresentation(
        title = res(copy.title, emptyArray()),
        body = res(copy.body, arrayOf(shownSubject)),
        attributionLabel = res(attributionLabel(attribution), emptyArray()),
        code = failure.reason.code.takeIf { attribution == Attribution.AppDefect || attribution == Attribution.PlatformLimit },
        action = next,
        actionLabel = actionLabel(next)?.let { res(it, emptyArray()) },
    )
}

/** "代码：xxx" line for a presentation that carries a code. */
fun FailurePresentation.codeLine(res: StringResolver): String? = code?.let { res(R.string.fail_code_label, arrayOf(it)) }

/** Title, body and the default object word used when the caller names none. */
internal data class FailureCopy(val title: Int, val body: Int, val subject: Int? = null)

internal fun failureCopy(reason: FailureReason): FailureCopy = when (reason) {
    FailureReason.Unexpected -> FailureCopy(R.string.fail_unexpected_title, R.string.fail_unexpected_body)
    FailureReason.HandlerUnavailable -> FailureCopy(R.string.fail_handler_unavailable_title, R.string.fail_handler_unavailable_body)
    FailureReason.InvalidRequest -> FailureCopy(R.string.fail_invalid_request_title, R.string.fail_invalid_request_body)
    FailureReason.SpaceMissing -> FailureCopy(R.string.fail_space_missing_title, R.string.fail_space_missing_body)
    FailureReason.SpacePaused -> FailureCopy(R.string.fail_space_paused_title, R.string.fail_space_paused_body)
    FailureReason.SpaceLocked -> FailureCopy(R.string.fail_space_locked_title, R.string.fail_space_locked_body)
    FailureReason.SpaceDisconnected -> FailureCopy(R.string.fail_space_disconnected_title, R.string.fail_space_disconnected_body)
    FailureReason.SpaceIncomplete -> FailureCopy(R.string.fail_space_incomplete_title, R.string.fail_space_incomplete_body)
    FailureReason.SpaceNotResponding -> FailureCopy(R.string.fail_space_not_responding_title, R.string.fail_space_not_responding_body)
    FailureReason.SpaceStateUnknown -> FailureCopy(R.string.fail_space_state_unknown_title, R.string.fail_space_state_unknown_body)
    FailureReason.SpaceAlreadyExists -> FailureCopy(R.string.fail_space_already_exists_title, R.string.fail_space_already_exists_body)
    FailureReason.ProfileStorageUnwritable -> FailureCopy(R.string.fail_profile_storage_unwritable_title, R.string.fail_profile_storage_unwritable_body)
    FailureReason.SharedStorageWriteDenied -> FailureCopy(R.string.fail_shared_storage_write_denied_title, R.string.fail_shared_storage_write_denied_body)
    FailureReason.SourceUnreadable -> FailureCopy(R.string.fail_source_unreadable_title, R.string.fail_source_unreadable_body, R.string.fail_subject_file)
    FailureReason.FileWriteFailed -> FailureCopy(R.string.fail_file_write_failed_title, R.string.fail_file_write_failed_body, R.string.fail_subject_file)
    FailureReason.AppMissing -> FailureCopy(R.string.fail_app_missing_title, R.string.fail_app_missing_body, R.string.fail_subject_app)
    FailureReason.AppNoLauncherEntry -> FailureCopy(R.string.fail_app_no_launcher_entry_title, R.string.fail_app_no_launcher_entry_body, R.string.fail_subject_app)
    FailureReason.AppFrozenByOther -> FailureCopy(R.string.fail_app_frozen_by_other_title, R.string.fail_app_frozen_by_other_body, R.string.fail_subject_app)
    FailureReason.LaunchDeniedBySystem -> FailureCopy(R.string.fail_launch_denied_by_system_title, R.string.fail_launch_denied_by_system_body, R.string.fail_subject_app)
    FailureReason.LaunchFailed -> FailureCopy(R.string.fail_launch_failed_title, R.string.fail_launch_failed_body, R.string.fail_subject_app)
    FailureReason.FreezeRejectedBySystem -> FailureCopy(R.string.fail_freeze_rejected_by_system_title, R.string.fail_freeze_rejected_by_system_body, R.string.fail_subject_app)
    FailureReason.InstallerConfirmUnavailable -> FailureCopy(R.string.fail_installer_confirm_unavailable_title, R.string.fail_installer_confirm_unavailable_body)
    FailureReason.UnknownSourcesNotAllowed -> FailureCopy(R.string.fail_unknown_sources_not_allowed_title, R.string.fail_unknown_sources_not_allowed_body)
    FailureReason.InstallRejectedBySystem -> FailureCopy(R.string.fail_install_rejected_by_system_title, R.string.fail_install_rejected_by_system_body, R.string.fail_subject_app)
    FailureReason.InstallCancelled -> FailureCopy(R.string.fail_install_cancelled_title, R.string.fail_install_cancelled_body)
    FailureReason.RootDenied -> FailureCopy(R.string.fail_root_denied_title, R.string.fail_root_denied_body)
    FailureReason.ShizukuNotRunning -> FailureCopy(R.string.fail_shizuku_not_running_title, R.string.fail_shizuku_not_running_body)
    FailureReason.ShizukuNotAuthorized -> FailureCopy(R.string.fail_shizuku_not_authorized_title, R.string.fail_shizuku_not_authorized_body)
    FailureReason.ShizukuNoResponse -> FailureCopy(R.string.fail_shizuku_no_response_title, R.string.fail_shizuku_no_response_body)
    FailureReason.ExternalAppUnavailable -> FailureCopy(R.string.fail_external_app_unavailable_title, R.string.fail_external_app_unavailable_body, R.string.fail_subject_app)
    FailureReason.WorkProfileSlotOccupied -> FailureCopy(R.string.fail_work_profile_slot_occupied_title, R.string.fail_work_profile_slot_occupied_body, R.string.fail_subject_slot_holder)
    FailureReason.UserLimitReached -> FailureCopy(R.string.fail_user_limit_reached_title, R.string.fail_user_limit_reached_body)
    FailureReason.ProvisioningCancelled -> FailureCopy(R.string.fail_provisioning_cancelled_title, R.string.fail_provisioning_cancelled_body)
    FailureReason.ProvisioningRefusedBySystem -> FailureCopy(R.string.fail_provisioning_refused_by_system_title, R.string.fail_provisioning_refused_by_system_body)
    FailureReason.SpaceActivationDeclined -> FailureCopy(R.string.fail_space_activation_declined_title, R.string.fail_space_activation_declined_body)
    FailureReason.SpaceEntryUnreachable -> FailureCopy(R.string.fail_space_entry_unreachable_title, R.string.fail_space_entry_unreachable_body)
    FailureReason.DeleteNeedsSystemSettings -> FailureCopy(R.string.fail_delete_needs_system_settings_title, R.string.fail_delete_needs_system_settings_body)
    FailureReason.SpaceInventoryUnreadable -> FailureCopy(R.string.fail_space_inventory_unreadable_title, R.string.fail_space_inventory_unreadable_body)
    FailureReason.DiagnosticsUnavailable -> FailureCopy(R.string.fail_diagnostics_unavailable_title, R.string.fail_diagnostics_unavailable_body)
    FailureReason.PolicyRestricted -> FailureCopy(R.string.fail_policy_restricted_title, R.string.fail_policy_restricted_body, R.string.fail_subject_app)
    FailureReason.UpdateCheckFailed -> FailureCopy(R.string.fail_update_check_failed_title, R.string.fail_update_check_failed_body)
    FailureReason.ShortcutInvalid -> FailureCopy(R.string.fail_shortcut_invalid_title, R.string.fail_shortcut_invalid_body)
    FailureReason.ShortcutNotSupported -> FailureCopy(R.string.fail_shortcut_not_supported_title, R.string.fail_shortcut_not_supported_body)
    FailureReason.ShortcutNotConfirmed -> FailureCopy(R.string.fail_shortcut_not_confirmed_title, R.string.fail_shortcut_not_confirmed_body, R.string.fail_subject_app)
}

internal fun attributionLabel(attribution: Attribution): Int = when (attribution) {
    Attribution.AppDefect -> R.string.fail_attr_app_defect
    Attribution.NeedsActionInApp -> R.string.fail_attr_needs_action_in_app
    Attribution.NeedsActionOutsideApp -> R.string.fail_attr_needs_action_outside_app
    Attribution.PlatformLimit -> R.string.fail_attr_platform_limit
    Attribution.ThirdPartyInterference -> R.string.fail_attr_third_party_interference
    Attribution.Transient -> R.string.fail_attr_transient
}

internal fun actionLabel(action: FailureAction): Int? = when (action) {
    FailureAction.None -> null
    FailureAction.Retry -> R.string.fail_action_retry
    FailureAction.ExportDiagnostics -> R.string.fail_action_export_diagnostics
    FailureAction.CreateSpace -> R.string.fail_action_create_space
    FailureAction.ResumeSpace -> R.string.fail_action_resume_space
    FailureAction.UnlockSpace -> R.string.fail_action_unlock_space
    FailureAction.ReconnectSpace -> R.string.fail_action_reconnect_space
    FailureAction.RepairSpace -> R.string.fail_action_repair_space
    FailureAction.OpenSpaceSettings -> R.string.fail_action_open_space_settings
    FailureAction.UnfreezeApp -> R.string.fail_action_unfreeze_app
    FailureAction.OpenInstallEntry -> R.string.fail_action_open_install_entry
    FailureAction.AllowUnknownSources -> R.string.fail_action_allow_unknown_sources
    FailureAction.ChangeCloneMode -> R.string.fail_action_change_clone_mode
    FailureAction.OpenRootManagerHint -> R.string.fail_action_open_root_manager_hint
    FailureAction.OpenShizuku -> R.string.fail_action_open_shizuku
    FailureAction.OpenSystemProfileSettings -> R.string.fail_action_open_system_profile_settings
    FailureAction.DeleteSpace -> R.string.fail_action_delete_space
    FailureAction.OpenAppDetails -> R.string.fail_action_open_app_details
}

/** The "what happened" sentence of [failure], for a disabled entry's inline explanation. */
fun failureSentence(context: android.content.Context, failure: Failure?, subject: String? = null): String? =
    failure?.let { presentFailure(it, subject, res = com.yzddmr6.prismspace.prism.compose.vm.prismResolver(context)).body }
