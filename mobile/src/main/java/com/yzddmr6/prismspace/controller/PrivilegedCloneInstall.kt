package com.yzddmr6.prismspace.controller

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.clone.CLONE_OPERATION
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.FactWait
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.space.WaitClock
import com.yzddmr6.prismspace.prism.compose.space.awaitFact
import com.yzddmr6.prismspace.prism.verify.FactVerifiers
import com.yzddmr6.prismspace.util.UserHandles
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/**
 * The one privileged install of a clone: `install-existing` of a package already on the device into
 * the dual space ([targetUser]), through the channel the live resolution returned. su runs the `pm`
 * command in [shell]; Shizuku runs [PrivilegedRemoteWorker] as a one-shot user service. Either way
 * the verdict is the package's presence for the target user, read afterwards ([verifyInstall]); what
 * the channel printed or replied only names the reason when the package is not there.
 * @return null when installed, else the failure.
 */
internal suspend fun installExistingPrivileged(context: Context, pkg: String, targetUser: Int, shell: PrivilegedShell): Failure? {
    val attempt = when (shell.transport) {
        PrivilegedTransport.SU -> withContext(Dispatchers.IO) { suInstallExisting(pkg, targetUser, shell) }
        PrivilegedTransport.SHIZUKU -> {
            val reply = withOneShotService(
                ShizukuUserServices(context, pkg),
                tag = "clone-$pkg-${serviceTags.incrementAndGet()}",
                timeoutMs = SHIZUKU_CONNECT_TIMEOUT_MS,
                noResponse = { why -> PrivilegedCloneReply(-1, why, why, noResponse = true) },
            ) { service -> transactClone(service, pkg, targetUser) }
            DiagnosticLog.i(TAG, "shizuku clone result pkg=$pkg targetUser=$targetUser code=${reply.resultCode} " +
                "exceptionClass=${reply.exceptionClass} message=${reply.message}")
            if (reply.resultCode == 1) null else reply.failure(pkg, targetUser)
        }
    }
    val profile = UserHandles.of(targetUser)
    return withContext(Dispatchers.IO) {
        verifyInstall(pkg, targetUser, attempt, installed = { FactVerifiers.verifyInstalled(context, profile, pkg) })
    }.also { DiagnosticLog.i(TAG, "clone install verdict pkg=$pkg targetUser=$targetUser via=${shell.name} reasonIfAbsent=${attempt?.reason?.code ?: "-"} result=${it?.reason?.code ?: "installed"}") }
}

/**
 * The verdict of one install-existing (V7 / V16): installed when the package is seen for the target
 * user within [INSTALL_VERIFY_CAP_MS], whatever [attempt] said; otherwise [attempt]'s reason (what
 * the channel reported), or — when it reported nothing wrong — the system not installing it. su that
 * produced no output at all ran nothing: one read, no wait.
 */
internal suspend fun verifyInstall(
    pkg: String,
    targetUser: Int,
    attempt: Failure?,
    installed: suspend () -> Boolean?,
    clock: WaitClock = WaitClock.System,
): Failure? {
    val seen = awaitFact(read = installed, isSeen = { it },
        capMs = if (attempt?.reason == FailureReason.RootDenied) 0L else INSTALL_VERIFY_CAP_MS, pollMs = INSTALL_VERIFY_POLL_MS, clock = clock)
    return when (seen) {
        is FactWait.Seen -> null
        is FactWait.NotYet -> attempt ?: if (seen.last == false)
            Failure(FailureReason.InstallRejectedBySystem, CLONE_OPERATION, "pkg=$pkg not installed for the target user after the channel reported success", targetUser)
        else Failure(FailureReason.Unexpected, CLONE_OPERATION, "pkg=$pkg install state unreadable for the target user", targetUser)
    }
}

/**
 * `pm install-existing` through the su [shell]. Blocking. Its output is evidence for the reason only:
 * no output = su gave nothing (denied); anything else is what pm said, used when the package is not there.
 */
internal fun suInstallExisting(pkg: String, targetUser: Int, shell: PrivilegedShell): Failure {
    val output = shell.run("pm install-existing --user $targetUser $pkg")
    return if (output.isNullOrEmpty()) Failure(FailureReason.RootDenied, CLONE_OPERATION, "pkg=$pkg route=su no output", targetUser)
    else Failure(FailureReason.InstallRejectedBySystem, CLONE_OPERATION, "pkg=$pkg route=su output=${output.joinToString("|").take(160)}", targetUser)
}

/** How a one-shot service is bound and removed. Production: Shizuku user services; tests fake it. */
internal interface OneShotServices<S> {
    fun bind(tag: String, onConnected: (S) -> Unit, onDisconnected: () -> Unit)
    /** Unbinds AND removes the service, so no privileged worker process is left behind. */
    fun remove(tag: String)
}

/**
 * Binds a service under a unique [tag], runs [use] on it, and removes it on every exit (answer,
 * timeout, disconnect, bind failure, exception). A service that never answers is [noResponse].
 */
internal suspend fun <S, T> withOneShotService(
    services: OneShotServices<S>,
    tag: String,
    timeoutMs: Long,
    noResponse: (String) -> T,
    use: suspend (S) -> T,
): T {
    val connected = CompletableDeferred<S?>()
    try {
        try {
            services.bind(tag, onConnected = { connected.complete(it) }, onDisconnected = { connected.complete(null) })
        } catch (e: RuntimeException) {
            // The reason travels in the failure detail, which gets the one log record.
            return noResponse("bind_failed:${e.javaClass.simpleName}:${e.message}")
        }
        val service = withTimeoutOrNull(timeoutMs) { connected.await() }
            ?: return noResponse(if (connected.isCompleted) "service_disconnected" else "service_timeout")
        return use(service)
    } finally {
        runCatching { services.remove(tag) }
    }
}

private class ShizukuUserServices(private val context: Context, private val pkg: String) : OneShotServices<IBinder> {
    private var args: Shizuku.UserServiceArgs? = null
    private var connection: ServiceConnection? = null

    override fun bind(tag: String, onConnected: (IBinder) -> Unit, onDisconnected: () -> Unit) {
        val args = Shizuku.UserServiceArgs(ComponentName(context, PrivilegedRemoteWorker::class.java))
            .daemon(false).processNameSuffix(pkg).tag(tag)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) = onConnected(service)
            override fun onServiceDisconnected(name: ComponentName?) = onDisconnected()
        }
        this.args = args
        this.connection = connection
        DiagnosticLog.i(TAG, "binding shizuku clone worker pkg=$pkg tag=$tag")
        Shizuku.bindUserService(args, connection)
    }

    override fun remove(tag: String) {
        val args = args ?: return
        val connection = connection ?: return
        Shizuku.unbindUserService(args, connection, true)
    }
}

/** The privileged-worker install transaction; resultCode 1 = installed for the target user. */
private suspend fun transactClone(service: IBinder, pkg: String, targetUser: Int): PrivilegedCloneReply =
    withContext(Dispatchers.IO) {
        val data = Parcel.obtain().apply { writeString(pkg); writeInt(targetUser) }
        val reply = Parcel.obtain()
        try {
            service.transact(PrivilegedRemoteWorker.TRANSACTION_CLONE_APP, data, reply, 0)
            PrivilegedCloneReply(reply.readInt(), reply.readString(), reply.readString())
        } catch (e: Exception) {
            DiagnosticLog.e(TAG, "shizuku clone transact failed pkg=$pkg", e)
            PrivilegedCloneReply(-1, e.javaClass.name, e.message, noResponse = e is android.os.DeadObjectException)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

internal data class PrivilegedCloneReply(
    val resultCode: Int,
    val exceptionClass: String?,
    val message: String?,
    /** The worker never answered (disconnect, timeout, bind failure): Shizuku did not respond. */
    val noResponse: Boolean = false,
) {
    /** The reason when the package is then not there: 0 = the worker dispatched the install but did
     *  not see it yet; a silent worker is Shizuku not responding; anything else is unforeseen. */
    fun failure(pkg: String, targetUser: Int): Failure {
        val detail = "pkg=$pkg code=$resultCode exception=${exceptionClass ?: "-"} message=${message ?: "-"}"
        val reason = when {
            noResponse -> FailureReason.ShizukuNoResponse
            resultCode == 0 -> FailureReason.InstallRejectedBySystem
            else -> FailureReason.Unexpected
        }
        return Failure(reason, CLONE_OPERATION, detail, targetUser)
    }
}

private val serviceTags = AtomicLong(System.currentTimeMillis())
private const val INSTALL_VERIFY_CAP_MS = 10_000L
private const val INSTALL_VERIFY_POLL_MS = 250L
private const val SHIZUKU_CONNECT_TIMEOUT_MS = 20_000L
private const val TAG = "Prism.CloneInstall"
