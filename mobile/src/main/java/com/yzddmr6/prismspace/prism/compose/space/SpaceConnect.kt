package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import android.os.UserHandle
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.engine.CrossProfile
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.LadderOutcome
import com.yzddmr6.prismspace.failure.Route
import com.yzddmr6.prismspace.failure.RouteResult
import com.yzddmr6.prismspace.failure.runLadder
import com.yzddmr6.prismspace.prism.launch.RelaySend
import com.yzddmr6.prismspace.prism.launch.sendLaunchRelay
import com.yzddmr6.prismspace.prism.service.ProfileEntryLauncher
import com.yzddmr6.prismspace.util.Users.Companion.toId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Which way the connection was made. */
enum class ConnectRoute {
    /** No page: the dual space's relay ran the handshake and finished; the user stayed where they were. */
    NoUi,
    /** The dual-space entry page was opened (only for a user-initiated reconnect); its effect is read afterwards. */
    EntryPage,
}

/** Every Android touch of one connect; faked on the JVM. */
interface ConnectPorts {
    /** Route A's request: the connect flag to the dual space's no-UI relay, through the system forwarder. */
    fun sendConnect(): RelaySend
    /** The connection fact: true when the bridge to the dual space answers; null when it cannot be read. */
    suspend fun connected(): Boolean?
    /** Route B: opens the dual-space entry page. */
    fun openEntryPage(): Boolean
}

const val CONNECT_OPERATION = "space.connect"

/**
 * How long the no-UI route waits for the connection to be read back before the next route (one
 * handshake took about 1.1 s on the device). Reaching it means "not seen yet, try the next route",
 * never "failed"; a handshake that completes after it is harmless — the connection fact still takes
 * effect through the health listener, at worst the entry page was opened once more than needed.
 */
const val NO_UI_CONNECT_CAP_MS = 8_000L

/**
 * The one way the Shuttle grant handshake is asked for from the main space (design D1). The handshake
 * needs a foreground activity in the dual space and nothing the user has to see, so the ladder is:
 *
 * 1. `no_ui`: the relay page, reached through the system cross-profile forwarder, runs the handshake and
 *    finishes. It holds only once the connection fact is read back ([awaitFact], capped by
 *    [NO_UI_CONNECT_CAP_MS]); not seen within the cap is "not yet", the next route's cue.
 * 2. `entry_page`: the dual-space entry page, only when [allowPage] (the user tapped reconnect). Its
 *    effect is judged by the caller's own wait, never by the launch having returned.
 *
 * Automatic callers pass [allowPage] = false: they never put a page in front of the user.
 */
suspend fun connectSpace(
    ports: ConnectPorts,
    allowPage: Boolean,
    userId: Int?,
    log: (String) -> Unit,
    capMs: Long = NO_UI_CONNECT_CAP_MS,
    pollMs: Long = SPACE_ACTION_POLL_MS,
    clock: WaitClock = WaitClock.System,
): LadderOutcome<ConnectRoute> {
    fun failure(reason: FailureReason, detail: String) = Failure(reason, CONNECT_OPERATION, detail, userId)
    val noUi = Route("no_ui") {
        var sent: RelaySend? = null
        val waited = awaitFact(
            read = { ports.connected() },
            isSeen = { it },
            capMs = capMs,
            pollMs = pollMs,
            clock = clock,
            start = { ports.sendConnect().also { sent = it } == RelaySend.Sent },
        )
        when {
            waited is FactWait.Seen -> RouteResult.Done(ConnectRoute.NoUi)
            sent == RelaySend.NoForwarder -> RouteResult.Skip("no_forwarder")
            sent is RelaySend.Failed -> RouteResult.Fail(failure(FailureReason.SpaceDisconnected, "no_ui send ${(sent as RelaySend.Failed).detail}"), next = true)
            else -> RouteResult.Fail(failure(FailureReason.SpaceDisconnected, "no_ui connection not seen last=${(waited as FactWait.NotYet).last}"), next = true)
        }
    }
    val entryPage = Route("entry_page") {
        when {
            !allowPage -> RouteResult.Skip("automatic")
            ports.openEntryPage() -> RouteResult.Done(ConnectRoute.EntryPage)
            else -> RouteResult.Fail(failure(FailureReason.SpaceEntryUnreachable, "entry did not start"), next = false)
        }
    }
    return runLadder(
        CONNECT_OPERATION,
        listOf(noUi, entryPage),
        exhausted = failure(FailureReason.SpaceDisconnected, "no route allowPage=$allowPage"),
        log = log,
    )
}

/** The Android wiring of [connectSpace] for [profile]. */
suspend fun connectSpace(context: Context, profile: UserHandle, allowPage: Boolean): LadderOutcome<ConnectRoute> {
    val app = context.applicationContext
    val health = BridgeHealthRepository(app)
    val ports = object : ConnectPorts {
        // The tapped activity when there is one; the application context otherwise (the automatic attempt
        // runs only while the main UI is resumed, so the start is a visible app's).
        override fun sendConnect(): RelaySend = sendLaunchRelay(context) { putExtra(CrossProfile.EXTRA_LAUNCH_RELAY_CONNECT, true) }
        override suspend fun connected(): Boolean? = withContext(Dispatchers.IO) {
            // A fresh measurement, never the cache; a sample whose availability changed re-classifies the space.
            health.refreshHealth(profile)?.available
        }
        override fun openEntryPage(): Boolean = ProfileEntryLauncher.start(context, profile)
    }
    return connectSpace(ports, allowPage, profile.toId(), log = { DiagnosticLog.i(TAG, "$it allowPage=$allowPage user=${profile.toId()}") })
}

private const val TAG = "Prism.SpaceConnect"
