package com.yzddmr6.prismspace.prism.verify

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.UserHandle
import com.yzddmr6.prismspace.data.helper.PRIVATE_FLAG_HIDDEN
import com.yzddmr6.prismspace.data.helper.installed
import com.yzddmr6.prismspace.data.helper.suspended
import com.yzddmr6.prismspace.util.Hacks

/**
 * One clone's state in the dual space, read from the main space after an action (verdicts spec,
 * "成功声明以事后事实为准"). Absent = not installed for that user.
 */
data class CloneState(val installed: Boolean, val hidden: Boolean, val suspended: Boolean) {
    /** The freeze mechanism hides, and falls back to suspending: either flag is a frozen clone. */
    val frozen: Boolean get() = installed && (hidden || suspended)
    /** Unfrozen = both flags lifted. */
    val free: Boolean get() = installed && !hidden && !suspended

    companion object { val ABSENT = CloneState(installed = false, hidden = false, suspended = false) }
}

/**
 * The verify-after-action readers. Each re-reads the fact an "已 X" claim rests on; null = the fact
 * could not be read, which never counts as done ([SuccessClaims] names which claim uses which reader).
 */
object FactVerifiers {

    /** [pkg] in [user], hidden packages included; null when the query or the hidden flag is unreadable. */
    fun cloneState(context: Context, user: UserHandle, pkg: String): CloneState? = try {
        val info = context.getSystemService(LauncherApps::class.java)!!
            .getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES, user)
        val privateFlags = Hacks.ApplicationInfo_privateFlags[info]
        if (info == null || privateFlags == null) null
        else CloneState(info.installed, privateFlags and PRIVATE_FLAG_HIDDEN == PRIVATE_FLAG_HIDDEN, info.suspended)
    } catch (_: PackageManager.NameNotFoundException) {
        CloneState.ABSENT
    } catch (_: RuntimeException) {
        null
    }

    fun verifyFrozen(context: Context, user: UserHandle, pkg: String): Boolean? = cloneState(context, user, pkg)?.frozen
    fun verifyUnfrozen(context: Context, user: UserHandle, pkg: String): Boolean? = cloneState(context, user, pkg)?.free
    fun verifyInstalled(context: Context, user: UserHandle, pkg: String): Boolean? = cloneState(context, user, pkg)?.installed
}

/** What backs one success claim: the reader that re-reads its fact after the action. */
data class ClaimBasis(val fact: String)

/**
 * The registry of success claims (design D4): every user-visible string that says something is done
 * ("已 X"), mapped to the fact read after the action that backs it, and every other "已 X" string
 * mapped to why it is not a completion claim. `SuccessClaimRegistryTest` fails when a "已 X" string
 * of any module is in neither map.
 */
object SuccessClaims {
    val verified: Map<String, ClaimBasis> = mapOf(
        "lz_app_frozen_ok" to ClaimBasis("FactVerifiers.verifyFrozen after SetAppFrozen (PrismAppControl.changeFrozen)"),
        "lz_app_unfrozen_ok" to ClaimBasis("FactVerifiers.verifyUnfrozen after SetAppFrozen (PrismAppControl.changeFrozen)"),
        "lz_vm_batch_freeze_ok" to ClaimBasis("FactVerifiers.verifyFrozen per item (changeFrozen)"),
        "lz_vm_batch_freeze_partial" to ClaimBasis("FactVerifiers.verifyFrozen per item (changeFrozen)"),
        "lz_vm_batch_unfreeze_ok" to ClaimBasis("FactVerifiers.verifyUnfrozen per item (changeFrozen)"),
        "lz_vm_batch_unfreeze_partial" to ClaimBasis("FactVerifiers.verifyUnfrozen per item (changeFrozen)"),
        "lz_setvm_space_suspended" to ClaimBasis("FactVerifiers.verifyFrozen per clone (PrismAppControl.setSpaceFrozen)"),
        "lz_setvm_space_resumed" to ClaimBasis("FactVerifiers.verifyUnfrozen per clone (PrismAppControl.setSpaceFrozen)"),
        "lz_space_suspend_reinstall_ok" to ClaimBasis("CloneSuspendRecovery.isSuspended == false after the reinstall"),
        "lz_xfer_result_all" to ClaimBasis("MediaRows.published (IS_PENDING=0 and queryable) per file"),
        "lz_xfer_result_cancelled" to ClaimBasis("MediaRows.published per sent file"),
        "lz_xfer_result_partial" to ClaimBasis("MediaRows.published per sent file"),
        "lz_xfer_item_sent" to ClaimBasis("MediaRows.published"),
        "lz_xfer_row_sent" to ClaimBasis("MediaRows.published (ledger row written after it)"),
        "lz_xfer_row_received_from" to ClaimBasis("MediaRows.published (ledger row written after it)"),
        "lz_xfer_row_received" to ClaimBasis("MediaRows.published (ledger row written after it)"),
        "fb_apk_transferred" to ClaimBasis("MediaRows.published per staged APK (MediaStorePublisher.publishSuite)"),
        "lz_space_detail_pending" to ClaimBasis("MediaRows.published per staged APK (MediaStorePublisher.publishSuite)"),
        "lz_home_pending_body" to ClaimBasis("MediaRows.published per staged APK (MediaStorePublisher.publishSuite)"),
        "lz_shell_prepare_copied" to ClaimBasis("MediaRows.published per staged APK (MediaStorePublisher.publishSuite)"),
        "lz_shell_prepare_read" to ClaimBasis("the APK set read from the source package (apkSet non-empty, every file opened)"),
        "lz_vm_batch_clone_prepared" to ClaimBasis("MediaRows.published per staged APK (MediaStorePublisher.publishSuite)"),
        "lz_vm_batch_clone_prepared_partial" to ClaimBasis("MediaRows.published per staged APK (MediaStorePublisher.publishSuite)"),
        "lz_pf_entry_pending_ready" to ClaimBasis("the copied APK set exists (ProfileApkInstaller.hasCopiedApkSet)"),
        "lz_vm_batch_clone_installed" to ClaimBasis("FactVerifiers.verifyInstalled after install-existing (installExistingPrivileged)"),
        "lz_vm_batch_clone_installed_partial" to ClaimBasis("FactVerifiers.verifyInstalled after install-existing (installExistingPrivileged)"),
        "lz_vm_batch_clone_mixed" to ClaimBasis("FactVerifiers.verifyInstalled / MediaRows.published per item"),
        "toast_successfully_cloned" to ClaimBasis("FactVerifiers.verifyInstalled after install-existing (installExistingPrivileged)"),
        "lz_space_detail_added" to ClaimBasis("the clone is in the dual space's package list (installed for that user)"),
        "lz_pf_install_success" to ClaimBasis("installReached: the installed version read after the session"),
        "lz_pf_install_done_title" to ClaimBasis("installReached: the installed version read after the session"),
        "lz_xfer_apk_installed" to ClaimBasis("the package installed in the target space (ApkSuiteFacts)"),
        "lz_app_shortcut_added" to ClaimBasis("the launcher's pin callback, or ShortcutManager.pinnedShortcuts contains the id"),
        "lz_space_action_healthy" to ClaimBasis("re-classified SpaceState.Healthy (runSpaceAction)"),
        "lz_space_created" to ClaimBasis("profile-side launcher entry enabled (SpaceProvisioningEngine convergence)"),
        "lz_vm_delete_success" to ClaimBasis("the user gone, or the system removing it (SpaceDeletionCoordinator.removalAccepted)"),
        "lz_app_removed_system_from_space" to ClaimBasis("the system app policy report re-read after the write"),
        "lz_sysapp_picker_result" to ClaimBasis("the system app policy report re-read after the write"),
        "lz_vm_uninstall_queue_summary" to ClaimBasis("the package absent from the dual space after each uninstall (UninstallQueue)"),
        "lz_vm_uninstall_queue_aborted" to ClaimBasis("the package absent from the dual space after each uninstall (UninstallQueue)"),
        "lz_setvm_root_granted" to ClaimBasis("PrivilegedExecutor resolved a working su channel"),
        "lz_setvm_shizuku_connected" to ClaimBasis("PrivilegedExecutor resolved a working Shizuku channel"),
        "lz_setvm_switched_normal" to ClaimBasis("the selected mode read back from the mode store"),
        "lz_pf_conn_ok" to ClaimBasis("a ping answered by the main space"),
        "lz_set_inventory_done" to ClaimBasis("the inventory session's own output"),
        "lz_setvm_update_latest" to ClaimBasis("the release feed's latest version compared with this build"),
        "lz_setvm_report_attached" to ClaimBasis("the report file written before the share sheet opened"),
        "lz_set_feedback_copied" to ClaimBasis("ClipboardManager.setPrimaryClip returned (local, synchronous)"),
    )

    /** "已 X" strings that do not claim an action completed, with the reason. */
    val notClaims: Map<String, String> = mapOf(
        "lz_app_shortcut_requested" to "says the request was sent",
        "lz_setvm_shizuku_permission_requested" to "says the request was sent",
        "lz_xfer_item_cancelled" to "a cancelled item",
        "lz_space_selected_count" to "selection count",
        "lz_space_row_selected" to "selection state",
        "lz_space_menu_sort_cloned" to "menu label",
        "lz_space_menu_filter_cloned_only" to "menu label",
        "lz_space_main_copy_lost_title" to "a state description",
        "lz_app_launch_frozen_subtitle" to "a state description",
        "lz_vm_chip_paused" to "a state description",
        "lz_set_suspend_state_frozen" to "a state description read from the clones' flags",
        "lz_set_suspend_state_mixed" to "a state description read from the clones' flags",
        "lz_vm_root_status_enabled" to "a state description of the selected mode",
        "lz_set_ready_title" to "a state description (classified healthy)",
        "lz_home_profile_ready" to "a state description (classified healthy)",
        "lz_home_status_normal_body" to "a state description (classified healthy)",
        "lz_home_status_suspended_title" to "a state description",
        "lz_home_status_suspended_body" to "a state description",
        "lz_home_tag_suspended" to "a state description",
        "lz_home_profile_suspended" to "a state description",
        "lz_home_status_locked_title" to "a state description",
        "lz_home_tag_locked" to "a state description",
        "prompt_space_deactivated" to "a state description",
        "lz_xfer_apk_space_gone" to "a state description",
        "lz_xfer_open_missing" to "a state description",
        "lz_xfer_share_skipped" to "a state description",
        "lz_xfer_share_missing" to "a state description",
        "lz_xfer_open_unrecorded" to "a state description",
        "lz_sysapp_picker_intro" to "shown only after the creation's own verification",
        "lz_setvm_mode_body_preference_unavailable" to "a state description of the selected mode",
        "lz_pf_files_clear_confirm_body" to "an explanation",
        "notification_permission_was_granted_title" to "names a permission another app holds",
        "prism_setup_feature_clone_body" to "an explanation",
        "lz_set_shizuku_step1" to "an instruction",
        "button_have_checked" to "a button the user taps",
        "device_admin_support_message_long" to "an explanation",
        "lz_vm_batch_uninstall_partial" to "says the uninstalls were started",
        "fb_opened_downloads" to "an Android surface opened; nothing is claimed about its content",
        "fb_opened_profile_entry" to "an Android surface opened",
    )

    /**
     * Completion claims that still rest on a return value, outside this change's files: listed so the
     * registry stays complete and the gap stays visible. Each names its owner.
     */
    val unverified: Map<String, String> = mapOf(
        "notification_app_watcher_title" to "watcher: posted on PrismSpace's own ACTION_PACKAGE_UNFROZEN, sent when DPM.setApplicationHidden(false) returned true",
        "toast_setup_complete" to "engine PrismProvisioning: shown after post-provisioning returned (provisioning-complete fact: tri-state-facts)",
        "toast_reprovision_done" to "engine PrismProvisioning: shown when reprovisioning threw nothing (provisioning-complete fact: tri-state-facts)",
    )
}
