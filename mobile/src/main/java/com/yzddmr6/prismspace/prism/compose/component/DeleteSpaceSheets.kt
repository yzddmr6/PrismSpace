package com.yzddmr6.prismspace.prism.compose.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.theme.PrismMinTouchTarget
import com.yzddmr6.prismspace.prism.compose.theme.PrismSpacing

// ---------------------------------------------------------------------------
// DeleteWarningSheet: first destructive confirmation.
// WARNING → "继续删除" / "取消"
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeleteWarningSheet(
    /** The clones that will be deleted; null = not known, so no number is stated. */
    cloneCount: Int?,
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
    /** Replaces the clone-count statement when the count is not known (a leftover space). */
    message: String? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(modifier = Modifier.padding(horizontal = PrismSpacing.Lg).padding(bottom = PrismSpacing.Xl)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = PrismSpacing.Md),
            ) {
                Icon(
                    imageVector = PrismIcons.Alert,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(end = PrismSpacing.Md),
                )
                Text(
                    text = stringResource(R.string.lz_app_delete_dual_space),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                // 两步确认第一步：陈述目标、数量与不可恢复后果。
                text = message ?: cloneCount?.let { stringResource(R.string.lz_app_delete_dual_space_warning_count, it) }
                    ?: stringResource(R.string.lz_app_delete_dual_space_warning_all),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PrismSpacing.Xl),
            )
            Button(
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth().heightIn(min = PrismMinTouchTarget).padding(bottom = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = Color.White,
                ),
            ) {
                Text(stringResource(R.string.lz_app_continue_delete))
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().heightIn(min = PrismMinTouchTarget),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Text(stringResource(R.string.lz_app_cancel))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// DeleteFinalSheet: final destructive confirmation.
// LAST CONFIRM → "确认永久删除" / "取消"
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeleteFinalSheet(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(modifier = Modifier.padding(horizontal = PrismSpacing.Lg).padding(bottom = PrismSpacing.Xl)) {
            Text(
                text = stringResource(R.string.lz_app_final_confirmation),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = PrismSpacing.Md),
            )
            Text(
                text = stringResource(R.string.lz_app_delete_final_warning),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PrismSpacing.Xl),
            )
            Button(
                onClick = onConfirm,
                modifier = Modifier.fillMaxWidth().heightIn(min = PrismMinTouchTarget).padding(bottom = 10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = Color.White,
                ),
            ) {
                Text(stringResource(R.string.lz_app_permanently_delete))
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth().heightIn(min = PrismMinTouchTarget),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) {
                Text(stringResource(R.string.lz_app_cancel))
            }
        }
    }
}

/**
 * Route 3 of the deletion ladder, shown directly (no destructive confirmation): the space is deleted
 * by the user inside the dual space, from PrismSpace's own entry there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DeleteInSpaceSheet(onOpen: () -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.padding(horizontal = PrismSpacing.Lg).padding(bottom = PrismSpacing.Xl)) {
            Text(stringResource(R.string.lz_delete_inside_title), style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = PrismSpacing.Md))
            Text(
                text = stringResource(R.string.lz_delete_inside_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PrismSpacing.Xl),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(PrismSpacing.Md)) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).heightIn(min = PrismMinTouchTarget),
                ) { Text(stringResource(R.string.lz_app_cancel)) }
                Button(
                    onClick = onOpen,
                    modifier = Modifier.weight(1f).heightIn(min = PrismMinTouchTarget),
                ) { Text(stringResource(R.string.lz_delete_inside_open)) }
            }
        }
    }
}
