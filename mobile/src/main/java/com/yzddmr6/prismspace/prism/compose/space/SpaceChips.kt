package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.prism.compose.vm.SpaceSegment

/** A chip in the space-page switcher row. */
data class SpaceChip(
    val id: String,
    val label: String,
    val selected: Boolean,
)

/** A Dual segment is valid only while the dual space exists. */
fun resolveSpaceSegment(requested: SpaceSegment, spaces: List<PrismSpace>): SpaceSegment =
    if (spaces.any { it.kind == PrismSpaceKind.Dual }) requested else SpaceSegment.Main

/** Chip row = main + the dual space when it exists; exactly the selected segment is highlighted. */
fun spaceChips(spaces: List<PrismSpace>, segment: SpaceSegment): List<SpaceChip> =
    spaces.map { space ->
        val selected = if (space.kind == PrismSpaceKind.Main) segment == SpaceSegment.Main else segment == SpaceSegment.Dual
        SpaceChip(space.id, space.displayName, selected)
    }
