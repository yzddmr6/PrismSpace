package com.yzddmr6.prismspace.prism.compose.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yzddmr6.prismspace.prism.compose.space.MAIN_SPACE_ID
import com.yzddmr6.prismspace.prism.compose.space.SpaceChip
import com.yzddmr6.prismspace.prism.compose.theme.LocalPrismExtraColors
import com.yzddmr6.prismspace.prism.compose.theme.PrismMinTouchTarget
import com.yzddmr6.prismspace.prism.compose.theme.PrismRadius
import com.yzddmr6.prismspace.prism.compose.theme.PrismSpacing

/**
 * Segmented control for the scrollable space switcher. Selected chips use a
 * surface fill and subtle shadow; unselected/create chips stay transparent.
 */
@Composable
fun SpaceSegmentChips(
    chips: List<SpaceChip>,
    onSelectMain: () -> Unit,
    onSelectDual: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Surface(
        shape = RoundedCornerShape(PrismRadius.Lg),
        color = LocalPrismExtraColors.current.track,
        modifier = modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints {
            val chipWidth = (maxWidth - PrismSpacing.Xs * (chips.size + 1)) / chips.size.coerceAtLeast(1)
            LazyRow(
                contentPadding = PaddingValues(PrismSpacing.Xs),
                horizontalArrangement = Arrangement.spacedBy(PrismSpacing.Xs),
            ) {
                items(chips, key = { it.id }) { chip ->
                    val selected = chip.selected
                    Surface(
                        shape = RoundedCornerShape(PrismRadius.Md),
                        color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                        shadowElevation = if (selected) 3.dp else 0.dp,
                        modifier = Modifier
                            .then(if (chips.size <= 2) Modifier.width(chipWidth) else Modifier)
                            .heightIn(min = PrismMinTouchTarget)
                            .semantics(mergeDescendants = true) {
                                role = Role.Tab
                                this.selected = selected
                            }
                            .clickable(enabled = enabled) {
                                if (chip.id == MAIN_SPACE_ID) onSelectMain() else onSelectDual()
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(horizontal = PrismSpacing.Lg, vertical = PrismSpacing.Md),
                        ) {
                            Text(
                                text = chip.label,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (selected) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
