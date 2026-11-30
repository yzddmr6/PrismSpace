package com.yzddmr6.prismspace.prism.compose.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yzddmr6.prismspace.prism.compose.component.AboutSheet
import com.yzddmr6.prismspace.prism.compose.nav.AppLaunchSignals
import com.yzddmr6.prismspace.prism.compose.component.ActionRow
import com.yzddmr6.prismspace.prism.compose.component.DeleteFinalSheet
import com.yzddmr6.prismspace.prism.compose.component.DeleteWarningSheet
import com.yzddmr6.prismspace.prism.compose.component.GroupCard
import com.yzddmr6.prismspace.prism.compose.component.NotificationStatusRow
import com.yzddmr6.prismspace.prism.compose.component.ModeGuideSheet
import com.yzddmr6.prismspace.prism.compose.component.NavRow
import com.yzddmr6.prismspace.prism.compose.component.PrismIcons
import com.yzddmr6.prismspace.prism.compose.component.PrismTextButton
import com.yzddmr6.prismspace.prism.compose.component.DeleteInSpaceSheet
import com.yzddmr6.prismspace.prism.compose.component.StatusRow
import com.yzddmr6.prismspace.prism.compose.space.DeletionPlan
import com.yzddmr6.prismspace.prism.compose.space.DeletionRoute
import com.yzddmr6.prismspace.prism.compose.space.SpaceAction
import com.yzddmr6.prismspace.prism.compose.space.SpaceActionRunner
import com.yzddmr6.prismspace.prism.compose.space.SpaceCategory
import com.yzddmr6.prismspace.prism.compose.space.SpaceLifecycleSignals
import com.yzddmr6.prismspace.prism.compose.space.deletesOnConfirm
import com.yzddmr6.prismspace.prism.compose.component.SwitchRow
import com.yzddmr6.prismspace.prism.compose.component.UpdateAvailableDialog
import com.yzddmr6.prismspace.prism.compose.theme.PrismSpacing
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.vm.ActionFeedback
import com.yzddmr6.prismspace.prism.compose.vm.AppFeedbackBus
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.prism.compose.vm.prismModeLabelRes
import com.yzddmr6.prismspace.prism.compose.vm.SettingsViewModel
import com.yzddmr6.prismspace.prism.compose.vm.spaceActionLabelRes
import com.yzddmr6.prismspace.prism.compose.vm.spaceDisabledReasonRes
import com.yzddmr6.prismspace.prism.compose.vm.suspendSwitchPresentation
import com.yzddmr6.prismspace.util.Activities
import com.yzddmr6.prismspace.util.PrismLocale

// ---------------------------------------------------------------------------
// SettingsScreen: run mode, space controls, diagnostics, update, language and about.
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen() {
    val vm: SettingsViewModel = viewModel()
    val uiState by vm.uiState.collectAsState()
    val context = LocalContext.current

    val runningAction by SpaceActionRunner.running.collectAsState()

    LaunchedEffect(Unit) { vm.refreshCapabilities() }
    LaunchedEffect(Unit) {
        // "Delete and create again" from Home or a failure card: the plan is built here, before any confirmation.
        SpaceLifecycleSignals.deletionRequests.collect { vm.requestDeletion(it.userId, it.recreateAfter) }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            // Back in front: capabilities are re-checked and the state source asked to invalidate once.
            if (event == Lifecycle.Event.ON_RESUME) vm.refreshCapabilities()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            // A confirmation left by leaving the screen is cancelled, never shown again unrequested.
            vm.dismissDeletion()
        }
    }

    // Sheet visibility state
    var showModeSheet by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { AppLaunchSignals.openModeSheet.collect { showModeSheet = true } }
    var showSpaceDetails by remember { mutableStateOf(false) }
    var showAboutSheet by remember { mutableStateOf(false) }
    var showLangDialog by remember { mutableStateOf(false) }

    if (showSpaceDetails) AlertDialog(
        onDismissRequest = { showSpaceDetails = false },
        title = { Text(stringResource(R.string.lz_shell_space_details)) },
        text = { Text(uiState?.cloneCount?.let { stringResource(R.string.lz_shell_space_details_summary, it) }
            ?: stringResource(R.string.lz_shell_space_details_summary_uncounted)) },
        confirmButton = { PrismTextButton(onClick = { showSpaceDetails = false }) { Text(stringResource(android.R.string.ok)) } },
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.lz_set_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = PrismSpacing.Lg, vertical = PrismSpacing.Sm),
            verticalArrangement = Arrangement.spacedBy(PrismSpacing.Md),
        ) {
            val state = uiState

            // ── 双开空间 ─────────────────────────────────────────────────
            // modeLabel derives from selectedMode, not transient capability detection.
            GroupCard(title = stringResource(R.string.lz_set_group_space)) {
                if (state == null) {
                    ActionRow(
                        title = stringResource(R.string.lz_home_loading),
                        leadingIcon = PrismIcons.Shield,
                        enabled = false,
                        onClick = {},
                    )
                } else {
                    // 我的双开空间：状态 + 主动作（与首页主按钮同一张表），健康时查看空间信息。
                    val running = runningAction != null
                    ActionRow(
                        title = state.spaceActionTitle,
                        summary = if (running) stringResource(R.string.lz_set_action_running) else state.spaceActionSummary,
                        leadingIcon = PrismIcons.Wrench,
                        enabled = state.spaceActionEnabled && !running,
                        onClick = {
                            if (state.spaceAction == SpaceAction.None) showSpaceDetails = true
                            else vm.runPrimaryAction(Activities.findActivityFrom(context) ?: context)
                        },
                    )
                    if (state.spaceUsability != com.yzddmr6.prismspace.prism.compose.space.SpaceUsability.NotProvisioned) {
                        // Entries that need the dual space: disabled with the state's reason; the way
                        // out is the state's primary action (the row above, and inline on 系统应用).
                        val disabledReason = spaceDisabledReasonRes(state.spaceUsability)
                        val primaryLabel = spaceActionLabelRes(state.spaceAction)
                        val switch = suspendSwitchPresentation(state.spaceFreezeState, state.spaceUsability)
                        SwitchRow(
                            title = stringResource(R.string.lz_set_suspend_title),
                            summary = stringResource(switch.summaryRes),
                            leadingIcon = PrismIcons.Snow,
                            checked = state.spaceSuspended,
                            enabled = switch.enabled,
                            onCheckedChange = { vm.suspendSpace(it) },
                        )
                        if (disabledReason == null) NavRow(
                            title = stringResource(R.string.lz_system_apps_title),
                            summary = stringResource(R.string.lz_set_system_apps_summary),
                            leadingIcon = PrismIcons.Droid,
                            onClick = { AppLaunchSignals.signalOpenSpaceSystemApps() },
                        ) else ActionRow(
                            title = stringResource(R.string.lz_system_apps_title),
                            summary = stringResource(disabledReason),
                            leadingIcon = PrismIcons.Droid,
                            enabled = false,
                            trailing = primaryLabel?.let { label ->
                                {
                                    PrismTextButton(
                                        onClick = { vm.runPrimaryAction(Activities.findActivityFrom(context) ?: context) },
                                        enabled = !running,
                                    ) { Text(stringResource(label)) }
                                }
                            },
                            onClick = {},
                        )
                    }
                    // 遗留空间（可按删除阶梯清理）与其它空间（只读，不提供删除）。
                    state.otherSpaces.forEach { row ->
                        if (row.cleanable) ActionRow(
                            title = row.title,
                            summary = row.summary,
                            leadingIcon = PrismIcons.Alert,
                            enabled = !state.deleting,
                            trailing = {
                                PrismTextButton(onClick = { vm.requestDeletion(row.userId) }, enabled = !state.deleting) {
                                    Text(stringResource(R.string.lz_set_cleanup))
                                }
                            },
                            onClick = { vm.requestDeletion(row.userId) },
                        ) else StatusRow(
                            title = row.title,
                            summary = row.summary,
                            leadingIcon = if (row.category == SpaceCategory.Leftover) PrismIcons.Alert else PrismIcons.Info,
                        )
                    }
                    // 清点只由用户触发；普通模式说明需要什么。
                    if (state.inventoryOffered) ActionRow(
                        title = stringResource(R.string.lz_set_inventory_title),
                        summary = if (state.inventoryRunning) stringResource(R.string.lz_set_inventory_running)
                            else stringResource(R.string.lz_set_inventory_summary, stringResource(prismModeLabelRes(state.selectedMode))),
                        leadingIcon = PrismIcons.Refresh,
                        enabled = !state.inventoryRunning,
                        onClick = { vm.checkAllSpaces() },
                    ) else StatusRow(
                        title = stringResource(R.string.lz_set_inventory_title),
                        summary = stringResource(R.string.lz_set_inventory_normal_hint),
                        leadingIcon = PrismIcons.Info,
                    )
                }
            }

            // ── 权限模式：当前方式 + 实时能力（每次添加不再询问） ──────────────
            GroupCard(title = stringResource(R.string.lz_set_group_clone_method)) {
                // Single label source avoids Home/Settings drift.
                val modeLabel = stringResource(prismModeLabelRes(uiState?.selectedMode ?: PrismMode.Normal))
                NavRow(
                    title = if (uiState?.selectedMode == PrismMode.Normal || uiState == null)
                        stringResource(R.string.lz_app_method_filesync_title) else modeLabel,
                    summary = if (uiState?.selectedMode == PrismMode.Normal || uiState == null)
                        stringResource(R.string.lz_app_method_filesync_summary) else stringResource(R.string.lz_shell_enhanced_method),
                    leadingIcon = PrismIcons.Key,
                    onClick = { showModeSheet = true },
                )
            }

            // ── 通用 ────────────────────────────────────────────────────
            GroupCard(title = stringResource(R.string.lz_set_group_general)) {
                // Shown only while notifications are off; asks only when tapped.
                NotificationStatusRow()
                val curLang = PrismLocale.getStored(context)
                val langLabel = when (curLang) {
                    PrismLocale.ZH -> stringResource(R.string.prism_language_zh)
                    PrismLocale.ZH_TW -> stringResource(R.string.prism_language_zh_tw)
                    PrismLocale.EN -> stringResource(R.string.prism_language_en)
                    else -> stringResource(R.string.prism_language_system)
                }
                NavRow(
                    title = stringResource(R.string.prism_settings_language),
                    summary = langLabel,
                    leadingIcon = Icons.Outlined.Language,
                    onClick = { showLangDialog = true },
                )
                // GitHub Releases update check.
                ActionRow(
                    title = stringResource(R.string.lz_set_check_update_title),
                    summary = stringResource(R.string.lz_shell_current_version, context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""),
                    leadingIcon = PrismIcons.Refresh,
                    onClick = { vm.checkForUpdate() },
                )
            }

            // ── 支持 ────────────────────────────────────────────────────
            GroupCard(title = stringResource(R.string.lz_set_group_support)) {
                // Diagnostic log export.
                ActionRow(
                    title = stringResource(R.string.lz_set_export_logs_title),
                    summary = stringResource(R.string.lz_set_export_logs_summary),
                    leadingIcon = Icons.Outlined.IosShare,
                    onClick = { vm.exportLogs(context) },
                )
                // Feedback and discussion.
                val feedbackAccount = stringResource(R.string.lz_set_feedback_account)
                val feedbackCopied = stringResource(R.string.lz_set_feedback_copied)
                val copyFeedbackAccount = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(feedbackAccount, feedbackAccount))
                    AppFeedbackBus.emit(ActionFeedback(feedbackCopied, isError = false))
                }
                ActionRow(
                    title = stringResource(R.string.lz_set_feedback_title),
                    summary = stringResource(R.string.lz_set_feedback_summary, feedbackAccount),
                    leadingIcon = PrismIcons.Info,
                    trailing = {
                        PrismTextButton(onClick = copyFeedbackAccount) {
                            Text(stringResource(R.string.lz_set_feedback_copy))
                        }
                    },
                    onClick = copyFeedbackAccount,
                )
                NavRow(
                    title = stringResource(R.string.lz_set_about_title),
                    summary = stringResource(R.string.lz_set_about_summary),
                    leadingIcon = PrismIcons.Info,
                    onClick = { showAboutSheet = true },
                )
            }

            // ── 危险区：删除路线在确认之前已定，文案与路线一致 ─────────────────────
            val deletion = state?.primaryDeletion
            if (deletion is DeletionPlan.Use) {
                GroupCard(title = stringResource(R.string.lz_set_group_danger)) {
                    ActionRow(
                        title = stringResource(R.string.lz_set_delete_space_title),
                        summary = stringResource(when {
                            state.deleting -> R.string.lz_set_deleting
                            deletion.deletesOnConfirm -> R.string.lz_set_delete_space_summary
                            deletion.route == DeletionRoute.InsideSpace -> R.string.lz_set_delete_space_summary_inside
                            else -> R.string.lz_set_delete_space_summary_system
                        }),
                        leadingIcon = PrismIcons.Trash,
                        danger = true,
                        enabled = !state.deleting,
                        onClick = { vm.requestDeletion(userId = null) },
                    )
                }
            }
        }
    }

    // ── Mode guide sheet ────────────────────────────────────────────────────
    if (showModeSheet) {
        // The selection is read from its one source (the persisted choice), never from a facts snapshot.
        val selectedMode by vm.selectedMode.collectAsState()
        ModeGuideSheet(
            currentMode = selectedMode,
            shizukuUnavailable = uiState?.shizukuAdbMode?.unavailable,
            rootUnavailable = uiState?.rootMode?.unavailable,
            onDismiss = { showModeSheet = false },
            onSetNormal = { vm.setNormalMode() },
            onCheckShizuku = { vm.checkShizuku() },
            onRequestRoot = { vm.requestRoot() },
        )
    }

    // ── About sheet ─────────────────────────────────────────────────────────
    if (showAboutSheet) {
        val versionText = remember(context) {
            try {
                val pi = context.packageManager.getPackageInfo(context.packageName, 0)
                val vc = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
                "v${pi.versionName ?: "?"} ($vc)"
            } catch (_: Exception) { "v?" }
        }
        AboutSheet(
            versionText = versionText,
            packageName = context.packageName,
            onDismiss = { showAboutSheet = false },
        )
    }

    // Deletion: the route was planned before this point. Routes that delete on confirmation get the
    // two-step destructive confirmation; "delete inside the dual space" is presented directly.
    val prompt = uiState?.deletionPrompt
    val deleteFinalStep = uiState?.deleteFinalStep == true
    if (prompt != null && !deleteFinalStep) when (prompt.route) {
        DeletionRoute.BridgeSelf, DeletionRoute.Privileged -> DeleteWarningSheet(
            cloneCount = uiState?.cloneCount,
            message = if (prompt.target.category == SpaceCategory.Mine) null
                else stringResource(R.string.lz_delete_leftover_warning, prompt.target.userId),
            onContinue = { vm.continueDeletion() },
            onDismiss = { vm.dismissDeletion() },
        )
        DeletionRoute.InsideSpace -> DeleteInSpaceSheet(
            onOpen = { vm.openDeletionInSpace() },
            onDismiss = { vm.dismissDeletion() },
        )
        DeletionRoute.SystemSettings -> Unit
    }
    if (prompt != null && deleteFinalStep) {
        DeleteFinalSheet(
            onConfirm = { vm.deleteDualSpace(Activities.findActivityFrom(context)) },
            onDismiss = { vm.dismissDeletion() },
        )
    }

    // ── Language picker ───────────────────────────────────────────────────────
    if (showLangDialog) {
        val current = PrismLocale.getStored(context)
        val options = listOf(
            PrismLocale.SYSTEM to stringResource(R.string.prism_language_system),
            PrismLocale.ZH to stringResource(R.string.prism_language_zh),
            PrismLocale.ZH_TW to stringResource(R.string.prism_language_zh_tw),
            PrismLocale.EN to stringResource(R.string.prism_language_en),
        )
        AlertDialog(
            onDismissRequest = { showLangDialog = false },
            title = { Text(stringResource(R.string.prism_settings_language)) },
            text = {
                Column {
                    options.forEach { (tag, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showLangDialog = false
                                    if (tag != current) {
                                        PrismLocale.setStored(context, tag)
                                        (context as? android.app.Activity)?.recreate()
                                    }
                                }
                                .padding(vertical = PrismSpacing.Md),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = tag == current, onClick = null)
                            Spacer(Modifier.width(PrismSpacing.Md))
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { PrismTextButton(onClick = { showLangDialog = false }) { Text(stringResource(R.string.lz_set_cancel)) } },
        )
    }

    // ── update-available dialog ───────────────────────────────────────────────
    uiState?.updateInfo?.let { info ->
        UpdateAvailableDialog(info = info, context = context, onDismiss = { vm.dismissUpdate() })
    }

}
