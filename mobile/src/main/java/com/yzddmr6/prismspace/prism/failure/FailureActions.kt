package com.yzddmr6.prismspace.prism.failure

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.nav.AppLaunchSignals
import com.yzddmr6.prismspace.prism.compose.nav.startShell
import com.yzddmr6.prismspace.prism.compose.vm.openShizukuEntry
import com.yzddmr6.prismspace.prism.compose.vm.shareDiagnostics
import com.yzddmr6.prismspace.prism.compose.vm.prismResolver
import com.yzddmr6.prismspace.prism.compose.space.SpaceActionRunner
import com.yzddmr6.prismspace.prism.compose.space.SpaceLifecycleSignals
import com.yzddmr6.prismspace.prism.compose.space.systemProfileSettingsIntent
import com.yzddmr6.prismspace.prism.service.FileBridgeService
import com.yzddmr6.prismspace.prism.service.FileTransferResult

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
 * The dispatch table of a failure's next step onto the flows that already exist: the space's primary
 * action (resume / unlock / reconnect / continue / create, one executor), the deletion plan, the
 * Settings space section, diagnostics export, the Shizuku entry, the system work-profile settings,
 * the run-mode row, the install entry and the unknown-sources setting. An action with no handler
 * on this host returns null and is not offered as a button.
 */
fun failureDispatch(activity: Activity, host: FailureHostKind): (PendingFailure, FailureAction) -> (() -> Unit)? = { _, action ->
    // App-level entries on the host's own lifecycle: a card never creates or keeps a screen's view model.
    val scope = (activity as? LifecycleOwner)?.lifecycleScope
    val main = host != FailureHostKind.DualSpace
    when (action) {
        FailureAction.None, FailureAction.Retry, FailureAction.UnfreezeApp -> null
        FailureAction.ExportDiagnostics -> if (main && scope != null) ({
            scope.launch { shareDiagnostics(activity)?.let { FailureCenter.report(activity, it) } }
        }) else null
        // The space's own next step: the primary action of its fresh state (one executor).
        FailureAction.CreateSpace, FailureAction.ReconnectSpace, FailureAction.RepairSpace,
        FailureAction.ResumeSpace, FailureAction.UnlockSpace ->
            if (main) ({ SpaceActionRunner.run(activity, requested = null) }) else null
        FailureAction.DeleteSpace -> if (host == FailureHostKind.MainShell) ({
            SpaceLifecycleSignals.requestDeletion(userId = null, recreateAfter = false)
            AppLaunchSignals.signalOpenRunMode()
        }) else null
        FailureAction.OpenShizuku -> if (main) ({ openShizukuEntry(activity); Unit }) else null
        // The Settings tab opens on its space section; from a standalone screen, back into the app shell
        // first, which asks for the tab in its own session.
        FailureAction.OpenSpaceSettings -> when (host) {
            FailureHostKind.MainShell -> ({ AppLaunchSignals.signalOpenRunMode(); Unit })
            FailureHostKind.MainStandalone -> ({
                if (startShell(activity, openSettings = true)) activity.finish()
            })
            FailureHostKind.DualSpace -> null
        }
        // The button names the mode sheet, so it opens the mode sheet (not only the Settings tab).
        FailureAction.ChangeCloneMode, FailureAction.OpenRootManagerHint ->
            if (host == FailureHostKind.MainShell) ({ AppLaunchSignals.signalOpenModeSheet() }) else null
        FailureAction.OpenSystemProfileSettings -> systemProfileSettingsIntent(activity)?.let { intent -> { openSystemSettingsScreen(activity, intent) } }
        FailureAction.OpenInstallEntry -> if (main) ({ openInstallEntry(activity) }) else null
        FailureAction.AllowUnknownSources -> ({ openUnknownSourcesSettings(activity) })
        FailureAction.OpenAppDetails -> ({ openSystemSettingsScreen(activity, appDetailsIntent(activity)) })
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

/**
 * Opens a web page in the user's browser; a phone where no app can open it gets the failure
 * presenter instead of nothing.
 */
fun openWebPage(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: RuntimeException) {
        FailureCenter.report(
            context,
            Failure(FailureReason.ExternalAppUnavailable, "external.open_url", e.failureDetail()),
            subject = prismResolver(context)(R.string.fail_subject_browser, emptyArray()),
        )
    }
}

/** Opens a system settings screen; when it cannot be started the failure presenter says so. */
fun openSystemSettingsScreen(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (e: RuntimeException) {
        FailureCenter.report(context, Failure(FailureReason.Unexpected, "settings.open_system_profile_settings", e.failureDetail()))
    }
}

/** PrismSpace's own app-info page in the current user. */
fun appDetailsIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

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
