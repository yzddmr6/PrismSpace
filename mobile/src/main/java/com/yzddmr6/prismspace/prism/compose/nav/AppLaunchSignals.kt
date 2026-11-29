package com.yzddmr6.prismspace.prism.compose.nav

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Cross-page requests of the main shell. Every request is a [OneShotSignal] of the shell's session:
 * delivered once, never replayed, and dropped when no shell session could act on it.
 */
object AppLaunchSignals {
    // "去启用" from the clone install-method selector, a failure card's "space settings", setup: the
    // Settings tab (its run-mode row and space section are at the top).
    private val settingsTabSignal = OneShotSignal<Unit>()
    val openRunMode: Flow<Unit> = settingsTabSignal.requests
    fun signalOpenRunMode(): Boolean = settingsTabSignal.emit(Unit)

    // 「更改」 in the add-clone sheet and the 「更改权限模式」/「查看权限模式」 failure buttons:
    // the Settings tab with the mode sheet open. One-shot, so a recreated Settings screen never reopens it.
    private val modeSheetSignal = OneShotSignal<Unit>()
    val openModeSheet: Flow<Unit> = modeSheetSignal.requests
    fun signalOpenModeSheet() {
        modeSheetSignal.emit(Unit)
        signalOpenRunMode()
    }

    // Multi-select on the Space screen owns the whole screen (batch bar at top + per-app checks).
    // The global 4-tab bottom nav must hide so it doesn't compete with the batch context. SpaceScreen
    // mirrors its multi-select state here; PrismNavHost observes it to gate the bottom bar.
    private val _multiSelectActive = MutableStateFlow(false)
    val multiSelectActive: StateFlow<Boolean> = _multiSelectActive
    fun setMultiSelectActive(active: Boolean) { _multiSelectActive.value = active }

    /** Where the Space screen opens for a cross-tab entry. */
    enum class SpaceEntry {
        /** Home「添加分身」: the main segment (the clone source list). */
        MainSegment,
        /** Settings「系统应用」: the dual segment with its system-apps view open. */
        DualSystemApps,
    }

    // Consumed by the Space screen once; the tab switch itself is the caller's (Home) or the host's (Settings).
    private val spaceEntrySignal = OneShotSignal<SpaceEntry>()
    val openSpaceEntry: Flow<SpaceEntry> = spaceEntrySignal.requests
    fun signalOpenSpaceMainSegment() { spaceEntrySignal.emit(SpaceEntry.MainSegment) }

    // Settings「系统应用」→ the Space tab (PrismNavHost switches tabs), dual segment + system-apps view.
    private val spaceTabSignal = OneShotSignal<Unit>()
    val openSpaceTab: Flow<Unit> = spaceTabSignal.requests
    fun signalOpenSpaceSystemApps() {
        spaceEntrySignal.emit(SpaceEntry.DualSystemApps)
        spaceTabSignal.emit(Unit)
    }

    // Space screen「添加系统应用」→ the system-app selection page (PrismNavHost navigates).
    // One-shot: a recreated Activity must never replay an old request (device 9.6 crash / stale space).
    data class SystemAppPickerRequest(val userId: Int, val origin: String)
    private val openSystemAppPickerSignal = OneShotSignal<SystemAppPickerRequest>()
    val openSystemAppPicker: Flow<SystemAppPickerRequest> = openSystemAppPickerSignal.requests
    fun signalOpenSystemAppPicker(userId: Int, origin: String) {
        openSystemAppPickerSignal.emit(SystemAppPickerRequest(userId, origin))
    }
}
