package com.yzddmr6.prismspace.settings.profile

import android.content.Context
import android.os.Build
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.vm.prismResolver
import com.yzddmr6.prismspace.prism.failure.ActivityFailureHost
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import com.yzddmr6.prismspace.prism.failure.codeLine
import com.yzddmr6.prismspace.prism.failure.presentFailure
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.component.ActionRow
import com.yzddmr6.prismspace.prism.compose.component.GroupCard
import com.yzddmr6.prismspace.prism.compose.component.PrismIcons
import com.yzddmr6.prismspace.prism.compose.component.PrismLevel
import com.yzddmr6.prismspace.prism.compose.component.PrismTextButton
import com.yzddmr6.prismspace.prism.compose.component.StatusHeroCard
import com.yzddmr6.prismspace.prism.compose.component.StatusRow
import com.yzddmr6.prismspace.prism.compose.component.TransferHistoryList
import com.yzddmr6.prismspace.prism.compose.component.TransferSheetHost
import com.yzddmr6.prismspace.prism.compose.theme.PrismTheme
import com.yzddmr6.prismspace.prism.compose.vm.TransferSheetViewModel
import com.yzddmr6.prismspace.prism.service.prepareSystemFilePickerUsable
import com.yzddmr6.prismspace.prism.transfer.TransferEntry
import com.yzddmr6.prismspace.prism.transfer.TransferLedger
import com.yzddmr6.prismspace.prism.transfer.TransferSheetState
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yzddmr6.prismspace.prism.transfer.VendorCloneNotice
import com.yzddmr6.prismspace.util.DevicePolicies

/**
 * Profile-side entry screen shown when user taps the "棱镜-双开空间" icon in work-profile launcher.
 *
 * Constraints:
 *  - This Activity runs in managed profile (user 12+), CANNOT access @OwnerUser APIs
 *    (Users.getLeftoverProfiles, SpaceRepository.dualSpace, etc.)
 *  - PackageManager.getInstalledApplications only sees this profile's apps, not user 0
 *  - DevicePolicies(context).isProfileOwner is the profile-local DPM check (safe)
 *  - Versions/Build are device-level, identical across users
 *
 * Design: keep the profile-side entry focused on transfer history and export guidance. Secondary
 * details such as version, device and main-space management instructions stay in the footer.
 */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrismProfileEntryScreen() {
    val context = LocalContext.current
    val state = remember { loadProfileEntryState(context) }
    val transferVm: TransferSheetViewModel = viewModel()
    // The picker result lands in this Activity, so the transfer runs here with no confirmation hop.
    val sendFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        transferVm.startInApp(uris, TransferEntry.ProfileEntry)
    }

    // This space's transfer ledger: files received here (shares, in-app sends, APK suites) and files
    // sent from here to the main space. Per-user by construction. Reload on every ON_RESUME: a clone or
    // transfer may have written a row while this screen was backgrounded.
    var transferState by remember { mutableStateOf<ProfileTransfers?>(null) }
    val transfers = transferState?.history.orEmpty()
    val pending = transferState?.pending.orEmpty()
    val transfersLifecycleOwner = LocalLifecycleOwner.current
    // Read-only system-level dual-apps notice: local check, then the main space over the bridge when
    // this side cannot read sibling profile types. Binder calls, so off the main thread and outside remember{}.
    var cloneNotice by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        cloneNotice = withContext(Dispatchers.IO) { VendorCloneNotice.show(context) }
    }
    val scope = rememberCoroutineScope()
    fun reloadTransfers() {
        scope.launch { transferState = withContext(Dispatchers.IO) { loadProfileTransfers(context) } }
    }
    DisposableEffect(transfersLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                reloadTransfers()
                // Back from the "install unknown apps" page: the waiting install continues by itself.
                ProfileApkInstaller.onEntryResumed(context)
            }
        }
        transfersLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { transfersLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val installing by ProfileApkInstaller.busy.collectAsState()
    val installedLabel by ProfileApkInstaller.lastInstalled.collectAsState()
    LaunchedEffect(installedLabel) { if (installedLabel != null) reloadTransfers() }
    val sheet by transferVm.state.collectAsState()
    val showingResult = sheet is TransferSheetState.Result
    LaunchedEffect(showingResult) { if (showingResult) reloadTransfers() }

    PrismTheme {
        Scaffold(
            topBar = {
                // Single, orienting title ("双开空间"): the launcher icon already identifies the
                // profile-side entry, so repeating the full launcher label here would be noisy.
                TopAppBar(title = { Text(stringResource(R.string.lz_pf_entry_topbar)) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
            },
            // The dual space's failure carrier: same presenter as the main space, persistent until closed.
            bottomBar = { ActivityFailureHost() },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Spacer(Modifier.height(8.dp))
                Surface(color = MaterialTheme.colorScheme.primaryContainer,
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
                    StatusRow(
                        title = stringResource(R.string.lz_shell_profile_identity),
                        summary = stringResource(R.string.lz_shell_profile_isolation),
                        leadingIcon = PrismIcons.Shield,
                    )
                }

                if (!state.isProfileOwner) {
                    // Genuine problem state — keep it prominent. Nothing here can fix provisioning
                    // (that lives in the main space), so no button: the footer says where to go.
                    StatusHeroCard(
                        level = PrismLevel.Warn,
                        title = stringResource(R.string.lz_pf_entry_hero_title_warn),
                        body = stringResource(R.string.lz_pf_entry_hero_body_warn),
                        tag = stringResource(R.string.lz_pf_entry_hero_tag_warn),
                        leadingIcon = Icons.Outlined.Shield,
                    )
                } else {
                    // 待安装 APK 区：安装动作只在这里（传输记录行不再内嵌安装按钮）。
                    if (transferState != null && transferState?.pending == null) {
                        Text(stringResource(R.string.lz_shell_pending_unavailable),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    installedLabel?.let { label -> InstalledCard(label) }
                    if (pending.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.lz_pf_entry_pending_installs),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            GroupCard {
                                pending.forEach { item ->
                                    val pkg = item.packageName!!
                                    // While its session is written and confirmed, the entry is busy: a second
                                    // tap would never replace the running session.
                                    val busy = pkg in installing
                                    ActionRow(
                                        title = item.displayName,
                                        summary = stringResource(R.string.lz_pf_entry_pending_ready),
                                        leadingIcon = PrismIcons.File,
                                        trailing = {
                                            Button(enabled = !busy, onClick = {
                                                ProfileApkInstaller.install(context, pkg, item.displayName)
                                            }) {
                                                if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                                Text(stringResource(if (busy) R.string.lz_pf_install_busy else R.string.lz_pf_install),
                                                    modifier = if (busy) Modifier.padding(start = 8.dp) else Modifier)
                                            }
                                        },
                                        onClick = { if (!busy) ProfileApkInstaller.install(context, pkg, item.displayName) },
                                    )
                                }
                            }
                        }
                    }

                    GroupCard {
                        ActionRow(
                            title = stringResource(R.string.lz_xfer_send_to_main),
                            summary = stringResource(R.string.lz_shell_profile_pick_files),
                            leadingIcon = PrismIcons.File,
                            onClick = {
                                if (prepareSystemFilePickerUsable(context)) {
                                    sendFiles.launch(arrayOf("*/*"))
                                } else {
                                    FailureCenter.report(
                                        context,
                                        Failure(FailureReason.ExternalAppUnavailable, "xfer.open_picker", "system picker not usable"),
                                        subject = context.getString(R.string.lz_xfer_subject_file_picker),
                                    )
                                }
                            },
                        )
                    }
                    if (cloneNotice) {
                        Text(
                            text = stringResource(R.string.lz_xfer_clone_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TransferHistoryList(
                        records = transfers,
                        currentIsParent = false,
                        onClear = {
                            scope.launch {
                                withContext(Dispatchers.IO) { TransferLedger.clear(context) }
                                reloadTransfers()
                            }
                        },
                        onRemove = { id ->
                            scope.launch {
                                withContext(Dispatchers.IO) { TransferLedger.remove(context, id) }
                                reloadTransfers()
                            }
                        },
                        onApkAction = { record ->
                            record.packageName?.let { ProfileApkInstaller.install(context, it, record.displayName) }
                        },
                    )
                }

                ProfileSpaceLifecycleSection(state.isProfileOwner)

                Spacer(Modifier.height(4.dp))

                // Secondary profile guidance and build/device context.
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (state.isProfileOwner) {
                        Text(
                            text = stringResource(R.string.lz_pf_entry_back_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "PrismSpace v${state.versionName} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.lz_pf_entry_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Spacer(Modifier.height(16.dp))
            }
        }

        TransferSheetHost(transferVm, onClosed = { reloadTransfers() })

        // The session result is classified, not guessed: a refusal by the ROM's own installer and a
        // real user cancel arrive with the same code, so only a refusal gets a way out offered here.
        ProfileInstallOutcomeDialog()
    }
}

/**
 * A verified install: says so, and says how to get back to the main space. There is no in-app jump:
 * the one cross-space route is the profile owner's intent forwarder, and it carries no "open the main space".
 */
@Composable
private fun InstalledCard(label: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.lz_pf_install_done_title, label), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.lz_pf_install_success), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.lz_pf_entry_back_hint), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { ProfileApkInstaller.consumeInstalled() }) { Text(stringResource(R.string.fail_dismiss)) }
        }
    }
}

@Composable
private fun ProfileInstallOutcomeDialog() {
    val context = LocalContext.current
    val outcome by ProfileApkInstaller.lastOutcome.collectAsState()
    val current = outcome as? ProfileInstallOutcome.Refused ?: return
    // The installer's own refusal: the failure presenter's copy, plus the one way out this space has
    // for a single-file package (hand the copied APK to the system installer directly).
    val res = remember(context) { prismResolver(context) }
    val shown = remember(current) {
        presentFailure(
            Failure(FailureReason.InstallRejectedBySystem, "install.session", "refused installer=${current.installerLabel ?: "-"}"),
            res = res,
        )
    }
    AlertDialog(
        onDismissRequest = { ProfileApkInstaller.consumeOutcome() },
        title = { Text(shown.title) },
        text = {
            Text(listOfNotNull(shown.body, listOfNotNull(shown.attributionLabel, shown.codeLine(res)).joinToString(" · ")).joinToString("\n\n"))
        },
        confirmButton = {
            if (current.singleApk) {
                TextButton(onClick = {
                    ProfileApkInstaller.consumeOutcome()
                    ProfileApkInstaller.openRefusedWithSystemInstaller(context)
                }) { Text(stringResource(R.string.lz_pf_install_open_with_system)) }
            }
        },
        dismissButton = {
            TextButton(onClick = { ProfileApkInstaller.consumeOutcome() }) { Text(stringResource(R.string.fail_dismiss)) }
        },
    )
}

/** State container for PrismProfileEntryScreen. Resolved synchronously from profile-local APIs. */
internal data class ProfileEntryState(
    val isProfileOwner: Boolean,
    val versionName: String,
    val versionCode: Long,
)

internal fun loadProfileEntryState(context: Context): ProfileEntryState {
    val isProfileOwner = runCatching { DevicePolicies(context).isProfileOwner }.getOrDefault(false)
    val pkg = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    @Suppress("DEPRECATION")
    val versionCode = pkg?.let {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode else it.versionCode.toLong()
    } ?: 0L
    val versionName = pkg?.versionName ?: "?"
    return ProfileEntryState(
        isProfileOwner = isProfileOwner,
        versionName = versionName,
        versionCode = versionCode,
    )
}
