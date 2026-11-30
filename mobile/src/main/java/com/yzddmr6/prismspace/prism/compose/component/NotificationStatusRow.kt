package com.yzddmr6.prismspace.prism.compose.component

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.notification.NotificationPermissionPrompt
import com.yzddmr6.prismspace.notification.NotificationPermissionPrompt.EnableRoute
import com.yzddmr6.prismspace.prism.failure.openSystemSettingsScreen
import com.yzddmr6.prismspace.util.Activities

/**
 * One line, shown only while notifications are off: 「通知未开启」 + 「开启」. The system request appears
 * only when the user taps it, in the space whose page it is; once the system no longer shows the request,
 * the tap opens the app's notification settings. Re-read on every resume (the user may have changed it
 * in settings). Used by the main-space settings page and the dual-space entry page.
 */
@Composable
fun NotificationStatusRow() {
    val context = LocalContext.current
    val activity = remember(context) { Activities.findActivityFrom(context) } ?: return
    var route by remember { mutableStateOf(NotificationPermissionPrompt.enableRoute(activity)) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        route = NotificationPermissionPrompt.enableRoute(activity)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) route = NotificationPermissionPrompt.enableRoute(activity)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val current = route ?: return
    val enable = {
        when (current) {
            EnableRoute.Request -> {
                NotificationPermissionPrompt.markRequested(activity)
                request.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            EnableRoute.OpenSettings -> openSystemSettingsScreen(activity, NotificationPermissionPrompt.settingsIntent(activity))
        }
    }
    ActionRow(
        title = stringResource(R.string.lz_notif_off_title),
        summary = stringResource(R.string.lz_notif_off_summary),
        leadingIcon = Icons.Outlined.NotificationsOff,
        trailing = { PrismTextButton(onClick = enable) { Text(stringResource(R.string.lz_notif_off_enable)) } },
        onClick = enable,
    )
}
