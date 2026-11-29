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
import com.yzddmr6.prismspace.failure.PrismFailureException
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import com.yzddmr6.prismspace.prism.verify.CloneState
import com.yzddmr6.prismspace.prism.verify.FactVerifiers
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

	/**
	 * Opens the system app info page of [app]. That page requires the app not to be hidden, so a
	 * frozen clone is unfrozen first. @return null once the page was started, else why it was not.
	 */
	@JvmStatic fun launchSystemAppSettings(app: PrismAppInfo): Failure? {
		if (app.isHidden || app.isSuspended) {
			// A suspension held by another manager does not keep the info page from opening.
			changeFrozen(app, false)?.takeIf { it.reason != FailureReason.AppFrozenByOther }?.let { return it }
		}
		return try {
			app.context().getSystemService(LauncherApps::class.java)!!.startAppDetailsActivity(ComponentName(app.packageName, ""), app.user, null, null)
			null
		} catch (e: RuntimeException) {
			Failure(FailureReason.Unexpected, "app.open_info", "pkg=${app.packageName} ${e.failureDetail()}", app.user.toId())
		}
	}

	/**
	 * Freezes or unfreezes one clone without presenting anything; the caller presents the result.
	 * @return null when the clone is now in the requested state, else the reason it is not.
	 * Critical packages are kept available by provisioning convergence (enabled + unhidden +
	 * unsuspended): a freeze would only leave them half-usable until the next convergence, so it is
	 * refused outright. Either way the result is read back from the clone's flags ([checkFrozen]):
	 * DPM can report success while a flag stays set (proven on device), and a suspension imposed by
	 * the system or the shell survives the profile owner's unsuspend.
	 */
	@JvmStatic fun changeFrozen(app: PrismAppInfo, frozen: Boolean): Failure? {
		val pkg = app.packageName
		if (frozen && app.isCritical) {
			DiagnosticLog.i(TAG, "freeze refused for critical pkg=$pkg")
			return Failure(FailureReason.PolicyRestricted, OPERATION_SET_FROZEN, "pkg=$pkg critical", app.user.toId())
		}
		val result = runProfileBridgeOperation(app.context(), target = BridgeTargets.profile(app.user.toId()), command = SetAppFrozen(pkg, frozen))
		val after = FactVerifiers.cloneState(app.context(), app.user, pkg)
		DiagnosticLog.i(TAG, "set_frozen pkg=$pkg frozen=$frozen call=${result.diagnosticValue()} after=$after")
		return when (val check = checkFrozen(pkg, frozen, app.user.toId(), result, after)) {
			FreezeCheck.Done -> null
			is FreezeCheck.Failed -> check.failure
			FreezeCheck.StillSuspended ->
				if (CloneSuspendRecovery.privilegedUnsuspend(app.context(), app.user, pkg, shell = null)) null
				else Failure(FailureReason.AppFrozenByOther, OPERATION_SET_FROZEN, "pkg=$pkg still suspended", app.user.toId())
		}
	}

	@OwnerUser @ProfileUser internal fun setAppFrozenLocally(context: Context, pkg: String, hidden: Boolean): Boolean {
		val policies = DevicePolicies(context)
		// Same hide+suspend hybrid as the whole-space freeze.
		if (applyFrozenWithFallback(policies, pkg, hidden)) return true
		val activeAdmins = policies.manager.activeAdmins
		// Decided in the dual space, where this handler runs: the device-policy refusal is the reason.
		// It crosses the bridge as the command's failure and is presented where the user tapped.
		val reason = if (activeAdmins != null && activeAdmins.any { pkg == it.packageName }) FailureReason.PolicyRestricted
			else FailureReason.FreezeRejectedBySystem
		throw PrismFailureException(reason, "pkg=$pkg hidden=$hidden")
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
	 * also lifts any lingering suspended flag. Every clone's flags are read back afterwards: one the
	 * profile side reported done but whose flags say otherwise (or cannot be read) is not done.
	 *  @return packages that are not in the requested state, or null if the profile is not ready. */
	@JvmStatic fun setSpaceFrozen(apps: List<PrismAppInfo>, frozen: Boolean): Array<String>? {
		if (apps.isEmpty()) return emptyArray()
		val pkgs = apps.map { it.packageName }.toTypedArray()
		val reported = runAppControl(
			apps.first().context(), apps.first().user,
			SetPackagesFrozen(pkgs.toList(), frozen),
		) ?: return null
		val notDone = apps.filter { app ->
			app.packageName in reported ||
				FactVerifiers.cloneState(app.context(), app.user, app.packageName)?.let { if (frozen) it.frozen else it.free } != true
		}.map { it.packageName }
		DiagnosticLog.i(TAG, "set_space_frozen frozen=$frozen count=${apps.size} reported_failed=${reported.size} verified_not_done=${notDone.size}")
		return notDone.toTypedArray()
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
	private const val OPERATION_SET_FROZEN = "app.set_frozen"
}

/** What one freeze / unfreeze came to, read from the bridge result and the flags read back after it. */
internal sealed interface FreezeCheck {
	data object Done : FreezeCheck
	data class Failed(val failure: Failure) : FreezeCheck
	/** Unfreeze: unhidden, but a suspension stays (possibly imposed by another manager). */
	data object StillSuspended : FreezeCheck
}

/**
 * The verdict of one freeze ([frozen] true) or unfreeze from the [call]'s result and the clone's
 * flags read [after] it (null = unreadable). An answered refusal keeps its reason; otherwise only
 * the flags decide — never the return value alone, in either direction (verdicts spec). Unreadable
 * flags are never "done".
 */
internal fun checkFrozen(pkg: String, frozen: Boolean, userId: Int, call: ShuttleOutcome<Boolean>, after: CloneState?): FreezeCheck {
	fun failed(reason: FailureReason, detail: String) = FreezeCheck.Failed(Failure(reason, "app.set_frozen", "pkg=$pkg frozen=$frozen $detail", userId))
	val noAnswer = call is ShuttleOutcome.Failed && call.failure.reason == FailureReason.SpaceNotResponding
	if (call is ShuttleOutcome.Failed && !noAnswer) return FreezeCheck.Failed(call.failure)
	val state = after ?: return if (call is ShuttleOutcome.Failed) FreezeCheck.Failed(call.failure)
		else failed(FailureReason.SpaceNotResponding, "flags unreadable after the call")
	if (!state.installed) return failed(FailureReason.AppMissing, "not installed")
	if (if (frozen) state.frozen else state.free) return FreezeCheck.Done
	if (call is ShuttleOutcome.Failed) return FreezeCheck.Failed(call.failure)
	if (!frozen && !state.hidden && state.suspended) return FreezeCheck.StillSuspended
	return failed(FailureReason.FreezeRejectedBySystem, "call=${(call as ShuttleOutcome.Value).value} after=$state")
}

/** Real app classification for uninstall diagnostics — never a hardcoded constant. */
internal fun uninstallItemCategory(system: Boolean) = if (system) "system" else "user"

/** Launch outcome carried by the uninstall event, recorded after the launch result is known. */
internal fun uninstallLaunchContent(launched: Boolean, failureReason: String?) =
	if (launched) "submitted" else "failed:${failureReason?.takeIf { it.isNotBlank() } ?: "unknown"}"
