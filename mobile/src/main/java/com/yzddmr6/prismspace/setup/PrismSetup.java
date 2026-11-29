package com.yzddmr6.prismspace.setup;

import static com.yzddmr6.prismspace.analytics.Analytics.Param.CONTENT;

import android.app.Activity;
import android.app.ProgressDialog;

import androidx.annotation.Nullable;

import com.yzddmr6.prismspace.prism.compose.nav.SystemAppPickerPrompt;
import com.yzddmr6.prismspace.analytics.Analytics;
import com.yzddmr6.prismspace.mobile.R;
import com.yzddmr6.prismspace.prism.compose.space.CreateSpaceResult;
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution;
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedShell;
import com.yzddmr6.prismspace.prism.compose.space.RootSetupPresentation;
import com.yzddmr6.prismspace.prism.compose.space.RootSetupResultMapping;
import com.yzddmr6.prismspace.prism.compose.space.RootSetupUiOutcome;
import com.yzddmr6.prismspace.prism.compose.space.SpaceProvisioningEngine;
import com.yzddmr6.prismspace.prism.compose.vm.ProvisioningFeedbackBridge;
import com.yzddmr6.prismspace.util.SafeAsyncTask;

/**
 * Implementation of PrismSpace / MainSpace setup & shutdown.
 *
 * Created by Oasis on 2017/3/8.
 */
public class PrismSetup {

	/**
	 * Privileged space creation (setup wizard fallback) through the shell the tapped button's
	 * channel resolved to. Exactly that one channel is used; none is chosen here.
	 */
	public static void startPrivilegedSetup(final Activity activity, final PrivilegedShell shell) {
		final ProgressDialog progress = ProgressDialog.show(activity, null, activity.getString(R.string.setup_root_profile_progress), true);
		SafeAsyncTask.execute(activity,
				context -> SpaceProvisioningEngine.createSpaceBlocking(context, shell),
				(context, result) -> showRootSetupResult(context, progress, result));
	}

	/** The space-state precheck refused creation before any channel was resolved. */
	public static void showPrivilegedSetupRefused(final Activity activity, final CreateSpaceResult result) {
		showRootSetupResult(activity, null, result);
	}

	/** The button's channel could not be obtained: say which, and never fall back to the other one. */
	public static void showPrivilegedChannelUnavailable(final Activity activity, final PrivilegedResolution.Unavailable.Reason reason) {
		if (reason == PrivilegedResolution.Unavailable.Reason.ShizukuNotAuthorized) {
			Analytics.$().event("setup_prism_shizuku_denied").send();
		} else {
			Analytics.$().event("setup_prism_root_failed").withRaw("phase", "1")
					.with(CONTENT, reason.name()).send();
		}
		ProvisioningFeedbackBridge.showChannelUnavailable(activity, reason);
	}

	private static void showRootSetupResult(final Activity activity, final @Nullable ProgressDialog progress,
	                                        final CreateSpaceResult result) {
		final RootSetupPresentation presentation = RootSetupResultMapping.presentation(result);
		dismissProgress(progress);
		if (presentation.getOutcome() == RootSetupUiOutcome.Success) {
			Analytics.$().event("setup_prism_root_done").send();
			// Ask which system apps to bring in; the profile-side status decides if it is still due.
			SystemAppPickerPrompt.markExpected(activity,
					result instanceof CreateSpaceResult.Success ? ((CreateSpaceResult.Success) result).getUserId() : null);
			ProvisioningFeedbackBridge.showCreateSuccess(activity);
			return;
		}
		if (presentation.getOutcome() == RootSetupUiOutcome.Pending) {
			Analytics.$().event("setup_prism_root_pending").send();
			ProvisioningFeedbackBridge.showCreatePending(activity);
			return;
		}
		if (presentation.getOutcome() == RootSetupUiOutcome.ExistingProfile) {
			Analytics.$().event("setup_prism_root_skipped").withRaw("reason", "existing_profile").send();
		} else {
			final int phase = presentation.getAnalyticsPhase() == null ? 2 : presentation.getAnalyticsPhase();
			Analytics.$().event("setup_prism_root_failed")
					.withRaw("phase", String.valueOf(phase))
					.with(CONTENT, result.toString()).send();
		}
		ProvisioningFeedbackBridge.showCreateFailure(activity, result);
	}

	private static void dismissProgress(final @Nullable ProgressDialog progress) {
		if (progress != null && progress.isShowing()) progress.dismiss();
	}
}
