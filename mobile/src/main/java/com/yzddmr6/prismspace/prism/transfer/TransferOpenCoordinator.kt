package com.yzddmr6.prismspace.prism.transfer

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.MATCH_DEFAULT_ONLY
import android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS
import androidx.annotation.WorkerThread
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.bridge.BridgeInspectResult
import com.yzddmr6.prismspace.bridge.BridgeOpenMode
import com.yzddmr6.prismspace.bridge.InspectTransferredFile
import com.yzddmr6.prismspace.engine.CrossProfile
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepositoryProvider
import com.yzddmr6.prismspace.prism.compose.space.SpaceStateRepository
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.vm.spaceActionGate
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.service.runDestinationBridgeOperation
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the caller's screen tells the user after an "open" tap. */
internal sealed interface OpenOutcome {
    data object Opened : OpenOutcome
    /** The open was handed to PrismSpace in [owner]; it completes there. */
    data class Handoff(val owner: SpaceRole) : OpenOutcome
    data object Missing : OpenOutcome
    data object NoViewer : OpenOutcome
    /** The owner has no record of this file (it was sent before the ledger existed there). */
    data class Unrecorded(val owner: SpaceRole) : OpenOutcome
    /** Gated, refused or failed: the catalogue failure the screen presents. */
    data class Failed(val failure: Failure) : OpenOutcome
}

/** Where "continue sharing in the other space" was tapped (diagnostics only). */
internal enum class ShareOrigin { Result, Ledger }

/** What the caller's screen tells the user after a "continue sharing in the other space" tap. */
internal sealed interface ShareOutcome {
    /** The share sheet started in this user; [dropped] files had vanished and were left out. */
    data class Opened(val dropped: Int) : ShareOutcome
    /** Handed to PrismSpace in [owner], which opens the share sheet there. */
    data class Handoff(val owner: SpaceRole, val dropped: Int) : ShareOutcome
    /** Nothing left to share. */
    data object Missing : ShareOutcome
    data object NoTarget : ShareOutcome
    /** Gated, refused or failed: the catalogue failure the screen presents. */
    data class Failed(val failure: Failure) : ShareOutcome
}

private const val STATE_COLLECTION_TIMEOUT_MS = 4_000L

/** Fresh dual-space usability, the same source as clone launch. Main space only (`@OwnerUser`). */
@WorkerThread
internal fun currentDualUsability(context: Context): SpaceUsability {
    // Collect fresh facts: a cold process (the share receiver) has none yet, and a warm one may hold
    // a stale "healthy" snapshot after the user paused work apps (both observed on device).
    SpaceStateRepository(context.applicationContext).refreshBlocking("transfer_gate", STATE_COLLECTION_TIMEOUT_MS)
    val repo = SpaceRepositoryProvider.get(context.applicationContext)
    return repo.dualSpace()?.let { repo.usabilityOf(it) } ?: SpaceUsability.NotProvisioned
}

/**
 * Caller side of "open folder / open file" for one ledger row. Received rows open here; Sent rows
 * live in the paired space and are executed by PrismSpace's own foreground activity there, reached
 * through the one cross-space route: the system intent forwarder (profile owner's native route).
 * Blocking work runs on IO; activity starts happen on the caller's main thread.
 */
internal object TransferOpenCoordinator {
    private const val TAG = "Prism.TransferOpen"

    suspend fun open(activity: Activity, record: TransferLedgerRecord, mode: OpenMode): OpenOutcome {
        val currentIsParent = runCatching { Users.isParentProfile() }.getOrDefault(true)
        val request = TransferOpenRequest(record.id, mode, record.contentUri, record.mime, record.relativePath)
        val owner = if (record.role == TransferRole.Received) {
            if (currentIsParent) SpaceRole.Main else SpaceRole.Dual
        } else {
            if (currentIsParent) SpaceRole.Dual else SpaceRole.Main
        }
        val ownerUserId = when {
            record.role == TransferRole.Received -> Users.currentId()
            currentIsParent -> Users.profile?.toId()
            else -> runCatching { Users.parentProfile.toId() }.getOrNull()
        }
        DiagnosticLog.i(
            TAG,
            "open.request id=${record.id} role=${record.role} mode=$mode owner=${ownerUserId ?: "-"} " +
                "current=${Users.currentId()} uriKnown=${record.contentUri != null}",
        )
        fun failed(detail: String) = OpenOutcome.Failed(Failure(FailureReason.Unexpected, OPEN_OPERATION, detail, ownerUserId))

        if (record.role == TransferRole.Received) {
            DiagnosticLog.i(TAG, "open.route route=local")
            return when (withContext(Dispatchers.IO) { TransferOpener.openLocal(activity, request) }) {
                OpenSurfaceResult.Opened -> OpenOutcome.Opened
                OpenSurfaceResult.Missing -> OpenOutcome.Missing
                OpenSurfaceResult.NoViewer -> OpenOutcome.NoViewer
                OpenSurfaceResult.Failed -> failed("local open surface failed")
            }
        }

        // Only the main space can compute dual-space usability; inside the dual space the main
        // space is necessarily running, and bridge failures are classified below.
        val usability = if (currentIsParent) withContext(Dispatchers.IO) { currentDualUsability(activity) } else null
        val gate = usability?.let { spaceActionGate(it, OPEN_OPERATION) }
        val route = TransferOpenPlanner.planOpenRoute(record.role, ownerUserId, gate)
        DiagnosticLog.i(TAG, "open.route route=${route.logName()} mode=$mode gate=${usability ?: "-"}")
        if (route is OpenRoute.Blocked) return OpenOutcome.Failed(route.failure)
        val ownerId = ownerUserId ?: return OpenOutcome.Failed(Failure(FailureReason.SpaceMissing, OPEN_OPERATION, "no owner user"))
        val target = bridgeTargetFor(ownerId)

        record.contentUri?.let { uri ->
            val inspected = withContext(Dispatchers.IO) {
                runDestinationBridgeOperation(
                    activity,
                    target,
                    command = InspectTransferredFile(uri, record.mime, mode.toBridge()),
                )
            }
            val result = (inspected as? ShuttleOutcome.Value)?.value
            DiagnosticLog.i(TAG, "open.inspect result=${result ?: "bridge:${inspected.javaClass.simpleName}"}")
            when (result) {
                BridgeInspectResult.Missing -> return OpenOutcome.Missing
                BridgeInspectResult.NoViewer -> return OpenOutcome.NoViewer
                BridgeInspectResult.Unrecorded -> return OpenOutcome.Unrecorded(owner)
                BridgeInspectResult.Exists -> Unit
                null -> return OpenOutcome.Failed(inspected.failureOrNull() ?: Failure(FailureReason.Unexpected, OPEN_OPERATION, "empty inspect result", ownerId))
            }
        }

        return if (forward(activity, request, currentIsParent, ownerId)) OpenOutcome.Handoff(owner) else failed("forward failed")
    }

    /**
     * "Continue sharing in the other space": the system share sheet is started by PrismSpace's own
     * foreground activity in [ownerUserId] (the user holding the published files), never by launching
     * a third-party app across users. The dual-space owner is gated first (main space only); every
     * file is pre-checked in the owner and vanished ones are left out.
     */
    suspend fun share(
        activity: Activity,
        origin: ShareOrigin,
        owner: SpaceRole,
        ownerUserId: Int?,
        items: List<ShareItem>,
        handoffId: String,
    ): ShareOutcome {
        val currentIsParent = runCatching { Users.isParentProfile() }.getOrDefault(true)
        val currentUserId = Users.currentId()
        DiagnosticLog.i(
            TAG,
            "xfer.share.request origin=${origin.name.lowercase()} id=$handoffId items=${items.size} " +
                "owner=${ownerUserId ?: "-"} current=$currentUserId",
        )
        fun failed(detail: String) = ShareOutcome.Failed(Failure(FailureReason.Unexpected, SHARE_OPERATION, detail, ownerUserId))
        if (items.isEmpty()) return ShareOutcome.Missing

        // Only the main space can compute dual-space usability, and only a dual-space owner needs it.
        val gated = currentIsParent && ownerUserId != currentUserId
        val usability = if (gated) withContext(Dispatchers.IO) { currentDualUsability(activity) } else null
        val gate = usability?.let { spaceActionGate(it, SHARE_OPERATION) }
        val route = TransferOpenPlanner.planShareRoute(ownerUserId, currentUserId, gate)
        DiagnosticLog.i(TAG, "xfer.share.route route=${route.logName()} mode=Share gate=${usability ?: "-"}")
        when (route) {
            is OpenRoute.Blocked -> return ShareOutcome.Failed(route.failure)
            OpenRoute.Local -> {
                val local = withContext(Dispatchers.IO) { TransferOpener.shareLocal(activity, items) }
                return when (local.result) {
                    OpenSurfaceResult.Opened -> ShareOutcome.Opened(local.dropped)
                    OpenSurfaceResult.Missing -> ShareOutcome.Missing
                    OpenSurfaceResult.NoViewer -> ShareOutcome.NoTarget
                    OpenSurfaceResult.Failed -> failed("local share surface failed")
                }
            }
            is OpenRoute.Forwarded -> Unit
        }
        val ownerId = ownerUserId ?: return ShareOutcome.Failed(Failure(FailureReason.SpaceMissing, SHARE_OPERATION, "no owner user"))
        val target = bridgeTargetFor(ownerId)

        val results = ArrayList<BridgeInspectResult?>(items.size)
        for (item in items) {
            val inspected = withContext(Dispatchers.IO) {
                runDestinationBridgeOperation(
                    activity,
                    target,
                    command = InspectTransferredFile(item.contentUri, item.mime, BridgeOpenMode.Share),
                )
            }
            val value = (inspected as? ShuttleOutcome.Value)?.value
            if (value == null) {
                DiagnosticLog.w(TAG, "xfer.share.inspect kept=- dropped=- result=bridge:${inspected.javaClass.simpleName}")
                return ShareOutcome.Failed(inspected.failureOrNull() ?: Failure(FailureReason.Unexpected, SHARE_OPERATION, "empty inspect result", ownerId))
            }
            results += value
        }
        val kept = when (val filter = TransferOpenPlanner.keepPresent(items, results)) {
            ShareFilter.BridgeFailed -> return failed("inspect results incomplete")
            is ShareFilter.Kept -> filter
        }
        DiagnosticLog.i(TAG, "xfer.share.inspect kept=${kept.items.size} dropped=${kept.dropped} result=ok")
        if (kept.items.isEmpty()) return ShareOutcome.Missing

        val request = TransferOpenRequest(handoffId, OpenMode.Share, null, null, null, kept.items)
        return if (forward(activity, request, currentIsParent, ownerId)) ShareOutcome.Handoff(owner, kept.dropped)
        else failed("forward failed")
    }

    /** Ledger-row variant: a Sent file row, owned by the paired space (same owner rule as [open]). */
    suspend fun shareRecord(activity: Activity, record: TransferLedgerRecord): ShareOutcome {
        val currentIsParent = runCatching { Users.isParentProfile() }.getOrDefault(true)
        val owner = if (currentIsParent) SpaceRole.Dual else SpaceRole.Main
        val ownerUserId = if (currentIsParent) Users.profile?.toId() else runCatching { Users.parentProfile.toId() }.getOrNull()
        val uri = record.contentUri
            ?: return ShareOutcome.Failed(Failure(FailureReason.Unexpected, SHARE_OPERATION, "ledger row without uri", ownerUserId))
        return share(activity, ShareOrigin.Ledger, owner, ownerUserId, listOf(ShareItem(uri, record.mime)), record.id)
    }

    /**
     * The one route: the system intent forwarder delivers [request] (extras only) to PrismSpace in
     * [ownerId]. Main -> dual names the forwarder explicitly when it can be resolved here (no local
     * chooser even if a vendor adds a match; the forwarder clears the component itself), else starts
     * implicitly (the FromMain alias is disabled in the main space). Dual -> main adds PARENT_PROFILE
     * and starts implicitly: the forwarder is not queryable from inside a managed profile. Fire and
     * forget: the receiver reports its own failures.
     */
    private fun forward(activity: Activity, request: TransferOpenRequest, fromParent: Boolean, ownerId: Int): Boolean {
        val intent = TransferOpenActivity.forwardIntent(request, fromParent)
        val via = try {
            if (fromParent) {
                val forwarder = findForwarder(activity, intent)
                if (forwarder != null) intent.component = forwarder
                if (forwarder != null) "explicit" else "implicit"
            } else {
                CrossProfile.decorateIntentForActivityInParentProfile(activity, intent)
                "parent_category"
            }
        } catch (e: RuntimeException) {
            DiagnosticLog.w(TAG, "open.forward failed reason=${failureReason(e)} stage=prepare")
            return false
        }
        return try {
            activity.startActivity(intent)
            DiagnosticLog.i(TAG, "open.forward sent owner=$ownerId mode=${request.mode} via=$via")
            true
        } catch (e: RuntimeException) {
            DiagnosticLog.w(TAG, "open.forward failed reason=${failureReason(e)} via=$via")
            false
        }
    }

    private fun findForwarder(context: Context, intent: Intent): ComponentName? = runCatching {
        context.packageManager.queryIntentActivities(Intent(intent).setComponent(null), MATCH_DISABLED_COMPONENTS or MATCH_DEFAULT_ONLY)
            .firstOrNull { it.activityInfo.packageName == TransferOpenPlanner.FORWARDER_PACKAGE }
            ?.activityInfo?.run { ComponentName(packageName, name) }
    }.getOrNull()

    private fun failureReason(e: RuntimeException) = when (e) {
        is ActivityNotFoundException -> "not_found"
        is SecurityException -> "security"
        else -> "error:${e.javaClass.simpleName}"
    }

    private const val OPEN_OPERATION = "xfer.open"
    private const val SHARE_OPERATION = "xfer.share"

    private fun OpenRoute.logName() = when (this) {
        OpenRoute.Local -> "local"
        is OpenRoute.Forwarded -> "forwarded"
        is OpenRoute.Blocked -> "blocked"
    }
}
