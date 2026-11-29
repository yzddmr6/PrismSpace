package com.yzddmr6.prismspace.settings.profile

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.bridge.Bridge
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.QueryMainSpaceReachesProfile
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.component.ActionRow
import com.yzddmr6.prismspace.prism.compose.component.DeleteFinalSheet
import com.yzddmr6.prismspace.prism.compose.component.DeleteWarningSheet
import com.yzddmr6.prismspace.prism.compose.component.GroupCard
import com.yzddmr6.prismspace.prism.compose.component.PrismIcons
import com.yzddmr6.prismspace.prism.compose.component.PrismTextButton
import com.yzddmr6.prismspace.prism.compose.component.StatusRow
import com.yzddmr6.prismspace.prism.compose.space.DeleteSpaceResult
import com.yzddmr6.prismspace.prism.compose.space.SpaceDeletionCoordinator
import com.yzddmr6.prismspace.prism.compose.space.isCountedClone
import com.yzddmr6.prismspace.bridge.MAX_PROFILE_APP_PAGE_SIZE
import com.yzddmr6.prismspace.data.MobileAppListPort
import com.yzddmr6.prismspace.data.profileEntriesComplete
import com.yzddmr6.prismspace.prism.compose.space.systemProfileSettingsIntent
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import com.yzddmr6.prismspace.prism.failure.openSystemSettingsScreen
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.util.Users
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the dual space knows about the main space reaching it. */
internal enum class MainSpaceConnection { Checking, Connected, NotConnected }

/**
 * The dual space's own lifecycle section of its entry screen: the connection confirmation and
 * "删除此双开空间". As profile owner, PrismSpace deletes the space locally (two-step confirmation,
 * no bridge, no privilege); otherwise it explains the system-settings path and offers no delete button.
 */
@Composable
internal fun ProfileSpaceLifecycleSection(isProfileOwner: Boolean) {
    if (isProfileOwner) {
        ProfileConnectionStatus()
        ProfileSelfDelete()
    } else {
        ProfileNotOwnerRemoval()
    }
}

@Composable
private fun ProfileConnectionStatus() {
    val context = LocalContext.current
    var connection by remember { mutableStateOf(MainSpaceConnection.Checking) }
    // Every resume re-checks: the user may come back here after tapping "Reconnect" in the main space.
    var checks by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) checks++ }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(checks) {
        if (checks == 0) return@LaunchedEffect
        if (connection != MainSpaceConnection.Connected) connection = MainSpaceConnection.Checking
        connection = awaitMainSpaceReach(context)
    }
    GroupCard {
        when (connection) {
            MainSpaceConnection.Checking -> StatusRow(title = stringResource(R.string.lz_pf_conn_checking), leadingIcon = PrismIcons.Refresh)
            // The way back is the system's own (Recents / the personal-work switcher): the dual space
            // starts nothing in the main space itself (single cross-space route rule).
            MainSpaceConnection.Connected -> StatusRow(
                title = stringResource(R.string.lz_pf_conn_ok),
                summary = stringResource(R.string.lz_pf_conn_ok_summary) + "\n" + stringResource(R.string.lz_pf_entry_back_hint),
                leadingIcon = PrismIcons.Shield,
            )
            MainSpaceConnection.NotConnected -> StatusRow(
                title = stringResource(R.string.lz_pf_conn_down),
                summary = stringResource(R.string.lz_pf_conn_down_summary),
                leadingIcon = PrismIcons.Alert,
            )
        }
    }
}

/** Asks the main space to ping this space, for a bounded while (the grant exchange started in onCreate). */
private suspend fun awaitMainSpaceReach(context: Context): MainSpaceConnection = withContext(Dispatchers.IO) {
    val userId = Users.currentId()
    repeat(CONNECTION_CHECKS) { attempt ->
        val target = BridgeTargets.parent()
        val outcome = target?.let { Bridge.inParent(context, it).execute(QueryMainSpaceReachesProfile(userId), CONNECTION_TIMEOUT_MS) }
        if (outcome is ShuttleOutcome.Value && outcome.value == true) {
            DiagnosticLog.i(TAG, "main space reaches profile user=$userId attempt=${attempt + 1}")
            return@withContext MainSpaceConnection.Connected
        }
        if (attempt == CONNECTION_CHECKS - 1) {
            DiagnosticLog.w(TAG, "main space does not reach profile user=$userId last=${outcome?.diagnosticValue() ?: "no_parent_target"}")
        }
        delay(CONNECTION_POLL_MS)
    }
    MainSpaceConnection.NotConnected
}

@Composable
private fun ProfileSelfDelete() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showWarning by remember { mutableStateOf(false) }
    var showFinal by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var cloneCount by remember { mutableStateOf<Int?>(null) }
    // Counted when the warning opens, the moment the number is shown: an install finished on this same
    // page since it was composed is included (not a count read once at composition).
    LaunchedEffect(showWarning) {
        if (!showWarning) return@LaunchedEffect
        cloneCount = null
        cloneCount = withContext(Dispatchers.IO) { localCloneCount(context) }
    }
    GroupCard(title = stringResource(R.string.lz_set_group_danger)) {
        ActionRow(
            title = stringResource(R.string.lz_pf_delete_title),
            summary = stringResource(if (deleting) R.string.lz_set_deleting else R.string.lz_pf_delete_summary),
            leadingIcon = PrismIcons.Trash,
            danger = true,
            enabled = !deleting,
            onClick = { showWarning = true },
        )
    }
    if (showWarning) DeleteWarningSheet(
        cloneCount = cloneCount,
        onContinue = { showWarning = false; showFinal = true },
        onDismiss = { showWarning = false },
    )
    if (showFinal) DeleteFinalSheet(
        onConfirm = {
            showFinal = false
            deleting = true
            scope.launch {
                // The owner's local wipe; the system removes this user and ends the process.
                val result = withContext(Dispatchers.IO) { SpaceDeletionCoordinator.deleteCurrentProfile(context) }
                if (result is DeleteSpaceResult.Failed) {
                    deleting = false
                    FailureCenter.report(context, result.failure)
                }
            }
        },
        onDismiss = { showFinal = false },
    )
}

@Composable
private fun ProfileNotOwnerRemoval() {
    val context = LocalContext.current
    GroupCard(title = stringResource(R.string.lz_set_group_danger)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.lz_pf_delete_not_owner_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.lz_pf_delete_not_owner_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val intent = remember(context) { systemProfileSettingsIntent(context) }
            if (intent != null) PrismTextButton(onClick = { openSystemSettingsScreen(context, intent) }) {
                Text(stringResource(R.string.lz_pf_open_system_settings))
            }
        }
    }
}

/**
 * The 分身 in this space by the main space's rule ([isCountedClone]), over the very entries this space
 * serves to the main space (its package list plus its system app policy), read locally; null when they
 * cannot be read. A plain getInstalledApplications() here misses apps on HyperOS (device evidence: 0 here
 * while the main space counted 1).
 */
private fun localCloneCount(context: Context): Int? = runCatching {
    var page = 0
    var count = 0
    do {
        val entries = MobileAppListPort.queryProfileApps(context, page++, MAX_PROFILE_APP_PAGE_SIZE)
        // A system package without its policy facts makes the count unknown, never a smaller number.
        if (!profileEntriesComplete(entries.entries)) return@runCatching null
        count += entries.entries.count { entry ->
            isCountedClone(
                installed = (entry.flags and ApplicationInfo.FLAG_INSTALLED) != 0,
                isSelf = entry.packageName == context.packageName,
                isSystem = (entry.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                enabled = entry.enabled,
                policyEnabled = entry.policyEnabled == true,
                policyHidden = entry.policyHidden == true,
            )
        }
    } while (entries.hasMore && page < MAX_COUNT_PAGES)
    count
}.onFailure { DiagnosticLog.w(TAG, "clone count unavailable", it) }.getOrNull()

private const val MAX_COUNT_PAGES = 1_000

private const val TAG = "Prism.ProfileLifecycle"
private const val CONNECTION_CHECKS = 10
private const val CONNECTION_POLL_MS = 2_000L
private const val CONNECTION_TIMEOUT_MS = 3_000L
