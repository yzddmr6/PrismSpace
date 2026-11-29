package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import android.content.pm.LauncherApps
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.bridge.Bridge
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.QueryProfileProvisioningFacts
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.util.DeviceAdmins
import com.yzddmr6.prismspace.util.Hacks
import com.yzddmr6.prismspace.util.Modules
import com.yzddmr6.prismspace.util.UserHandles
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import com.yzddmr6.prismspace.prism.service.ProfileEntryLauncher
import com.yzddmr6.prismspace.settings.PrismSettingsActivity
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.space.SpaceStateClassifier
import kotlinx.coroutines.Dispatchers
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
        // Success is convergence, not "transaction exited 0": wait until the profile itself says
        // provisioning is complete. Neither package resolvability (passed on a half-provisioned
        // HyperOS 1 profile) nor the marker (lit by the entry enabler as soon as we own the profile,
        // seconds before convergence ends) is that fact.
        val converged = awaitFact(
            read = { provisioningConverged(context, la, pending) },
            isSeen = { it },
            capMs = SPACE_CONVERGENCE_CAP_MS,
            pollMs = PROFILE_CONVERGENCE_POLL_MS,
        )
        if (converged is FactWait.NotYet) {
            // Not converged yet is not "incomplete": the user exists and the profile side keeps going.
            SpaceProvisioningTracker.clear()
            DiagnosticLog.w(TAG, "privileged create convergence pending user=$pid transport=${shell.name}")
            return@withContext CreateSpaceResult.ConvergencePending(pid)
        }
        SpaceProvisioningTracker.markReturnedSuccess()
        DiagnosticLog.i(TAG, "privileged create success user=$pid transport=${shell.name}")
        return@withContext CreateSpaceResult.Success(pid)
    }

    /**
     * The one completion criterion of a privileged creation: the profile's own provisioning-complete
     * fact. The entry (marker) is only the precondition for asking — without it the bridge cannot
     * reach the profile. Null (unknown) and false are "not yet", never success.
     */
    private fun provisioningConverged(context: Context, la: LauncherApps, profile: android.os.UserHandle): Boolean? {
        val entryEnabled = runCatching {
            la.getActivityList(Modules.MODULE_ENGINE, profile).orEmpty()
                .any { it.componentName.className == PrismSettingsActivity::class.java.name }
        }.getOrNull() ?: return null
        if (!entryEnabled) return false
        return provisioningCompleteFact(context, profile)
    }

    /** The profile's own named fact (see `ProvisionProgress.provisioningComplete`); null when it cannot be asked. */
    private fun provisioningCompleteFact(context: Context, profile: android.os.UserHandle): Boolean? {
        val target = BridgeTargets.profileFresh(context, profile.toId()) ?: return null
        return (Bridge.inProfile(context, target).execute(QueryProfileProvisioningFacts, timeoutMs = 1_500L) as? ShuttleOutcome.Value)
            ?.value?.provisionComplete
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
            // The full listing that also says "being removed" (dumpsys user prints <removing>).
            parseDumpsysUsers(shell.run("dumpsys user")).takeIf { it.isNotEmpty() }?.let { users ->
                val user = users.firstOrNull { it.userId == userId }
                when { user == null -> RemovalFact.Gone; user.removing -> RemovalFact.Removing; else -> RemovalFact.Listed }
            }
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
     * Past its cap the transaction is ours to stop (design D6): the whole process group
     * (setsid made the pid its leader) gets TERM, whose trap rolls the half-created user back
     * and restores `fw.max_users`; the verdict waits for that rollback to be written.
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
        val output = { runCatching { outputFile.readLines() }.getOrDefault(emptyList()) }
        val ended = awaitFact(read = output, isSeen = ::provisioningTransactionFinished,
            capMs = ROOT_TRANSACTION_TIMEOUT_MS, pollMs = ROOT_TRANSACTION_POLL_MS)
        if (ended is FactWait.Seen) {
            shell.run("rm -f ${shellQuote(outputFile.absolutePath)}")
            return ended.fact
        }
        shell.run(stopTransactionGroupCommand(pid))
        val rolledBack = awaitFact(read = output, isSeen = ::provisioningTransactionFinished,
            capMs = ROOT_ROLLBACK_CAP_MS, pollMs = ROOT_TRANSACTION_POLL_MS)
        shell.run("rm -f ${shellQuote(outputFile.absolutePath)}")
        DiagnosticLog.w(TAG, "privileged create transaction stopped after cap pid=$pid " +
            "rollback=${if (rolledBack is FactWait.Seen) "observed" else "not_observed"}")
        return when (rolledBack) {
            is FactWait.Seen -> rolledBack.fact
            is FactWait.NotYet -> rolledBack.last.orEmpty() + "PRISM_PROVISION_FAILED stage=timeout rollback=not_observed"
        }
    }

    private const val TAG = "Prism.SpaceProvision"
    const val DELETE_OPERATION = "space.delete"
    const val CREATE_OPERATION = "space.create"
    private const val ROOT_TRANSACTION_OUTPUT_PATH = "/data/local/tmp/prism-provisioning-transaction.log"
    private const val ROOT_TRANSACTION_TIMEOUT_MS = 120_000L
    /** The TERM trap's rollback is one `pm remove-user` plus a setprop. */
    private const val ROOT_ROLLBACK_CAP_MS = 30_000L
    private const val ROOT_TRANSACTION_POLL_MS = 200L
    private const val PROFILE_CONVERGENCE_POLL_MS = 500L
}
