package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import com.yzddmr6.prismspace.failure.FailureReason

/**
 * Why the dual space cannot be used right now ([reason], the same catalogue reason a gated entry
 * reports) and its way out ([action], the primary action of that state, run by [SpaceActionRunner]).
 * Empty states and disabled entries show both instead of a dead end.
 */
data class SpaceUnavailable(val reason: FailureReason, val action: SpaceAction)

/**
 * Pure: null while the facts are still being read, when the space is usable, or when its state has
 * no action of its own (creation in progress). An unreadable state offers retry.
 */
fun spaceUnavailable(snapshot: SpaceSnapshot, primary: KnownSpace?): SpaceUnavailable? = when (snapshot) {
    SpaceSnapshot.Loading -> null
    is SpaceSnapshot.Failed -> SpaceUnavailable(FailureReason.SpaceStateUnknown, SpaceAction.Retry)
    is SpaceSnapshot.Loaded -> {
        val reason = stateFailureReason(snapshot.state)
        val action = primaryAction(snapshot.state, primary)
        if (reason == null || action == SpaceAction.None) null else SpaceUnavailable(reason, action)
    }
}

/** The process-wide snapshot and catalogue, read without IO. */
fun currentSpaceUnavailable(context: Context): SpaceUnavailable? {
    val snapshot = SpaceStateRepository(context).state.value
    val primary = runCatching { currentSpaceCatalog(context).firstOrNull { it.category == SpaceCategory.Mine } }.getOrNull()
    return spaceUnavailable(snapshot, primary)
}
