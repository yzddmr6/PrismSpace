package com.yzddmr6.prismspace.failure

/** Who has to act on a failure. Every reason carries exactly one. */
enum class Attribution { AppDefect, NeedsActionInApp, NeedsActionOutsideApp, PlatformLimit, ThirdPartyInterference, Transient }

/** The closed set of next steps a failure presentation may offer. */
enum class FailureAction {
    None, Retry, ExportDiagnostics,
    CreateSpace, ResumeSpace, UnlockSpace, ReconnectSpace, RepairSpace, OpenSpaceSettings,
    UnfreezeApp, OpenInstallEntry, AllowUnknownSources, ChangeCloneMode,
    OpenRootManagerHint, OpenShizuku, OpenSystemProfileSettings,
    /** The deletion ladder of the dual space (plan first, then the route-specific confirmation). */
    DeleteSpace,
    /** This app's own system app-info page (where vendor permissions such as HyperOS 「桌面快捷方式」 live). */
    OpenAppDetails,
}

/**
 * The one failure-reason catalogue shared by the main space and the dual space. A [code] is a
 * stable wire and diagnostics identifier: once released it never changes meaning. The attribution
 * and the default next step are properties of the reason, never of the screen that shows it.
 */
enum class FailureReason(val code: String, val attribution: Attribution, val defaultAction: FailureAction) {
    Unexpected("unexpected", Attribution.AppDefect, FailureAction.ExportDiagnostics),
    HandlerUnavailable("handler_unavailable", Attribution.AppDefect, FailureAction.ExportDiagnostics),
    InvalidRequest("invalid_request", Attribution.AppDefect, FailureAction.ExportDiagnostics),

    SpaceMissing("space_missing", Attribution.NeedsActionInApp, FailureAction.CreateSpace),
    SpacePaused("space_paused", Attribution.NeedsActionInApp, FailureAction.ResumeSpace),
    SpaceLocked("space_locked", Attribution.NeedsActionInApp, FailureAction.UnlockSpace),
    SpaceDisconnected("space_disconnected", Attribution.NeedsActionInApp, FailureAction.ReconnectSpace),
    SpaceIncomplete("space_incomplete", Attribution.NeedsActionInApp, FailureAction.RepairSpace),
    SpaceNotResponding("space_not_responding", Attribution.Transient, FailureAction.Retry),
    SpaceStateUnknown("space_state_unknown", Attribution.Transient, FailureAction.Retry),
    SpaceAlreadyExists("space_already_exists", Attribution.NeedsActionInApp, FailureAction.OpenSpaceSettings),

    ProfileStorageUnwritable("profile_storage_unwritable", Attribution.PlatformLimit, FailureAction.ExportDiagnostics),
    SharedStorageWriteDenied("shared_storage_write_denied", Attribution.PlatformLimit, FailureAction.ExportDiagnostics),
    SourceUnreadable("source_unreadable", Attribution.NeedsActionInApp, FailureAction.Retry),
    FileWriteFailed("file_write_failed", Attribution.Transient, FailureAction.Retry),

    AppMissing("app_missing", Attribution.NeedsActionInApp, FailureAction.None),
    AppNoLauncherEntry("app_no_launcher_entry", Attribution.PlatformLimit, FailureAction.None),
    AppFrozenByOther("app_frozen_by_other", Attribution.ThirdPartyInterference, FailureAction.None),
    LaunchDeniedBySystem("launch_denied_by_system", Attribution.PlatformLimit, FailureAction.ExportDiagnostics),
    LaunchFailed("launch_failed", Attribution.AppDefect, FailureAction.ExportDiagnostics),
    FreezeRejectedBySystem("freeze_rejected_by_system", Attribution.PlatformLimit, FailureAction.None),

    InstallerConfirmUnavailable("installer_confirm_unavailable", Attribution.ThirdPartyInterference, FailureAction.None),
    UnknownSourcesNotAllowed("unknown_sources_not_allowed", Attribution.NeedsActionOutsideApp, FailureAction.AllowUnknownSources),
    InstallRejectedBySystem("install_rejected_by_system", Attribution.PlatformLimit, FailureAction.None),
    InstallCancelled("install_cancelled", Attribution.NeedsActionInApp, FailureAction.OpenInstallEntry),

    RootDenied("root_denied", Attribution.NeedsActionOutsideApp, FailureAction.OpenRootManagerHint),
    ShizukuNotRunning("shizuku_not_running", Attribution.NeedsActionOutsideApp, FailureAction.OpenShizuku),
    ShizukuNotAuthorized("shizuku_not_authorized", Attribution.NeedsActionOutsideApp, FailureAction.OpenShizuku),
    ShizukuNoResponse("shizuku_no_response", Attribution.Transient, FailureAction.Retry),
    ExternalAppUnavailable("external_app_unavailable", Attribution.NeedsActionOutsideApp, FailureAction.None),

    WorkProfileSlotOccupied("work_profile_slot_occupied", Attribution.NeedsActionOutsideApp, FailureAction.OpenSystemProfileSettings),
    UserLimitReached("user_limit_reached", Attribution.PlatformLimit, FailureAction.None),
    ProvisioningCancelled("provisioning_cancelled", Attribution.NeedsActionInApp, FailureAction.CreateSpace),
    ProvisioningRefusedBySystem("provisioning_refused_by_system", Attribution.PlatformLimit, FailureAction.ExportDiagnostics),
    SpaceActivationDeclined("space_activation_declined", Attribution.NeedsActionInApp, FailureAction.ResumeSpace),
    SpaceEntryUnreachable("space_entry_unreachable", Attribution.NeedsActionInApp, FailureAction.None),
    DeleteNeedsSystemSettings("delete_needs_system_settings", Attribution.NeedsActionOutsideApp, FailureAction.OpenSystemProfileSettings),
    /** The user-triggered privileged space inventory returned output this device's format cannot be read from. */
    SpaceInventoryUnreadable("space_inventory_unreadable", Attribution.PlatformLimit, FailureAction.ExportDiagnostics),

    DiagnosticsUnavailable("diagnostics_unavailable", Attribution.Transient, FailureAction.Retry),
    PolicyRestricted("policy_restricted", Attribution.PlatformLimit, FailureAction.None),
    UpdateCheckFailed("update_check_failed", Attribution.Transient, FailureAction.Retry),
    ShortcutInvalid("shortcut_invalid", Attribution.NeedsActionInApp, FailureAction.None),
    ShortcutNotSupported("shortcut_not_supported", Attribution.PlatformLimit, FailureAction.None),
    /** The launcher accepted a pin request but never confirmed it, on a ROM that silently refuses
     *  pinning without its own permission (MIUI / HyperOS). */
    ShortcutNotConfirmed("shortcut_not_confirmed", Attribution.NeedsActionOutsideApp, FailureAction.OpenAppDetails),
    ;

    companion object {
        private val byCode = entries.associateBy(FailureReason::code)

        /** Both sides ship in one APK, so an unknown code is a defect; it never becomes a guess. */
        fun fromCode(code: String?): FailureReason = code?.let(byCode::get) ?: Unexpected
    }
}

/**
 * One failure. [operation] names what failed (a bridge command id or a caller operation name);
 * [detail] is diagnostic evidence for the rolling log only and never reaches a screen.
 * [targetUser] is the user the operation was aimed at, when there is one.
 * [recorded] is true once the failure has its single rolling-log record, so the layer that
 * presents it does not write a second one.
 */
data class Failure(
    val reason: FailureReason,
    val operation: String,
    val detail: String? = null,
    val targetUser: Int? = null,
    val recorded: Boolean = false,
)

/** Thrown by a handler at the point a failure happens; the dispatcher turns it into a wire failure. */
class PrismFailureException(
    val reason: FailureReason,
    val detail: String? = null,
    cause: Throwable? = null,
) : RuntimeException("${reason.code}${detail?.let { ": $it" }.orEmpty()}", cause)

/** Class, message and the first [frames] stack frames: what `unexpected` carries in its detail. */
fun Throwable.failureDetail(frames: Int = 8): String = buildString {
    append(this@failureDetail.javaClass.name)
    append(": ")
    append(message.orEmpty())
    stackTrace.take(frames).forEach { append(" | at ").append(it) }
    cause?.takeIf { it !== this@failureDetail }?.let { append(" | caused by ").append(it.javaClass.name).append(": ").append(it.message.orEmpty()) }
}
