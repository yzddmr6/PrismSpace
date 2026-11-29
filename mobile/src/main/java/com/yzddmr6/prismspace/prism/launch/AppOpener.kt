package com.yzddmr6.prismspace.prism.launch

import com.yzddmr6.prismspace.engine.LAUNCH_OPERATION
import com.yzddmr6.prismspace.engine.launchReadinessFailure
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.LadderOutcome
import com.yzddmr6.prismspace.failure.Route
import com.yzddmr6.prismspace.failure.RouteResult
import com.yzddmr6.prismspace.failure.runLadder
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.vm.spaceUsabilityReason
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the opener knows about one clone before it touches anything. Null means "the query failed":
 * an unknown fact never blocks an open, only a definite one does.
 */
data class CloneFacts(
    val installed: Boolean?,
    val hidden: Boolean,
    val suspended: Boolean,
    /** Enabled launcher (or action) entry in the dual space. */
    val launcherEntry: Boolean?,
    /** Profile-side action entry of a package without a launcher activity (HyperOS Settings). */
    val entryAction: String?,
)

sealed interface OpenResult {
    data class Opened(val route: String) : OpenResult
    /** The same app is already being opened; this trigger is dropped without any effect. */
    object Ignored : OpenResult
    data class Failed(val failure: Failure) : OpenResult
}

sealed interface RelaySend {
    object Sent : RelaySend
    /** The system cross-profile forwarder does not resolve the relay request (filter missing). */
    object NoForwarder : RelaySend
    data class Failed(val detail: String) : RelaySend
}

/** Every Android, bridge and privileged touch of one open; faked on the JVM. All calls run off the main thread. */
interface AppOpenPorts {
    /** The dual space's user id, or null when PrismSpace owns none. */
    fun targetUser(): Int?
    suspend fun usability(): SpaceUsability
    fun facts(pkg: String): CloneFacts
    /** One bridge call: unhide + unsuspend + re-verify in the dual space; the readiness code ("" = free). */
    fun ensureFree(pkg: String): ShuttleOutcome<String>
    /** Main-side re-check of the suspended flag; null when the query failed. */
    fun suspended(pkg: String): Boolean?
    /** The selected mode's channel, resolved live (may prompt). */
    suspend fun privileged(): PrivilegedResolution
    fun privilegedUnsuspend(pkg: String, shell: PrivilegedShell): Boolean
    /** Route 1: [com.yzddmr6.prismspace.engine.PrismManager.launchApp]. */
    fun startDirect(pkg: String): RouteResult<Unit>
    fun newNonce(): String
    fun registerRelay(nonce: String, pkg: String, entryAction: String?): ShuttleOutcome<Boolean>
    fun installRelayForwarding(): ShuttleOutcome<Boolean>
    fun sendRelay(nonce: String): RelaySend
    fun awaitRelay(nonce: String): ShuttleOutcome<String>
    /** The main launcher component (`pkg/class`) in the dual space, or null when it cannot be read. */
    fun launcherComponent(pkg: String): String?
}

/**
 * The one way a dual-space clone is opened, for the in-app open button, the action sheet and launcher
 * shortcuts: gate → unfreeze (one bridge call, verified) → launch ladder (direct → profile side →
 * privileged) → result. Headless: callers present a [OpenResult.Failed] through the failure center.
 * A successful open writes its one diagnostic record here; a failed one carries the ladder line in its
 * detail and gets its record when it is presented.
 */
class AppOpener(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val log: (String) -> Unit,
) {
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    suspend fun open(pkg: String, ports: AppOpenPorts): OpenResult {
        if (!inFlight.add(pkg)) return OpenResult.Ignored
        return try {
            withContext(io) { Attempt(pkg, ports).run() }
        } finally {
            inFlight.remove(pkg)
        }
    }

    private inner class Attempt(private val pkg: String, private val ports: AppOpenPorts) {
        private var user: Int? = null
        private var resolution: PrivilegedResolution? = null

        private suspend fun privileged(): PrivilegedResolution = resolution ?: ports.privileged().also { resolution = it }

        private fun failure(reason: FailureReason, detail: String) = Failure(reason, LAUNCH_OPERATION, "pkg=$pkg $detail", user)
        private fun failed(reason: FailureReason, detail: String) = OpenResult.Failed(failure(reason, detail))

        suspend fun run(): OpenResult {
            // 1. Gate: decided on facts only, no side effect and no cross-space call.
            user = ports.targetUser() ?: return failed(FailureReason.SpaceMissing, "gate no dual space")
            val usability = ports.usability()
            // Unknown — nothing collected yet in a cold process, or the connection still being checked —
            // never refuses: the open itself wakes the dual space, and its result is the answer.
            if (usability != SpaceUsability.Unknown) spaceUsabilityReason(usability)?.let { return failed(it, "gate usability=$usability") }
            val facts = ports.facts(pkg)
            if (facts.installed == false) return failed(FailureReason.AppMissing, "gate not installed")
            if (facts.launcherEntry == false) return failed(FailureReason.AppNoLauncherEntry, "gate no launcher entry")

            // 2. Unfreeze: hide and suspend are lifted together and verified in one bridge call.
            if (facts.hidden || facts.suspended || facts.installed == null) unfreeze()?.let { return it }

            // 3. Launch ladder.
            var line = ""
            val outcome = runLadder(
                LAUNCH_OPERATION,
                listOf(
                    Route(ROUTE_DIRECT) { direct(facts.entryAction) },
                    Route(ROUTE_PROFILE_SIDE) { profileSide(facts.entryAction) },
                    Route(ROUTE_PRIVILEGED) { privilegedLaunch(facts.entryAction) },
                ),
                exhausted = failure(FailureReason.LaunchDeniedBySystem, "no route applied"),
                log = { line = it },
            )
            val record = "$line pkg=$pkg user=$user" + if (usability == SpaceUsability.Unknown) " gate=unknown" else ""
            return when (outcome) {
                is LadderOutcome.Value -> OpenResult.Opened(outcome.route).also { log(record) }
                is LadderOutcome.Failed -> OpenResult.Failed(outcome.failure.copy(detail = "${outcome.failure.detail} | $record"))
            }
        }

        private suspend fun unfreeze(): OpenResult.Failed? {
            val code = when (val freed = ports.ensureFree(pkg)) {
                // No answer is not "not done": the unfreeze may have happened. Re-read the flags once.
                is ShuttleOutcome.Failed ->
                    if (freed.failure.reason == FailureReason.SpaceNotResponding && ports.facts(pkg).isFree()) ""
                    else return OpenResult.Failed(freed.failure)
                is ShuttleOutcome.Value -> freed.value.orEmpty()
            }
            // DPM can report success while another manager's suspension stays: verify the flag either way.
            val stillSuspended = code == STILL_SUSPENDED || (code.isEmpty() && ports.suspended(pkg) == true)
            if (!stillSuspended) return launchReadinessFailure(code, pkg, user)?.let(OpenResult::Failed)
            return when (val channel = privileged()) {
                PrivilegedResolution.NotApplicable -> failed(FailureReason.AppFrozenByOther, "readiness=$STILL_SUSPENDED mode=normal")
                is PrivilegedResolution.Unavailable -> failed(channel.reason.failure, "readiness=$STILL_SUSPENDED channel unavailable")
                is PrivilegedResolution.Ready ->
                    if (ports.privilegedUnsuspend(pkg, channel.shell)) null
                    else failed(FailureReason.AppFrozenByOther, "readiness=$STILL_SUSPENDED after ${channel.shell.name} unsuspend")
            }
        }

        private fun direct(entryAction: String?): RouteResult<Unit> {
            val result = ports.startDirect(pkg)
            // An action-entry package has no launcher activity for LauncherApps; the profile side fires its action.
            if (entryAction != null && result is RouteResult.Fail && result.failure.reason == FailureReason.AppNoLauncherEntry)
                return RouteResult.Skip("entry_action")
            return result
        }

        private fun profileSideFailed(detail: String) =
            RouteResult.Fail(failure(FailureReason.LaunchDeniedBySystem, "route=$ROUTE_PROFILE_SIDE $detail"), next = true)

        private fun profileSide(entryAction: String?): RouteResult<Unit> {
            val nonce = ports.newNonce()
            when (val registered = ports.registerRelay(nonce, pkg, entryAction)) {
                is ShuttleOutcome.Failed -> return RouteResult.Skip("unregistered_${registered.failure.reason.code}")
                is ShuttleOutcome.Value -> if (registered.value != true) return profileSideFailed("request refused")
            }
            var sent = ports.sendRelay(nonce)
            if (sent == RelaySend.NoForwarder) {
                // A space provisioned before the relay filter existed gets it now, then the request is resent.
                when (val installed = ports.installRelayForwarding()) {
                    is ShuttleOutcome.Failed -> return profileSideFailed("forwarding install ${installed.failure.reason.code}")
                    is ShuttleOutcome.Value -> sent = ports.sendRelay(nonce)
                }
            }
            when (sent) {
                RelaySend.Sent -> Unit
                RelaySend.NoForwarder -> return profileSideFailed("forwarder unresolvable")
                is RelaySend.Failed -> return profileSideFailed("send ${sent.detail}")
            }
            return when (val settled = ports.awaitRelay(nonce)) {
                is ShuttleOutcome.Failed -> profileSideFailed("await ${settled.failure.reason.code}")
                is ShuttleOutcome.Value ->
                    if (settled.value == RelayStatus.STARTED) RouteResult.Done(Unit) else profileSideFailed("relay=${settled.value}")
            }
        }

        private suspend fun privilegedLaunch(entryAction: String?): RouteResult<Unit> = when (val channel = privileged()) {
            PrivilegedResolution.NotApplicable -> RouteResult.Skip("normal_mode")
            is PrivilegedResolution.Unavailable ->
                RouteResult.Fail(failure(channel.reason.failure, "route=$ROUTE_PRIVILEGED channel unavailable"), next = false)
            is PrivilegedResolution.Ready -> {
                val command = privilegedLaunchCommand(user!!, pkg, entryAction, ports.launcherComponent(pkg))
                val output = command?.let(channel.shell::run)
                if (command != null && privilegedLaunchSucceeded(output)) RouteResult.Done(Unit)
                else RouteResult.Fail(failure(FailureReason.LaunchFailed,
                    "route=$ROUTE_PRIVILEGED via=${channel.shell.name} output=${output?.joinToString("|")?.take(200) ?: if (command == null) "no_command" else "transport"}"),
                    next = false)
            }
        }
    }

    companion object {
        const val ROUTE_DIRECT = "direct"
        const val ROUTE_PROFILE_SIDE = "profile_side"
        const val ROUTE_PRIVILEGED = "privileged"
        private const val STILL_SUSPENDED = "still_suspended"
    }
}

/** Read and installed, neither hidden nor suspended. An unreadable package is not known to be free. */
internal fun CloneFacts.isFree(): Boolean = installed == true && !hidden && !suspended

private val SHELL_TOKEN = Regex("[A-Za-z0-9_.]{1,255}")
private val SHELL_COMPONENT = Regex("[A-Za-z0-9_.]{1,255}/[A-Za-z0-9_.$]{1,255}")

/**
 * The privileged launch command: `am start --user <id>` of the main launcher component, of the
 * action entry, or (component unreadable) of the package's MAIN/LAUNCHER intent. Every token is
 * validated and single-quoted; null when nothing safe can be built.
 */
internal fun privilegedLaunchCommand(userId: Int, pkg: String, entryAction: String?, component: String?): String? {
    if (!SHELL_TOKEN.matches(pkg)) return null
    val target = when {
        component != null && SHELL_COMPONENT.matches(component) && component.startsWith("$pkg/") -> "-n '$component'"
        entryAction != null -> if (SHELL_TOKEN.matches(entryAction)) "-a '$entryAction' -p '$pkg'" else return null
        else -> "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p '$pkg'"
    }
    return "am start --user $userId $target 2>&1"
}

/** `am start` reports refusals on its output ("Error: …", "Security exception: …"), not in its exit status. */
internal fun privilegedLaunchSucceeded(output: List<String>?): Boolean =
    output != null && output.none { line -> line.trimStart().startsWith("Error") || line.contains("exception", ignoreCase = true) }
