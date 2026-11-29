package com.yzddmr6.prismspace.prism.compose.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.space.SpaceAction
import com.yzddmr6.prismspace.prism.compose.space.SpaceActionRunner
import com.yzddmr6.prismspace.prism.compose.space.SpaceUnavailable
import com.yzddmr6.prismspace.prism.compose.theme.PrismMinTouchTarget
import com.yzddmr6.prismspace.prism.compose.theme.PrismSpacing
import com.yzddmr6.prismspace.prism.compose.vm.spaceActionLabelRes
import com.yzddmr6.prismspace.prism.failure.failureCopy
import com.yzddmr6.prismspace.util.Activities

/**
 * An unusable dual space where an entry or a list would be: what is wrong (the catalogue reason's
 * title and sentence) and the state's primary action as a button, run by the one executor — the
 * same table as the Home button, never a new recovery action. While any action runs it shows progress.
 */
@Composable
fun SpaceUnavailableNotice(
    notice: SpaceUnavailable,
    modifier: Modifier = Modifier,
    centered: Boolean = false,
) {
    val context = LocalContext.current
    val running by SpaceActionRunner.running.collectAsState()
    val copy = failureCopy(notice.reason)
    val align = if (centered) TextAlign.Center else TextAlign.Start
    Column(
        modifier = modifier,
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Text(
            text = stringResource(copy.title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = align,
        )
        Text(
            text = stringResource(copy.body, ""),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = align,
            modifier = Modifier.padding(top = PrismSpacing.Xs),
        )
        spaceActionLabelRes(notice.action)?.let { label ->
            Button(
                onClick = { SpaceActionRunner.run(Activities.findActivityFrom(context) ?: context, notice.action) },
                enabled = running == null && notice.action != SpaceAction.None,
                modifier = Modifier.padding(top = PrismSpacing.Md).heightIn(min = PrismMinTouchTarget),
            ) {
                Text(if (running != null) stringResource(R.string.lz_set_action_running) else stringResource(label))
            }
        }
    }
}
