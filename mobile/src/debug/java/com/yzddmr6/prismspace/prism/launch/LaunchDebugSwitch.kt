package com.yzddmr6.prismspace.prism.launch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.yzddmr6.prismspace.analytics.DiagnosticLog

/**
 * Debug builds only (release has a constant-false twin in src/release): forces the direct launch route
 * to fail as if the system refused it, so the profile-side and privileged routes can be verified on a
 * device where LauncherApps works. Toggled from adb (the receiver requires DUMP, which only the shell holds):
 *
 *   adb shell am broadcast --user 0 -n com.yzddmr6.prismspace/com.yzddmr6.prismspace.prism.launch.LaunchDebugSwitchReceiver --ez force true
 *   adb shell am broadcast --user 0 -n com.yzddmr6.prismspace/com.yzddmr6.prismspace.prism.launch.LaunchDebugSwitchReceiver --ez force false
 */
internal object LaunchDebugSwitch {
    fun forcesDirectFailure(context: Context): Boolean = prefs(context).getBoolean(KEY_FORCE, false)

    internal fun set(context: Context, force: Boolean) {
        prefs(context).edit().putBoolean(KEY_FORCE, force).apply()
        DiagnosticLog.i(TAG, "debug force_direct_launch_failure=$force")
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val PREFS = "debug_launch_switch"
    private const val KEY_FORCE = "force_direct_failure"
    private const val TAG = "Prism.AppOpen"
}

class LaunchDebugSwitchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val force = intent.getBooleanExtra(EXTRA_FORCE, false)
        LaunchDebugSwitch.set(context, force)
        resultData = "force_direct_failure=$force"
    }

    private companion object {
        const val EXTRA_FORCE = "force"
    }
}
