package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.vm.MultiSelect
import com.yzddmr6.prismspace.prism.compose.vm.MultiSelectState
import com.yzddmr6.prismspace.prism.compose.vm.SpaceFreezeState
import com.yzddmr6.prismspace.prism.compose.vm.SpaceRow
import com.yzddmr6.prismspace.prism.compose.vm.SpaceSegment
import com.yzddmr6.prismspace.prism.compose.vm.spaceDisabledReasonRes
import com.yzddmr6.prismspace.prism.compose.vm.suspendSwitchPresentation
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Unavailable states name the real reason and offer the state's primary action (presentation-truth). */
class SpaceUnavailableTest {

    private fun loaded(state: SpaceState) = spaceUnavailable(SpaceSnapshot.Loaded(state), primary = null)

    @Test fun eachUnusableStateGetsItsReasonAndItsPrimaryAction() {
        assertEquals(SpaceUnavailable(FailureReason.SpacePaused, SpaceAction.Resume), loaded(SpaceState.Inactive(10)))
        assertEquals(SpaceUnavailable(FailureReason.SpaceLocked, SpaceAction.Unlock), loaded(SpaceState.Locked(10)))
        assertEquals(SpaceUnavailable(FailureReason.SpaceDisconnected, SpaceAction.Reconnect), loaded(SpaceState.BridgeDown(10, SpaceBridgeCause.Failed)))
        assertEquals(SpaceUnavailable(FailureReason.SpaceMissing, SpaceAction.Create), loaded(SpaceState.NoProfile))
        assertEquals(
            SpaceUnavailable(FailureReason.SpaceIncomplete, SpaceAction.ContinueSetup),
            loaded(SpaceState.HalfProvisioned(10, resumable = true, prismIsOwner = true)),
        )
    }

    @Test fun aHealthySpaceOrOneStillBeingCreatedOrReadShowsNothing() {
        assertNull(loaded(SpaceState.Healthy(10)))
        assertNull(loaded(SpaceState.Provisioning(10)))
        assertNull(spaceUnavailable(SpaceSnapshot.Loading, primary = null))
    }

    @Test fun anUnreadableStateOffersRetry() {
        val notice = spaceUnavailable(SpaceSnapshot.Failed(SpaceSnapshotFailure("x", null), lastKnown = null), primary = null)
        assertEquals(SpaceUnavailable(FailureReason.SpaceStateUnknown, SpaceAction.Retry), notice)
    }

    @Test fun aPausedSpaceNeverReadsAsAnUnknownFreezeState() {
        val paused = suspendSwitchPresentation(SpaceFreezeState.Unknown, SpaceUsability.Suspended)
        assertFalse(paused.enabled)
        assertEquals(R.string.lz_set_suspend_disabled_paused, paused.summaryRes)
        assertEquals(R.string.lz_set_suspend_disabled_paused, spaceDisabledReasonRes(SpaceUsability.Suspended))
        assertEquals(R.string.lz_set_suspend_disabled_locked, spaceDisabledReasonRes(SpaceUsability.LockedNeedsUnlock))
        assertNull(spaceDisabledReasonRes(SpaceUsability.Usable))
    }

    @Test fun clearingTheSelectionKeepsBatchManagementOpen() {
        val rows = listOf("a", "b", "c").map {
            SpaceRow(it, it, frozen = false, suspended = false, launchable = true, system = false, cloned = true,
                prepared = false, segment = SpaceSegment.Dual, chipText = null, chipOk = true)
        }
        val cleared = MultiSelect.clear(MultiSelectState(rows, setOf("a", "b", "c")))
        assertEquals(emptySet<String>(), cleared.selected)
        assertEquals(rows, cleared.domain)
    }
}
