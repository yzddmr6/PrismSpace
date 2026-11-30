package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import android.os.UserManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.failure.LadderOutcome
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.util.Users.Companion.toId
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Whether the main UI ([com.yzddmr6.prismspace.MainActivity]) is resumed right now: read from that
 * activity's own lifecycle, which the system drives; nothing here keeps a copy of the state.
 */
object MainUiPresence {
    @Volatile private var shell: WeakReference<LifecycleOwner>? = null

    /** Called by the main UI when it is created in the main space. */
    @JvmStatic fun attach(owner: LifecycleOwner) { shell = WeakReference(owner) }

    fun isResumed(): Boolean = shell?.get()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
}

/**
 * Self-healing for recoverable bridge-down states (profile-bridge spec, design D2): one no-UI connect
 * step ([connectSpace] with no entry page), at most once per BridgeDown interval, and only while the main
 * UI is in front. Not in front: nothing is started and nothing is queued; the classification made when the
 * user is back decides again. Not recovered: the space stays "disconnected · reconnect" for the user.
 *
 * Only provider-unresolvable and grant-lost causes qualify: both are cured by a foreground handshake.
 * Environmental states (profile stopped/quiet/locked) never reach BridgeDown — the classifier maps them
 * to Inactive/Locked first — and HalfProvisioned belongs to the convergence trampoline.
 */
internal object SpaceBridgeAutoRecovery {
    enum class Action { Trigger, AlreadyAttempted, NotInFront, Irrecoverable, NotBridgeDown }

    /** Profiles whose current BridgeDown interval already had its one attempt. */
    private val attempted = ConcurrentHashMap.newKeySet<Int>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isRecoverableCause(cause: SpaceBridgeCause): Boolean =
        cause == SpaceBridgeCause.ProviderUnavailable || cause == SpaceBridgeCause.PermissionDenied

    /** Pure decision, unit-tested. */
    fun decide(state: SpaceState, attemptedInInterval: Boolean, mainUiResumed: Boolean): Action = when {
        state !is SpaceState.BridgeDown -> Action.NotBridgeDown
        !isRecoverableCause(state.cause) -> Action.Irrecoverable
        attemptedInInterval -> Action.AlreadyAttempted
        !mainUiResumed -> Action.NotInFront
        else -> Action.Trigger
    }

    /** Called from the space-state collector after every classification. Never throws, never blocks it. */
    fun maybeRecover(context: Context, state: SpaceState) = maybeRecover(
        state,
        mainUiResumed = MainUiPresence::isResumed,
        // A state record: written when the verdict for a profile changes, not on every classification.
        record = { key, line -> DiagnosticLog.onChange(TAG, key, line) },
        log = { DiagnosticLog.i(TAG, it) },
        connect = { userId -> connectWithoutPage(context, userId) },
    )

    /** The attempt runs on its own scope; [connect] is the no-UI connect step for a profile. */
    internal fun maybeRecover(
        state: SpaceState,
        mainUiResumed: () -> Boolean,
        record: (key: String, line: String) -> Unit,
        log: (String) -> Unit,
        connect: suspend (Int) -> LadderOutcome<ConnectRoute>?,
    ) {
        if (state !is SpaceState.BridgeDown) {
            // The interval ended: the next BridgeDown gets its own attempt.
            state.userId?.let { attempted.remove(it) } ?: attempted.clear()
            return
        }
        val userId = state.userId
        val action = decide(state, userId in attempted, mainUiResumed())
        record("auto_recover:$userId", "bridge auto-recover user=$userId cause=${state.cause} action=$action")
        if (action != Action.Trigger || !attempted.add(userId)) return
        scope.launch {
            val outcome = runCatching { connect(userId) }.getOrNull()
            log("bridge auto-recover result user=$userId cause=${state.cause} " +
                "recovered=${outcome is LadderOutcome.Value}" +
                ((outcome as? LadderOutcome.Failed)?.let { " reason=${it.failure.reason.code}" } ?: ""))
        }
    }

    private suspend fun connectWithoutPage(context: Context, userId: Int): LadderOutcome<ConnectRoute>? {
        val profile = context.getSystemService(UserManager::class.java)?.userProfiles?.firstOrNull { it.toId() == userId }
            ?: return null
        return connectSpace(context, profile, allowPage = false)
    }

    /** Test hook. */
    internal fun reset() = attempted.clear()

    private const val TAG = "Prism.BridgeRecovery"
}
