package com.yzddmr6.prismspace.prism.compose.vm

import com.yzddmr6.prismspace.clone.CLONE_OPERATION
import com.yzddmr6.prismspace.clone.CloneFallback
import com.yzddmr6.prismspace.clone.CloneProgress
import com.yzddmr6.prismspace.clone.CloneResult
import com.yzddmr6.prismspace.clone.CloneSource
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.last

internal data class BatchCloneCounts(val prepared: Int, val installed: Int, val failed: Int)

/** One batch run: the three counts, every failed app with its reason, and why the selected privileged
 *  mode was not used when apps were prepared instead ([fallback], the first one seen). */
internal data class BatchCloneSummary(
    val counts: BatchCloneCounts,
    val failures: List<Pair<CloneSource, Failure>>,
    val fallback: CloneFallback? = null,
) {
    /** Failed apps grouped by reason, in first-seen order: one presentation per reason. */
    val failuresByReason: Map<FailureReason, List<Pair<CloneSource, Failure>>> get() = failures.groupBy { it.second.reason }
}

/**
 * A batch is the single add ([add], the clone executor) called once per app, in order, consuming
 * each add's real result. A throwing add counts as failed; cancellation propagates. When an add
 * fails because the dual space became unusable (a space-gate reason), the run stops and every
 * remaining app is counted as failed with that same reason, without being attempted.
 * [onProgress] fires before each app (done so far, total, the app now being added).
 */
internal suspend fun runBatchClone(
    sources: List<CloneSource>,
    add: (CloneSource) -> Flow<CloneProgress>,
    onProgress: (done: Int, total: Int, current: CloneSource) -> Unit = { _, _, _ -> },
): BatchCloneSummary {
    var prepared = 0
    var installed = 0
    var fallback: CloneFallback? = null
    val failures = ArrayList<Pair<CloneSource, Failure>>()
    for ((index, source) in sources.withIndex()) {
        onProgress(index, sources.size, source)
        val result = try {
            add(source).last() as? CloneResult
                ?: CloneResult.Failed(Failure(FailureReason.Unexpected, CLONE_OPERATION, "pkg=${source.pkg} no result"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            CloneResult.Failed(Failure(FailureReason.Unexpected, CLONE_OPERATION, "pkg=${source.pkg} " + t.failureDetail()))
        }
        when (result) {
            is CloneResult.Installed -> installed++
            is CloneResult.Prepared -> {
                prepared++
                fallback = fallback ?: result.fallback
            }
            is CloneResult.Failed -> {
                failures += source to result.failure
                if (result.failure.reason in SPACE_GATE_REASONS) {
                    sources.drop(index + 1).forEach { rest ->
                        failures += rest to result.failure.copy(detail = "pkg=${rest.pkg} not attempted: space unusable")
                    }
                    break
                }
            }
        }
    }
    return BatchCloneSummary(BatchCloneCounts(prepared, installed, failures.size), failures, fallback)
}

/** The reasons the space gate ends an add with: the space itself is unusable. */
private val SPACE_GATE_REASONS: Set<FailureReason> =
    com.yzddmr6.prismspace.prism.compose.space.SpaceUsability.entries.mapNotNullTo(HashSet(), ::spaceUsabilityReason)
