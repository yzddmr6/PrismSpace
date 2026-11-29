package com.yzddmr6.prismspace.prism.compose

import com.yzddmr6.prismspace.prism.compose.vm.SpaceSegment
import com.yzddmr6.prismspace.prism.compose.vm.SpaceUiState
import com.yzddmr6.prismspace.prism.compose.vm.mainAppIsCloned
import com.yzddmr6.prismspace.prism.compose.space.PrismSpace
import com.yzddmr6.prismspace.prism.compose.space.PrismSpaceKind
import com.yzddmr6.prismspace.prism.compose.space.resolveSpaceSegment
import com.yzddmr6.prismspace.prism.compose.space.spaceChips
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SpaceUiStateTest {

    private val main = PrismSpace("main", 0, PrismSpaceKind.Main, "主空间")
    private val dual = PrismSpace("dual", 22, PrismSpaceKind.Dual, "双开空间")

    @Test
    fun `main and dual spaces default to user apps like the approved demo`() {
        val state = SpaceUiState()

        assertFalse(state.showSystem)
        assertFalse(state.showSystemDual)
    }

    @Test
    fun `dual segment falls back to main when no dual space exists`() {
        assertEquals(SpaceSegment.Main, resolveSpaceSegment(SpaceSegment.Dual, listOf(main)))
    }

    @Test
    fun `requested segment stands while the dual space exists`() {
        assertEquals(SpaceSegment.Dual, resolveSpaceSegment(SpaceSegment.Dual, listOf(main, dual)))
        assertEquals(SpaceSegment.Main, resolveSpaceSegment(SpaceSegment.Main, listOf(main, dual)))
    }

    @Test
    fun `chips are main and dual with exactly the active segment selected`() {
        val onDual = spaceChips(listOf(main, dual), SpaceSegment.Dual)
        assertEquals(listOf("main" to false, "dual" to true), onDual.map { it.id to it.selected })
        val onMain = spaceChips(listOf(main, dual), SpaceSegment.Main)
        assertEquals(listOf("main" to true, "dual" to false), onMain.map { it.id to it.selected })
        assertEquals(listOf("主空间", "双开空间"), onMain.map { it.label })
    }

    @Test
    fun `without a dual space only the main chip exists`() {
        assertEquals(listOf("main"), spaceChips(listOf(main), SpaceSegment.Main).map { it.id })
    }

    @Test
    fun `system package presence alone is not a clone`() {
        assertEquals(false, mainAppIsCloned(isSystem = true, installedInDual = true, policyEnabledInDual = false))
    }

    @Test
    fun `system package the dual policy enables by choice is cloned`() {
        assertEquals(true, mainAppIsCloned(isSystem = true, installedInDual = true, policyEnabledInDual = true))
    }

    @Test
    fun `policy enabled but not installed in dual is not cloned`() {
        assertEquals(false, mainAppIsCloned(isSystem = true, installedInDual = false, policyEnabledInDual = true))
    }

    @Test
    fun `third party clone follows dual installation fact`() {
        assertEquals(true, mainAppIsCloned(isSystem = false, installedInDual = true, policyEnabledInDual = false))
        assertEquals(false, mainAppIsCloned(isSystem = false, installedInDual = false, policyEnabledInDual = true))
    }
}
