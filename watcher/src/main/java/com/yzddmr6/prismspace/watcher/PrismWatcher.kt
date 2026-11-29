package com.yzddmr6.prismspace.watcher

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.failure.record
import android.app.Notification
import android.app.Notification.CATEGORY_PROGRESS
import android.app.Notification.CATEGORY_STATUS
import android.app.Notification.VISIBILITY_PUBLIC
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.PendingIntent.FLAG_IMMUTABLE
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.app.admin.DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE_PER_USER
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
import android.content.pm.PackageManager.DONT_KILL_APP
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.P
import android.os.Build.VERSION_CODES.Q
import android.os.IBinder
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.core.content.getSystemService
import androidx.core.graphics.createBitmap
import com.yzddmr6.prismspace.PrismNameManager
import com.yzddmr6.prismspace.home.HomeRole
import com.yzddmr6.prismspace.notification.NotificationIds
import com.yzddmr6.prismspace.notification.post
import com.yzddmr6.prismspace.bridge.ACTION_START_PROFILE_DEACTIVATION
import com.yzddmr6.prismspace.bridge.Bridge
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.EXTRA_PROFILE_USER_ID
import com.yzddmr6.prismspace.bridge.QueryParentIsProfileOwner
import com.yzddmr6.prismspace.bridge.StartProfileDeactivation
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.util.DPM
import com.yzddmr6.prismspace.util.DevicePolicies
import com.yzddmr6.prismspace.util.OwnerUser
import com.yzddmr6.prismspace.util.Toasts
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.UserHandles
import com.yzddmr6.prismspace.util.Users.Companion.ACTION_USER_INFO_CHANGED
import com.yzddmr6.prismspace.util.Users.Companion.EXTRA_USER_HANDLE
import com.yzddmr6.prismspace.util.Users.Companion.toId
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch

/**
 * Watch recently started managed-profile and offer action to stop.
 *
 * Created by Oasis on 2019-2-25.
 */
@RequiresApi(P) class PrismWatcher : BroadcastReceiver() {

	override fun onReceive(context: Context, intent: Intent) {
		Log.d(TAG, "onReceive: $intent")
		if (intent.action !in listOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED,
				Intent.ACTION_MY_PACKAGE_REPLACED, NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED,
				NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED, ACTION_USER_INFO_CHANGED))
			return
		if (Users.isParentProfile()) return context.packageManager.setComponentEnabledSetting(ComponentName(context, javaClass),
				COMPONENT_ENABLED_STATE_DISABLED, DONT_KILL_APP)
		val policies = DevicePolicies(context)
		if (! policies.isProfileOwner) return
		if (intent.action == ACTION_USER_INFO_CHANGED
			&& intent.getIntExtra(EXTRA_USER_HANDLE, Users.NULL_ID) != Users.currentId()) return
		if (NotificationIds.PrismWatcher.isBlocked(context)) return

		if (context.getSystemService<UserManager>()?.isUserUnlocked == false) return    // Not unlocked yet
		val canRestart = policies.isManagedProfile && ! policies.invoke(DPM::isUsingUnifiedPassword)
				&& policies.manager.storageEncryptionStatus == ENCRYPTION_STATUS_ACTIVE_PER_USER
		// Since Android 10 this side cannot pause its own space: the action hands the user to the
		// system settings page instead, so it says so — and is not offered when no such page resolves.
		val pauseInSettings = SDK_INT >= Q
		val canPause = ! pauseInSettings || Intent(Settings.ACTION_SYNC_SETTINGS).resolveActivity(context.packageManager) != null

		NotificationIds.PrismWatcher.post(context) {
			setOngoing(true).setGroup(GROUP).setGroupSummary(true).setCategory(CATEGORY_STATUS).setVisibility(VISIBILITY_PUBLIC)
			setSmallIcon(com.yzddmr6.prismspace.shared.R.drawable.ic_landscape_black_24dp)
			setLargeIcon(Icon.createWithBitmap(getAppIcon(context)))
			setColor(context.getColor(com.yzddmr6.prismspace.shared.R.color.primary))
			setContentTitle(context.getString(R.string.notification_space_watcher_title, PrismNameManager.getName(context)))
			// Each action is named by its real effect: "Lock" evicts the space's key (unlock again to use
			// the clones); "Pause" stops the space, here or through system settings.
			when {
				canRestart -> setContentText(context.getText(R.string.notification_space_watcher_text_for_restart))
				canPause -> setContentText(context.getText(R.string.notification_space_watcher_text_for_deactivate))
			}
			if (canRestart) addServiceAction(context, R.string.action_restart_space, Intent.ACTION_REBOOT)
			if (canPause) addServiceAction(context, if (pauseInSettings) R.string.action_pause_in_settings else R.string.action_deactivate_space)
			addAction(Notification.Action.Builder(null, context.getText(R.string.action_settings), PendingIntent.getActivity(context, 0,
				NotificationIds.PrismWatcher.buildChannelSettingsIntent(context), FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE)).build()) }
	}

	private fun Notification.Builder.addServiceAction(context: Context, @StringRes label: Int, action: String? = null) {
		addAction(Notification.Action.Builder(null, context.getText(label), PendingIntent.getService(context, 0,
			Intent(context, PrismDeactivationService::class.java).setAction(action), FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE)).build())
	}

	private fun getAppIcon(context: Context): Bitmap {
		val size = context.resources.getDimensionPixelSize(android.R.dimen.app_icon_size)
		return createBitmap(size, size).also { bitmap ->
			context.applicationInfo.loadIcon(context.packageManager).apply {
				setBounds(0, 0, size, size)
				draw(Canvas(bitmap)) }}
	}

	class PrismDeactivationService: Service() {

		@OptIn(DelicateCoroutinesApi::class)
		override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
			val action = intent?.action
			if (action == ACTION_START_PROFILE_DEACTIVATION) {
				val profileId = intent.getIntExtra(EXTRA_PROFILE_USER_ID, Users.NULL_ID)
				if (profileId != Users.NULL_ID) requestQuietMode(UserHandles.of(profileId))
				stopSelf()
				return START_NOT_STICKY
			}
			if (action == Intent.ACTION_REBOOT) {
				DevicePolicies(this).manager.lockNow(DevicePolicyManager.FLAG_EVICT_CREDENTIAL_ENCRYPTION_KEY)
			} else if (SDK_INT >= Q) {      // "Deactivate"
				if (Users.isParentProfile()) { @Suppress("DEPRECATION")
					intent?.getParcelableExtra<UserHandle>(Intent.EXTRA_USER)?.also { profile ->
						GlobalScope.launch { requestQuietModeApi29(this@PrismDeactivationService, profile) }
						return START_STICKY }   // Still ongoing
				} else {
					if (isParentProfileOwner(this) == true) { // The automatic way
						val profile = Users.current()
						BridgeTargets.parent()?.let { target ->
							Bridge.inParent(this, target).execute(StartProfileDeactivation(profile.toId()))
						}
					}
					else try {                              // The manual way
						startActivity(Intent(Settings.ACTION_SYNC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
						Toasts.showLong(applicationContext, R.string.toast_manual_quiet_mode) }
					catch (e: ActivityNotFoundException) { quietModeSettingsUnavailable(e) }
				}
			} else requestQuietMode(Users.current())
			stopSelf()
			return START_NOT_STICKY
		}

		@OwnerUser @RequiresApi(Q) private suspend fun requestQuietModeApi29(context: Context, profile: UserHandle) {
			if (! DevicePolicies(context).isProfileOwner) return startSystemSyncSettings()

			Log.i(TAG, "Preparing to deactivating PrismSpace (${profile.toId()})...")

			val successful = HomeRole.runWithHomeRole(context) {
				registerReceiver(object : BroadcastReceiver() { override fun onReceive(c: Context, intent: Intent) { @Suppress("DEPRECATION")
					val user = intent.getParcelableExtra<UserHandle>(Intent.EXTRA_USER)
					if (user != profile) return

					unregisterReceiver(this)
					Log.i(TAG, "PrismSpace is deactivated: ${user.toId()}")
				}}, IntentFilter(Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE))

				Log.i(TAG, "Deactivating PrismSpace ${profile.toId()}...")
				requestQuietMode(profile) }

			Toasts.showShort(context, if (successful) R.string.prompt_space_deactivated else R.string.prompt_failed_deactivating_space)
		}

		private fun requestQuietMode(profile: UserHandle) {
			// requestQuietModeEnabled() requires us running as foreground (service).
			NotificationIds.PrismWatcher.startForeground(this, Notification.Builder(this, null)
				.setSmallIcon(com.yzddmr6.prismspace.shared.R.drawable.ic_landscape_black_24dp)
				.setCategory(CATEGORY_PROGRESS).setColor(getColor(com.yzddmr6.prismspace.shared.R.color.primary))
				.setProgress(0, 0, true).setContentTitle(getString(R.string.notification_deactivating_clone_space)))

			try { getSystemService<UserManager>()!!.requestQuietModeEnabled(true, profile) }
			catch (e: SecurityException) {   // Fall-back to manual control
				startSystemSyncSettings().also { Log.d(TAG, "Error deactivating PrismSpace ${profile.toId()}", e) }}
			finally { stopForeground(STOP_FOREGROUND_REMOVE) }
		}

		private fun isParentProfileOwner(context: Context): Boolean? {
			val target = BridgeTargets.parent() ?: return null
			return when (val outcome = Bridge.inParent(context, target).execute(QueryParentIsProfileOwner)) {
				is ShuttleOutcome.Value -> outcome.value
				else -> null
			}
		}

		private fun startSystemSyncSettings() {
			try {
				startActivity(Intent(Settings.ACTION_SYNC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
				Toasts.showLong(applicationContext, R.string.toast_manual_quiet_mode) }
			catch (e: ActivityNotFoundException) { quietModeSettingsUnavailable(e) }
		}

		/** No PrismSpace screen is in front here: one log record and a long toast that says what happened. */
		private fun quietModeSettingsUnavailable(e: ActivityNotFoundException) {
			Failure(FailureReason.ExternalAppUnavailable, "watcher.open_sync_settings", e.failureDetail()).record()
			Toasts.showLong(applicationContext, R.string.toast_quiet_mode_settings_unavailable)
		}

		override fun onBind(intent: Intent): IBinder? = null
	}
}

// With shared notification group, app watcher (group child) actually hides PrismSpace watcher (group summary), which only shows up if no app watchers.
internal const val GROUP = "Watcher"
private const val TAG = "Prism.Watcher"
