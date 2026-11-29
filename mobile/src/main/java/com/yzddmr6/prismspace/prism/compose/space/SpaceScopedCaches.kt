package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.data.PrismAppListProvider
import com.yzddmr6.prismspace.space.SpaceFacts
import com.yzddmr6.prismspace.space.SpaceState

/**
 * What the in-memory data that lives and dies with a space must do after one classification
 * (ui-state: "随空间而生的数据随空间而灭"), decided from two SUCCESSFUL classifications of the one state
 * source — the previous one and this one. An undetermined or failed collection is never a "before" nor
 * an "after": it concludes nothing (a profile read that failed is not "the profile is gone").
 *
 * Persisted data that outlives the process (pending installs, sent APK-suite rows) carries the space's
 * identity and is matched on read; it needs no cleanup here.
 */
internal data class SpaceScopedCleanup(
    /** Users in the previous classification's public facts and not in this one's: their inventory rows are history. */
    val goneUsers: Set<Int>,
    /** Users whose cached package list must be read again: gone, or just became usable (a new availability generation). */
    val rereadAppLists: Set<Int>,
) {
    val isEmpty: Boolean get() = goneUsers.isEmpty() && rereadAppLists.isEmpty()
}

/** The primary space a classification is about; a foreign profile is not ours. */
private fun SpaceState?.primaryUser(): Int? = if (this == null || this is SpaceState.ForeignProfile) null else userId

/** [previous] and [current]: facts and state of two successful classifications; null = none before. */
internal fun spaceScopedCleanup(
    previous: Pair<SpaceFacts, SpaceState>?,
    current: Pair<SpaceFacts, SpaceState>,
): SpaceScopedCleanup {
    // Without an earlier successful classification nothing is known to have gone away.
    if (previous == null) return SpaceScopedCleanup(emptySet(), emptySet())
    val (previousFacts, previousState) = previous
    val (facts, state) = current
    val present = facts.profiles.mapTo(HashSet()) { it.userId }
    val gone = previousFacts.profiles.map { it.userId }.filterNot { it in present }.toSet()
    val becameUsable = listOfNotNull(state.primaryUser()).filter { user ->
        spaceUsabilityFromState(state, user) == SpaceUsability.Usable &&
            spaceUsabilityFromState(previousState, user) != SpaceUsability.Usable
    }
    return SpaceScopedCleanup(goneUsers = gone, rereadAppLists = gone + becameUsable)
}

/** Applies [cleanup] before the new state is published, so no subscriber renders the stale data. */
internal fun applySpaceScopedCleanup(context: Context, cleanup: SpaceScopedCleanup) {
    if (cleanup.isEmpty) return
    DiagnosticLog.i(SpaceStateRepository.TAG, "space scoped cleanup gone=${cleanup.goneUsers} reread=${cleanup.rereadAppLists}")
    cleanup.goneUsers.forEach(SpaceInventoryStore::forget)
    cleanup.rereadAppLists.forEach { runCatching { PrismAppListProvider.getInstance(context).forgetProfile(it) } }
}

/**
 * Remembers the last successful classification and turns each collection into its cleanup. A
 * collection that produced no state (a deciding fact unknown, or the collection failed: [state] null)
 * concludes nothing and does not replace the "before".
 */
internal class SpaceScopedCleanupTracker {
    private var lastClassified: Pair<SpaceFacts, SpaceState>? = null

    @Synchronized fun onCollected(facts: SpaceFacts?, state: SpaceState?): SpaceScopedCleanup {
        if (facts == null || state == null) return SpaceScopedCleanup(emptySet(), emptySet())
        return spaceScopedCleanup(lastClassified, facts to state).also { lastClassified = facts to state }
    }
}
