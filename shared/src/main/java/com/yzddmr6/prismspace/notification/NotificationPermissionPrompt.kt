package com.yzddmr6.prismspace.notification

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.yzddmr6.prismspace.analytics.DiagnosticLog

/**
 * The notification permission, asked only by the control that names it (foreground-conduct spec):
 * never when a page opens, never on an unrelated action. [enableRoute] says what that control's tap
 * does; null means notifications are on and the control is not shown.
 */
object NotificationPermissionPrompt {

    enum class EnableRoute {
        /** The system permission request can still be shown. */
        Request,
        /** The system will not show the request again (or there is none to show): the app's notification settings. */
        OpenSettings,
    }

    fun enableRoute(activity: Activity): EnableRoute? {
        val sdk = Build.VERSION.SDK_INT
        val permissionGranted = sdk < Build.VERSION_CODES.TIRAMISU ||
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return route(
            sdk = sdk,
            notificationsEnabled = NotificationManagerCompat.from(activity).areNotificationsEnabled(),
            permissionGranted = permissionGranted,
            asked = prefs(activity).getBoolean(KEY_ASKED, false),
            rationale = sdk >= Build.VERSION_CODES.TIRAMISU &&
                activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS),
        )
    }

    /**
     * Pure. Before the first request, or after one denial (the system then shows the rationale flag),
     * the request can be shown; after the second denial the system stays silent, so the tap opens settings.
     */
    internal fun route(sdk: Int, notificationsEnabled: Boolean, permissionGranted: Boolean, asked: Boolean, rationale: Boolean): EnableRoute? = when {
        notificationsEnabled -> null
        sdk >= Build.VERSION_CODES.TIRAMISU && !permissionGranted && (!asked || rationale) -> EnableRoute.Request
        else -> EnableRoute.OpenSettings
    }

    /** Recorded when the request is sent, so a later tap can tell "never asked" from "asked, silenced". */
    fun markRequested(context: Context) {
        prefs(context).edit().putBoolean(KEY_ASKED, true).apply()
        DiagnosticLog.i(TAG, "notification permission requested by its control")
    }

    /** This app's notification settings (its app-info page before Android 8). */
    fun settingsIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val PREFS = "notification_permission"
    private const val KEY_ASKED = "asked"
    private const val TAG = "Prism.Notification"
}
