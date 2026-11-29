package com.yzddmr6.prismspace.prism.compose.component

import com.yzddmr6.prismspace.prism.failure.failureSentence
import android.app.Activity
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.theme.PrismSpacing
import com.yzddmr6.prismspace.prism.compose.vm.SpaceRow
import com.yzddmr6.prismspace.prism.compose.vm.SpaceSegment
import com.yzddmr6.prismspace.prism.compose.vm.SpaceViewModel
import com.yzddmr6.prismspace.prism.compose.vm.ActionFeedback
import com.yzddmr6.prismspace.prism.compose.vm.AppFeedbackBus
import com.yzddmr6.prismspace.prism.compose.vm.SpaceActionGate
import com.yzddmr6.prismspace.prism.compose.vm.prismResolver
import com.yzddmr6.prismspace.prism.compose.vm.AppLaunchability
import com.yzddmr6.prismspace.prism.compose.vm.DualFreezeAction
import com.yzddmr6.prismspace.prism.compose.vm.SystemMembershipAction
import com.yzddmr6.prismspace.prism.compose.vm.dualFreezeAction
import com.yzddmr6.prismspace.prism.compose.vm.systemMembershipAction
import com.yzddmr6.prismspace.shortcut.PrismAppShortcut
import kotlinx.coroutines.launch

/**
 * Bottom-sheet action drawer for the Space screen.
 *
 * Dual segment:
 *   启动应用 → vm.launch (same launchability verdict as the row; 无界面 explains a missing entry)
 *   冻结/解冻 → vm.setFrozen (not for policy-hidden rows: resuming would bypass the policy)
 *   应用信息 → vm.openSystemSettings
 *   系统应用: 添加到双开空间 / 从双开空间移除 → vm.setSystemAppInSpace (policy-routed)
 *   卸载分身 (danger, user apps) → vm.remove, gated by [uninstallEntry] on dual-space usability
 *
 * Main segment:
 *   打开应用设置 → vm.openSystemSettings
 *   克隆到双开空间 → opens clone flow
 *   (if prepared) 继续安装 → profile install entry, gated by [installEntry] on dual-space usability
 *   (if cloned) 跳双开空间 → onJumpDual
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppActionSheet(
    row: SpaceRow,
    context: android.content.Context,
    vm: SpaceViewModel,
    uninstallEntry: SpaceActionGate,
    installEntry: SpaceActionGate,
    freezeEntry: SpaceActionGate,
    onDismiss: () -> Unit,
    onJumpDual: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val activity = LocalContext.current as? Activity

    fun dismiss() {
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = PrismSpacing.Sm),
        ) {
            // Header: app name + package
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = PrismSpacing.Md)) {
                Text(
                    text = row.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = row.pkg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Divider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(PrismSpacing.Xs))

            if (row.segment == SpaceSegment.Dual) {
                // --- Dual tab actions ---
                // A clone is "frozen" to the user if it's hidden OR suspended (one unified concept);
                // 解冻 then clears whichever applied (vm.setFrozen(false) recovers both).
                val paused = row.frozen || row.suspended
                if (row.launchable) {
                    SheetAction(
                        icon = PrismIcons.Play,
                        title = stringResource(R.string.lz_app_launch),
                        subtitle = if (paused) stringResource(R.string.lz_app_launch_frozen_subtitle) else null,
                    ) {
                        dismiss()
                        vm.launch(context, row.pkg, SpaceSegment.Dual)
                    }
                }

                // Information rows: rendered disabled and not clickable (no click, no ripple).
                if (row.launchability == AppLaunchability.NoLauncherEntry && !row.policyHidden) {
                    SheetAction(
                        icon = PrismIcons.Info,
                        title = stringResource(R.string.lz_vm_chip_no_ui),
                        subtitle = stringResource(R.string.lz_app_no_launcher_entry),
                        enabled = false,
                        onClick = null,
                    )
                }

                if (!row.policyHidden) when (dualFreezeAction(row)) {
                    // Critical packages are kept available by PrismSpace: no freeze action, only the reason.
                    DualFreezeAction.KeptAvailable -> SheetAction(
                        icon = PrismIcons.Info,
                        title = stringResource(R.string.lz_app_freeze),
                        subtitle = stringResource(R.string.dialog_critical_app_kept_available),
                        enabled = false,
                        onClick = null,
                    )
                    // The result is shown by the screen (success feedback or the failure presenter).
                    // Gated on dual-space usability like uninstall: a blocked tap shows the reason.
                    DualFreezeAction.Freeze, DualFreezeAction.Unfreeze -> SheetAction(
                        icon = if (paused) PrismIcons.Sun else PrismIcons.Snow,
                        title = if (paused) stringResource(R.string.lz_app_unfreeze) else stringResource(R.string.lz_app_freeze),
                        // The first place freezing is offered says what it means.
                        subtitle = when {
                            !freezeEntry.enabled -> failureSentence(context, freezeEntry.failure)
                            paused -> null
                            else -> stringResource(R.string.lz_app_freeze_subtitle)
                        },
                        enabled = freezeEntry.enabled,
                    ) {
                        if (!freezeEntry.enabled) {
                            freezeEntry.failure?.let { vm.reportFailure(it) }
                            return@SheetAction
                        }
                        dismiss()
                        vm.setFrozen(row.pkg, !paused)
                    }
                }

                // A pinned shortcut needs a launcher activity; action entries (Settings) have none.
                if (row.launchable && row.entryAction == null) {
                    SheetAction(
                        icon = PrismIcons.Add,
                        title = stringResource(R.string.lz_app_create_shortcut),
                    ) {
                        dismiss()
                        vm.appFor(row.pkg, SpaceSegment.Dual)?.let { app ->
                            // A refusal is presented by requestPin; a request handed to the launcher is said here.
                            if (PrismAppShortcut.requestPin(context, app)) AppFeedbackBus.emit(ActionFeedback(
                                prismResolver(context)(R.string.lz_app_shortcut_requested, arrayOf(row.label)), isError = false))
                        }
                    }
                }

                // App info unhides first; for a policy-hidden package that would bypass the policy.
                // On a frozen clone the entry says so up front; a failed unfreeze is presented.
                if (!row.policyHidden) SheetAction(
                    icon = PrismIcons.Gear,
                    title = stringResource(R.string.lz_app_app_info),
                    subtitle = if (paused) stringResource(R.string.lz_app_app_info_frozen_subtitle) else null,
                ) {
                    dismiss()
                    vm.openSystemSettings(row.pkg, SpaceSegment.Dual)
                }

                when (systemMembershipAction(row)) {
                    SystemMembershipAction.Add -> SheetAction(
                        icon = PrismIcons.Add,
                        title = stringResource(R.string.lz_app_add_system_to_space),
                    ) {
                        dismiss()
                        vm.setSystemAppInSpace(row.pkg, available = true)
                    }
                    SystemMembershipAction.Remove -> SheetAction(
                        icon = PrismIcons.Trash,
                        title = stringResource(R.string.lz_app_remove_system_from_space),
                        subtitle = stringResource(R.string.lz_app_remove_system_from_space_subtitle),
                        danger = true,
                    ) {
                        dismiss()
                        vm.setSystemAppInSpace(row.pkg, available = false)
                    }
                    SystemMembershipAction.None -> Unit
                }

                // System packages leave the space through the policy above, never through an uninstall.
                if (!row.system) SheetAction(
                    icon = PrismIcons.Trash,
                    title = stringResource(R.string.lz_app_uninstall_clone),
                    subtitle = if (uninstallEntry.enabled) null else failureSentence(context, uninstallEntry.failure),
                    danger = true,
                    enabled = uninstallEntry.enabled,
                ) {
                    // Gated on dual-space usability: a disabled entry surfaces the guidance and
                    // fires no uninstall request (fail closed; the request itself is re-checked
                    // against fresh usability inside vm.remove).
                    if (!uninstallEntry.enabled) {
                        uninstallEntry.failure?.let { vm.reportFailure(it) }
                        return@SheetAction
                    }
                    dismiss()
                    val activity = context as? Activity ?: return@SheetAction
                    vm.remove(activity, row.pkg, SpaceSegment.Dual)
                }
            } else {
                // --- Main tab actions ---
                // 启动应用 is the most frequent action → first when the package actually has
                // a launcher activity. System-app search can surface packages without one.
                if (row.launchable) {
                    SheetAction(
                        icon = PrismIcons.Play,
                        title = stringResource(R.string.lz_app_launch),
                    ) {
                        dismiss()
                        vm.launch(context, row.pkg, SpaceSegment.Main)
                    }
                }

                SheetAction(
                    icon = PrismIcons.Gear,
                    title = stringResource(R.string.lz_app_app_info),   // unified label with the Dual tab (was "打开应用设置")
                ) {
                    dismiss()
                    vm.openSystemSettings(row.pkg, SpaceSegment.Main)
                }

                if (!row.cloneStateKnown) {
                    SheetAction(icon = PrismIcons.Info, title = stringResource(R.string.lz_space_detail_unknown),
                        subtitle = stringResource(R.string.lz_space_cached_list), enabled = false, onClick = null)
                } else if (row.cloned) {
                    SheetAction(
                        icon = PrismIcons.Grid,
                        title = stringResource(R.string.lz_app_go_to_dual_space),
                    ) {
                        dismiss()
                        onJumpDual()
                    }
                } else if (row.prepared) {
                    SheetAction(
                        icon = PrismIcons.Add,
                        title = stringResource(R.string.lz_app_continue_install),
                        subtitle = if (installEntry.enabled) null else failureSentence(context, installEntry.failure),
                        enabled = installEntry.enabled,
                    ) {
                        // Pending-install gate: the 待安装 record stays untouched; a blocked tap only
                        // surfaces the state guidance and fires no install flow.
                        if (!installEntry.enabled) {
                            installEntry.failure?.let { vm.reportFailure(it) }
                            return@SheetAction
                        }
                        dismiss()
                        if (activity != null) vm.openInstallEntry(activity)
                    }
                } else {
                    SheetAction(
                        icon = PrismIcons.Add,
                        title = stringResource(R.string.lz_app_clone_to_dual_space),
                    ) {
                        dismiss()
                        vm.requestClone(row.pkg)
                    }
                }
            }

            Spacer(modifier = Modifier.height(PrismSpacing.Sm))
        }
    }
}

@Composable
private fun SheetAction(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    danger: Boolean = false,
    enabled: Boolean = true,
    /** null = an information row: nothing happens on tap, so it is not clickable at all. */
    onClick: (() -> Unit)?,
) {
    val contentColor = (if (danger) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurface)
        .let { if (enabled) it else it.copy(alpha = DisabledAlpha) }
    val iconColor = (if (danger) MaterialTheme.colorScheme.error
                     else MaterialTheme.colorScheme.onSurfaceVariant)
        .let { if (enabled) it else it.copy(alpha = DisabledAlpha) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconColor,
            modifier = Modifier.size(PrismSpacing.Xl),
        )
        Spacer(modifier = Modifier.width(PrismSpacing.Lg))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = contentColor,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
