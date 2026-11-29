package com.yzddmr6.prismspace.bridge

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.preference.PreferenceManager
import android.provider.Settings
import com.yzddmr6.prismspace.appops.AppOpsHelper
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.provisioning.ProvisionProgress
import com.yzddmr6.prismspace.shuttle.ShuttleProvider
import com.yzddmr6.prismspace.util.DevicePolicies
import com.yzddmr6.prismspace.util.UserHandles
import com.yzddmr6.prismspace.util.Users

const val ACTION_START_PROFILE_DEACTIVATION = "com.yzddmr6.prismspace.action.START_PROFILE_DEACTIVATION"
const val EXTRA_PROFILE_USER_ID = "com.yzddmr6.prismspace.extra.PROFILE_USER_ID"

internal object CoreBridgeOperations {
    /** Each fact is answered on its own; one that cannot be read is null, never false. */
    fun queryProfileProvisioningFacts(context: Context) = ProfileProvisioningFactsDto(
        profileOwner = runCatching { DevicePolicies(context).isProfileOwner }
            .onFailure { DiagnosticLog.w(TAG, "profile owner fact unavailable", it) }.getOrNull(),
        provisionComplete = profileProvisioningComplete(context),
    )

    fun triggerIncrementalProvisioning(context: Context): Boolean {
        if (!DevicePolicies(context).isProfileOwner) return false
        val intent = Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE)
            .setComponent(ComponentName(context.packageName, PROVISIONING_SERVICE))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
        else context.startService(intent)
        return true
    }

    fun wipeProfile(context: Context): Boolean = ProfileWipe.wipeSelf(context)

    fun queryIsProfileOwner(context: Context) = DevicePolicies(context).isProfileOwner

    fun establishBackwardGrant(context: Context) = ShuttleProvider.establishBackwardGrant(context)

    fun setAppOpMode(context: Context, packageName: String, op: Int, mode: Int, uid: Int) {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) { "App-op delegation requires Android P" }
        require(UserHandles.getUserId(uid) == Users.currentId()) { "UID does not belong to command user" }
        AppOpsHelper(context).setMode(packageName, op, mode, uid)
    }

    fun startProfileDeactivation(context: Context, profileUserId: Int) {
        requireNotNull(BridgeTargets.profile(profileUserId)) { "Unmanaged profile $profileUserId" }
        val implicit = Intent(ACTION_START_PROFILE_DEACTIVATION)
            .setPackage(context.packageName)
            .putExtra(EXTRA_PROFILE_USER_ID, profileUserId)
        val component = requireNotNull(context.packageManager.resolveService(implicit, 0)?.serviceInfo) {
            "Profile deactivation service is unavailable"
        }.let { ComponentName(it.packageName, it.name) }
        context.startService(implicit.setComponent(component))
    }

    fun openAppDetails(context: Context, packageName: String) {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** Creates an immutable, one-use confirmation in the target profile. The foreground parent
     *  sends it with its visible-activity launch privileges; calling startActivity here would be
     *  silently blocked by Android's background activity restrictions. The creator user fixes
     *  the uninstall target, and the sender cannot change the package or inject user extras. */
    fun requestAppUninstall(context: Context, packageName: String): UninstallLaunchDto =
        when (val spec = uninstallIntentSpec(packageName, context.packageName)) {
            is UninstallIntentSpec.Refused -> UninstallLaunchDto(UninstallLaunchKind.Failed, spec.reason)
            is UninstallIntentSpec.Launch -> try {
                check(DevicePolicies(context).isProfileOwner) { "not_profile_owner" }
                val intent = Intent(spec.action, Uri.parse(spec.packageUri))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val handler = context.packageManager.resolveActivity(intent, PackageManager.MATCH_SYSTEM_ONLY)
                    ?.activityInfo ?: error("no_system_uninstaller")
                intent.component = ComponentName(handler.packageName, handler.name)
                val confirmation = PendingIntent.getActivity(context, 0, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT)
                UninstallLaunchDto(UninstallLaunchKind.Prepared, confirmation = confirmation)
            } catch (error: RuntimeException) {
                DiagnosticLog.w(TAG, "profile uninstall launch failed pkg=$packageName exception=${error.javaClass.name}")
                UninstallLaunchDto(UninstallLaunchKind.Failed, error.javaClass.simpleName)
            }
        }

    fun openDiagnosticsSnapshot(context: Context): DiagnosticsSnapshotSessionDto =
        DiagnosticLog.openChunkedSnapshot(context).let { session ->
            DiagnosticsSnapshotSessionDto(session.token, session.totalLength)
        }

    fun readDiagnosticsChunk(context: Context, token: String, offset: Long): DiagnosticsChunkResultDto =
        DiagnosticLog.readChunkedSnapshot(token, offset, DIAGNOSTICS_CHUNK_BYTES)
            ?.let { DiagnosticsChunkDto(it.bytes, it.eof) }
            ?: DiagnosticsSnapshotInvalid

    fun closeDiagnosticsSnapshot(context: Context, token: String) =
        DiagnosticLog.closeChunkedSnapshot(token)
}

/**
 * This profile's named fact "provisioning complete" ([ProvisionProgress.provisioningComplete]):
 * the recorded progress says completed and the profile is enabled. Null when either cannot be read
 * (e.g. credential-encrypted preferences while the profile is locked).
 */
fun profileProvisioningComplete(context: Context): Boolean? {
    val state = runCatching {
        @Suppress("DEPRECATION")
        PreferenceManager.getDefaultSharedPreferences(context).getInt(ProvisionProgress.KEY, ProvisionProgress.NONE)
    }.onFailure { DiagnosticLog.w(TAG, "provision progress unreadable", it) }.getOrNull() ?: return null
    val enabled = runCatching { Users.isCurrentProfileEnabled(context) }
        .onFailure { DiagnosticLog.w(TAG, "profile enabled fact unreadable", it) }.getOrNull() ?: return null
    return ProvisionProgress.provisioningComplete(state, enabled)
}

/** Gate for profile-side package events crossing users: only a definite "complete" lets them through. */
fun isProfileProvisioningComplete(context: Context): Boolean = profileProvisioningComplete(context) == true

/** The only irreversible profile-local data erasure primitive. */
object ProfileWipe {
    fun wipeSelf(context: Context): Boolean {
        val policies = DevicePolicies(context)
        if (!policies.isProfileOwner) return false
        policies.manager.wipeData(0)
        return true
    }
}

/**
 * Pure, JVM-testable spec for the profile-side system-uninstall intent. [Launch] carries exactly an
 * action and a package `Uri` — there is structurally no field through which a caller could name a
 * target user, so the uninstall confirmation can only ever run against the caller's own user.
 */
internal sealed interface UninstallIntentSpec {
    data class Launch(val action: String, val packageUri: String) : UninstallIntentSpec
    data class Refused(val reason: String) : UninstallIntentSpec
}

internal fun uninstallIntentSpec(packageName: String, selfPackageName: String): UninstallIntentSpec = when {
    packageName.isBlank() -> UninstallIntentSpec.Refused("blank_package")
    packageName == selfPackageName -> UninstallIntentSpec.Refused("self_uninstall")
    else -> UninstallIntentSpec.Launch(Intent.ACTION_UNINSTALL_PACKAGE, "package:$packageName")
}

private const val PROVISIONING_SERVICE = "com.yzddmr6.prismspace.provisioning.PrismProvisioning"
private const val TAG = "Prism.CoreOps"
