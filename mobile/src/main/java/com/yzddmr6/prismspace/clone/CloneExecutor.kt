package com.yzddmr6.prismspace.clone

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.LadderOutcome
import com.yzddmr6.prismspace.failure.Route
import com.yzddmr6.prismspace.failure.RouteResult
import com.yzddmr6.prismspace.failure.runLadder
import com.yzddmr6.prismspace.prism.compose.space.ChannelSource
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedExecutor
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.vm.spaceUsabilityReason
import com.yzddmr6.prismspace.prism.service.FileTransferResult
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** The facts about one main-space app an add starts from. */
data class CloneSource(
    val pkg: String,
    val label: String,
    /** A system app (or one the dual space's system-app policy keeps out): enabled through the policy, never copied. */
    val systemApp: Boolean,
)

/** What one add is doing right now, then how it ended (the last item is always a [CloneResult]). */
sealed interface CloneProgress {
    /** The space gate and the live resolution of the selected mode's channel (may show an authorization prompt). */
    data object Checking : CloneProgress
    data object EnablingSystemApp : CloneProgress
    /** The privileged install, then the post-install step (unsuspend + package refresh). */
    data class Installing(val transport: PrivilegedTransport) : CloneProgress
    /** The complete APK set (base + every split) is being copied into the dual space. */
    data object Copying : CloneProgress
}

/** Exactly one of three outcomes per app. [Prepared] is never "installed": the user still confirms in the dual space. */
sealed interface CloneResult : CloneProgress {
    /** In the dual space. [transport] = the privileged channel that installed it; null = a system app enabled by the policy. */
    data class Installed(val transport: PrivilegedTransport?) : CloneResult

    /** Copied, awaiting the user's confirmation in the dual-space install entry. [fallback] = why the selected
     *  privileged mode was not used, when it was selected but its channel could not be obtained. */
    data class Prepared(val fallback: CloneFallback? = null) : CloneResult

    data class Failed(val failure: Failure) : CloneResult
}

/** The selected privileged mode ([transport]) could not be used because of [reason]; the normal route ran instead. */
data class CloneFallback(val transport: PrivilegedTransport, val reason: FailureReason)

/** The side-effecting steps of an add. Production: [AndroidClonePorts]; tests fake them. */
interface ClonePorts {
    /** Fresh usability of the one dual space. */
    fun usability(): SpaceUsability

    /** Enables a system app through the dual space's system-app policy; null = verified available. */
    fun enableSystemApp(source: CloneSource): Failure?

    /** The one privileged install (`install-existing` into the dual space) through [shell]; null = verified installed. */
    suspend fun installPrivileged(source: CloneSource, shell: PrivilegedShell): Failure?

    /** The post-install step shared by single and batch adds: lift a suspension on the fresh clone, refresh its package state. */
    fun afterInstall(source: CloneSource, shell: PrivilegedShell)

    /** Base APK + every split of the main-space app; empty when it cannot be read. */
    fun apkSet(source: CloneSource): List<File>

    /** Copies [apks] into the dual space's public Downloads (the dual half of the ledger is written there). */
    fun importApkSet(source: CloneSource, apks: List<File>): FileTransferResult

    /** Records the pending-install marker and the outgoing ledger row of a copied set. */
    fun recordPrepared(source: CloneSource, targetUri: String?)
}

/**
 * The one way an app is added to the dual space; a batch is this, called once per app.
 * Order per app: gate (an unusable space ends with its reason, no side effect) → system apps through
 * the policy → the route ladder: privileged install when the selected mode's channel resolves live,
 * else the normal preparation. A channel that cannot be obtained falls to the normal route and says
 * so ([CloneResult.Prepared.fallback]); an install command that ran and failed ends the add.
 * Holds no UI object; everything runs on [io].
 */
class CloneExecutor(
    private val ports: ClonePorts,
    private val privileged: PrivilegedExecutor,
    private val log: (String) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    fun add(source: CloneSource): Flow<CloneProgress> = flow {
        emit(CloneProgress.Checking)
        emit(run(source))
    }.flowOn(io)

    private suspend fun FlowCollector<CloneProgress>.run(source: CloneSource): CloneResult {
        spaceUsabilityReason(ports.usability())?.let { reason ->
            return CloneResult.Failed(Failure(reason, CLONE_OPERATION, "gate pkg=${source.pkg}"))
        }
        if (source.systemApp) {
            emit(CloneProgress.EnablingSystemApp)
            return ports.enableSystemApp(source)?.let(CloneResult::Failed) ?: CloneResult.Installed(transport = null)
        }
        var fallback: CloneFallback? = null
        val outcome = runLadder(
            CLONE_OPERATION,
            listOf(
                Route("privileged") {
                    when (val resolution = privileged.resolve(ChannelSource.SelectedMode)) {
                        PrivilegedResolution.NotApplicable -> RouteResult.Skip("normal_mode")
                        is PrivilegedResolution.Unavailable -> {
                            fallback = CloneFallback(resolution.reason.transport(), resolution.reason.failure)
                            RouteResult.Fail(
                                Failure(resolution.reason.failure, CLONE_OPERATION, "pkg=${source.pkg} route=privileged ${resolution.reason}"),
                                next = true,
                            )
                        }
                        is PrivilegedResolution.Ready -> {
                            emit(CloneProgress.Installing(resolution.shell.transport))
                            val failure = ports.installPrivileged(source, resolution.shell)
                            if (failure != null) RouteResult.Fail(failure, next = false)
                            else {
                                ports.afterInstall(source, resolution.shell)
                                RouteResult.Done(CloneResult.Installed(resolution.shell.transport))
                            }
                        }
                    }
                },
                Route("normal") {
                    emit(CloneProgress.Copying)
                    val apks = ports.apkSet(source)
                    if (apks.isEmpty()) {
                        return@Route RouteResult.Fail(Failure(FailureReason.SourceUnreadable, CLONE_OPERATION, "pkg=${source.pkg} empty apk set"), next = false)
                    }
                    when (val copied = ports.importApkSet(source, apks)) {
                        is FileTransferResult.Done -> {
                            ports.recordPrepared(source, copied.targetUri)
                            RouteResult.Done(CloneResult.Prepared(fallback))
                        }
                        is FileTransferResult.Failed -> RouteResult.Fail(copied.failure, next = false)
                    }
                },
            ),
            exhausted = Failure(FailureReason.Unexpected, CLONE_OPERATION, "pkg=${source.pkg} no route"),
            log = log,
        )
        return when (outcome) {
            is LadderOutcome.Value -> outcome.value
            is LadderOutcome.Failed -> CloneResult.Failed(outcome.failure)
        }
    }
}

/** A failure that a retry of the same add may fix (the reason's default next step is "retry"). */
fun Failure.retryable(): Boolean = reason.defaultAction == com.yzddmr6.prismspace.failure.FailureAction.Retry

private fun PrivilegedResolution.Unavailable.Reason.transport(): PrivilegedTransport = when (this) {
    PrivilegedResolution.Unavailable.Reason.RootDenied -> PrivilegedTransport.SU
    PrivilegedResolution.Unavailable.Reason.ShizukuNotRunning,
    PrivilegedResolution.Unavailable.Reason.ShizukuNotAuthorized -> PrivilegedTransport.SHIZUKU
}

/** Resolves the selected mode's channel at most once and hands the same answer to every later add
 *  (a batch: at most one su / Shizuku prompt per run, never one per app). */
class ResolveOnce(private val executor: PrivilegedExecutor) : PrivilegedExecutor {
    private var resolved: PrivilegedResolution? = null
    override suspend fun resolve(source: ChannelSource): PrivilegedResolution =
        resolved ?: executor.resolve(source).also { resolved = it }
}

/** For a caller that must never install silently (the system-app picker's preinstalled group): normal preparation only. */
object NoPrivilege : PrivilegedExecutor {
    override suspend fun resolve(source: ChannelSource): PrivilegedResolution = PrivilegedResolution.NotApplicable
}

const val CLONE_OPERATION = "clone.add"
