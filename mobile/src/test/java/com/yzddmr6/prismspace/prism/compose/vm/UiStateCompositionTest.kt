package com.yzddmr6.prismspace.prism.compose.vm

import com.yzddmr6.prismspace.prism.compose.component.PrismLevel
import com.yzddmr6.prismspace.prism.compose.nav.PrismRoutes
import com.yzddmr6.prismspace.prism.compose.nav.shouldOpenSetupPicker
import com.yzddmr6.prismspace.prism.compose.screen.resolveSelectedRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ui-state: interaction and user-intent parts are never taken from an older facts build. */
class UiStateCompositionTest {

    private val row = SettingsModeRow("", null, "", isActive = false)
    private fun facts(selected: PrismMode) = SettingsUiModel(
        modeTitle = "", modeBody = "", level = PrismLevel.Ok, profileOwnerReady = true,
        normalMode = row.copy(isActive = selected == PrismMode.Normal),
        shizukuAdbMode = row.copy(isActive = selected == PrismMode.Shizuku),
        rootMode = row.copy(isActive = selected == PrismMode.Root),
        selectedMode = selected,
        inventoryOffered = selected != PrismMode.Normal,
    )

    // U3: Shizuku granted from the mode sheet while a resume-time rebuild (which read Normal) lands.
    @Test fun `the selected mode comes from its own source, not from the facts build`() {
        val shown = facts(PrismMode.Normal).withSelectedMode(PrismMode.Shizuku)
        assertEquals(PrismMode.Shizuku, shown.selectedMode)
        assertTrue(shown.shizukuAdbMode.isActive)
        assertFalse(shown.normalMode.isActive)
        assertFalse(shown.rootMode.isActive)
        assertTrue(shown.inventoryOffered)
    }

    private fun spaceRow(pkg: String, frozen: Boolean) = mapRows(
        listOf(SpaceAppInput(pkg, pkg, frozen = frozen, suspended = false, launchable = true, system = false, cloned = false, segment = SpaceSegment.Dual)),
        { _, _ -> "" },
    ).single()

    // U7: the action sheet shows the row as it is now, not as it was when the sheet opened.
    @Test fun `the action sheet resolves its row from the rows shown now`() {
        val opened = spaceRow("a", frozen = false)
        val frozenNow = spaceRow("a", frozen = true)
        assertEquals(frozenNow, resolveSelectedRow("a", SpaceSegmentState.Content(listOf(frozenNow)), last = opened))
        // Removed from the space: the sheet closes.
        assertNull(resolveSelectedRow("a", SpaceSegmentState.Content(listOf(spaceRow("b", false))), last = opened))
        assertNull(resolveSelectedRow("a", SpaceSegmentState.Unavailable, last = opened))
        // A reload in progress keeps the last resolution.
        assertEquals(opened, resolveSelectedRow("a", SpaceSegmentState.Loading, last = opened))
        assertNull(resolveSelectedRow(null, SpaceSegmentState.Content(listOf(opened)), last = opened))
    }

    // U6: a recreated Activity restores the open picker; the setup expectation must not open a fresh one.
    @Test fun `the setup picker is not reopened over the restored one`() {
        assertFalse(shouldOpenSetupPicker(PrismRoutes.SYSTEM_APP_PICKER))
        assertTrue(shouldOpenSetupPicker(PrismRoutes.HOME))
        assertTrue(shouldOpenSetupPicker(null))
    }
}
