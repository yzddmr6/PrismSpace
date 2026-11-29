package com.yzddmr6.prismspace.prism.failure

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepositoryProvider
import com.yzddmr6.prismspace.prism.compose.space.SpaceSnapshot
import com.yzddmr6.prismspace.prism.compose.space.SpaceStateRepository
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.util.Users
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.vm.prismResolver

/**
 * The failure carrier: the oldest pending failure stays on screen until the user taps its action,
 * closes it, or (a space reason) the space state that caused it is gone; the next one follows. [dispatch] returns null for an action this host cannot run,
 * in which case no button is offered for it; [hint] may name where that step is done instead.
 */
@Composable
fun FailureHost(
    modifier: Modifier = Modifier,
    dispatch: (PendingFailure, FailureAction) -> (() -> Unit)?,
    hint: (FailureAction) -> String? = { null },
) {
    // Visible only while started: a host left in the background does not count as "a card in front".
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var hide: (() -> Unit)? = null
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (hide == null) hide = FailureCenter.markHostVisible()
                Lifecycle.Event.ON_STOP -> { hide?.invoke(); hide = null }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            hide?.invoke()
            hide = null
        }
    }
    // A space card lives exactly as long as its cause: the classified space state is applied to the
    // queue (which drops resolved cards for good) and to what is drawn right now (no stale frame).
    val space by spaceUsabilityFlow().collectAsState(initial = SpaceUsability.Unknown to null)
    val (usability, dualUserId) = space
    LaunchedEffect(space) { FailureCenter.onSpaceUsability(usability, dualUserId) }
    val queue by FailureCenter.pending.collectAsState()
    val shown = queue.filterNot { isCauseResolved(it, usability, dualUserId) }
    val head = shown.firstOrNull() ?: return
    FailureCard(
        item = head,
        remaining = shown.size - 1,
        dispatch = dispatch,
        hint = hint,
        onDismiss = { FailureCenter.dismiss(head.id) },
        modifier = modifier,
    )
}

@Composable
fun FailureCard(
    item: PendingFailure,
    remaining: Int,
    dispatch: (PendingFailure, FailureAction) -> (() -> Unit)?,
    hint: (FailureAction) -> String?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val res = remember(context) { prismResolver(context) }
    val shown = remember(item.id) { presentFailure(item.failure, item.subject, item.action, res) }
    val run = if (shown.action == FailureAction.Retry) item.retry else dispatch(item, shown.action)
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 3.dp,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
            Text(shown.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(shown.body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp, end = 8.dp))
            val meta = listOfNotNull(shown.attributionLabel, shown.codeLine(res)).joinToString(" · ")
            Text(meta, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 6.dp))
            if (run == null) hint(shown.action)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp, end = 8.dp))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (remaining > 0) Text(
                    "+$remaining",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.weight(1f).padding(top = 14.dp),
                )
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.fail_dismiss)) }
                if (run != null && shown.actionLabel != null) TextButton(onClick = {
                    onDismiss()
                    run()
                }) { Text(shown.actionLabel) }
            }
        }
    }
}

/**
 * The dual space's classified usability for the main user's hosts; the dual-space process does not
 * classify its own space, so its hosts never auto-dismiss (Unknown resolves nothing).
 */
@Composable
private fun spaceUsabilityFlow(): Flow<Pair<SpaceUsability, Int?>> {
    val app = LocalContext.current.applicationContext
    return remember(app) {
        if (!runCatching { Users.isParentProfile() }.getOrDefault(false)) flowOf(SpaceUsability.Unknown to null)
        else SpaceStateRepository(app).state.map { snapshot ->
            if (snapshot !is SpaceSnapshot.Loaded) SpaceUsability.Unknown to null
            else SpaceRepositoryProvider.get(app).let { repo ->
                val dual = repo.dualSpace()
                (dual?.let(repo::usabilityOf) ?: SpaceUsability.NotProvisioned) to dual?.userId
            }
        }
    }
}

/** [FailureHost] wired to the dispatch table of the activity it is shown in. */
@Composable
fun ActivityFailureHost(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val activity = remember(context) { context.findHostActivity() } ?: return
    val kind = remember(activity) { failureHostKind(activity) }
    FailureHost(modifier, dispatch = remember(activity, kind) { failureDispatch(activity, kind) }, hint = remember(activity, kind) { failureHint(activity, kind) })
}

private tailrec fun android.content.Context.findHostActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findHostActivity()
    else -> null
}
