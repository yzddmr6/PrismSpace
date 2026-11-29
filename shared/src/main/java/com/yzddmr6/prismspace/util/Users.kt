package com.yzddmr6.prismspace.util

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
import android.content.pm.LauncherApps
import android.graphics.drawable.Drawable
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.*
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.analytics.analytics
import com.yzddmr6.prismspace.home.HomeRole
import com.yzddmr6.prismspace.space.ProfileOwnership
import com.yzddmr6.prismspace.space.ProfileOwnershipEvidenceCollector
import com.yzddmr6.prismspace.space.SpaceFacts
import com.yzddmr6.prismspace.space.SpaceStateClassifier
import com.yzddmr6.prismspace.util.PseudoContentProvider
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Utility class for user-related helpers. Only works within the process where this provider is declared to be running.
 *
 * Created by Oasis on 2016/9/25.
 */
class Users : PseudoContentProvider() {

	override fun onCreate(): Boolean {
		Log.v(TAG, "onCreate()")
		val priority = IntentFilter.SYSTEM_HIGH_PRIORITY - 1
		val filter = IntentFilters.forActions(
			Intent.ACTION_MANAGED_PROFILE_ADDED,
			Intent.ACTION_MANAGED_PROFILE_REMOVED,
			Intent.ACTION_MANAGED_PROFILE_AVAILABLE,
			Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE,
			Intent.ACTION_MANAGED_PROFILE_UNLOCKED,      // Sent to the parent; ACTION_USER_UNLOCKED only reaches the unlocked user itself
			Intent.ACTION_USER_UNLOCKED,
			Intent.ACTION_MY_PACKAGE_REPLACED,
			DevicePolicyManager.ACTION_PROFILE_OWNER_CHANGED,
		).inPriority(priority)
		if (SDK_INT >= TIRAMISU) {
			context().registerReceiver(mProfileChangeObserver, filter, Context.RECEIVER_NOT_EXPORTED)
		} else {
			@Suppress("UnspecifiedRegisterReceiverFlag")
			context().registerReceiver(mProfileChangeObserver, filter)
		}
		refreshUsers(context())
		return true
	}

	private val mProfileChangeObserver: BroadcastReceiver = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) {
		val user = intent.getParcelableExtra<UserHandle>(Intent.EXTRA_USER)
		val action = intent.action ?: return
		Log.i(TAG, "User state changed action=$action user=${user?.toId() ?: NULL_ID}")
		refreshUsers(context)
		notifyChanged(action)
	}}

	companion object {
		const val ACTION_USER_INFO_CHANGED = "android.intent.action.USER_INFO_CHANGED"  // Hidden in Intent
		const val EXTRA_USER_HANDLE = "android.intent.extra.user_handle"                // Hidden in Intent

		@JvmField var profile: UserHandle? = null // The one dual space: the ownership primary (semi-immutable, until profile is created or destroyed)
		@JvmStatic lateinit var parentProfile: UserHandle; private set
		@JvmStatic fun hasProfile() = profile != null

		private val CURRENT: UserHandle = Process.myUserHandle()
		private val CURRENT_ID = CURRENT.toId()
		private val changeListeners = CopyOnWriteArraySet<(String) -> Unit>()
		@JvmStatic fun current() = CURRENT
		@JvmStatic fun currentId() = CURRENT_ID
		const val NULL_ID = -10000

		/** Reuses the provider's single persistent receiver as the process-wide invalidation source. */
		@JvmStatic fun addChangeListener(listener: (String) -> Unit) {
			changeListeners += listener
		}

		@JvmStatic fun removeChangeListener(listener: (String) -> Unit) {
			changeListeners -= listener
		}

		private fun notifyChanged(action: String) {
			changeListeners.forEach { it(action) }
		}

		/** This method should not be called under normal circumstance.  */
		@JvmStatic fun refreshUsers(context: Context) {
			mDebugBuild = context.applicationInfo.flags and FLAG_DEBUGGABLE != 0
			val um = context.getSystemService<UserManager>()!!
			// User ids are opaque Android identifiers. Profiles such as Samsung Secure Folder and
			// vendor clone users legitimately use ids >= 100, so classification must use evidence.
			val profiles = um.userProfiles.orEmpty()
			sProfileCount = profiles.size
			parentProfile = profiles.firstOrNull() ?: CURRENT
			sCurrentProfileManagedByPrism = false
			if (parentProfile == CURRENT) {      // Running in parent profile
				// Same evidence and same ranking as SpaceStateClassifier.classify: profile == the
				// classified state's userId, never enumeration order. Every other ranked profile is leftover.
				val collector = ProfileOwnershipEvidenceCollector(context, TAG)
				val candidates = profiles.filterNot { it == parentProfile }
				val facts = SpaceFacts(candidates.map { collector.collect(it).toFacts(it.toId()) })
				val ownership = SpaceStateClassifier.ownership(facts, Modules.MODULE_ENGINE)
				val byId = candidates.associateBy { it.toId() }
				profile = ownership.primary?.let(byId::get)
				sLeftoverProfiles = ownership.leftover.mapNotNull(byId::get)
				sOwnership = ownership
				logOwnership(ownership)
			} else {
				sCurrentProfileManagedByPrism = runCatching { DevicePolicies(context).isProfileOwner }.getOrDefault(false)
				val enabled = isCurrentProfileEnabled(profiles)
				for (user in profiles.filterNot { it == parentProfile })
					if (user != CURRENT) Log.w(TAG, "Skip sibling profile (may not managed by PrismSpace): ${user.toId()}")
					else if (sCurrentProfileManagedByPrism) Log.i(TAG, "Profile managed by PrismSpace: ${user.toId()}")
					else Log.w(TAG, "Current profile is not managed by PrismSpace: ${user.toId()}")
				if (! enabled) Log.i(TAG, "Current profile ${CURRENT_ID} is not enabled yet (owner=$sCurrentProfileManagedByPrism)")

				// Inside the profile, "the dual space" exists only once it is both ours and enabled: a profile
				// the system provisioning flow has not enabled yet is not a space (pre-#36 meaning, restored).
				profile = CURRENT.takeIf { sCurrentProfileManagedByPrism && enabled }
				sLeftoverProfiles = emptyList()
			}
		}

		/**
		 * Is the current (non-parent) profile enabled? [UserManager.getUserProfiles] lists enabled profiles
		 * only, so a managed profile the system provisioning flow has not enabled yet
		 * ([android.app.admin.DevicePolicyManager.setProfileEnabled] not called) is absent from it. Live query.
		 */
		@JvmStatic fun isCurrentProfileEnabled(context: Context): Boolean =
			isCurrentProfileEnabled(context.getSystemService<UserManager>()!!.userProfiles.orEmpty())

		private fun isCurrentProfileEnabled(enabledProfiles: List<UserHandle>) = CURRENT in enabledProfiles

		/** Logged only when the partition changes within this process. */
		private fun logOwnership(ownership: ProfileOwnership) =
			DiagnosticLog.onChange(TAG, "ownership", "ownership refreshed ${ownership.diagnosticLine()}")

			/** Best-effort availability helper for non-deciding callers; space classification reads
			 *  [profileRunningFact] instead. Falls back to "not quiet" when the running state is unreadable. */
			fun isProfileRunning(context: Context, user: UserHandle): Boolean =
				profileRunningFact(context, user) ?: ! isProfileQuietModeEnabled(context, user)

			/** Best-effort helper; "not quiet" when unreadable. Space classification reads [profileQuietModeFact]. */
			fun isProfileQuietModeEnabled(context: Context, user: UserHandle): Boolean =
				profileQuietModeFact(context, user) == true

			/** Whether [user] is running: null when the platform cannot answer (API 24, or the query failed). */
			fun profileRunningFact(context: Context, user: UserHandle): Boolean? {
				if (CURRENT == user) return true
				if (SDK_INT < N_MR1) return null
				return runCatching { context.getSystemService<UserManager>()!!.isUserRunning(user) }
					.onFailure { Log.w(TAG, "Error checking running state for user ${user.toId()}", it) }
					.getOrNull()
			}

			/** Whether [user] is in quiet mode (paused): null when the query failed. */
			fun profileQuietModeFact(context: Context, user: UserHandle): Boolean? {
				if (CURRENT == user) return false
				return runCatching { context.getSystemService<UserManager>()!!.isQuietModeEnabled(user) }
					.onFailure { Log.w(TAG, "Error checking quiet mode for user ${user.toId()}", it) }
					.getOrNull()
			}

			/** Whether [user]'s credential-encrypted storage is unlocked: null when the query failed. */
			fun profileUnlockedFact(context: Context, user: UserHandle): Boolean? =
				runCatching { context.getSystemService<UserManager>()!!.isUserUnlocked(user) }
					.onFailure { Log.w(TAG, "Error checking unlock state for user ${user.toId()}", it) }
					.getOrNull()

			fun isProfileAvailable(context: Context, user: UserHandle): Boolean =
				isProfileRunning(context, user) && ! isProfileQuietModeEnabled(context, user)

		/**
		 * Read-only: is there a vendor CLONE profile (e.g. XSpace) in this profile group? Callable from
		 * both spaces; blocking binder calls, so call off the main thread. Kept out of [refreshUsers] and
		 * space classification on purpose: it only drives an explanatory notice.
		 */
		@JvmStatic fun vendorCloneProfilePresence(context: Context): CloneProfilePresence {
			if (SDK_INT < VANILLA_ICE_CREAM) return VendorCloneProfiles.presence(SDK_INT, emptyList())
				.also { logClonePresence(it, 0, 0) }
			val profiles = runCatching { context.getSystemService<UserManager>()!!.userProfiles.orEmpty() }.getOrDefault(emptyList())
			val launcherApps = context.getSystemService<LauncherApps>()
			val types = profiles.map { profile -> runCatching { launcherApps?.getLauncherUserInfo(profile)?.userType }.getOrNull() }
			return VendorCloneProfiles.presence(SDK_INT, types)
				.also { logClonePresence(it, profiles.size, types.count { type -> type == null }) }
		}

		/** Logged only when the value changes within this process. */
		private fun logClonePresence(presence: CloneProfilePresence, profiles: Int, unreadable: Int) =
			DiagnosticLog.onChange(TAG, "clone_presence", "clone_profile presence=$presence sdk=$SDK_INT profiles=$profiles unreadable=$unreadable")

		@JvmStatic fun isSystemUser() = CURRENT_ID == 0
		@JvmStatic fun isParentProfile() = CURRENT_ID == parentProfile.toId()
		@JvmStatic fun UserHandle?.isParentProfile() = this == parentProfile
		@JvmStatic fun isParentProfile(userId: Int) = userId == parentProfile.toId()
		@JvmStatic fun isCurrentProfileManagedByPrism() = sCurrentProfileManagedByPrism

		/** Profiles with PrismSpace evidence other than [profile] (marked or not); never an action target. */
		@OwnerUser @JvmStatic fun getLeftoverProfiles(): List<UserHandle> = sLeftoverProfiles.also { ensureParentProfile() }
		/** Last parent-side ownership partition (diagnostics); [ProfileOwnership.EMPTY] before the first refresh. */
		@OwnerUser @JvmStatic fun ownership(): ProfileOwnership = sOwnership.also { ensureParentProfile() }
		/** Including parent profile and profiles not managed by PrismSpace (probably created by other DPC in non-primary user. */
		fun getProfileCount() = sProfileCount
		@JvmStatic fun UserHandle.toId() = hashCode()
		@JvmStatic fun isSameApp(uid1: Int, uid2: Int) = getAppId(uid1) == getAppId(uid2)
		private fun getAppId(uid: Int) = uid % PER_USER_RANGE
		private fun ensureParentProfile() = check(! mDebugBuild || isParentProfile()) { "Not called in owner user" }

		fun getUserBadgedIcon(context: Context, icon: Drawable, user: UserHandle) =
			try { context.packageManager.getUserBadgedIcon(icon, user) }
			catch (e: SecurityException) {    // (Mostly "Vivo" devices before Android Q) "SecurityException: You need MANAGE_USERS permission to: check if specified user a managed profile outside your profile group"
				icon.also { if (SDK_INT >= Q) analytics().logAndReport(TAG, "Error getting user badged icon", e) }}

		/**
		 * Asks Android to take [profile] out of quiet mode. Only the request: when the caller is not the profile
		 * owner, Android shows its own confirmation, so whether the profile resumed is a later fact, judged by
		 * the caller after the user is back (see the space activation wait). Blocking binder calls.
		 * @return whether the request was delivered (true also when the profile is already available).
		 */
		@RequiresApi(P) suspend fun requestQuietModeDisabled(context: Context, profile: UserHandle): Boolean {
			val um = context.getSystemService<UserManager>()!!
			if (isProfileAvailable(context, profile) && um.isUserUnlocked(profile)) {
				Log.i(TAG, "PrismSpace ${profile.toId()} is already available")
				return true
			}
			Log.i(TAG, "Activating PrismSpace ${profile.toId()}...")
			return runCatching {
				if (DevicePolicies(context).isProfileOrDeviceOwnerOnCallingUser) {
					HomeRole.runWithHomeRole(context) { um.requestQuietModeEnabled(false, profile) }
				} else {
					// A normal parent app cannot change DPM preferred activities. Launching
					// its profile entry lets Android present the work-profile activation UI.
					val launcher = context.getSystemService<LauncherApps>()!!
					val entry = launcher.getActivityList(context.packageName, profile).firstOrNull()
					if (entry == null) false else {
						launcher.startMainActivity(entry.componentName, profile, null, null)
						true
					}
				}
			}.onFailure { e ->
				Log.e(TAG, "Failed to request quiet mode disabled for user ${profile.toId()}", e)
			}.getOrDefault(false)
		}


		private var mDebugBuild = false
		private var sProfileCount: Int = 0
		@Volatile private var sCurrentProfileManagedByPrism = false
		@Volatile private var sLeftoverProfiles: List<UserHandle> = emptyList() // Also safe if initialized in another process.
		@Volatile private var sOwnership: ProfileOwnership = ProfileOwnership.EMPTY
		private const val PER_USER_RANGE = 100000
		private const val TAG = "Prism.Users"
	}
}
