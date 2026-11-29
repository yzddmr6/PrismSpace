package com.yzddmr6.prismspace.prism.service

import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.util.Users.Companion.toId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.RequestAppUninstall
import com.yzddmr6.prismspace.bridge.UninstallLaunchKind
import com.yzddmr6.prismspace.shuttle.DEFAULT_SYNC_TIMEOUT_MS

/**
 * Asks the managed profile to present the system uninstaller for a clone.
 *
 * The uninstall confirmation is created inside the profile and sent by the foreground parent,
 * so its immutable creator user fixes the target to the profile (issue #6). There is
 * deliberately no user-0 fallback: any failure is reported, never rerouted.
 */
internal class ProfileUninstallLauncher {

    sealed interface Result {
        data object Launched : Result

        data class Failed(val failure: Failure) : Result
    }

    suspend fun requestUninstall(context: Context, packageName: String, targetUserId: Int, canLaunch: () -> Boolean): Result {
        val command = RequestAppUninstall(packageName)
        val target = BridgeTargets.profile(targetUserId)
            ?: return Result.Failed(Failure(FailureReason.SpaceMissing, command.id, "pkg=$packageName", targetUserId))
        val bridge = withContext(Dispatchers.IO) {
            runProfileBridgeOperation(context, target = target, timeoutMs = DEFAULT_SYNC_TIMEOUT_MS, command = command)
        }
        return when (bridge) {
            is ShuttleOutcome.Value -> when (val outcome = bridge.value) {
                null -> Result.Failed(Failure(FailureReason.Unexpected, command.id, "pkg=$packageName empty result", targetUserId))
                else -> when (outcome.kind) {
                    UninstallLaunchKind.Prepared -> sendConfirmation(context, packageName, targetUserId, outcome.confirmation, canLaunch)
                    // The dual space reports its own refusal as a short diagnostic string; it is
                    // evidence, not a reason to guess from.
                    UninstallLaunchKind.Failed -> Result.Failed(
                        Failure(FailureReason.Unexpected, command.id, "pkg=$packageName profile=${outcome.reason ?: "unknown"}", targetUserId),
                    )
                }
            }
            is ShuttleOutcome.Failed -> Result.Failed(bridge.failure)
        }
    }

    /** Only this foreground boundary may send the profile-owned confirmation. */
    private suspend fun sendConfirmation(
        context: Context,
        packageName: String,
        targetUserId: Int,
        confirmation: PendingIntent?,
        canLaunch: () -> Boolean,
    ): Result = withContext(Dispatchers.Main) {
        fun failed(detail: String) =
            Result.Failed(Failure(FailureReason.Unexpected, SEND_OPERATION, "pkg=$packageName $detail", targetUserId))
        if (confirmation == null) return@withContext failed("missing_confirmation")
        if (confirmation.creatorPackage != context.packageName || confirmation.creatorUserHandle.toId() != targetUserId)
            return@withContext failed("wrong_confirmation_owner")
        if (!canLaunch()) {
            confirmation.cancel()
            return@withContext failed("host_not_resumed")
        }
        try {
            val options = if (Build.VERSION.SDK_INT >= 34) ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                .toBundle() else null
            confirmation.send(context, 0, null, null, null, null, options)
            Result.Launched
        } catch (error: Exception) {
            failed(error.failureDetail())
        }
    }

    private companion object {
        private const val SEND_OPERATION = "app.send_uninstall_confirmation"
    }
}
