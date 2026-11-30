package com.yzddmr6.prismspace.prism.compose.vm

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.yzddmr6.prismspace.MainActivity
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.nav.whenResumed
import com.yzddmr6.prismspace.prism.compose.space.CreateSpaceResult
import com.yzddmr6.prismspace.prism.compose.space.KnownSpace
import com.yzddmr6.prismspace.prism.compose.space.OwnerFact
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.SpaceCategory
import com.yzddmr6.prismspace.prism.compose.space.SpaceProvisioningEngine.CREATE_OPERATION
import com.yzddmr6.prismspace.prism.compose.space.UserKind
import com.yzddmr6.prismspace.prism.compose.space.currentSpaceCatalog
import com.yzddmr6.prismspace.prism.compose.space.slotHolder
import com.yzddmr6.prismspace.prism.failure.FailureDialog
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.util.PrismLocale

/**
 * The catalogue failure of a creation result; null for success and for a creation still converging
 * (not a failure: [ProvisioningFeedbackBridge.showCreatePending]). The slot being taken by another
 * work profile (or a vendor app-twin feature) is said as such, never as "this device allows one
 * dual space".
 */
fun createSpaceFailure(result: CreateSpaceResult): Failure? = when (result) {
    is CreateSpaceResult.Success -> null
    is CreateSpaceResult.CapReached -> Failure(FailureReason.UserLimitReached, CREATE_OPERATION, "max users=${result.max}")
    CreateSpaceResult.ManagedProfileLimitReached -> Failure(FailureReason.WorkProfileSlotOccupied, CREATE_OPERATION, "pm: managed profile limit")
    CreateSpaceResult.StateRefreshFailed -> Failure(FailureReason.SpaceStateUnknown, CREATE_OPERATION, "preflight state unreadable")
    is CreateSpaceResult.BlockedByState -> Failure(
        if (result.state is SpaceState.OrphanProfile || result.state is SpaceState.ForeignProfile) FailureReason.WorkProfileSlotOccupied
        else FailureReason.SpaceAlreadyExists,
        CREATE_OPERATION,
        "blocked by state=${result.state}",
        result.state.userId,
    )
    is CreateSpaceResult.ConvergencePending -> null
    is CreateSpaceResult.Failed -> Failure(result.reason, CREATE_OPERATION, result.detail)
}

/** The slot holder as the slot-occupied failure names it (which of the three kinds it is). */
internal fun slotHolderLabel(context: Context, space: KnownSpace): String {
    val res = PrismLocale.wrap(context)
    val owner = space.owner
    return when {
        space.category == SpaceCategory.Leftover -> res.getString(R.string.lz_slot_holder_leftover, space.userId)
        space.kind == UserKind.Clone -> res.getString(R.string.lz_slot_holder_clone, space.userId)
        owner is OwnerFact.Package -> res.getString(R.string.lz_slot_holder_owned, ownerAppLabel(context, owner.packageName), space.userId)
        else -> res.getString(R.string.lz_slot_holder_managed, space.userId)
    }
}

/** The installed app's label in the main space, or its package name. */
internal fun ownerAppLabel(context: Context, packageName: String): String = runCatching {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
}.getOrDefault(packageName)

/** Java bridge for the setup Activity shell: one failure dialog from the one presenter. */
object ProvisioningFeedbackBridge {
    /** "An existing space / the slot is taken" leads to PrismSpace's space section, naming the holder when a fact knows it. */
    @JvmStatic fun showCreateFailure(activity: Activity, result: CreateSpaceResult) {
        val failure = createSpaceFailure(result) ?: return
        val toSpaceSection = failure.reason == FailureReason.WorkProfileSlotOccupied || failure.reason == FailureReason.SpaceAlreadyExists
        val subject = if (failure.reason == FailureReason.WorkProfileSlotOccupied)
            slotHolder(currentSpaceCatalog(activity))?.let { slotHolderLabel(activity, it) } else null
        FailureDialog.show(activity, failure, subject, if (toSpaceSection) FailureAction.OpenSpaceSettings else null)
    }

    /** The privileged creation converged: say so, then hand over to the app shell. */
    @JvmStatic fun showCreateSuccess(activity: Activity) {
        AppFeedbackBus.emit(ActionFeedback(PrismLocale.wrap(activity).getString(R.string.lz_space_created), isError = false))
        // After the creation's wait: only while the setup screen is in front, else when the user is back (design D7).
        whenResumed(activity, "create_success") {
            activity.startActivity(Intent(activity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            activity.finish()
        }
    }

    /** The space was created and is still converging: said as progress; the app shell then shows its live state. */
    @JvmStatic fun showCreatePending(activity: Activity) {
        AppFeedbackBus.emit(ActionFeedback(PrismLocale.wrap(activity).getString(R.string.lz_space_action_pending), isError = false))
        // After the creation's wait: only while the setup screen is in front, else when the user is back (design D7).
        whenResumed(activity, "create_pending") {
            activity.startActivity(Intent(activity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            activity.finish()
        }
    }

    /** The tapped button's channel could not be obtained: say which; never fall back to the other. */
    @JvmStatic fun showChannelUnavailable(activity: Activity, reason: PrivilegedResolution.Unavailable.Reason) =
        FailureDialog.show(activity, Failure(reason.failure, CREATE_OPERATION, "button channel $reason"))
}
