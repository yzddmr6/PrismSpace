package com.yzddmr6.prismspace.prism.transfer

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.UserHandle
import com.yzddmr6.prismspace.data.helper.installed
import com.yzddmr6.prismspace.prism.service.TransferDirection
import com.yzddmr6.prismspace.space.SpaceIdentity
import com.yzddmr6.prismspace.util.Users

/**
 * The state of one APK-suite transfer read from the system (call off the main thread). The suite was
 * sent to install in the dual space; from the main space that space may be gone, from either side
 * the package may already be installed there. Anything unreadable stays [ApkSuiteState.Pending], so
 * the install entry is never taken away on a guess.
 */
internal fun apkSuiteState(context: Context, record: TransferLedgerRecord, currentIsParent: Boolean): ApkSuiteState {
    val pkg = record.packageName?.takeIf { it.isNotBlank() } ?: return ApkSuiteState.Pending
    if (record.direction == TransferDirection.ToMain) return ApkSuiteState.Pending
    return if (currentIsParent) {
        val profile = runCatching { Users.profile }.getOrNull() ?: return ApkSuiteState.SpaceGone
        // The suite was sent to one particular dual space: never offer to install it into another one.
        val recorded = record.spaceSerial ?: return ApkSuiteState.TargetUnknown
        val current = SpaceIdentity.serialOf(context, profile) ?: return ApkSuiteState.TargetUnknown
        if (!SpaceIdentity.matches(recorded, current)) return ApkSuiteState.SpaceGone
        installedIn(context, pkg, profile)
    } else {
        try {
            @Suppress("DEPRECATION")
            if (context.packageManager.getApplicationInfo(pkg, 0).installed) ApkSuiteState.Installed else ApkSuiteState.Pending
        } catch (_: PackageManager.NameNotFoundException) { ApkSuiteState.Pending }
        catch (_: RuntimeException) { ApkSuiteState.Pending }
    }
}

private fun installedIn(context: Context, pkg: String, profile: UserHandle): ApkSuiteState = try {
    val info = context.getSystemService(LauncherApps::class.java)!!
        .getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES, profile)
    if (info.installed) ApkSuiteState.Installed else ApkSuiteState.Pending
} catch (_: PackageManager.NameNotFoundException) { ApkSuiteState.Pending }
catch (_: RuntimeException) { ApkSuiteState.Pending }
