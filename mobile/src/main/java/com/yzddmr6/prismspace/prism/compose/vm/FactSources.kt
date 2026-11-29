package com.yzddmr6.prismspace.prism.compose.vm

import com.yzddmr6.prismspace.prism.compose.space.SpaceRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * One tick per change of the spaces' package lists (an app frozen, unfrozen, added or removed in any
 * space, from inside the app or not), starting with one for the initial build: the input that makes
 * a screen's package-derived facts (counts, freeze state, overview) follow the lists by subscription.
 */
internal fun packageChanges(repository: SpaceRepository): Flow<Unit> =
    repository.appChanges().map { }.onStart { emit(Unit) }
