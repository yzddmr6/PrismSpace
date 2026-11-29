package com.yzddmr6.prismspace.clone

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.prism.compose.space.ChannelSource
import com.yzddmr6.prismspace.prism.compose.space.FakePrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedExecutor
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.service.FileTransferResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/** Records every side effect an add performs; each answer is configurable per test. */
class FakeClonePorts(
    var usability: SpaceUsability = SpaceUsability.Usable,
    var systemEnable: (CloneSource) -> Failure? = { null },
    var install: (CloneSource, PrivilegedShell) -> Failure? = { _, _ -> null },
    var apks: (CloneSource) -> List<File> = { listOf(File("/data/app/${it.pkg}/base.apk"), File("/data/app/${it.pkg}/split_config.arm64.apk")) },
    var import: (CloneSource, List<File>) -> FileTransferResult = { s, _ -> FileTransferResult.Done("ok", s.pkg, "content://media/${s.pkg}") },
) : ClonePorts {
    val events = mutableListOf<String>()

    override fun usability(): SpaceUsability = usability.also { events += "gate" }
    override fun enableSystemApp(source: CloneSource): Failure? = systemEnable(source).also { events += "system:${source.pkg}" }
    override suspend fun installPrivileged(source: CloneSource, shell: PrivilegedShell): Failure? =
        install(source, shell).also { events += "install:${source.pkg}:${shell.transport}" }
    override fun afterInstall(source: CloneSource, shell: PrivilegedShell) { events += "after:${source.pkg}:${shell.transport}" }
    override fun apkSet(source: CloneSource): List<File> = apks(source).also { events += "apks:${source.pkg}:${it.size}" }
    override fun importApkSet(source: CloneSource, apks: List<File>): FileTransferResult =
        import(source, apks).also { events += "import:${source.pkg}:${apks.size}" }
    override fun recordPrepared(source: CloneSource, targetUri: String?) { events += "record:${source.pkg}:$targetUri" }

    fun count(prefix: String) = events.count { it.startsWith(prefix) }
}

/** A channel resolver that answers [resolution] and counts how often it is asked. */
class FakeChannel(var resolution: PrivilegedResolution) : PrivilegedExecutor {
    var resolves = 0
    override suspend fun resolve(source: ChannelSource): PrivilegedResolution {
        check(source == ChannelSource.SelectedMode) { "an add resolves the selected mode's channel, never a named one" }
        resolves++
        return resolution
    }

    companion object {
        fun ready(transport: PrivilegedTransport) = FakeChannel(PrivilegedResolution.Ready(FakePrivilegedShell(transport)))
        fun unavailable(reason: PrivilegedResolution.Unavailable.Reason) = FakeChannel(PrivilegedResolution.Unavailable(reason))
        fun normal() = FakeChannel(PrivilegedResolution.NotApplicable)
    }
}

fun source(pkg: String, system: Boolean = false) = CloneSource(pkg, "Label $pkg", system)

fun executor(ports: ClonePorts, channel: PrivilegedExecutor, log: MutableList<String> = mutableListOf()) =
    CloneExecutor(ports, channel, log = { log += it }, io = Dispatchers.Unconfined)

fun CloneExecutor.steps(source: CloneSource): List<CloneProgress> = runBlocking { add(source).toList() }
