package com.yzddmr6.prismspace.prism.transfer

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.yzddmr6.prismspace.bridge.AbortWriteSession
import com.yzddmr6.prismspace.bridge.BridgeFileStore
import com.yzddmr6.prismspace.bridge.BridgeTarget
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.FinishWriteSession
import com.yzddmr6.prismspace.bridge.OpenWriteSession
import com.yzddmr6.prismspace.bridge.PublishedFileDto
import com.yzddmr6.prismspace.bridge.RecordTransfer
import com.yzddmr6.prismspace.bridge.TransferLedgerDto
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.prism.service.TransferSource
import com.yzddmr6.prismspace.prism.service.runDestinationBridgeOperation
import com.yzddmr6.prismspace.util.Users

/**
 * Bridge target for a user id: the parent user maps to [BridgeTargets.parent], anything else must be
 * a PrismSpace-managed profile. When the id is the current user the bridge dispatches locally, which
 * is how "write in this space" stays the degenerate case of the same pipeline.
 */
internal fun bridgeTargetFor(userId: Int): BridgeTarget? =
    if (runCatching { Users.isParentProfile(userId) }.getOrDefault(false)) BridgeTargets.parent()
    else BridgeTargets.profile(userId)

internal class AndroidTransferPorts(private val context: Context) : TransferPorts {

    override fun openSession(
        targetUserId: Int,
        store: BridgeFileStore,
        name: String,
        mime: String,
        relativePath: String,
    ): ShuttleOutcome<PendingWrite> {
        val target = bridgeTargetFor(targetUserId)
        return when (val result = runDestinationBridgeOperation(
            context,
            target,
            command = OpenWriteSession(store, name, mime, relativePath),
        )) {
            is ShuttleOutcome.Value -> ShuttleOutcome.Value(
                result.value?.let { PendingWrite(it.uri, ParcelFileDescriptor.AutoCloseOutputStream(it.descriptor)) },
            )
            is ShuttleOutcome.Failed -> result
        }
    }

    override fun finish(
        targetUserId: Int,
        store: BridgeFileStore,
        uri: String,
        dto: TransferLedgerDto,
    ): ShuttleOutcome<PublishedFileDto> {
        val target = bridgeTargetFor(targetUserId)
        return runDestinationBridgeOperation(
            context,
            target,
            command = FinishWriteSession(store, uri, dto),
        )
    }

    override fun abort(targetUserId: Int, store: BridgeFileStore, uri: String, transferId: String) {
        val target = bridgeTargetFor(targetUserId) ?: return
        runCatching {
            runDestinationBridgeOperation(
                context,
                target,
                command = AbortWriteSession(store, uri, transferId),
            )
        }
    }

    override fun source(item: TransferItem): TransferSource = TransferSource.fromUriCandidates(
        context.contentResolver,
        listOf(Uri.parse(item.source.readableUri)),
        item.source.displayName,
        item.source.mime,
        item.source.declaredSize,
    )

    override fun recordSent(sourceUserId: Int, dto: TransferLedgerDto, contentUri: String): Boolean {
        if (sourceUserId == Users.currentId()) {
            TransferLedger.record(context, dto.toLedgerRecord(contentUri))
            return true
        }
        val target = bridgeTargetFor(sourceUserId) ?: return false
        val result = runDestinationBridgeOperation(
            context,
            target,
            command = RecordTransfer(dto, contentUri),
        )
        return result is ShuttleOutcome.Value && result.value == true
    }

}
