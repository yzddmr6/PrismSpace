package com.yzddmr6.prismspace.prism.compose

import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.space.SpaceAction
import com.yzddmr6.prismspace.prism.compose.space.SpacePresentation
import com.yzddmr6.prismspace.prism.compose.space.SpacePresentationKind
import com.yzddmr6.prismspace.prism.compose.space.presentSpace
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.vm.SpaceFreezeState
import com.yzddmr6.prismspace.prism.compose.vm.settingsSpaceAction
import com.yzddmr6.prismspace.prism.compose.vm.spaceActionLabelRes
import com.yzddmr6.prismspace.prism.compose.vm.suspendSwitchPresentation
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSpaceActionTest {
    private val res: (Int, Array<out Any>) -> String = { id, _ -> id.toString() }

    private fun row(state: SpaceState, isMiui: Boolean = false) = settingsSpaceAction(presentSpace(state), res, isMiui)

    @Test fun unreadableFactsOfferRetryInsteadOfCreation() {
        val action = settingsSpaceAction(SpacePresentation(SpacePresentationKind.Unavailable, state = null), res)
        assertEquals(SpaceAction.Retry, action.action)
        assertEquals(R.string.lz_set_state_unavailable_title.toString(), action.title)
        assertEquals(R.string.lz_set_retry_summary.toString(), action.summary)
        assertTrue("a primary action is never disabled without an explanation or a retry", action.enabled)
    }

    @Test fun checkingAndProvisioningAreInProgressWithAnExplanation() {
        val checking = settingsSpaceAction(SpacePresentation(SpacePresentationKind.Checking, state = null), res)
        assertEquals(SpaceAction.None, checking.action)
        assertFalse(checking.enabled)
        assertEquals(R.string.lz_set_checking_summary.toString(), checking.summary)
        val provisioning = row(SpaceState.Provisioning(22))
        assertFalse(provisioning.enabled)
        assertEquals(R.string.lz_set_provisioning_summary.toString(), provisioning.summary)
    }

    @Test fun theRowTitleIsTheSharedPrimaryActionLabel() {
        listOf(
            SpaceState.NoProfile to R.string.lz_set_create_title,
            SpaceState.OrphanProfile(22) to R.string.lz_set_recreate_title,
            SpaceState.HalfProvisioned(22, resumable = false, prismIsOwner = null) to R.string.lz_set_continue_title,
            SpaceState.HalfProvisioned(22, resumable = false, prismIsOwner = false) to R.string.lz_set_recreate_title,
            SpaceState.Inactive(22) to R.string.lz_set_resume_title,
            SpaceState.Locked(22) to R.string.lz_set_unlock_title,
            SpaceState.BridgeDown(22, SpaceBridgeCause.Failed) to R.string.lz_set_reconnect_title,
        ).forEach { (state, title) ->
            val action = row(state)
            assertEquals("title of $state", title.toString(), action.title)
            assertEquals(spaceActionLabelRes(action.action)?.toString(), action.title)
            assertTrue(action.enabled)
        }
    }

    @Test fun aSpaceOwnedByAnotherAppIsAHeldSlotNamingTheOwner() {
        val owned = com.yzddmr6.prismspace.prism.compose.space.KnownSpace(
            userId = 22, category = com.yzddmr6.prismspace.prism.compose.space.SpaceCategory.Mine,
            kind = com.yzddmr6.prismspace.prism.compose.space.UserKind.Managed,
            owner = com.yzddmr6.prismspace.prism.compose.space.OwnerFact.Package("com.example.mdm"),
            prismInstalled = true, parentIsCurrent = true, disabled = null, partial = false, visible = true,
            entryLaunchable = false, state = null, scope = com.yzddmr6.prismspace.prism.compose.space.DeletionScope.OutOfScope,
        )
        val resolver: (Int, Array<out Any>) -> String = { id, args -> "$id:${args.joinToString()}" }
        val action = settingsSpaceAction(
            presentSpace(SpaceState.HalfProvisioned(22, resumable = false, prismIsOwner = false)), resolver,
            primary = owned, appLabel = { "MDM" },
        )
        assertEquals(SpaceAction.SlotHeldByOther, action.action)
        assertEquals("${R.string.lz_set_slot_held_title}:", action.title)
        assertEquals("${R.string.lz_set_slot_held_summary}:MDM", action.summary)
        assertTrue(action.enabled)
    }

    @Test fun bridgeFailureCopyRetainsTheClassifiedCause() {
        val denied = row(SpaceState.BridgeDown(22, SpaceBridgeCause.PermissionDenied))
        val timeout = row(SpaceState.BridgeDown(22, SpaceBridgeCause.TimedOut))
        assertEquals(R.string.lz_set_reconnect_permission_denied.toString(), denied.summary)
        assertEquals(R.string.lz_set_reconnect_timed_out.toString(), timeout.summary)
    }

    @Test fun miuiBridgeFailureAppendsAutostartHint() {
        val hint = R.string.lz_set_reconnect_miui_hint.toString()
        val miui = row(SpaceState.BridgeDown(22, SpaceBridgeCause.Failed), isMiui = true)
        assertTrue(miui.summary.endsWith(hint))
        assertTrue(miui.summary.startsWith(R.string.lz_set_reconnect_failed.toString()))

        val stock = row(SpaceState.BridgeDown(22, SpaceBridgeCause.Failed), isMiui = false)
        assertEquals(R.string.lz_set_reconnect_failed.toString(), stock.summary)
    }

    // ── 暂停所有分身 switch presentation (真实聚合状态驱动；锁定/断连禁用并说明) ──

    @Test fun suspendSwitchFollowsRealAggregateState() {
        // 开关说真话：混合暂停状态呈现 Mixed 文案且可操作。
        val mixed = suspendSwitchPresentation(SpaceFreezeState.Mixed, SpaceUsability.Usable)
        assertTrue(mixed.enabled)
        assertEquals(R.string.lz_set_suspend_state_mixed, mixed.summaryRes)

        val frozen = suspendSwitchPresentation(SpaceFreezeState.Frozen, SpaceUsability.Usable)
        assertTrue(frozen.enabled)
        assertEquals(R.string.lz_set_suspend_state_frozen, frozen.summaryRes)
    }

    @Test fun suspendSwitchDisabledWithReasonWhenLockedOrBridgeDown() {
        val locked = suspendSwitchPresentation(SpaceFreezeState.Active, SpaceUsability.LockedNeedsUnlock)
        assertFalse(locked.enabled)
        assertEquals(R.string.lz_set_suspend_disabled_locked, locked.summaryRes)

        val bridge = suspendSwitchPresentation(SpaceFreezeState.Active, SpaceUsability.BridgeNotReady)
        assertFalse(bridge.enabled)
        assertEquals(R.string.lz_set_suspend_disabled_bridge, bridge.summaryRes)
    }

    @Test fun suspendSwitchUnknownFactsReadUnknownAndDisable() {
        val unknown = suspendSwitchPresentation(SpaceFreezeState.Unknown, SpaceUsability.Usable)
        assertFalse(unknown.enabled)
        assertEquals(R.string.lz_set_suspend_state_unknown, unknown.summaryRes)
    }
}
