package com.yzddmr6.prismspace.prism.transfer

import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.bridge.BridgeFileStore
import com.yzddmr6.prismspace.bridge.BridgeTransferRole
import com.yzddmr6.prismspace.bridge.PublishedFileDto
import com.yzddmr6.prismspace.bridge.TransferLedgerDto
import com.yzddmr6.prismspace.prism.service.CrossSpaceFileTransferPolicy
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.prism.service.FileTransferPolicy
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.prism.service.SingleCopyTransferResult
import com.yzddmr6.prismspace.prism.service.TransferCancellationSignal
import com.yzddmr6.prismspace.prism.service.TransferDirection
import com.yzddmr6.prismspace.prism.service.TransferSource
import com.yzddmr6.prismspace.prism.service.transferSingleCopy
import java.io.OutputStream

/** An open MediaStore write session in the target user; [output] wraps the bridged descriptor. */
internal data class PendingWrite(val uri: String, val output: OutputStream)

/**
 * Everything the executor needs from Android and the bridge. The Android implementation wraps
 * `runDestinationBridgeOperation` (local dispatch when the target is the current user); tests fake it.
 */
internal interface TransferPorts {
    fun openSession(
        targetUserId: Int,
        store: BridgeFileStore,
        name: String,
        mime: String,
        relativePath: String,
    ): ShuttleOutcome<PendingWrite>
    fun finish(targetUserId: Int, store: BridgeFileStore, uri: String, dto: TransferLedgerDto): ShuttleOutcome<PublishedFileDto>
    fun abort(targetUserId: Int, store: BridgeFileStore, uri: String, transferId: String)
    fun source(item: TransferItem): TransferSource
    /** Writes the "Sent" row in the source user; false when that write failed. */
    fun recordSent(sourceUserId: Int, dto: TransferLedgerDto, contentUri: String): Boolean
}

internal sealed interface ExecutorEvent {
    data class ItemStarted(val index: Int, val total: Int, val item: TransferItem) : ExecutorEvent
    data class ItemProgress(val index: Int, val written: Long) : ExecutorEvent
    data class ItemFinished(val index: Int, val outcome: TransferOutcome) : ExecutorEvent
}

/**
 * Both ledger rows keep what MediaStore actually published (it renames on collision, e.g.
 * "photo (1).png"); the requested name / folder are used only when the owner could not read them back.
 */
internal fun TransferLedgerDto.withPublished(published: PublishedFileDto): TransferLedgerDto = copy(
    displayName = published.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: displayName,
    relativePath = published.relativePath?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: relativePath,
)

/** Log sink; JVM tests record lines instead of hitting android.util.Log. */
internal interface TransferLog {
    fun info(message: String)
    fun warn(message: String, error: Throwable? = null)

    object Diagnostic : TransferLog {
        private const val TAG = "Prism.FileBridge"
        override fun info(message: String) = DiagnosticLog.i(TAG, message)
        override fun warn(message: String, error: Throwable?) = DiagnosticLog.w(TAG, message, error)
    }
}

/**
 * Serial executor for one [TransferRequest]: every item ends with exactly one [TransferOutcome] and
 * exactly one `xfer.item.result` log line paired with its `xfer.item.queued` line.
 */
internal class TransferExecutor(
    private val ports: TransferPorts,
    private val log: TransferLog = TransferLog.Diagnostic,
) {

    fun run(
        request: TransferRequest,
        cancellation: TransferCancellationSignal,
        onEvent: (ExecutorEvent) -> Unit = {},
    ): List<TransferOutcome> {
        val destination = request.destination
        val sourceRole = if (destination.target == SpaceRole.Dual) SpaceRole.Main else SpaceRole.Dual
        request.items.forEachIndexed { index, item ->
            log.info(
                "xfer.item.queued batch=${request.batchId} id=${item.transferId} idx=$index mime=${item.source.mime} " +
                    "declared=${item.source.declaredSize ?: "unknown"} source=${destination.sourceUserId} " +
                    "target=${destination.targetUserId ?: "none"}",
            )
        }
        val outcomes = ArrayList<TransferOutcome>(request.items.size)
        request.items.forEachIndexed { index, item ->
            val outcome = if (cancellation.isCancelled()) {
                TransferOutcome.Cancelled(item.transferId, started = false)
            } else {
                onEvent(ExecutorEvent.ItemStarted(index, request.items.size, item))
                runCatching { transferOne(index, item, destination, sourceRole, cancellation, onEvent) }
                    .getOrElse { error ->
                        TransferOutcome.Failed(
                            item.transferId,
                            Failure(FailureReason.Unexpected, ITEM_OPERATION, error.failureDetail(), destination.targetUserId),
                            destination.target,
                        )
                    }
            }
            logResult(outcome)
            outcomes += outcome
            onEvent(ExecutorEvent.ItemFinished(index, outcome))
        }
        return outcomes
    }

    private fun transferOne(
        index: Int,
        item: TransferItem,
        destination: TransferDestination.OtherSpace,
        sourceRole: SpaceRole,
        cancellation: TransferCancellationSignal,
        onEvent: (ExecutorEvent) -> Unit,
    ): TransferOutcome {
        val id = item.transferId
        fun local(reason: FailureReason, detail: String, side: SpaceRole?) = TransferOutcome.Failed(
            id, Failure(reason, ITEM_OPERATION, detail, destination.targetUserId), side,
        )
        val targetUserId = destination.targetUserId
            ?: return local(FailureReason.SpaceMissing, "no target user", destination.target)
        val mime = item.source.mime
        val safeName = FileTransferPolicy.safeDisplayName(item.source.displayName)
        val placement = CrossSpaceFileTransferPolicy.destination(mime)
        val store = if (placement.isImage) BridgeFileStore.Media else BridgeFileStore.Downloads
        val session = when (val opened = ports.openSession(targetUserId, store, safeName, mime, placement.relativePath)) {
            is ShuttleOutcome.Value -> opened.value
                ?: return local(FailureReason.Unexpected, "open session returned no descriptor", destination.target)
            is ShuttleOutcome.Failed -> return bridgeFailure(id, opened.failure, destination.target)
        }
        val write = transferSingleCopy(
            source = ports.source(item),
            output = session.output,
            cancellation = cancellation,
            onProgress = { written -> onEvent(ExecutorEvent.ItemProgress(index, written)) },
            abort = { ports.abort(targetUserId, store, session.uri, id) },
        )
        val bytes = when (write) {
            is SingleCopyTransferResult.Written -> write.bytes
            SingleCopyTransferResult.Cancelled -> return TransferOutcome.Cancelled(id, started = true)
            SingleCopyTransferResult.SourceUnreadable ->
                return local(FailureReason.SourceUnreadable, "source stream", sourceRole)
            SingleCopyTransferResult.TargetWriteFailed ->
                return local(FailureReason.FileWriteFailed, "target stream", destination.target)
        }
        val received = TransferLedgerDto(
            transferId = id,
            displayName = safeName,
            mime = mime,
            sizeBytes = bytes,
            relativePath = placement.displayLocation,
            direction = (if (destination.target == SpaceRole.Dual) TransferDirection.ToProfile else TransferDirection.ToMain)
                .toBridgeDirection(),
            role = BridgeTransferRole.Received,
        )
        val finished = runCatching { ports.finish(targetUserId, store, session.uri, received) }
            .getOrElse { ShuttleOutcome.Failed(Failure(FailureReason.Unexpected, ITEM_OPERATION, it.failureDetail(), targetUserId)) }
        if (finished is ShuttleOutcome.Failed) {
            // The bytes may be complete but the row is still pending: not a usable transfer. The
            // abort also removes the target's "Received" row (abort carries the transferId).
            runCatching { ports.abort(targetUserId, store, session.uri, id) }
                .onFailure { log.warn("xfer.item.abort_failed id=$id", it) }
            return bridgeFailure(id, finished.failure, destination.target)
        }
        val published = (finished as ShuttleOutcome.Value).value ?: PublishedFileDto(session.uri, null, null)
        val actual = received.withPublished(published)
        val sentRecorded = runCatching {
            ports.recordSent(destination.sourceUserId, actual.copy(role = BridgeTransferRole.Sent), published.uri)
        }.getOrDefault(false)
        if (!sentRecorded) {
            // The file really arrived; the result stays "sent". Only the source-side row is missing.
            log.warn("ledger.sent_record_failed id=$id source=${destination.sourceUserId}")
        }
        return TransferOutcome.Sent(id, published.uri, bytes, actual.displayName, actual.relativePath)
    }

    /** A failure the target side (or the connection) reported, pointed at the side that failed. */
    private fun bridgeFailure(id: String, failure: Failure, target: SpaceRole): TransferOutcome.Failed {
        val side = if (failure.reason in CONNECTION_REASONS) null else target
        return TransferOutcome.Failed(id, failure, side)
    }

    /** The one result line per item; a failure created here carries its detail (bridge failures
     *  already have their record from the bridge). */
    private fun logResult(outcome: TransferOutcome) {
        val line = when (outcome) {
            is TransferOutcome.Sent ->
                "xfer.item.result id=${outcome.transferId} outcome=sent reason=- side=- started=true bytes=${outcome.bytes}"
            is TransferOutcome.Failed ->
                "xfer.item.result id=${outcome.transferId} outcome=failed reason=${outcome.failure.reason.code} " +
                    "side=${outcome.failedSpace ?: "-"} started=true bytes=0" +
                    if (outcome.failure.recorded) "" else " detail=${outcome.failure.detail ?: "-"}"
            is TransferOutcome.Cancelled ->
                "xfer.item.result id=${outcome.transferId} outcome=cancelled reason=- side=- " +
                    "started=${outcome.started} bytes=0"
        }
        if (outcome is TransferOutcome.Sent) log.info(line) else log.warn(line)
    }

    private companion object {
        const val ITEM_OPERATION = "xfer.item"
        val CONNECTION_REASONS = setOf(FailureReason.SpaceDisconnected, FailureReason.SpaceNotResponding)
    }
}
