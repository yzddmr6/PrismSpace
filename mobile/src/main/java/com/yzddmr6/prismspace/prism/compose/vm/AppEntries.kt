package com.yzddmr6.prismspace.prism.compose.vm

import android.content.Context
import android.content.Intent
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import com.yzddmr6.prismspace.prism.model.SettingsActionPlanner
import com.yzddmr6.prismspace.prism.model.ShizukuSettingsAction
import com.yzddmr6.prismspace.util.PrismLocale
import rikka.shizuku.Shizuku

/*
 * App-level entries that both a screen and a failure card's next step run. They belong to no view
 * model, so a failure card never has to create one (or keep one alive) to act.
 */

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val SHIZUKU_PERMISSION_REQUEST = 1601
private const val SHIZUKU_NAME = "Shizuku"
private const val TAG = "Prism.AppEntries"

/**
 * The Shizuku entry: not running → its manager app; running but not authorized → the permission
 * request. Returns the step taken; [ShizukuSettingsAction.Refresh] (already authorized) does nothing here.
 * Failures to open either are reported through the failure carrier.
 */
fun openShizukuEntry(context: Context): ShizukuSettingsAction {
    val action = SettingsActionPlanner.shizukuAction(ShizukuUtil.isAvailable(), ShizukuUtil.isAuthorized())
    when (action) {
        ShizukuSettingsAction.OpenManager -> {
            val intent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            if (intent == null) {
                FailureCenter.report(context, Failure(FailureReason.ExternalAppUnavailable, "settings.open_shizuku", "not installed"), subject = SHIZUKU_NAME)
            } else try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: android.content.ActivityNotFoundException) {
                FailureCenter.report(context, Failure(FailureReason.ExternalAppUnavailable, "settings.open_shizuku", e.failureDetail()), subject = SHIZUKU_NAME)
            }
        }
        ShizukuSettingsAction.RequestPermission -> try {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST)
            AppFeedbackBus.emit(ActionFeedback(PrismLocale.wrap(context).getString(R.string.lz_setvm_shizuku_permission_requested), isError = false))
        } catch (e: RuntimeException) {
            // The request itself did not reach Shizuku's service.
            FailureCenter.report(context, Failure(FailureReason.ShizukuNoResponse, "settings.request_shizuku_permission", e.failureDetail()))
        }
        ShizukuSettingsAction.Refresh -> Unit
    }
    return action
}

/**
 * The diagnostics report through the system share sheet; null when it opened, else the failure for
 * the caller to report (with a retry it owns).
 */
suspend fun shareDiagnostics(context: Context): Failure? {
    val res = PrismLocale.wrap(context)
    AppFeedbackBus.emit(ActionFeedback(res.getString(R.string.lz_setvm_sharing_report), isError = false))
    return try {
        val subject = res.getString(R.string.lz_setvm_report_subject)
        val (fileName, intent) = DiagnosticsExporter.buildShare(
            context,
            subject = subject,
            attachedText = { name -> res.getString(R.string.lz_setvm_report_attached, name) },
        )
        DiagnosticsExporter.launchShare(context, subject, intent)
        DiagnosticLog.i(TAG, "diagnostic export share sheet opened file=$fileName")
        null
    } catch (e: Exception) {
        Failure(FailureReason.DiagnosticsUnavailable, "diagnostics.export", e.failureDetail())
    }
}
