package com.yzddmr6.prismspace.prism.compose.vm

import android.content.Context
import android.content.pm.LauncherApps
import android.os.UserHandle
import com.yzddmr6.prismspace.data.PrismAppInfo
import com.yzddmr6.prismspace.data.PrismAppListProvider
import com.yzddmr6.prismspace.util.Users.Companion.isParentProfile

/** One launchability verdict for rows, the action sheet, launch and shortcuts; never keyed on "is system". */
enum class AppLaunchability { Launchable, Paused, NoLauncherEntry }

/**
 * @param hasEnabledLauncherEntry whether the package has an enabled launcher activity in its own
 *        space; null when unknown (no fresh source covers a hidden package).
 */
fun resolveLaunchability(hasEnabledLauncherEntry: Boolean?, hidden: Boolean, suspended: Boolean): AppLaunchability = when {
    hasEnabledLauncherEntry == false -> AppLaunchability.NoLauncherEntry
    hidden || suspended -> AppLaunchability.Paused         // Entry true or unknown: offer resume, re-evaluate afterwards.
    // True or unknown: offer "open". Only a definite "no entry" hides it; an unknown fact is settled
    // by the launch itself, which reports a missing entry as its own failure.
    else -> AppLaunchability.Launchable
}

/**
 * Launcher-entry fact for one dual-space package. Visible packages are read from LauncherApps
 * now; a hidden package is invisible there, so the profile-side snapshot carried by the app list
 * page (enabled entries only, hidden packages included) is used instead.
 */
internal fun dualLauncherEntry(app: PrismAppInfo, visibleLauncherPackages: Set<String>?): Boolean? =
    dualLauncherEntry(app.context(), app.user, app.packageName, app.isHidden, dualEntryAction(app), visibleLauncherPackages)

/** The same fact from a package name alone (launcher shortcuts and the opener have no [PrismAppInfo]). */
internal fun dualLauncherEntry(
    context: Context,
    profile: UserHandle,
    pkg: String,
    hidden: Boolean,
    entryAction: String?,
    visibleLauncherPackages: Set<String>?,
): Boolean? {
    // An action entry (Settings without a launcher component on HyperOS) is an entry as well.
    if (entryAction != null) return true
    return when {
        !hidden && visibleLauncherPackages != null -> pkg in visibleLauncherPackages
        !hidden -> runCatching {
            context.getSystemService(LauncherApps::class.java)!!.getActivityList(pkg, profile).isNotEmpty()
        }.getOrNull()
        else -> PrismAppListProvider.getInstance(context).snapshotLauncherEntry(profile, pkg)
    }
}

/** Profile-side action entry of a dual-space package without a launcher activity, if any. */
internal fun dualEntryAction(app: PrismAppInfo): String? =
    if (app.user.isParentProfile()) null
    else PrismAppListProvider.getInstance(app.context()).snapshotEntryAction(app.user, app.packageName)
