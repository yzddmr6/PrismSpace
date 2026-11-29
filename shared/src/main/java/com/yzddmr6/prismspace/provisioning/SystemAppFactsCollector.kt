package com.yzddmr6.prismspace.provisioning

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PackageManager.MATCH_DIRECT_BOOT_AWARE
import android.content.pm.PackageManager.MATCH_DIRECT_BOOT_UNAWARE
import android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS
import android.content.pm.PackageManager.MATCH_SYSTEM_ONLY
import android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES
import android.view.inputmethod.InputMethodManager
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.util.ProfileUser

/** Everything the policy needs to know about the platform, collected once per pass. */
data class SystemAppFacts(
    val facts: List<PackageFact>,
    val critical: Set<String>,
    /** System input method packages; null when the input method list could not be read. */
    val exempt: Set<String>?,
    /** Packages with an *enabled* launcher entry (launchability scope, hidden packages included). */
    val enabledLauncherPackages: Set<String>,
    /**
     * Packages without an enabled launcher entry whose UI is still reachable through a well-known
     * system action inside this profile (pkg → action). HyperOS ships Settings in a fresh work
     * profile without a launcher component while ACTION_SETTINGS still resolves to it.
     */
    val entryActions: Map<String, String> = emptyMap(),
)

/** Well-known actions that open an app's main UI when it has no launcher entry. */
val SYSTEM_ENTRY_ACTIONS: List<String> = listOf(android.provider.Settings.ACTION_SETTINGS)

/**
 * Profile-side fact collection (design §3). The policy scope of "has a launcher entry" includes
 * disabled components like AOSP provisioning; the launchability scope does not, so an app that
 * disables its own entry reads as not openable.
 */
@ProfileUser object SystemAppFactsCollector {

    /** @param extraPackages non-enumerated packages to classify too (defaults and overrides). */
    @SuppressLint("QueryPermissionsNeeded", "WrongConstant")
    fun collect(context: Context, extraPackages: Set<String>): SystemAppFacts {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // 1. Explicit system query: some HyperOS builds omit system packages from the general one.
        //    MATCH_UNINSTALLED_PACKAGES keeps hidden packages in the result.
        val system = pm.getInstalledApplications(MATCH_UNINSTALLED_PACKAGES or MATCH_DISABLED_COMPONENTS or MATCH_SYSTEM_ONLY)
            .associateBy { it.packageName }
        // 2. Policy scope launcher set: disabled entries count, OEMs may enable them at runtime.
        val policyLauncher = pm.queryIntentActivities(launcher, MATCH_UNINSTALLED_PACKAGES or MATCH_DISABLED_COMPONENTS
                or MATCH_DIRECT_BOOT_AWARE or MATCH_DIRECT_BOOT_UNAWARE)
            .mapNotNullTo(HashSet()) { it.activityInfo?.packageName }
        // 3. Launchability scope: enabled entries only.
        val enabledLauncher = pm.queryIntentActivities(launcher, MATCH_UNINSTALLED_PACKAGES)
            .mapNotNullTo(HashSet()) { it.activityInfo?.packageName }
        val facts = ArrayList<PackageFact>(system.size + extraPackages.size)
        system.values.forEach { facts += it.toFact(policyLauncher) }
        extraPackages.filterNot(system::containsKey).forEach { pkg ->
            val info = try {
                @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, MATCH_UNINSTALLED_PACKAGES)
            } catch (e: PackageManager.NameNotFoundException) { null }
            if (info != null) facts += info.toFact(policyLauncher)
        }
        // 4. System input methods are exempt, same scope as the retired AOSP-derived task. An
        //    unreadable list is unknown (null), never "no input methods": that would hide the keyboard.
        val exempt = runCatching {
            context.getSystemService(InputMethodManager::class.java)!!.inputMethodList
                .filter { it.serviceInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
                .mapTo(HashSet()) { it.packageName }
        }.onFailure { DiagnosticLog.w(TAG, "input method list unavailable; nothing is hidden this pass", it) }.getOrNull()
        val critical = SystemAppsManager.detectCriticalSystemPackages(pm)
        return SystemAppFacts(
            facts = facts,
            critical = critical,
            exempt = exempt,
            enabledLauncherPackages = enabledLauncher,
            entryActions = collectEntryActions(pm, enabledLauncher, critical),
        )
    }

    /**
     * Action entries for packages without an enabled launcher entry. An unqualified query is not
     * enough: a managed profile's Settings registers a skip-current-profile filter that forwards
     * ACTION_SETTINGS to the parent, which hides its own handler. Package-qualified queries bypass
     * cross-profile resolution, so the profile's own handler is found among the critical packages
     * (the ACTION_SETTINGS handler is always critical, see SystemAppsManager).
     */
    private fun collectEntryActions(pm: PackageManager, enabledLauncher: Set<String>, critical: Set<String>): Map<String, String> {
        val entryActions = LinkedHashMap<String, String>()
        SYSTEM_ENTRY_ACTIONS.forEach { action ->
            val direct = runCatching { pm.resolveActivity(Intent(action), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName }
                .getOrNull()?.takeIf { it != "android" }
            val owner = (listOfNotNull(direct) + critical.sorted()).firstOrNull { pkg ->
                pkg !in enabledLauncher && pkg !in entryActions && runCatching {
                    pm.queryIntentActivities(Intent(action).setPackage(pkg), PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
                }.getOrDefault(false)
            } ?: return@forEach
            entryActions[owner] = action
        }
        return entryActions
    }

    private const val TAG = "Prism.SysAppFacts"

    private fun ApplicationInfo.toFact(launcherPackages: Set<String>) = PackageFact(
        pkg = packageName,
        isSystem = flags and ApplicationInfo.FLAG_SYSTEM != 0,
        hasLauncherEntry = packageName in launcherPackages,
        installed = flags and ApplicationInfo.FLAG_INSTALLED != 0,
    )
}
