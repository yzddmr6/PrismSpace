package com.yzddmr6.prismspace.prism.launch

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.engine.CrossProfile
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.shuttle.ShuttleProvider

/** The relay's status codes, as they cross the bridge in [com.yzddmr6.prismspace.bridge.AwaitLaunchRelay]. */
internal object RelayStatus {
    const val STARTED = "started"
    /** The relay page was never reached before the deadline; the request was withdrawn. */
    const val NOT_REACHED = "not_reached"
    /** The relay page took the request but did not report back in time. */
    const val UNCONFIRMED = "unconfirmed"
    const val UNKNOWN = "unknown"
    const val FAILED_PREFIX = "failed:"
    internal const val PENDING = "pending"
    internal const val CLAIMED = "claimed"
}

/** What the relay page may start: a package, optionally through its profile-side action entry. */
internal data class RelayRequest(val packageName: String, val entryAction: String?)

internal sealed interface RelayClaim {
    data class Accept(val request: RelayRequest) : RelayClaim
    /** [reason]: `missing`, `unknown`, `expired` or `used`. Logged only; the page does nothing else. */
    data class Ignore(val reason: String) : RelayClaim
}

/** What one forwarded request to the relay page asks for. */
internal sealed interface RelayRequestKind {
    /** "Open this clone": a nonce registered over the bridge beforehand, claimed once. */
    data class Launch(val nonce: String) : RelayRequestKind
    /** "Connect": run the Shuttle grant handshake from the foreground; no parameters, idempotent. */
    data object Connect : RelayRequestKind
    /** Neither: nothing happens (logged only). */
    data object Nothing : RelayRequestKind
}

/** A nonce makes it a launch request (the connect flag is then irrelevant); otherwise only the explicit flag connects. */
internal fun relayRequestKind(nonce: String?, connect: Boolean): RelayRequestKind = when {
    !nonce.isNullOrEmpty() -> RelayRequestKind.Launch(nonce)
    connect -> RelayRequestKind.Connect
    else -> RelayRequestKind.Nothing
}

private val NONCE = Regex("[0-9a-f]{32}")
private val TOKEN = Regex("[A-Za-z0-9_.]{1,255}")

/** A nonce is exactly what the main space generates; package and action names are plain identifiers. */
internal fun relayFieldsValid(nonce: String, packageName: String, entryAction: String?): Boolean =
    NONCE.matches(nonce) && TOKEN.matches(packageName) && (entryAction == null || TOKEN.matches(entryAction))

/**
 * Dual-space registry of one-time launch requests (memory only). The main space registers
 * `(nonce, package)` over the bridge, then sends the forwarded intent carrying only the nonce; the
 * relay page [claim]s it exactly once before [ttlMs] runs out. Anything else (another app's
 * intent, a replay, a late arrival) claims nothing, so the exported relay cannot be used to start
 * an arbitrary component. Pure apart from [now]; the bridge side waits with [awaitSettled].
 */
internal class LaunchRelayRegistry(
    private val now: () -> Long,
    private val ttlMs: Long = RELAY_TTL_MS,
) {
    private enum class State { Pending, Claimed, Started, Failed, Withdrawn }

    private class Entry(val request: RelayRequest, val expiresAt: Long) {
        var state = State.Pending
        var detail: String? = null
    }

    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized fun register(nonce: String, packageName: String, entryAction: String?): Boolean {
        val time = now()
        entries.values.removeAll { time > it.expiresAt + ttlMs }
        if (!relayFieldsValid(nonce, packageName, entryAction) || nonce in entries || entries.size >= MAX_ENTRIES) return false
        entries[nonce] = Entry(RelayRequest(packageName, entryAction), time + ttlMs)
        return true
    }

    @Synchronized fun claim(nonce: String?): RelayClaim {
        if (nonce.isNullOrEmpty()) return RelayClaim.Ignore("missing")
        val entry = entries[nonce] ?: return RelayClaim.Ignore("unknown")
        if (entry.state != State.Pending) return RelayClaim.Ignore("used")
        if (now() > entry.expiresAt) {
            entry.state = State.Withdrawn
            return RelayClaim.Ignore("expired")
        }
        entry.state = State.Claimed
        return RelayClaim.Accept(entry.request)
    }

    @Synchronized fun complete(nonce: String, started: Boolean, detail: String?) {
        val entry = entries[nonce]?.takeIf { it.state == State.Claimed } ?: return
        entry.state = if (started) State.Started else State.Failed
        entry.detail = detail
    }

    /** Current status; with [withdraw] a still-unclaimed request is withdrawn (it can never start later). */
    @Synchronized fun settle(nonce: String, withdraw: Boolean): String {
        val entry = entries[nonce] ?: return RelayStatus.UNKNOWN
        if (entry.state == State.Pending && (withdraw || now() > entry.expiresAt)) entry.state = State.Withdrawn
        return when (entry.state) {
            State.Pending -> RelayStatus.PENDING
            State.Claimed -> RelayStatus.CLAIMED
            State.Started -> RelayStatus.STARTED
            State.Failed -> RelayStatus.FAILED_PREFIX + entry.detail.orEmpty()
            State.Withdrawn -> RelayStatus.NOT_REACHED
        }
    }

    /**
     * Waits until the relay page settles [nonce]: up to [waitMs] for it to be reached, then [graceMs]
     * more once it was claimed. Server-bounded, never caller-chosen; [sleep] is injectable for tests.
     */
    fun awaitSettled(nonce: String, waitMs: Long = RELAY_WAIT_MS, graceMs: Long = RELAY_GRACE_MS, sleep: (Long) -> Unit = Thread::sleep): String {
        val deadline = now() + waitMs
        while (true) {
            val status = settle(nonce, withdraw = now() >= deadline)
            if (status != RelayStatus.PENDING && status != RelayStatus.CLAIMED) return status
            if (now() >= deadline + graceMs) return RelayStatus.UNCONFIRMED
            sleep(RELAY_POLL_MS)
        }
    }

    internal companion object {
        const val RELAY_TTL_MS = 60_000L
        // Wait + grace stay below the bridge's default synchronous timeout (4.5 s).
        const val RELAY_WAIT_MS = 2_500L
        const val RELAY_GRACE_MS = 1_000L
        const val RELAY_POLL_MS = 50L
        const val MAX_ENTRIES = 32
    }
}

/** The dual space's process-wide registry and the bridge handlers that use it. */
internal object LaunchRelay {
    val registry = LaunchRelayRegistry(SystemClock::elapsedRealtime)

    fun register(nonce: String, packageName: String, entryAction: String?): Boolean =
        registry.register(nonce, packageName, entryAction).also {
            DiagnosticLog.i(TAG, "relay.register pkg=$packageName entryAction=${entryAction != null} accepted=$it")
        }

    fun await(nonce: String): String = registry.awaitSettled(nonce)

    internal const val TAG = "Prism.LaunchRelay"
}

/**
 * No-UI page in the dual space, reached from the main space only through the system cross-profile
 * intent forwarder ([CrossProfile.ACTION_LAUNCH_RELAY]). Exported because the forwarder has to resolve
 * it. A launch request starts the target only for a nonce the main space registered over the bridge,
 * once, within its lifetime. A connect request ([CrossProfile.EXTRA_LAUNCH_RELAY_CONNECT]) runs the
 * Shuttle grant handshake from this foreground activity — the one thing the handshake needs — and
 * finishes: the user stays where they were. Anything else does nothing (no toast, no start) and finishes.
 */
class LaunchRelayActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A hostile Bundle that fails to unparcel reads as a request with neither field.
        val nonce = runCatching { intent?.getStringExtra(CrossProfile.EXTRA_LAUNCH_RELAY_NONCE) }.getOrNull()
        val connect = runCatching { intent?.getBooleanExtra(CrossProfile.EXTRA_LAUNCH_RELAY_CONNECT, false) }.getOrNull() == true
        when (val kind = relayRequestKind(nonce, connect)) {
            is RelayRequestKind.Launch -> when (val claim = LaunchRelay.registry.claim(kind.nonce)) {
                is RelayClaim.Ignore -> DiagnosticLog.w(LaunchRelay.TAG, "relay.ignored reason=${claim.reason}")
                is RelayClaim.Accept -> {
                    val failure = start(claim.request)
                    LaunchRelay.registry.complete(kind.nonce, started = failure == null, detail = failure)
                    DiagnosticLog.i(LaunchRelay.TAG, "relay.start pkg=${claim.request.packageName} result=${failure ?: "started"}")
                }
            }
            RelayRequestKind.Connect -> {
                val result = runCatching { ShuttleProvider.initializeFromProfileForeground(this) }
                DiagnosticLog.i(LaunchRelay.TAG, "relay.connect handshake=${result.exceptionOrNull()?.failureDetail(1)?.take(160) ?: "requested"}")
            }
            RelayRequestKind.Nothing -> DiagnosticLog.w(LaunchRelay.TAG, "relay.ignored reason=missing")
        }
        finish()
    }

    /** @return null when started, otherwise a short diagnostic code. */
    private fun start(request: RelayRequest): String? = try {
        val pkg = request.packageName
        val intent = if (request.entryAction != null) {
            val action = Intent(request.entryAction).setPackage(pkg)
            val target = packageManager.resolveActivity(action, 0)?.activityInfo?.takeIf { it.packageName == pkg }
            target?.let { action.setComponent(ComponentName(it.packageName, it.name)) }
        } else packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) "no_entry"
        else {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            null
        }
    } catch (e: RuntimeException) {
        e.failureDetail(1).take(160)
    }
}
