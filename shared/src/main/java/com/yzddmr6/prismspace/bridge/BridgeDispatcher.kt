package com.yzddmr6.prismspace.bridge

import android.content.Context
import android.os.Bundle
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.failure.FAILURE_TAG
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.PrismFailureException
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.provisioning.SystemAppPolicyRuntime
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.util.Users

/**
 * The reason a handler failure crosses the wire with. A handler states its reason by throwing
 * [PrismFailureException]; an [IllegalArgumentException] comes from a command's own `require`
 * checks; anything else was not foreseen and is `unexpected`, with the evidence in the detail.
 */
internal fun handlerFailure(operation: String, error: Throwable): Failure = when (error) {
    is PrismFailureException -> Failure(error.reason, operation, listOfNotNull(error.detail, error.cause?.failureDetail()).joinToString(" | ").ifEmpty { null })
    is IllegalArgumentException -> Failure(FailureReason.InvalidRequest, operation, error.failureDetail())
    else -> Failure(FailureReason.Unexpected, operation, error.failureDetail())
}

/**
 * Which commands the serving side may execute while its user is still credential-locked. Handlers
 * behind every other command read or write credential-encrypted storage (preferences, ledgers,
 * MediaStore, diagnostics files) somewhere on their path, so they are refused with
 * [FailureReason.SpaceLocked] instead of failing deep inside the handler.
 */
internal object BridgeLockPolicy {
    fun servableWhileLocked(command: BridgeCommand<*>): Boolean = command == Ping
}

internal object BridgeDispatcher {
    fun dispatch(context: Context, command: BridgeCommand<*>): Bundle = try {
        when (command) {
            Ping -> success(Ping, true)
            is SetAppFrozen -> appControl(command) { setAppFrozen(context, command.packageName, command.frozen) }
            is SetPackageSuspended -> appControl(command) { setPackageSuspended(context, command.packageName, command.suspended) }
            is SetPackagesFrozen -> appControl(command) {
                setPackagesFrozen(context, command.packageNames, command.frozen)
            }
            is EnsureAppFreeToLaunch -> appControl(command) { ensureAppFreeToLaunch(context, command.packageName) }
            is OpenWriteSession -> fileBridge(command) {
                openWriteSession(context, command.store, command.safeName, command.mimeType, command.relativePath)
            }
            is FinishWriteSession -> fileBridge(command) {
                finishWriteSession(context, command.store, command.targetUri, command.record)
            }
            is AbortWriteSession -> fileBridge(command) {
                abortWriteSession(context, command.store, command.targetUri, command.transferId)
            }
            is ImportApkSet -> fileBridge(command) {
                importApkSet(context, command.paths, command.label, command.packageName, command.cloneLocation)
            }
            is CompleteClonePreparation -> fileBridge(command) {
                completeClonePreparation(context, command.packageName)
            }
            QueryPendingClonePreparations -> fileBridge(QueryPendingClonePreparations) {
                queryPendingClonePreparations(context)
            }
            is RunBridgeSelfTest -> fileBridge(command) { runSelfTest(context, command.marker) }
            is InstallCrossProfileForwarding -> fileBridge(command) {
                installCrossProfileForwarding(context, command.kind)
            }
            is RecordTransfer -> fileBridge(command) { recordTransfer(context, command.record, command.contentUri) }
            is InspectTransferredFile -> fileBridge(command) {
                inspectTransferredFile(context, command.contentUri, command.mime, command.mode)
            }
            is QueryProfileAppsPage -> appList(command) {
                queryProfileApps(context, command.pageIndex, command.pageSize)
            }
            is UpdateAllShortcutsInProfile -> shortcut(command) {
                updateAll(context, command.dynamicLabel)
            }
            is RemoveShortcutsInParent -> shortcut(command) {
                removeInParent(context, command.packageName, command.profileUserId)
            }
            is RefreshShortcutInParent -> shortcut(command) {
                refreshInParent(context, command.packageName, command.profileUserId)
            }
            QueryDynamicShortcutLabelEnabled -> shortcut(QueryDynamicShortcutLabelEnabled) {
                queryDynamicLabelEnabled(context)
            }
            is PrepareProfileShortcutLaunch -> shortcut(command) {
                prepareProfileLaunch(
                    context,
                    command.packageName,
                    command.action,
                    command.dataUri,
                    command.categories,
                )
            }
            CancelProfileShortcutLaunch -> shortcut(CancelProfileShortcutLaunch) {
                cancelProfileLaunch(context)
            }
            is QuerySystemAppSelectionPage -> success(
                command,
                SystemAppPolicyRuntime.querySelectionPage(context, command.pageIndex, command.pageSize),
            )
            is ApplySystemAppSelection -> success(
                command,
                SystemAppPolicyRuntime.applySelection(context, command.changes, command.finish),
            )
            QueryProfileProvisioningFacts -> success(
                QueryProfileProvisioningFacts,
                CoreBridgeOperations.queryProfileProvisioningFacts(context),
            )
            TriggerIncrementalProvisioning -> success(
                TriggerIncrementalProvisioning,
                CoreBridgeOperations.triggerIncrementalProvisioning(context),
            )
            WipeProfile -> success(WipeProfile, CoreBridgeOperations.wipeProfile(context))
            QueryParentIsProfileOwner -> success(
                QueryParentIsProfileOwner,
                CoreBridgeOperations.queryIsProfileOwner(context),
            )
            QueryVendorCloneProfilePresence -> success(
                QueryVendorCloneProfilePresence,
                Users.vendorCloneProfilePresence(context),
            )
            EstablishBackwardGrant -> success(
                EstablishBackwardGrant,
                CoreBridgeOperations.establishBackwardGrant(context),
            )
            is SetAppOpMode -> success(command, CoreBridgeOperations.setAppOpMode(
                context,
                command.packageName,
                command.op,
                command.mode,
                command.uid,
            ))
            is StartProfileDeactivation -> success(
                command,
                CoreBridgeOperations.startProfileDeactivation(context, command.profileUserId),
            )
            is UnfreezeAndLaunchApp -> success(
                command,
                CoreBridgeOperations.unfreezeAndLaunch(context, command.packageName),
            )
            is OpenAppDetailsInProfile -> success(
                command,
                CoreBridgeOperations.openAppDetails(context, command.packageName),
            )
            is RequestAppUninstall -> success(
                command,
                CoreBridgeOperations.requestAppUninstall(context, command.packageName),
            )
            OpenDiagnosticsSnapshot -> success(
                OpenDiagnosticsSnapshot,
                CoreBridgeOperations.openDiagnosticsSnapshot(context),
            )
            is ReadDiagnosticsChunk -> success(
                command,
                CoreBridgeOperations.readDiagnosticsChunk(context, command.token, command.offset),
            )
            is CloseDiagnosticsSnapshot -> success(
                command,
                CoreBridgeOperations.closeDiagnosticsSnapshot(context, command.token),
            )
        }
    } catch (error: Throwable) {
        BridgeWire.failure(handlerFailure(command.id, error))
    }

    private fun <R> appControl(command: BridgeCommand<R>, block: AppControlPort.() -> R): Bundle {
        val port = BridgePorts.handlers()?.appControl ?: return portMissing(command, "AppControlPort")
        return success(command, port.block())
    }

    private fun <R> fileBridge(command: BridgeCommand<R>, block: FileBridgePort.() -> R): Bundle {
        val port = BridgePorts.handlers()?.fileBridge ?: return portMissing(command, "FileBridgePort")
        return success(command, port.block())
    }

    private fun <R> appList(command: BridgeCommand<R>, block: AppListPort.() -> R): Bundle {
        val port = BridgePorts.handlers()?.appList ?: return portMissing(command, "AppListPort")
        return success(command, port.block())
    }

    private fun <R> shortcut(command: BridgeCommand<R>, block: ShortcutPort.() -> R): Bundle {
        val port = BridgePorts.handlers()?.shortcut ?: return portMissing(command, "ShortcutPort")
        return success(command, port.block())
    }

    private fun portMissing(command: BridgeCommand<*>, port: String) =
        BridgeWire.failure(Failure(FailureReason.HandlerUnavailable, command.id, "port=$port"))

    private fun <R> success(command: BridgeCommand<R>, result: R) = Bundle().apply {
        command.encodeResult(result, this)
    }
}

internal object BridgeWire {
    const val KEY_COMMAND = "bridge.command"

    fun methodName(command: BridgeCommand<*>) = command.id

    fun readCommand(extras: Bundle): BridgeCommand<*>? {
        extras.classLoader = BridgeCommand::class.java.classLoader
        @Suppress("DEPRECATION")
        return extras.getParcelable(KEY_COMMAND)
    }

    fun request(command: BridgeCommand<*>) = Bundle(1).apply {
        classLoader = BridgeCommand::class.java.classLoader
        putParcelable(KEY_COMMAND, command)
    }

    /**
     * A served failure arrives with the reason its handler gave, untouched; a response that cannot
     * be decoded is our own protocol defect and is `unexpected`, never a guess.
     */
    fun <R> decode(command: BridgeCommand<R>, response: Bundle): ShuttleOutcome<R> {
        response.classLoader = BridgeCommand::class.java.classLoader
        val code = response.getString(FAILURE_REASON)
        if (code != null) return ShuttleOutcome.Failed(
            Failure(
                FailureReason.fromCode(code),
                response.getString(FAILURE_OPERATION) ?: command.id,
                response.getString(FAILURE_DETAIL),
            ),
        )
        return try {
            ShuttleOutcome.Value(command.decodeResult(response))
        } catch (error: RuntimeException) {
            ShuttleOutcome.Failed(Failure(FailureReason.Unexpected, command.id, "undecodable response: " + error.failureDetail()))
        }
    }

    /** The wire form of a failure: reason code, operation and diagnostic detail. The serving side
     *  keeps one line of its own (without stack frames); the caller records the full detail. */
    fun failure(failure: Failure): Bundle = Bundle().apply {
        putString(FAILURE_REASON, failure.reason.code)
        putString(FAILURE_OPERATION, failure.operation)
        failure.detail?.let { putString(FAILURE_DETAIL, it) }
        DiagnosticLog.w(
            FAILURE_TAG,
            "served op=${failure.operation} reason=${failure.reason.code} " +
                "detail=${failure.detail?.substringBefore(" | at ")?.replace('\n', ' ') ?: "-"}",
        )
    }

    fun userLocked(operation: String): Bundle =
        failure(Failure(FailureReason.SpaceLocked, operation, "serving user is not unlocked"))

    fun invalidRequest(operation: String, message: String): Bundle =
        failure(Failure(FailureReason.InvalidRequest, operation, message))
}

private const val FAILURE_REASON = "bridge.failure.reason"
private const val FAILURE_OPERATION = "bridge.failure.operation"
private const val FAILURE_DETAIL = "bridge.failure.detail"
