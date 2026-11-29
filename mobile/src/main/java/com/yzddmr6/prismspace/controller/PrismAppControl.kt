package com.yzddmr6.prismspace.controller

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.os.UserHandle
import com.yzddmr6.prismspace.analytics.Analytics.Param.CONTENT
import com.yzddmr6.prismspace.analytics.Analytics.Param.ITEM_CATEGORY
import com.yzddmr6.prismspace.analytics.Analytics.Param.ITEM_ID
import com.yzddmr6.prismspace.analytics.analytics
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.ProfileCommand
import com.yzddmr6.prismspace.bridge.SetAppFrozen
import com.yzddmr6.prismspace.bridge.SetPackageSuspended
import com.yzddmr6.prismspace.bridge.SetPackagesFrozen
import com.yzddmr6.prismspace.data.PrismAppInfo
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.prism.service.runProfileBridgeOperation
import com.yzddmr6.prismspace.util.DevicePolicies
import com.yzddmr6.prismspace.util.OwnerUser
import com.yzddmr6.prismspace.util.ProfileUser
import com.yzddmr6.prismspace.util.Users.Companion.toId

object PrismAppControl {

	// Non-system clones are uninstalled only through the profile-routed queue (issue #6): the old
	// user-0 ACTION_UNINSTALL_PACKAGE + EXTRA_USER path is gone with no fallback. System packages
	// leave a dual space through the system app policy (SystemAppSelectionClient), never here.

	/** Records a clone-uninstall attempt with the real classification, emitted only after the
	 *  profile-side launch outcome is known. */
	@JvmStatic fun logUninstallLaunchOutcome(packageName: String, system: Boolean, launched: Boolean, failureReason: String?) {
		analytics().event("action_uninstall")
			.with(ITEM_ID, packageName)
			.with(ITEM_CATEGORY, uninstallItemCategory(system))
			.with(CONTENT, uninstallLaunchContent(launched, failureReason))
			.send()
	}

	@JvmStatic fun launchSystemAppSettings(app: PrismAppInfo) {    // Stock app info activity requires the target app not hidden.
		if (unfreezeIfNeeded(app))
			app.context().getSystemService(LauncherApps::class.java)!!.startAppDetailsActivity(ComponentName(app.packageName, ""), app.user, null, null)
	}

	/** @return true if not frozen (neither hidden nor suspended) or successfully unfrozen, false otherwise. */
	private fun unfreezeIfNeeded(app: PrismAppInfo): Boolean {
		return if (! app.isHidden && ! app.isSuspended) true else unfreeze(app) == true
	}

	@JvmStatic fun freeze(app: PrismAppInfo): Boolean {
		val pkg = app.packageName
		// Critical packages are kept available by provisioning convergence (enabled + unhidden + unsuspended);
		// a freeze would only leave them half-usable until the next convergence, so it is refused outright.
		if (app.isCritical) {
			DiagnosticLog.i(TAG, "freeze refused for critical pkg=$pkg")
			return false
		}
		return runAppControl(app.context(), app.user, SetAppFrozen(pkg, true)) ?: false
	}

	@JvmStatic fun unfreeze(app: PrismAppInfo) = unfreeze(app.context(), app.user, app.packageName)
	private fun unfreeze(context: Context, profile: UserHandle, pkg: String): Boolean? {
		val viaBridge = runAppControl(context, profile, SetAppFrozen(pkg, false))
		// A suspension imposed by the system/shell survives the profile owner's DPM unsuspend —
		// and worse, DPM can report success while the flag stays set (proven on-device). Never
		// trust the call result; verify the flag. Bridge-down stays null for honest reporting.
		if (viaBridge == true && CloneSuspendRecovery.isSuspended(context, profile, pkg) == false) return true
		if (CloneSuspendRecovery.privilegedUnsuspend(context, profile, pkg, shell = null)) {
			DiagnosticLog.i(TAG, "unfreeze pkg=$pkg recovered via privileged unsuspend")
			return true
		}
		return viaBridge
	}

	@OwnerUser @ProfileUser internal fun setAppFrozenLocally(context: Context, pkg: String, hidden: Boolean): Boolean {
		val policies = DevicePolicies(context)
		// Same hide+suspend hybrid as the whole-space freeze. Only toast on genuine failure.
		if (applyFrozenWithFallback(policies, pkg, hidden)) return true
		val activeAdmins = policies.manager.activeAdmins
		// Raised in the dual space, where this handler runs: the device-policy refusal is the reason.
		val reason = if (activeAdmins != null && activeAdmins.any { pkg == it.packageName }) FailureReason.PolicyRestricted
			else FailureReason.FreezeRejectedBySystem
		FailureCenter.report(context, Failure(reason, "app.set_frozen", "pkg=$pkg hidden=$hidden"), subject = pkg)
		return false
	}

	@JvmStatic fun setSuspended(app: PrismAppInfo, suspended: Boolean): Boolean {
		val pkg = app.packageName
		val viaBridge = runAppControl(
			app.context(), app.user,
			SetPackageSuspended(pkg, suspended),
		) == true
		if (suspended) return viaBridge
		// Same cross-suspender gap as unfreeze, including the false-success case: verify the flag.
		if (viaBridge && CloneSuspendRecovery.isSuspended(app.context(), app.user, pkg) == false) return true
		return CloneSuspendRecovery.privilegedUnsuspend(app.context(), app.user, pkg, shell = null)
	}
	fun setPackagesSuspended(context: Context, pkgs: Array<String>, suspended: Boolean): Array<String>
			= DevicePolicies(context).invoke(DevicePolicyManager::setPackagesSuspended, pkgs, suspended)

	/** Whole-space freeze: hide every user clone of one dual space, routed through
	 * the profile bridge so the DPM call runs as profile owner inside the work profile. It uses the same
	 * freeze mechanism as per-app freeze so badge and recovery behavior stay consistent; unfreeze
	 * also lifts any lingering suspended flag.
	 *  @return packages that could not be updated, or null if the profile is not ready. */
	@JvmStatic fun setSpaceFrozen(apps: List<PrismAppInfo>, frozen: Boolean): Array<String>? {
		if (apps.isEmpty()) return emptyArray()
		val pkgs = apps.map { it.packageName }.toTypedArray()
		return runAppControl(
			apps.first().context(), apps.first().user,
			SetPackagesFrozen(pkgs.toList(), frozen),
		)
	}

	/** Freeze/unfreeze [pkg] resiliently across OEM quirks.
	 * Strategy:
	 * - freeze: prefer hide for the clean "app vanishes" UX; if hide does not take effect, fall
	 *   back to suspend through a different enforcement path.
	 * - unfreeze: always clear both hide and suspend, since either could have frozen it.
	 * setPackagesSuspended returns the packages it could not update; empty means success.
	 * Runs inside the profile process (profile-owner DPM). */
	@OwnerUser @ProfileUser private fun applyFrozenWithFallback(policies: DevicePolicies, pkg: String, frozen: Boolean): Boolean {
		val hideOk = policies.setApplicationHidden(pkg, frozen) ||
				policies.invoke(DevicePolicyManager::isApplicationHidden, pkg) == frozen
		return if (frozen) {
			if (hideOk) true
			else policies.invoke(DevicePolicyManager::setPackagesSuspended, arrayOf(pkg), true).isEmpty()
		} else {
			val unsuspendOk = policies.invoke(DevicePolicyManager::setPackagesSuspended, arrayOf(pkg), false).isEmpty()
			hideOk && unsuspendOk
		}
	}

	@OwnerUser @ProfileUser internal fun setPackagesFrozenLocally(
		context: Context,
		packageNames: List<String>,
		frozen: Boolean,
	): Array<String> {
		val policies = DevicePolicies(context)
		return packageNames.filter { pkg -> !applyFrozenWithFallback(policies, pkg, frozen) }.toTypedArray()
	}

	/** @return the value, or null after the failure was presented. */
	private fun <T> runAppControl(
		context: Context,
		profile: UserHandle,
		command: ProfileCommand<T>,
	): T? = when (val result = runProfileBridgeOperation(
		context,
		target = BridgeTargets.profile(profile.toId()),
		command = command,
	)) {
			is ShuttleOutcome.Value -> result.value
			is ShuttleOutcome.Failed -> null.also { FailureCenter.report(context, result.failure) }
		}

	private const val TAG = "Prism.AppControl"
}

/** Real app classification for uninstall diagnostics — never a hardcoded constant. */
internal fun uninstallItemCategory(system: Boolean) = if (system) "system" else "user"

/** Launch outcome carried by the uninstall event, recorded after the launch result is known. */
internal fun uninstallLaunchContent(launched: Boolean, failureReason: String?) =
	if (launched) "submitted" else "failed:${failureReason?.takeIf { it.isNotBlank() } ?: "unknown"}"
