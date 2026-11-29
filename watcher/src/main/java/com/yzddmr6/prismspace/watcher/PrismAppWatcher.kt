package com.yzddmr6.prismspace.watcher

import android.Manifest.permission
import android.app.Notification
import android.app.PendingIntent
import android.app.PendingIntent.FLAG_IMMUTABLE
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.content.*
import android.content.Intent.ACTION_PACKAGE_REMOVED
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.O
import android.os.Build.VERSION_CODES.Q
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.ColorRes
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
import com.yzddmr6.prismspace.util.Apps
import com.yzddmr6.prismspace.util.Toasts
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.record
import com.yzddmr6.prismspace.engine.PrismManager
import com.yzddmr6.prismspace.notification.NotificationIds
import com.yzddmr6.prismspace.notification.post
import com.yzddmr6.prismspace.util.DPM
import com.yzddmr6.prismspace.util.DevicePolicies
import com.yzddmr6.prismspace.util.PseudoContentProvider
import java.util.*

/**
 * App watcher for unfrozen apps in PrismSpace, for convenient refreezing.
 *
 * Created by Oasis on 2019-2-27.
 */
@RequiresApi(O) class PrismAppWatcher : BroadcastReceiver() {

	override fun onReceive(context: Context, intent: Intent) {
		val data = intent.data; val action = intent.action ?: return; val ssp = data?.schemeSpecificPart ?: return
		when (action) {
			ACTION_REFREEZE -> refreeze(context, ssp, intent.getStringArrayListExtra(EXTRA_WATCHING_PERMISSIONS))
			ACTION_DISMISS  -> NotificationIds.PrismAppWatcher.cancel(context, if ("package" == data.scheme) ssp else data.toString())
			ACTION_PACKAGE_REMOVED,
			Intent.ACTION_PACKAGE_FULLY_REMOVED -> NotificationIds.PrismAppWatcher.cancel(context, ssp)
			DevicePolicies.ACTION_PACKAGE_UNFROZEN ->
				try {
					if (NotificationIds.PrismAppWatcher.isBlocked(context)) return
					val info = context.packageManager.getPackageInfo(ssp, PackageManager.GET_PERMISSIONS)
					Log.i(TAG, "App is available: $ssp")
					startWatching(context, info) }
				catch (e: PackageManager.NameNotFoundException) {
					Log.w(TAG, "App is unavailable: $ssp")
					NotificationIds.PrismAppWatcher.cancel(context, ssp) }
			ACTION_REVOKE_PERMISSION -> {
				val pkg = data.scheme!!; val policies = DevicePolicies(context)
				val hidden = policies.invoke(DPM::isApplicationHidden, pkg)
				if (hidden) policies.setApplicationHiddenWithoutAppOpsSaver(pkg, false) // setPermissionGrantState() only works for unfrozen app
				try {
					if (policies.invoke(DPM::setPermissionGrantState, pkg, ssp, DPM.PERMISSION_GRANT_STATE_DENIED))
						policies.invoke(DPM::setPermissionGrantState, pkg, ssp, DPM.PERMISSION_GRANT_STATE_DEFAULT)
					else Log.e(TAG, "Failed to revoke permission $ssp for $pkg") }
				finally { if (hidden) policies.setApplicationHiddenWithoutAppOpsSaver(pkg, true) }
				NotificationIds.PrismAppWatcher.cancel(context, data.toString()) }}
	}

	private fun refreeze(context: Context, pkg: String, watching_permissions: List<String>?) {
		// The freeze used to be a broadcast to the engine's own API receiver, which ran only after this method had
		// returned. Keep that order in-process: permission checks while the app is still visible, freeze last.
		try { notifyGrantedPermissions(context, pkg, watching_permissions) }
		finally { freeze(context, pkg) }
	}

	/** In-process equivalent of the removed ACTION_FREEZE handler for a single package. The tap gets its
	 *  result: the notification goes away once the clone is frozen; otherwise a toast says it is not. */
	private fun freeze(context: Context, pkg: String) {
		val result = try { if (PrismManager.ensureAppHiddenState(context, pkg, true)) null else "Failed: $pkg" }
		catch (e: RuntimeException) { "Internal exception: $e" }     // PrismSpace might have been deactivated or not set up yet.
		Log.i(TAG, "Refreeze $pkg result: ${result ?: "Success"}")
		if (result == null) return NotificationIds.PrismAppWatcher.cancel(context, pkg)
		Failure(FailureReason.FreezeRejectedBySystem, "watcher.refreeze", result).record()
		Toasts.showLong(context, context.getString(R.string.toast_refreeze_failed, Apps.of(context).getAppName(pkg)))
	}

	private fun notifyGrantedPermissions(context: Context, pkg: String, watching_permissions: List<String>?) {
		if (watching_permissions == null) return
		val pm = context.packageManager
		val grantedPermissions = watching_permissions.filter { pm.checkPermission(it, pkg) == PERMISSION_GRANTED }.toTypedArray()
		if (grantedPermissions.isEmpty()) return

		val appName = Apps.of(context).getAppName(pkg)
		for (granted_permission in grantedPermissions) try {
			val permissionLabel = pm.getPermissionInfo(granted_permission, 0).loadLabel(pm)
			val tag = Uri.fromParts(pkg, granted_permission, null).toString()
			NotificationIds.PrismAppWatcher.post(context, tag) {
				buildShared(context, pkg, com.yzddmr6.prismspace.shared.R.color.accent)
				setSubText(appName).setContentTitle(context.getString(R.string.notification_permission_was_granted_title, permissionLabel))
				setContentText(context.getText(R.string.notification_permission_was_granted_text))
				addAction(Notification.Action.Builder(null, context.getText(R.string.action_keep_granted),
					makePendingIntent(context, ACTION_DISMISS, pkg, granted_permission)).build())
				addAction(Notification.Action.Builder(null, context.getText(R.string.action_revoke_granted),
					makePendingIntent(context, ACTION_REVOKE_PERMISSION, pkg, granted_permission)).build()) }}
		catch (_: PackageManager.NameNotFoundException) {}  // Should never happen
	}

	/** This provider tracks all freezing and unfreezing events triggered by other modules within the default process of PrismSpace  */
	class AppStateTracker : PseudoContentProvider() {

		override fun onCreate() = false.also { Handler(Looper.getMainLooper()).post {
			ContextCompat.registerReceiver(context(), PrismAppWatcher(),
			IntentFilter(DevicePolicies.ACTION_PACKAGE_UNFROZEN).apply {
				addAction(ACTION_PACKAGE_REMOVED); addDataScheme(("package")) }, RECEIVER_NOT_EXPORTED)
		}}
	}

	companion object {

		private val CONCERNED_PERMISSIONS: Collection<String> = listOf(
				permission.CAMERA, permission.RECORD_AUDIO, permission.READ_SMS, permission.RECEIVE_SMS,
				permission.ACCESS_COARSE_LOCATION, permission.ACCESS_FINE_LOCATION)

		private const val ACTION_REFREEZE = "REFREEZE"
		private const val ACTION_DISMISS = "DISMISS"
		private const val ACTION_REVOKE_PERMISSION = "REVOKE_PERMISSION"
		private const val EXTRA_WATCHING_PERMISSIONS = "permissions" // ArrayList<String>

		private fun startWatching(context: Context, info: PackageInfo) {
			val watchingPermissions: ArrayList<String>?
			val requestedPermissions = info.requestedPermissions
			if (requestedPermissions != null) {
				watchingPermissions = ArrayList()
				for (i in requestedPermissions.indices) if (info.requestedPermissionsFlags!![i] and PackageInfo.REQUESTED_PERMISSION_GRANTED == 0) {
					val permission = requestedPermissions[i]
					if (CONCERNED_PERMISSIONS.contains(permission)) watchingPermissions.add(permission)
				}
			} else watchingPermissions = null
			val pkg = info.packageName; val appLabel = info.applicationInfo?.loadLabel(context.packageManager) ?: pkg
			NotificationIds.PrismAppWatcher.post(context, pkg) {
				buildShared(context, pkg, com.yzddmr6.prismspace.shared.R.color.primary)
				setContentTitle(context.getString(R.string.notification_app_watcher_title, appLabel)).setContentText(context.getText(R.string.notification_app_watcher_text))
				setContentIntent(makePendingIntent(context, ACTION_REFREEZE, "package", pkg) {
					watchingPermissions?.also { putStringArrayListExtra(EXTRA_WATCHING_PERMISSIONS, it) }})
				addAction(Notification.Action.Builder(null, context.getText(R.string.action_settings), PendingIntent.getActivity(context, 0,
					NotificationIds.PrismWatcher.buildChannelSettingsIntent(context), FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE)).build())
				addAction(Notification.Action.Builder(null, context.getText(R.string.action_dismiss),
					makePendingIntent(context, ACTION_DISMISS, "package", pkg)).build()) }
		}

		private fun makePendingIntent(context: Context, action: String, scheme: String, ssp: String, extras: ((Intent).() -> Unit)? = null)
				= PendingIntent.getBroadcast(context, 0, Intent(action).setClass(context, PrismAppWatcher::class.java).apply {
					data = Uri.fromParts(scheme, ssp, null); extras?.invoke(this)
				}, FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE)

		private fun Notification.Builder.buildShared(context: Context, pkg: String, @ColorRes color: Int) {
			val shortcutId = "launch:$pkg"
			// Not ongoing: a reminder the user may swipe away, not a running state of PrismSpace.
			setOngoing(false).setColor(context.getColor(color)).setVisibility(Notification.VISIBILITY_PUBLIC)
					.setSmallIcon(com.yzddmr6.prismspace.shared.R.drawable.ic_landscape_black_24dp)
					.setGroup(GROUP).setCategory(Notification.CATEGORY_STATUS).setShortcutId(shortcutId)
			if (SDK_INT >= Q) setLocusId(LocusId(shortcutId))
		}
	}
}

private const val TAG = "Prism.AppWatcher"
