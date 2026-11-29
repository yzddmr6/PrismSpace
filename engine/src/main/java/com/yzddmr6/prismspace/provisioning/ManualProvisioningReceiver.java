package com.yzddmr6.prismspace.provisioning;

import static android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
import static android.content.pm.PackageManager.DONT_KILL_APP;

import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.yzddmr6.prismspace.analytics.DiagnosticLog;
import com.yzddmr6.prismspace.util.DevicePolicies;
import com.yzddmr6.prismspace.util.Users;

/**
 * Receiver for starting post-provisioning procedure for manual provisioning.
 *
 * The enabled state of this receiver in managed profile also serves as an indication of pending manual provisioning.
 *
 * Created by Oasis on 2017/4/8.
 */
public class ManualProvisioningReceiver extends BroadcastReceiver { // Full class name must start with "com.yzddmr6.prismspace.provision", see MainActivity.onCreateInProfile()

	@Override public void onReceive(final Context context, final Intent intent) {
		final String action = intent.getAction();
		if (action == null || Intent.ACTION_USER_INITIALIZE.equals(action)) {
			final boolean inParent = Users.isParentProfile();
			final boolean enabled = ! inParent && Users.isCurrentProfileEnabled(context);
			final boolean owner = ! inParent && new DevicePolicies(context).isProfileOwner();
			final ManualProvisioningDecision.Verdict verdict = ManualProvisioningDecision.decide(inParent, enabled, owner);
			DiagnosticLog.INSTANCE.i(TAG, "user_initialize action=" + action + " enabled=" + enabled + " owner=" + owner + " verdict=" + verdict);
			// Not enabled yet = the system provisioning flow is running; it completes through PROVISIONING_SUCCESSFUL.
			if (verdict != ManualProvisioningDecision.Verdict.StartManualProvisioning) return;
			Log.i(TAG, (action != null ? "User initialized: " : "Provisioning resumed: ") + Users.toId(android.os.Process.myUserHandle()));
			PrismProvisioning.start(context, action);

			context.getPackageManager().setComponentEnabledSetting(new ComponentName(context, getClass()), COMPONENT_ENABLED_STATE_DISABLED, DONT_KILL_APP);	// Disable self
		} else if (DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED.equals(action)){
			Log.i(TAG, "Device owner changed.");
			if (new DevicePolicies(context).isActiveDeviceOwner()) PrismProvisioning.start(context, action);
		}
	}

	private static final String TAG = ManualProvisioningReceiver.class.getSimpleName();
}
