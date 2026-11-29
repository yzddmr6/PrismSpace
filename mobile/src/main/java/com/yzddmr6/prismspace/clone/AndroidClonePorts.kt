package com.yzddmr6.prismspace.clone

import android.content.Context
import android.os.UserHandle
import com.yzddmr6.prismspace.analytics.Analytics
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.analytics.analytics
import com.yzddmr6.prismspace.controller.ClonePreparationStore
import com.yzddmr6.prismspace.controller.CloneSuspendRecovery
import com.yzddmr6.prismspace.controller.SystemAppSelectionClient
import com.yzddmr6.prismspace.controller.installExistingPrivileged
import com.yzddmr6.prismspace.data.PrismAppListProvider
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedExecutor
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedExecutorProvider
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedShell
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepositoryProvider
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.service.FileBridgeService
import com.yzddmr6.prismspace.prism.service.FileTransferResult
import com.yzddmr6.prismspace.prism.service.TransferDirection
import com.yzddmr6.prismspace.prism.transfer.TransferKind
import com.yzddmr6.prismspace.prism.transfer.TransferLedger
import com.yzddmr6.prismspace.prism.transfer.TransferLedgerRecord
import com.yzddmr6.prismspace.prism.transfer.TransferPaths
import com.yzddmr6.prismspace.prism.transfer.TransferRole
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.space.SpaceIdentity
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import java.io.File
import java.util.UUID

/** The production steps of an add, against the one dual space ([Users.profile]). */
internal class AndroidClonePorts(context: Context) : ClonePorts {
    private val context = context.applicationContext

    private fun target(): UserHandle? = Users.profile

    override fun usability(): SpaceUsability {
        val repo = SpaceRepositoryProvider.get(context)
        val dual = repo.dualSpace() ?: return SpaceUsability.NotProvisioned
        return repo.usabilityOf(dual)
    }

    override fun enableSystemApp(source: CloneSource): Failure? {
        val target = target() ?: return Failure(FailureReason.SpaceMissing, CLONE_OPERATION, "pkg=${source.pkg} no dual space")
        analytics().event("clone_sys").with(Analytics.Param.ITEM_ID, source.pkg).send()
        val report = when (val result = SystemAppSelectionClient.setAvailable(context, target.toId(), source.pkg, available = true)) {
            is ShuttleOutcome.Failed -> return result.failure
            is ShuttleOutcome.Value -> result.value
        } ?: return Failure(FailureReason.Unexpected, CLONE_OPERATION, "pkg=${source.pkg} empty policy report", target.toId())
        if (source.pkg in report.available) return null
        // The profile-side policy answered without making it available: gone from the device, or refused.
        val reason = if (source.pkg in report.absent) FailureReason.AppMissing else FailureReason.PolicyRestricted
        val bucket = when (source.pkg) { in report.unavailable -> "unavailable"; in report.absent -> "absent"; in report.failed -> "failed"; else -> "ignored" }
        return Failure(reason, CLONE_OPERATION, "pkg=${source.pkg} policy=$bucket", target.toId())
    }

    override suspend fun installPrivileged(source: CloneSource, shell: PrivilegedShell): Failure? {
        val target = target() ?: return Failure(FailureReason.SpaceMissing, CLONE_OPERATION, "pkg=${source.pkg} no dual space")
        if (shell.transport == PrivilegedTransport.SU) analytics().event("clone_root").with(Analytics.Param.ITEM_ID, source.pkg).send()
        return installExistingPrivileged(context, source.pkg, target.toId(), shell)
    }

    override fun afterInstall(source: CloneSource, shell: PrivilegedShell) {
        val target = target() ?: return
        // install-existing restores nothing else: a system/policy-imposed suspend or hide on the fresh
        // clone would leave it instantly unlaunchable. Best-effort, through the same channel.
        val unsuspend = CloneSuspendRecovery.ensureUnsuspended(context, target, source.pkg, shell)
        PrismAppListProvider.getInstance(context).refreshPackage(source.pkg, target, true)
        DiagnosticLog.i(TAG, "clone post-install pkg=${source.pkg} user=${target.toId()} unsuspend=$unsuspend")
    }

    override fun apkSet(source: CloneSource): List<File> = runCatching {
        val info = context.packageManager.getApplicationInfo(source.pkg, 0)
        buildList {
            info.publicSourceDir?.takeIf { it.isNotEmpty() }?.let { add(File(it)) }
            info.splitSourceDirs?.forEach { add(File(it)) }
        }
    }.getOrDefault(emptyList())

    override fun importApkSet(source: CloneSource, apks: List<File>): FileTransferResult {
        analytics().event("clone_file_sync").with(Analytics.Param.ITEM_ID, source.pkg).send()
        return FileBridgeService().importApksToProfile(context, apks, source.label, source.pkg)
    }

    override fun recordPrepared(source: CloneSource, targetUri: String?) {
        ClonePreparationStore.add(context, source.pkg)
        // The outgoing half in the main-space ledger; the dual half is recorded where the suite is
        // published (MobileFileBridgePort.importApkSet).
        TransferLedger.upsertApkSuite(context, TransferLedgerRecord(
            id = UUID.randomUUID().toString(), displayName = source.label,
            mime = "application/vnd.android.package-archive", sizeBytes = null, contentUri = targetUri,
            relativePath = TransferPaths.DOWNLOAD_LOCATION, direction = TransferDirection.ToProfile,
            role = TransferRole.Sent, kind = TransferKind.ApkSuite, packageName = source.pkg, apkUris = emptyList(),
            timeMillis = System.currentTimeMillis(), legacy = false,
            spaceSerial = Users.profile?.let { SpaceIdentity.serialOf(context, it) }))
    }

    private companion object { const val TAG = "Prism.Clone" }
}

/** The add executor of this process, against the one dual space. [privileged] = whose channel (see [ResolveOnce], [NoPrivilege]). */
internal fun cloneExecutor(context: Context, privileged: PrivilegedExecutor = PrivilegedExecutorProvider.get(context)): CloneExecutor =
    CloneExecutor(AndroidClonePorts(context), privileged, log = { DiagnosticLog.i("Prism.Clone", it) })
