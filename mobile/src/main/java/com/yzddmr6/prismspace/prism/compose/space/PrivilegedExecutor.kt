package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.vm.CapabilityRepository
import com.yzddmr6.prismspace.prism.compose.vm.CapabilityRepositoryProvider
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.prism.compose.vm.ShizukuUtil
import com.yzddmr6.prismspace.setup.ShizukuSetupAuthorization
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Where the privileged channel comes from. It is always explicit; nothing infers "whichever is available". */
sealed interface ChannelSource {
    /** An operation the user started in the selected mode (or an enhancement step inside it). */
    object SelectedMode : ChannelSource

    /** A button that names its channel (「用 Shizuku 创建」「用 Root 创建」「授权 Root」). */
    data class Button(val transport: PrivilegedTransport) : ChannelSource
}

sealed interface PrivilegedResolution {
    data class Ready(val shell: PrivilegedShell) : PrivilegedResolution

    /** The selected mode is Normal and the caller is not an explicit privileged entry: use no privilege. */
    object NotApplicable : PrivilegedResolution

    data class Unavailable(val reason: Reason) : PrivilegedResolution {
        enum class Reason(val failure: FailureReason) {
            RootDenied(FailureReason.RootDenied),
            ShizukuNotRunning(FailureReason.ShizukuNotRunning),
            ShizukuNotAuthorized(FailureReason.ShizukuNotAuthorized),
        }
    }
}

/** The single entry through which su or Shizuku is obtained (spec: 特权执行单一入口). */
interface PrivilegedExecutor {
    /** May raise an authorization prompt: call only from a user-initiated operation, never on the main thread. */
    suspend fun resolve(source: ChannelSource): PrivilegedResolution
}

/** The channel rule (spec table): a button names its channel; otherwise the selected mode decides, Normal uses none. */
fun selectTransport(mode: PrismMode, source: ChannelSource): PrivilegedTransport? = when (source) {
    is ChannelSource.Button -> source.transport
    ChannelSource.SelectedMode -> when (mode) {
        PrismMode.Root -> PrivilegedTransport.SU
        PrismMode.Shizuku -> PrivilegedTransport.SHIZUKU
        PrismMode.Normal -> null
    }
}

/** The only Root criterion: `id` run through su reports uid 0. */
fun probeRoot(shell: PrivilegedShell): Boolean = shell.run("id")?.any { "uid=0" in it } == true

class DefaultPrivilegedExecutor(
    private val capabilities: CapabilityRepository,
    private val suShell: () -> PrivilegedShell = ::SuPrivilegedShell,
    private val shizukuShell: () -> PrivilegedShell = ::ShizukuPrivilegedShell,
    private val shizukuRunning: () -> Boolean = ShizukuUtil::isAvailable,
    private val shizukuAuthorized: () -> Boolean = ShizukuUtil::isAuthorized,
    private val requestShizukuPermission: suspend () -> Boolean = ::requestShizukuPermissionOnce,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val log: (String) -> Unit = { DiagnosticLog.i(TAG, it) },
) : PrivilegedExecutor {

    override suspend fun resolve(source: ChannelSource): PrivilegedResolution = withContext(io) {
        val mode = capabilities.selectedMode.value
        val transport = selectTransport(mode, source)
        val resolution = when (transport) {
            null -> PrivilegedResolution.NotApplicable
            PrivilegedTransport.SU -> resolveSu()
            PrivilegedTransport.SHIZUKU -> resolveShizuku()
        }
        log("privileged resolve source=${source.label()} mode=$mode transport=${transport?.name ?: "none"} result=${resolution.label()}")
        resolution
    }

    private fun resolveSu(): PrivilegedResolution {
        val shell = suShell()
        return if (probeRoot(shell)) {
            capabilities.markRootReady()
            PrivilegedResolution.Ready(shell)
        } else {
            capabilities.markRootUnavailable()
            PrivilegedResolution.Unavailable(PrivilegedResolution.Unavailable.Reason.RootDenied)
        }
    }

    private suspend fun resolveShizuku(): PrivilegedResolution {
        if (!shizukuRunning()) {
            capabilities.markShizukuUnavailable()
            return PrivilegedResolution.Unavailable(PrivilegedResolution.Unavailable.Reason.ShizukuNotRunning)
        }
        if (!shizukuAuthorized() && !requestShizukuPermission()) {
            capabilities.markShizukuUnavailable()
            return PrivilegedResolution.Unavailable(PrivilegedResolution.Unavailable.Reason.ShizukuNotAuthorized)
        }
        capabilities.markShizukuReady()
        return PrivilegedResolution.Ready(shizukuShell())
    }

    private companion object {
        const val TAG = "Prism.Privileged"

        fun ChannelSource.label(): String = when (this) {
            ChannelSource.SelectedMode -> "selected_mode"
            is ChannelSource.Button -> "button_${transport.name.lowercase()}"
        }

        fun PrivilegedResolution.label(): String = when (this) {
            is PrivilegedResolution.Ready -> "ready_${shell.name}"
            PrivilegedResolution.NotApplicable -> "not_applicable"
            is PrivilegedResolution.Unavailable -> reason.name
        }
    }
}

/** The existing one-shot Shizuku permission flow, awaited; the result arrives on the main thread. */
private suspend fun requestShizukuPermissionOnce(): Boolean = suspendCancellableCoroutine { cont ->
    ShizukuSetupAuthorization.requestPermission { granted -> if (cont.isActive) cont.resume(granted) }
}

/** Manual DI seam matching [CapabilityRepositoryProvider]. */
object PrivilegedExecutorProvider {
    @Volatile private var instance: PrivilegedExecutor? = null
    fun get(context: Context): PrivilegedExecutor =
        instance ?: synchronized(this) {
            instance ?: DefaultPrivilegedExecutor(CapabilityRepositoryProvider.get(context)).also { instance = it }
        }
    @VisibleForTesting fun setForTest(executor: PrivilegedExecutor?) { instance = executor }
}
