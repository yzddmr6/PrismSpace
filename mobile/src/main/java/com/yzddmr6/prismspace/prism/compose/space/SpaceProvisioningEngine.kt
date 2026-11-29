package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import android.content.pm.LauncherApps
import android.os.SystemClock
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.util.DeviceAdmins
import com.yzddmr6.prismspace.util.Hacks
import com.yzddmr6.prismspace.util.Modules
import com.yzddmr6.prismspace.util.UserHandles
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.prism.service.ProfileEntryLauncher
import com.yzddmr6.prismspace.settings.PrismSettingsActivity
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.space.SpaceStateClassifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

/** Privileged create/delete of PrismSpace-managed profile spaces. PUBLIC APIs only;
 *  pure parsing/decisions delegated to SpaceProvisioningParsers. Activity-free.
 *  The command transaction is transport-agnostic; the caller passes the shell it resolved through
 *  [PrivilegedExecutor], so exactly one channel is used per operation and none is chosen here. */
object SpaceProvisioningEngine {

    private const val DEFAULT_MAX_USERS_SETPROP = 10  // historical fw.max_users AOSP default; used only when the real cap is Unknown

    private fun maxUsersProperty(): String? =
        (Hacks.SystemProperties_get.invoke(MAX_USERS_PROPERTY).statically() as? String)?.takeIf { it.isNotBlank() }

    private fun maxUsers(): Int? {
        val property = maxUsersProperty()?.toIntOrNull()
        val resource = runCatching {
                val r = android.content.res.Resources.getSystem()
                val id = r.getIdentifier("config_multiuserMaximumUsers", "integer", "android")
                if (id == 0) null else r.getInteger(id)
            }.getOrNull()
        return effectiveMaxUsers(property, resource)
    }

    fun probeMaxSpaces(): SpaceCapProbe =
        computeCap(maxUsers(), if (Users.hasProfile()) 1 else 0)

    /** Worker-thread entry for the Java setup shell; never call on the main thread. */
    @JvmStatic fun createSpaceBlocking(context: Context, shell: PrivilegedShell): CreateSpaceResult =
        runBlocking { createSpace(context, shell) }

    suspend fun createSpace(context: Context, shell: PrivilegedShell): CreateSpaceResult = withContext(Dispatchers.IO) {
        val stateRepository = SpaceStateRepository(context)
        val preflight = stateRepository.preflightCreate()
            ?: return@withContext CreateSpaceResult.StateRefreshFailed
        if (!SpaceStateClassifier.ownProfileAbsent(preflight)) {
            DiagnosticLog.w(TAG, "privileged create blocked by state=$preflight")
            return@withContext CreateSpaceResult.BlockedByState(preflight)
        }
        val probe = probeMaxSpaces()
        (probe as? SpaceCapProbe.Known)
            ?.takeIf { it.current >= it.max }
            ?.let { return@withContext CreateSpaceResult.CapReached(it.max) }
        val cap = (probe as? SpaceCapProbe.Known)?.max ?: DEFAULT_MAX_USERS_SETPROP
        val maxUsersOriginal = maxUsersProperty()
        val admin = DeviceAdmins.getComponentName(context).flattenToString()
        val command = buildRootProvisioningCommand(
            RootProvisioningCommandInput(
                parentUserId = Users.currentId(),
                temporaryMaxUsers = cap,
                packageName = Modules.MODULE_ENGINE,
                adminComponent = admin,
                maxUsersOriginal = maxUsersOriginal,
            ),
        )
        ProvisioningSideEffects.logMaxUsersWrite(maxUsersOriginal, cap)
        SpaceProvisioningTracker.markStarted()
        val output = try {
            runDetachedProvisioningTransaction(shell, command)
        } catch (e: RuntimeException) {
            SpaceProvisioningTracker.clear()
            return@withContext CreateSpaceResult.Failed(FailureReason.Unexpected, "transport=${shell.name} shell failed: " + e.failureDetail(), analyticsPhase = 2)
        }
        val create = parsePmCreateOutput(output)
        when (create) {
            PmCreateOutcome.LimitReached -> {
                DiagnosticLog.w(TAG, "privileged create blocked: device max-users cap=$cap transport=${shell.name}")
                SpaceProvisioningTracker.clear()
                return@withContext CreateSpaceResult.CapReached(cap)
            }
            PmCreateOutcome.ManagedProfileLimit -> {
                DiagnosticLog.w(TAG, "privileged create blocked: managed profile slot occupied transport=${shell.name}")
                SpaceProvisioningTracker.clear()
                return@withContext CreateSpaceResult.ManagedProfileLimitReached
            }
            is PmCreateOutcome.Failed -> {
                SpaceProvisioningTracker.clear()
                return@withContext CreateSpaceResult.Failed(FailureReason.ProvisioningRefusedBySystem, "transport=${shell.name} pm create: ${create.reason}", analyticsPhase = 1)
            }
            is PmCreateOutcome.Created -> Unit
        }
        val pid = (create as PmCreateOutcome.Created).userId
        if (!provisioningCompleted(output, pid)) {
            SpaceProvisioningTracker.clear()
            val reason = provisioningFailure(output) ?: "provisioning transaction incomplete"
            return@withContext CreateSpaceResult.Failed(FailureReason.SpaceIncomplete, "user=$pid transport=${shell.name} $reason", analyticsPhase = 2)
        }
        // The privileged path never runs the system provisioning flow, so no provisioning
        // broadcast is guaranteed (HyperOS 1 evidence). Drive profile-side convergence through
        // the always-on trampoline — the channel that does not depend on ROM behavior.
        val pending = UserHandles.of(pid)
        ProfileEntryLauncher.startConvergence(context, pending)
        val la = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        // Success is convergence, not "transaction exited 0": wait until the profile-side
        // launcher entry is actually enabled (the marker definition itself). Package
        // resolvability alone passed on a half-provisioned HyperOS 1 profile — never again.
        if (!awaitProfileConvergence(la, pending)) {
            SpaceProvisioningTracker.clear()
            DiagnosticLog.w(TAG, "privileged create convergence timeout user=$pid transport=${shell.name}")
            return@withContext CreateSpaceResult.ConvergenceTimeout(pid)
        }
        SpaceProvisioningTracker.markReturnedSuccess()
        DiagnosticLog.i(TAG, "privileged create success user=$pid transport=${shell.name}")
        return@withContext CreateSpaceResult.Success(pid)
    }

    private suspend fun awaitProfileConvergence(la: LauncherApps, profile: android.os.UserHandle): Boolean {
        val deadline = SystemClock.elapsedRealtime() + PROFILE_CONVERGENCE_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val converged = runCatching {
                la.getActivityList(Modules.MODULE_ENGINE, profile).orEmpty()
                    .any { it.componentName.className == PrismSettingsActivity::class.java.name }
            }.getOrDefault(false)
            if (converged) return true
            delay(PROFILE_CONVERGENCE_POLL_MS)
        }
        return false
    }

    /**
     * The privileged route: one shell command verifies the deletable scope and only then removes
     * [userId]; success is the user being gone from the main space's view ([visible]: it was in the
     * public profile list) and from the full user list.
     */
    suspend fun deleteSpace(context: Context, userId: Int, visible: Boolean, shell: PrivilegedShell): RemovalRun = withContext(Dispatchers.IO) {
        val output = shell.run(buildVerifiedRootRemovalCommand(userId, Users.currentId(), Modules.MODULE_ENGINE))
        rootRemovalRefusal(output)?.let { refusal ->
            DiagnosticLog.w(TAG, "privileged delete refused user=$userId transport=${shell.name} reason=$refusal")
            return@withContext RemovalRun.NotSent(
                Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "route=privileged transport=${shell.name} refused=$refusal", userId),
            )
        }
        val removal = parsePmRemoveOutput(output)
        // A refusal printed by pm is final; without output (transport) the effect is unknown and checked.
        val refusedByPm = removal is PmRemoveOutcome.Failed && removal.reason != null
        val gone = !refusedByPm && SpaceDeletionCoordinator.awaitProfileRemoval(context, userId, requireListed = !visible) {
            parseListedUserIds(shell.run("pm list users"))
        }
        SpaceStateRepository(context).refresh("privileged_delete")
        when {
            gone -> RemovalRun.Removed.also { DiagnosticLog.i(TAG, "privileged delete success user=$userId transport=${shell.name}") }
            removal is PmRemoveOutcome.Failed -> RemovalRun.SentFailed(
                Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "route=privileged transport=${shell.name} pm remove: ${removal.reason}", userId),
            )
            else -> RemovalRun.SentFailed(
                Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "route=privileged transport=${shell.name} removal not confirmed", userId),
            )
        }
    }

    /**
     * Runs the detached transaction and polls its output file. The file lives in
     * /data/local/tmp because a shell-uid transaction cannot write the app-private
     * directory (0700), while every transport can write there and the app can read
     * it back; removal goes through the transport since the file is not ours.
     */
    private suspend fun runDetachedProvisioningTransaction(shell: PrivilegedShell, command: String): List<String>? {
        val outputFile = File(ROOT_TRANSACTION_OUTPUT_PATH)
        runCatching { outputFile.delete() }   // stale output from an older run must not fake completion
        val pid = shell.run(detachedRootProvisioningLauncher(command, outputFile.absolutePath))
            ?.asSequence()
            ?.map(String::trim)
            ?.mapNotNull(String::toLongOrNull)
            ?.lastOrNull()
            ?: return null
        val deadline = SystemClock.elapsedRealtime() + ROOT_TRANSACTION_TIMEOUT_MS
        var lines = emptyList<String>()
        while (SystemClock.elapsedRealtime() < deadline) {
            lines = runCatching { outputFile.readLines() }.getOrDefault(emptyList())
            if (provisioningTransactionFinished(lines)) {
                shell.run("rm -f ${shellQuote(outputFile.absolutePath)}")
                return lines
            }
            delay(ROOT_TRANSACTION_POLL_MS)
        }
        shell.run("kill -TERM $pid")
        delay(ROOT_TRANSACTION_POLL_MS)
        lines = runCatching { outputFile.readLines() }.getOrDefault(lines)
        shell.run("rm -f ${shellQuote(outputFile.absolutePath)}")
        return lines + "PRISM_PROVISION_FAILED stage=timeout"
    }

    private const val TAG = "Prism.SpaceProvision"
    const val DELETE_OPERATION = "space.delete"
    const val CREATE_OPERATION = "space.create"
    private const val ROOT_TRANSACTION_OUTPUT_PATH = "/data/local/tmp/prism-provisioning-transaction.log"
    private const val ROOT_TRANSACTION_TIMEOUT_MS = 120_000L
    private const val ROOT_TRANSACTION_POLL_MS = 200L
    private const val PROFILE_CONVERGENCE_TIMEOUT_MS = 45_000L
    private const val PROFILE_CONVERGENCE_POLL_MS = 500L
}
