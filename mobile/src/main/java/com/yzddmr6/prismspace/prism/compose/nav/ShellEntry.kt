package com.yzddmr6.prismspace.prism.compose.nav

import android.content.Context
import android.content.Intent
import com.yzddmr6.prismspace.MainActivity
import com.yzddmr6.prismspace.analytics.DiagnosticLog

/** Intent extra: the shell opens on the Settings tab (its space section) — navigation only, never a confirmation. */
const val EXTRA_SHELL_OPEN_SETTINGS = "com.yzddmr6.prismspace.extra.OPEN_SETTINGS"

/**
 * Brings the main shell to the front. [openSettings] makes the shell itself request the Settings tab
 * once it runs, so the request is born in the session that shows it (an existing shell receives it
 * through onNewIntent). False when the shell could not be started from [context].
 */
fun startShell(context: Context, openSettings: Boolean): Boolean = try {
    val intent = if (openSettings) Intent(context, MainActivity::class.java)
        .putExtra(EXTRA_SHELL_OPEN_SETTINGS, true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    else (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent(context, MainActivity::class.java))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    context.startActivity(intent)
    true
} catch (e: RuntimeException) {
    DiagnosticLog.w("Prism.Shell", "shell start failed: ${e.javaClass.simpleName}")
    false
}

/** Called by the shell for its own launch intent (creation without saved state, or onNewIntent). */
fun consumeShellIntent(intent: Intent?) {
    if (intent?.getBooleanExtra(EXTRA_SHELL_OPEN_SETTINGS, false) != true) return
    intent.removeExtra(EXTRA_SHELL_OPEN_SETTINGS)
    AppLaunchSignals.signalOpenRunMode()
}
