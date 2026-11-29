package com.yzddmr6.prismspace.clone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.component.PrismTextButton
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.theme.PrismMinTouchTarget
import com.yzddmr6.prismspace.prism.compose.theme.PrismSpacing
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.prism.compose.vm.StringResolver
import com.yzddmr6.prismspace.prism.compose.vm.prismModeLabelRes
import com.yzddmr6.prismspace.prism.compose.vm.prismResolver
import com.yzddmr6.prismspace.prism.failure.presentFailure

/** The method the confirm sheet names: the selected mode (a global preference), never a probe. */
enum class CloneMethod { SystemEnable, Root, Shizuku, Normal }

fun cloneMethod(systemApp: Boolean, mode: PrismMode): CloneMethod = when {
    systemApp -> CloneMethod.SystemEnable
    mode == PrismMode.Root -> CloneMethod.Root
    mode == PrismMode.Shizuku -> CloneMethod.Shizuku
    else -> CloneMethod.Normal
}

/** What the add sheet shows. A failed add is not a sheet state: it goes to the failure carrier. */
sealed interface CloneSheetState {
    val source: CloneSource

    data class Confirm(override val source: CloneSource, val method: CloneMethod, val alreadyCloned: Boolean) : CloneSheetState

    /** The add is running; the sheet cannot be dismissed and the entry cannot be triggered again. */
    data class Running(override val source: CloneSource, val progress: CloneProgress) : CloneSheetState

    /** [result] is [CloneResult.Installed] or [CloneResult.Prepared]. */
    data class Finished(override val source: CloneSource, val result: CloneResult) : CloneSheetState
}

/**
 * The add-clone sheet: confirm with the selected method (「更改」 opens the run-mode settings), the
 * running step, then the result. Prepared is presented as "copied, confirm in the dual space",
 * never as installed. Pure render: every action is a callback into the ViewModel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloneSheet(
    state: CloneSheetState,
    onConfirm: () -> Unit,
    onChangeMethod: () -> Unit,
    onOpenInstallEntry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val running by rememberUpdatedState(state is CloneSheetState.Running)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !running },
    )
    ModalBottomSheet(
        onDismissRequest = { if (!running) onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = PrismSpacing.Md),
            verticalArrangement = Arrangement.spacedBy(PrismSpacing.Sm),
        ) {
            Text(
                text = stringResource(R.string.lz_clone_confirm_title, state.source.label),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            when (state) {
                is CloneSheetState.Confirm -> ConfirmBody(state, onConfirm, onChangeMethod)
                is CloneSheetState.Running -> RunningBody(state.progress)
                is CloneSheetState.Finished -> FinishedBody(state, onOpenInstallEntry, onDismiss)
            }
        }
    }
}

@Composable
private fun ConfirmBody(state: CloneSheetState.Confirm, onConfirm: () -> Unit, onChangeMethod: () -> Unit) {
    val (methodTitle, methodSummary) = when (state.method) {
        CloneMethod.Root -> R.string.lz_app_method_root_title to R.string.lz_app_method_root_summary_ready
        CloneMethod.Shizuku -> R.string.lz_app_method_shizuku_title to R.string.lz_app_method_shizuku_summary_ready
        CloneMethod.SystemEnable -> R.string.lz_system_apps_title to R.string.lz_clone_confirm_body_system
        CloneMethod.Normal -> R.string.lz_app_method_filesync_title to R.string.lz_app_method_filesync_summary
    }
    Text(
        text = when (state.method) {
            CloneMethod.Normal -> stringResource(R.string.lz_clone_confirm_body_filesync)
            CloneMethod.SystemEnable -> stringResource(R.string.lz_clone_confirm_body_system)
            else -> stringResource(R.string.lz_clone_confirm_body_auto, stringResource(methodTitle))
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(modifier = Modifier.fillMaxWidth().padding(top = PrismSpacing.Xs), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(methodTitle), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            Text(stringResource(methodSummary), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        PrismTextButton(onClick = onChangeMethod) { Text(stringResource(R.string.lz_clone_change_method)) }
    }
    Button(
        onClick = onConfirm,
        enabled = !state.alreadyCloned,
        modifier = Modifier.fillMaxWidth().heightIn(min = PrismMinTouchTarget),
    ) {
        Text(stringResource(when (state.method) {
            CloneMethod.Normal -> R.string.lz_clone_prepare_packages
            CloneMethod.SystemEnable -> R.string.lz_clone_enable_system
            else -> R.string.lz_clone_auto_install
        }))
    }
}

@Composable
private fun RunningBody(progress: CloneProgress) {
    if (progress == CloneProgress.Copying) {
        // The normal route's three steps; step 2 is the one running.
        Text(stringResource(R.string.lz_shell_prepare_read), style = MaterialTheme.typography.bodyMedium)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PrismSpacing.Sm)) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(
            text = when (progress) {
                is CloneProgress.Installing -> stringResource(R.string.lz_clone_step_installing, stringResource(prismModeLabelRes(progress.transport.mode())))
                CloneProgress.Copying -> stringResource(R.string.lz_shell_prepare_copy)
                CloneProgress.EnablingSystemApp -> stringResource(R.string.lz_clone_step_enabling)
                else -> stringResource(R.string.lz_clone_step_checking)
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (progress == CloneProgress.Copying) {
        Text(stringResource(R.string.lz_shell_prepare_confirm), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FinishedBody(state: CloneSheetState.Finished, onOpenInstallEntry: () -> Unit, onDismiss: () -> Unit) {
    when (val result = state.result) {
        is CloneResult.Prepared -> {
            result.fallback?.let { fallback ->
                val context = LocalContext.current
                Text(
                    remember(fallback) { cloneFallbackNote(fallback, prismResolver(context)) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(stringResource(R.string.lz_home_pending_body), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.lz_shell_prepare_read), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.lz_shell_prepare_copied), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.lz_shell_prepare_confirm), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onOpenInstallEntry, modifier = Modifier.fillMaxWidth().heightIn(min = PrismMinTouchTarget)) {
                Text(stringResource(R.string.lz_home_pending_action))
            }
            PrismTextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.lz_app_filesync_install_later))
            }
        }
        else -> {
            Text(stringResource(R.string.toast_successfully_cloned, state.source.label), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = PrismMinTouchTarget)) {
                Text(stringResource(R.string.lz_clone_done))
            }
        }
    }
}

/** "未使用 Shizuku：Shizuku 没有运行": the mode that was not used and why, in the failure catalogue's own words. */
fun cloneFallbackNote(fallback: CloneFallback, res: StringResolver): String =
    res(R.string.lz_clone_fallback_note, arrayOf(
        res(prismModeLabelRes(fallback.transport.mode()), emptyArray()),
        presentFailure(Failure(fallback.reason, CLONE_OPERATION), res = res).title,
    ))

private fun PrivilegedTransport.mode(): PrismMode = when (this) {
    PrivilegedTransport.SU -> PrismMode.Root
    PrivilegedTransport.SHIZUKU -> PrismMode.Shizuku
}
