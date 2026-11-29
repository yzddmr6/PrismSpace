package com.yzddmr6.prismspace

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserHandle
import com.yzddmr6.prismspace.shared.R
import com.yzddmr6.prismspace.util.DevicePolicies
import com.yzddmr6.prismspace.util.ProfileUser
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.ACTION_USER_INFO_CHANGED
import com.yzddmr6.prismspace.util.Users.Companion.EXTRA_USER_HANDLE
import com.yzddmr6.prismspace.util.Users.Companion.isParentProfile
import com.yzddmr6.prismspace.util.Users.Companion.toId
import com.yzddmr6.prismspace.util.sendProtectedBroadcastInternally

object PrismNameManager {

	@ProfileUser fun getName(context: Context) =
		getStore(context).getString(buildPrismNameKey(context), null) ?: getDefaultName(context)

	private fun getDefaultName(context: Context, profile: UserHandle = Users.current()): String {
		if (profile.isParentProfile()) return context.getString(R.string.mainland_name)
		val prismCount = Users.getProfileCount() - 1    // Only reached outside the parent profile.
		return if (prismCount > 1) getDefaultSpecificName(context, profile) else context.getString(R.string.default_space_name)
	}

	private fun getDefaultSpecificName(context: Context, profile: UserHandle = Users.current()) =
		when (val profileId = profile.toId()) {
			0    -> context.getString(R.string.mainland_name)
			10   -> context.getString(R.string.default_space0_name)
			11   -> context.getString(R.string.default_space1_name)
			12   -> context.getString(R.string.default_space2_name)
			13   -> context.getString(R.string.default_space3_name)
			else -> context.getString(R.string.default_spaceN_name, profileId) }

	@ProfileUser private fun saveProfileName(context: Context, name: String)
			= getStore(context).edit().putString(buildPrismNameKey(context), name).apply()

	@Suppress("DEPRECATION") private fun getStore(context: Context) =
		android.preference.PreferenceManager.getDefaultSharedPreferences(context.createDeviceProtectedStorageContext())

	private fun buildPrismNameKey(context: Context) = context.getString(R.string.key_space_name)

	@ProfileUser fun setName(context: Context, name: String) = applyName(context, name)

	// Extra spaces improve readability in system UI (for example, app uninstall confirmation).
	@ProfileUser private fun applyName(context: Context, name: String) {
		DevicePolicies(context).invoke(DevicePolicyManager::setProfileName, " $name ")
		saveProfileName(context, name)
		sendProtectedBroadcastInternally(context, Intent(ACTION_USER_INFO_CHANGED).putExtra(EXTRA_USER_HANDLE, Users.currentId()))
	}

	class NameInitializer: BroadcastReceiver() {

		override fun onReceive(context: Context, intent: Intent?) {
			if (intent?.action == Intent.ACTION_USER_INITIALIZE)
				applyName(context, getDefaultName(context))
		}
	}
}
