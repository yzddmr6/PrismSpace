package com.yzddmr6.prismspace.prism.launch

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
import android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS
import android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES
import android.os.UserHandle
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.bridge.AwaitLaunchRelay
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.CrossProfileForwardingKind
import com.yzddmr6.prismspace.bridge.EnsureAppFreeToLaunch
import com.yzddmr6.prismspace.bridge.InstallCrossProfileForwarding
import com.yzddmr6.prismspace.bridge.RegisterLaunchRelay
import com.yzddmr6.prismspace.controller.CloneSuspendRecovery
import com.yzddmr6.prismspace.data.PrismAppListProvider
import com.yzddmr6.prismspace.data.helper.hidden
import com.yzddmr6.prismspace.data.helper.installed
import com.yzddmr6.prismspace.data.helper.suspended
import com.yzddmr6.prismspace.engine.CrossProfile
import com.yzddmr6.prismspace.engine.PrismManager
import com.yzddmr6.prismspace.engine.directLaunchFailure
import com.yzddmr6.prismspace.failure.RouteResult
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.prism.compose.space.ChannelSource
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedExecutorProvider
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepositoryProvider
import com.yzddmr6.prismspace.prism.compose.space.SpaceStateRepository
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.vm.dualLauncherEntry
import com.yzddmr6.prismspace.prism.service.runProfileBridgeOperation
import com.yzddmr6.prismspace.shuttle.DEFAULT_SYNC_TIMEOUT_MS
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import java.security.SecureRandom
import kotlinx.coroutines.withTimeoutOrNull

/** The process-wide opener: one in-flight set, so a repeated trigger for the same app is ignored. */
internal object AppOpening {
    private val opener = AppOpener(log = { DiagnosticLog.i(TAG, it) })

    /** Opens [pkg] in the dual space. [context] should be the foreground activity that was tapped. */
    suspend fun open(context: Context, pkg: String): OpenResult = opener.open(pkg, AndroidAppOpenPorts(context, Users.profile))

    private const val TAG = "Prism.AppOpen"
}

/** The real ports. [profile] is the dual space at the time of the tap. */
internal class AndroidAppOpenPorts(
    private val context: Context,
    private val profile: UserHandle?,
) : AppOpenPorts {
    private val app = context.applicationContext
    private val launcherApps get() = context.getSystemService(LauncherApps::class.java)!!
    private val target get() = profile?.let { BridgeTargets.profile(it.toId()) }

    override fun targetUser(): Int? = profile?.toId()

    override suspend fun usability(): SpaceUsability {
        // A cold process (a launcher shortcut) has no facts yet: collect once; a warm one reads its snapshot.
        val state = SpaceStateRepository(app)
        if (state.currentState() == null) withTimeoutOrNull(STATE_COLLECTION_TIMEOUT_MS) { state.refresh("app_open") }
        val repo = SpaceRepositoryProvider.get(app)
        return repo.dualSpace()?.let(repo::usabilityOf) ?: SpaceUsability.NotProvisioned
    }

    override fun facts(pkg: String): CloneFacts {
        val user = profile!!
        val entryAction = PrismAppListProvider.getInstance(app).snapshotEntryAction(user, pkg)
        val info = try {
            launcherApps.getApplicationInfo(pkg, MATCH_UNINSTALLED_PACKAGES, user)
        } catch (_: PackageManager.NameNotFoundException) {
            return CloneFacts(installed = false, hidden = false, suspended = false, launcherEntry = null, entryAction = entryAction)
        } catch (_: RuntimeException) {
            null
        } ?: return CloneFacts(installed = null, hidden = false, suspended = false, launcherEntry = null, entryAction = entryAction)
        return CloneFacts(
            installed = info.installed,
            hidden = info.hidden,
            suspended = info.suspended,
            launcherEntry = dualLauncherEntry(app, user, pkg, info.hidden, entryAction, visibleLauncherPackages = null),
            entryAction = entryAction,
        )
    }

    override fun ensureFree(pkg: String): ShuttleOutcome<String> =
        runProfileBridgeOperation(context, target = target, timeoutMs = DEFAULT_SYNC_TIMEOUT_MS, command = EnsureAppFreeToLaunch(pkg))

    override fun suspended(pkg: String): Boolean? = CloneSuspendRecovery.isSuspended(context, profile!!, pkg)

    override suspend fun privileged(): PrivilegedResolution =
        PrivilegedExecutorProvider.get(app).resolve(ChannelSource.SelectedMode)

    override fun privilegedUnsuspend(pkg: String, shell: PrivilegedShell): Boolean =
        CloneSuspendRecovery.privilegedUnsuspend(context, profile!!, pkg, shell)

    override fun startDirect(pkg: String): RouteResult<Unit> {
        if (LaunchDebugSwitch.forcesDirectFailure(app))
            return directLaunchFailure(SecurityException("debug switch: direct launch forced to fail"), pkg, profile!!.toId())
        return PrismManager.launchApp(context, pkg, profile!!)
    }

    override fun newNonce(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    override fun registerRelay(nonce: String, pkg: String, entryAction: String?): ShuttleOutcome<Boolean> =
        runProfileBridgeOperation(context, target = target, command = RegisterLaunchRelay(nonce, pkg, entryAction))

    override fun installRelayForwarding(): ShuttleOutcome<Boolean> =
        runProfileBridgeOperation(context, target = target, command = InstallCrossProfileForwarding(CrossProfileForwardingKind.AppLaunch))

    override fun sendRelay(nonce: String): RelaySend =
        sendLaunchRelay(context) { putExtra(CrossProfile.EXTRA_LAUNCH_RELAY_NONCE, nonce) }

    override fun awaitRelay(nonce: String): ShuttleOutcome<String> =
        runProfileBridgeOperation(context, target = target, timeoutMs = DEFAULT_SYNC_TIMEOUT_MS, command = AwaitLaunchRelay(nonce))

    override fun launcherComponent(pkg: String): String? = runCatching {
        launcherApps.getActivityList(pkg, profile!!).firstOrNull()?.componentName?.flattenToString()
    }.getOrNull()

    private companion object {
        const val STATE_COLLECTION_TIMEOUT_MS = 4_000L
        val random = SecureRandom()
    }
}

/**
 * Sends one [CrossProfile.ACTION_LAUNCH_RELAY] request to the dual space's relay page through the system
 * cross-profile forwarder, explicitly (never PrismSpace's own relay of this main user). [extras] says what
 * the request is: a launch nonce or the connect flag. [RelaySend.Sent] only means the forwarder was started.
 */
internal fun sendLaunchRelay(context: Context, extras: Intent.() -> Unit): RelaySend {
    val intent = Intent(CrossProfile.ACTION_LAUNCH_RELAY)
        .addCategory(CrossProfile.CATEGORY_MANAGED_PROFILE)
        .apply(extras)
    val forwarder = runCatching {
        context.packageManager.queryIntentActivities(intent, MATCH_DISABLED_COMPONENTS or MATCH_DEFAULT_ONLY)
            .firstOrNull { it.activityInfo.packageName == FORWARDER_PACKAGE }
            ?.activityInfo?.run { ComponentName(packageName, name) }
    }.getOrNull() ?: return RelaySend.NoForwarder
    return try {
        context.startActivity(intent.setComponent(forwarder)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        RelaySend.Sent
    } catch (e: RuntimeException) {
        RelaySend.Failed(e.failureDetail(1).take(160))
    }
}

private const val FORWARDER_PACKAGE = "android"
