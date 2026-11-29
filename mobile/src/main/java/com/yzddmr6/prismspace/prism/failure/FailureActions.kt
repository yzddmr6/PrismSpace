package com.yzddmr6.prismspace.prism.failure

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.nav.AppLaunchSignals
import com.yzddmr6.prismspace.prism.compose.vm.SettingsViewModel
import com.yzddmr6.prismspace.prism.compose.vm.prismResolver
import com.yzddmr6.prismspace.prism.service.FileBridgeService
import com.yzddmr6.prismspace.prism.service.FileTransferResult
import com.yzddmr6.prismspace.setup.PrismSetup

/** Where a failure carrier lives; it decides which next steps can be run from there. */
enum class FailureHostKind {
    /** The main-space app shell: every space flow and the Settings tab are reachable. */
    MainShell,
    /** A main-space screen outside the app shell (share receiver): no tab navigation. */
    MainStandalone,
    /** PrismSpace inside the dual space. */
    DualSpace,
}

/**
 * The dispatch table of a failure's next step onto the flows that already exist: space repair /
 * resume / unlock / reconnect / create (the Settings repair entry), diagnostics export, the Shizuku
 * entry, the system removal prompt, the run-mode row, the install entry and the unknown-sources
 * setting. An action with no handler on this host returns null and is not offered as a button.
 */
fun failureDispatch(activity: Activity, host: FailureHostKind): (PendingFailure, FailureAction) -> (() -> Unit)? = { _, action ->
    fun settings() = (activity as? ComponentActivity)?.let { ViewModelProvider(it)[SettingsViewModel::class.java] }
    val main = host != FailureHostKind.DualSpace
    when (action) {
        FailureAction.None, FailureAction.Retry, FailureAction.UnfreezeApp -> null
        FailureAction.ExportDiagnostics -> if (main) settings()?.let { vm -> { vm.exportLogs(activity) } } else null
        FailureAction.CreateSpace, FailureAction.ReconnectSpace, FailureAction.RepairSpace ->
            if (main) settings()?.let { vm -> { vm.repairSpace(activity) } } else null
        FailureAction.ResumeSpace, FailureAction.UnlockSpace ->
            if (main) settings()?.let { vm -> { vm.repairSpace(activity, activationOnly = true) } } else null
        FailureAction.OpenShizuku -> if (main) settings()?.let { vm -> { vm.handleShizukuAction() } } else null
        FailureAction.OpenSpaceSettings, FailureAction.ChangeCloneMode, FailureAction.OpenRootManagerHint ->
            if (host == FailureHostKind.MainShell) ({ AppLaunchSignals.signalOpenRunMode() }) else null
        FailureAction.OpenSystemProfileSettings -> ({ PrismSetup.promptManualRemoval(activity) })
        FailureAction.OpenInstallEntry -> if (main) ({ openInstallEntry(activity) }) else null
        FailureAction.AllowUnknownSources -> ({ openUnknownSourcesSettings(activity) })
    }
}

/** What a host without a handler tells the user about a step done elsewhere. */
fun failureHint(context: Context, host: FailureHostKind): (FailureAction) -> String? = { action ->
    if (host == FailureHostKind.DualSpace && action == FailureAction.ExportDiagnostics)
        prismResolver(context)(R.string.fail_export_in_main_hint, emptyArray())
    else null
}

/** Opens the dual-space install entry; an entry that cannot be reached goes to the failure carrier. */
fun openInstallEntry(activity: Activity) {
    val result = FileBridgeService().openProfileInstallEntry(activity)
    if (result is FileTransferResult.Failed) FailureCenter.report(activity, result.failure)
}

/** The system "install unknown apps" page for PrismSpace in the current user. */
fun openUnknownSourcesSettings(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (e: RuntimeException) {
        FailureCenter.report(context, Failure(FailureReason.Unexpected, "settings.open_unknown_sources", e.failureDetail()))
    }
}

/** The host kind of the screen [activity] shows. */
fun failureHostKind(activity: Activity): FailureHostKind = when {
    !runCatching { com.yzddmr6.prismspace.util.Users.isParentProfile() }.getOrDefault(true) -> FailureHostKind.DualSpace
    activity is com.yzddmr6.prismspace.MainActivity -> FailureHostKind.MainShell
    else -> FailureHostKind.MainStandalone
}
