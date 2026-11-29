package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.prism.compose.vm.DefaultCapabilityRepository
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext

/** Records every command; answers each with [output] (null = transport failure). */
class FakePrivilegedShell(
    override val transport: PrivilegedTransport,
    private val output: List<String>? = listOf("uid=0(root) gid=0(root)"),
) : PrivilegedShell {
    val commands = mutableListOf<String>()
    override fun run(command: String): List<String>? {
        commands += command
        return output
    }
}

/** Fake device: which channels exist and how they answer. Every port touch is counted. */
class FakePrivilegedDevice(
    var mode: PrismMode,
    var suOutput: List<String>? = listOf("uid=0(root) gid=0(root)"),
    var shizukuRunning: Boolean = true,
    var shizukuAuthorized: Boolean = true,
    var grantOnRequest: Boolean = false,
) {
    val capabilities = DefaultCapabilityRepository(shizukuAuthorized = { false }).also { it.setSelectedMode(mode) }
    val suShells = mutableListOf<FakePrivilegedShell>()
    val shizukuShells = mutableListOf<FakePrivilegedShell>()
    var shizukuChecks = 0
    var permissionRequests = 0
    var dispatches = 0

    /** Counts dispatches so a test can prove resolve leaves the caller's thread. */
    private val io = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches++
            block.run()
        }
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = true
    }

    val privilegedTouches: Int
        get() = suShells.size + shizukuShells.size + shizukuChecks + permissionRequests

    fun executor(): PrivilegedExecutor {
        capabilities.setSelectedMode(mode)
        return DefaultPrivilegedExecutor(
            capabilities = capabilities,
            suShell = { FakePrivilegedShell(PrivilegedTransport.SU, suOutput).also { suShells += it } },
            shizukuShell = { FakePrivilegedShell(PrivilegedTransport.SHIZUKU).also { shizukuShells += it } },
            shizukuRunning = { shizukuChecks++; shizukuRunning },
            shizukuAuthorized = { shizukuChecks++; shizukuAuthorized },
            requestShizukuPermission = { permissionRequests++; grantOnRequest },
            io = io,
            log = {},
        )
    }
}
