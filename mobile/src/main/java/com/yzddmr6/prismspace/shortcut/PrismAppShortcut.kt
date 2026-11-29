package com.yzddmr6.prismspace.shortcut

import com.yzddmr6.prismspace.analytics.DiagnosticLog
import android.app.ActivityManager
import android.app.Service
import android.content.*
import android.content.Intent.*
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES
import android.content.pm.PackageManager.NameNotFoundException
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Bitmap.Config.ARGB_8888
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Binder
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.O
import android.os.Build.VERSION_CODES.Q
import android.os.Bundle
import android.os.UserHandle
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import com.yzddmr6.prismspace.util.LauncherAppsCompat
import com.yzddmr6.prismspace.util.UserHandles
import com.yzddmr6.prismspace.util.Apps
import com.yzddmr6.prismspace.analytics.analytics
import com.yzddmr6.prismspace.data.helper.hidden
import com.yzddmr6.prismspace.data.helper.installed
import com.yzddmr6.prismspace.data.helper.user
import com.yzddmr6.prismspace.data.helper.userId
import com.yzddmr6.prismspace.engine.PrismManager
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.RouteResult
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.prism.launch.AppOpening
import com.yzddmr6.prismspace.prism.launch.OpenResult
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import com.yzddmr6.prismspace.bridge.Bridge
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.QueryDynamicShortcutLabelEnabled
import com.yzddmr6.prismspace.bridge.RefreshShortcutInParent
import com.yzddmr6.prismspace.bridge.RemoveShortcutsInParent
import com.yzddmr6.prismspace.bridge.ShortcutPort
import com.yzddmr6.prismspace.bridge.UpdateAllShortcutsInProfile
import com.yzddmr6.prismspace.bridge.isProfileProvisioningComplete
import com.yzddmr6.prismspace.settings.PrismSettings
import com.yzddmr6.prismspace.util.LifecycleActivity
import com.yzddmr6.prismspace.util.OwnerUser
import com.yzddmr6.prismspace.util.ProfileUser
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import com.yzddmr6.prismspace.prism.compose.space.FactWait
import com.yzddmr6.prismspace.prism.compose.space.WaitEvent
import com.yzddmr6.prismspace.prism.compose.space.awaitFact
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import android.app.PendingIntent
import java.net.URISyntaxException

object PrismAppShortcut {

	private const val ACTION_LAUNCH_APP = "com.yzddmr6.prismspace.action.LAUNCH_APP"
	private const val SCHEME_PACKAGE = "package"            // Introduced in PrismSpace 2.8 (deprecated)
	private const val SCHEME_ANDROID_APP = "android-app"    // Introduced in PrismSpace 5.0 (deprecated)
	private const val SCHEME_APP = "app"                    // Introduced in PrismSpace 5.3 (replacing "android-app" used before to avoid shortcut intent corruption after reboot)

	/**
	 * Asks the launcher to pin [app] and waits up to [confirmTimeoutMs] for the launcher's
	 * confirmation: its pin callback, or the shortcut appearing among this app's pinned shortcuts.
	 * A refusal is presented here; [onSent] runs once the request has been handed to the launcher.
	 * An [PinOutcome.Unconfirmed] request stays watched for [PIN_REQUEST_LIFETIME_MS] (a launcher's own
	 * confirmation dialog can take longer than the wait, V6); a confirmation then calls [onLateConfirmed].
	 */
	@OwnerUser suspend fun pin(context: Context, app: ApplicationInfo, onSent: () -> Unit,
			onLateConfirmed: () -> Unit = {}, confirmTimeoutMs: Long = PIN_CONFIRM_TIMEOUT_MS): PinOutcome {
		// The shortcut belongs to the desktop where the user requested it: the parent user. Creating
		// it through the profile's ShortcutManager only registers a profile-local dynamic shortcut;
		// launchers such as HyperOS then cannot pin it onto the parent desktop. The shortcut intent
		// already carries the validated profile id and crosses the boundary only when it is tapped.
		val dynamic = isDynamicLabelEnabled(context)
		if (SDK_INT < O) return if (requestLegacyPin(context, app)) PinOutcome.Unconfirmed.also { onSent() } else PinOutcome.Refused
		val appContext = context.applicationContext
		val nonce = java.util.UUID.randomUUID().toString()
		val id = getShortcutId(app.packageName, app.userId)
		val called = AtomicBoolean(false)
		val signals = Channel<WaitEvent>(Channel.UNLIMITED)
		val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, intent: Intent) {
			if (intent.getStringExtra(EXTRA_PIN_NONCE) == nonce) { called.set(true); signals.trySend(WaitEvent.Recheck) }
		}}
		// The fact: the launcher called back, or the shortcut is among this app's pinned shortcuts.
		val pinned = suspend { called.get() || runCatching { appContext.getSystemService<ShortcutManager>()!!.pinnedShortcuts.any { it.id == id } }.getOrDefault(false) }
		androidx.core.content.ContextCompat.registerReceiver(appContext, receiver, IntentFilter(ACTION_PIN_CONFIRMED),
			androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
		var watchedLater = false
		try {
			val callback = PendingIntent.getBroadcast(appContext, nonce.hashCode(),
				Intent(ACTION_PIN_CONFIRMED).setPackage(appContext.packageName).putExtra(EXTRA_PIN_NONCE, nonce),
				PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT).intentSender
			if (! requestPinAsUser(context, app, dynamic, callback)) return PinOutcome.Refused
			onSent()
			val seen = awaitFact(read = pinned, isSeen = { it }, capMs = confirmTimeoutMs, events = signals.receiveAsFlow(), pollMs = PIN_POLL_MS)
			val outcome = if (seen is FactWait.Seen) PinOutcome.Confirmed else PinOutcome.Unconfirmed
			DiagnosticLog.i(TAG, "op=shortcut.request_pin pkg=${app.packageName} user=${app.userId} outcome=${outcome.name.lowercase()}")
			if (outcome == PinOutcome.Unconfirmed) {
				// Not confirmed yet is not refused: the receiver stays registered while the request can still be answered.
				watchedLater = true
				lateConfirmations.launch {
					try {
						val late = awaitFact(read = pinned, isSeen = { it }, capMs = PIN_REQUEST_LIFETIME_MS, events = signals.receiveAsFlow(), pollMs = PIN_LATE_POLL_MS)
						DiagnosticLog.i(TAG, "op=shortcut.request_pin pkg=${app.packageName} user=${app.userId} late=${late is FactWait.Seen}")
						if (late is FactWait.Seen) onLateConfirmed()
					} finally { runCatching { appContext.unregisterReceiver(receiver) } }
				}
			}
			return outcome
		} finally { if (! watchedLater) runCatching { appContext.unregisterReceiver(receiver) } }
	}

	private val lateConfirmations = CoroutineScope(SupervisorJob() + Dispatchers.Default)

	/** @return true when the launcher accepted the pin request; false after the refusal was presented. */
	@OwnerUser @ProfileUser @JvmStatic fun requestPinAsUser(context: Context, app: ApplicationInfo, dynamic: Boolean,
			callback: IntentSender? = null): Boolean {
		if (SDK_INT < O) return requestLegacyPin(context, app)

		val sm: ShortcutManager = context.getSystemService() ?: return false.also { showToastForShortcutFailure(context, "no shortcut service") }
		val info = buildShortcutInfo(context, app, dynamic)
		try { sm.addDynamicShortcuts(listOf(info)) }
		catch (e: RuntimeException) { Log.e(TAG, "Error adding dynamic shortcut", e) }

		// false = this launcher does not support pinning; that result used to be dropped.
		val requested = try { sm.requestPinShortcut(info, callback) }
			catch (e: RuntimeException) { return false.also { showToastForShortcutFailure(context, e.failureDetail()) } }
		if (! requested) showToastForShortcutFailure(context, "launcher does not support pinning")
		return requested
	}

	/** What became of one pin request. A launcher that pins without calling back reads as [Unconfirmed]. */
	enum class PinOutcome { Refused, Confirmed, Unconfirmed }

	/**
	 * What the user is told after the request was sent. An unconfirmed request is a failure only on a
	 * ROM known to refuse pinning silently without its own permission (MIUI / HyperOS 「桌面快捷方式」);
	 * elsewhere "the request was sent" is all that can truthfully be said.
	 */
	internal fun pinFollowUp(outcome: PinOutcome, romGatesPinning: Boolean): FailureReason? =
		if (outcome == PinOutcome.Unconfirmed && romGatesPinning) FailureReason.ShortcutNotConfirmed else null

	private const val ACTION_PIN_CONFIRMED = "com.yzddmr6.prismspace.action.SHORTCUT_PIN_CONFIRMED"
	private const val EXTRA_PIN_NONCE = "nonce"
	/** The launcher calls back right after pinning; a ROM that shows its own confirmation is given a few seconds. */
	private const val PIN_CONFIRM_TIMEOUT_MS = 5_000L
	private const val PIN_POLL_MS = 500L
	/** How long an unconfirmed request is still watched for a late confirmation. */
	private const val PIN_REQUEST_LIFETIME_MS = 120_000L
	private const val PIN_LATE_POLL_MS = 2_000L

	@OwnerUser @ProfileUser private fun remove(context: Context, pkg: String) {
		val id = getShortcutId(pkg, Users.current().toId())
		ShortcutManagerCompat.removeLongLivedShortcuts(context, listOf(id))

		if (! Users.isParentProfile()) {
			val profileId = Users.currentId()
			BridgeTargets.parent()?.let { target ->
				Bridge.inParent(context, target).execute(RemoveShortcutsInParent(pkg, profileId))
			}
		}
	}

	@OwnerUser @ProfileUser @RequiresApi(O) fun updateIfNeeded(context: Context, app: ApplicationInfo, isCrossProfile: Boolean) {
		val sm: ShortcutManager = context.getSystemService() ?: return
		val id = getShortcutId(app.packageName, app.userId, isCrossProfile)
		sm.pinnedShortcuts.firstOrNull { it.id == id } ?: sm.dynamicShortcuts.firstOrNull { it.id == id } ?: return // Ensure existence
		update(context, app, dynamic = true)
	}

	@OwnerUser @RequiresApi(O) fun updateAllInActiveProfiles(context: Context) {
		val dynamic = isDynamicLabelEnabled(context)
		updateAll(context, dynamic)
		Users.profile?.let { BridgeTargets.profile(it.toId()) }?.let { target ->
			Bridge.inProfile(context, target).execute(UpdateAllShortcutsInProfile(dynamic))
		}
	}

	@RequiresApi(O) fun updateAll(context: Context, dynamic: Boolean) {
		Log.i(TAG, "Updating all pinned shortcuts...")
		val sm: ShortcutManager = context.getSystemService() ?: return
		val la: LauncherApps = context.getSystemService() ?: return
		sm.pinnedShortcuts.plus(sm.dynamicShortcuts).distinctBy { it.id }.forEach { shortcut ->
			val parsed = parseShortcutId(shortcut.id)?.takeIf { it.size <= 2 } ?: return@forEach
			val pkg = parsed[0]
			val profileId = try { parsed.getOrNull(1)?.toInt() } catch (e: NumberFormatException) { return@forEach }
			val profile = profileId?.let { UserHandles.of(it) } ?: Users.current()
			val app = try { la.getApplicationInfo(pkg, MATCH_UNINSTALLED_PACKAGES, profile).takeIf { it.installed } }
				catch (e: NameNotFoundException) { null }
				?: return@forEach sm.removeDynamicShortcuts(listOf(getShortcutId(pkg, profile.toId())))
			update(context, app, dynamic) }
	}

	@OwnerUser @RequiresApi(O) private fun update(context: Context, app: ApplicationInfo, dynamic: Boolean) {
		Log.i(TAG, "Updating shortcut for ${app.packageName} in profile ${app.userId}")
		val shortcut = buildShortcutInfo(context, app, dynamic)
		context.getSystemService<ShortcutManager>()?.updateShortcuts(listOf(shortcut))
	}

	private fun buildLabel(context: Context, app: ApplicationInfo, dynamic: Boolean)
			= app.loadLabel(context.packageManager).let { buildLabelPrefix(context, app, dynamic)?.plus(it) ?: it }

	private fun buildLabelPrefix(context: Context, app: ApplicationInfo, dynamic: Boolean) = when {
		SDK_INT < O -> @Suppress("DEPRECATION") android.preference.PreferenceManager.getDefaultSharedPreferences(context)
				.getString(context.getString(R.string.key_launch_shortcut_prefix), context.getString(R.string.default_launch_shortcut_prefix))
		dynamic -> getDynamicPrefix(context, app)
		else -> null }

	private fun getDynamicPrefix(context: Context, app: ApplicationInfo)
			= if (app.hidden) context.getString(R.string.default_launch_shortcut_prefix) else null

	@RequiresApi(O) private fun buildShortcutInfo(context: Context, app: ApplicationInfo, dynamic: Boolean): ShortcutInfo {
		val pkg = app.packageName; val userId = app.userId; val isCrossProfile = isCrossProfile(userId)
		val shortcutId = getShortcutId(pkg, userId, isCrossProfile)
		val label = buildLabel(context, app, dynamic)
		val intent = buildShortcutIntent(context, pkg, userId)
		val drawable = getAppIconDrawable(context, context.getSystemService()!!, app)
		val sm = context.getSystemService<ShortcutManager>()!!
		return ShortcutInfo.Builder(context, shortcutId).setIntent(intent).setShortLabel(label).apply {
			// A clone's shortcut carries the same work badge as the clone's own icon, so it never looks
			// like the main-space app. The badge sits in a corner, outside any adaptive-icon mask's safe
			// zone, so the badged icon is a plain bitmap the launcher does not mask.
			setIcon(if (isCrossProfile) Icon.createWithBitmap(Users.getUserBadgedIcon(context, drawable, app.user)
					.toPlainBitmap(sm.iconMaxWidth, sm.iconMaxHeight))
				else Icon.createWithAdaptiveBitmap(drawable.toBitmap(sm.iconMaxWidth, sm.iconMaxHeight)))
			if (SDK_INT >= Q) setLocusId(LocusId(shortcutId))
		}.build()
	}

	private fun buildShortcutIntent(context: Context, pkg: String, userId: Int) = Intent(ACTION_LAUNCH_APP, Uri.Builder()
			.scheme(SCHEME_APP).encodedAuthority(if (Users.isParentProfile(userId)) pkg else "$userId@$pkg").build())
			.addCategory(CATEGORY_LAUNCHER).setPackage(context.packageName)

	private const val SHORTCUT_ID_PREFIX = "launch:"    // launch:<pkg>[@<user ID>]
	internal fun getShortcutId(pkg: String, userId: Int, isCrossProfile: Boolean = isCrossProfile(userId))
			= "$SHORTCUT_ID_PREFIX$pkg".let { if (isCrossProfile) it.plus("@$userId") else it }
	private fun parseShortcutId(id: String)
			= id.takeIf { it.startsWith(SHORTCUT_ID_PREFIX) }?.substring(SHORTCUT_ID_PREFIX.length)?.split('@')

	@RequiresApi(O) private fun Drawable.toBitmap(width: Int, height: Int): Bitmap {
		val eif = AdaptiveIconDrawable.getExtraInsetFraction()
		return Bitmap.createBitmap(((1 + 2 * eif) * width).toInt(), ((1 + 2 * eif) * height).toInt(), ARGB_8888).also { bitmap ->
			setBounds((width * eif).toInt(), (height * eif).toInt(), (width * (1 + eif)).toInt(), (height * (1 + eif)).toInt())
			draw(Canvas(bitmap).apply { drawColor(Color.WHITE) }) }
	}

	private fun Drawable.toPlainBitmap(width: Int, height: Int): Bitmap =
		Bitmap.createBitmap(width, height, ARGB_8888).also { bitmap -> setBounds(0, 0, width, height); draw(Canvas(bitmap)) }

	private fun requestLegacyPin(context: Context, app: ApplicationInfo): Boolean {
		val label = buildLabel(context, app, dynamic = false)
		val intent = buildShortcutIntent(context, app.packageName, app.userId)
		val am: ActivityManager = context.getSystemService()!!; val size = am.launcherLargeIconSize
		val bitmap = getAppIconDrawable(context, am, app).let { drawable ->
			Bitmap.createBitmap(size, size, ARGB_8888).also { bitmap -> drawable.draw(Canvas(bitmap)) }}
		val shortcut = ShortcutInfoCompat.Builder(context, ""/* unused */).setIntent(intent).setShortLabel(label)
				.setIcon(IconCompat.createWithBitmap(bitmap)).build()
		if (ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)) return true
		showToastForShortcutFailure(context)
		return false
	}

	private fun getAppIconDrawable(context: Context, am: ActivityManager, app: ApplicationInfo): Drawable
			= getAppIconLargeDrawable(context, am, app) ?: app.loadIcon(context.packageManager)   // Fallback to default density icon

	private fun getAppIconLargeDrawable(context: Context, am: ActivityManager, app: ApplicationInfo): Drawable?
			= if (app.icon == 0) null else try { context.packageManager.getResourcesForApplication(app)
				.getDrawableForDensity(app.icon, am.launcherLargeIconDensity, null) }
			catch (_: NameNotFoundException) { null } catch (_: Resources.NotFoundException) { null }

	/**
	 * A clone shortcut carries the user it was created for. When that is not the current dual space
	 * (the space was deleted, maybe replaced by a new one), the shortcut itself is stale: it cannot be
	 * repaired by creating or resuming a space, only re-created. Null when it targets the current one.
	 */
	internal fun staleShortcutFailure(pkg: String, targetUserId: Int, dualUserId: Int?): Failure? =
		if (targetUserId == dualUserId) null
		else Failure(FailureReason.ShortcutInvalid, SHORTCUT_OPERATION,
			"pkg=$pkg target=$targetUserId dual=${dualUserId ?: "none"}", targetUserId)

	private fun showToastForShortcutFailure(context: Context, detail: String = "launcher refused") = FailureCenter.report(
		context, Failure(FailureReason.ShortcutNotSupported, "shortcut.request_pin", detail))

	private fun isCrossProfile(userId: Int) = userId != Users.current().toId()

	@ProfileUser @RequiresApi(O) class ShortcutSyncService: Service() {

		private val mPackageObserver = object: BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) {
			// A new profile cannot have pinned shortcuts yet. Package broadcasts emitted while Android
			// is still provisioning it also arrive before the parent can resolve this profile.
			if (! isProfileProvisioningComplete(context)) return
			val pkg = intent.data?.schemeSpecificPart ?: return
			if (intent.getBooleanExtra(EXTRA_REPLACING, false)) return  // Ignore package removal during replacing
			Log.d(TAG, "Package event: $intent")
			if (intent.`package` == context.packageName) return         // Skip duplicate broadcast directly sent to installer (that's us).

			val info = try { context.packageManager.getApplicationInfo(pkg, MATCH_UNINSTALLED_PACKAGES) }
			catch (e: NameNotFoundException) { return remove(context, pkg) }    // Actual package uninstall

			updateIfNeeded(context, info, false)

			if (! Users.isParentProfile()) { // For cross-profile shortcut
				val profile = Users.current()
				BridgeTargets.parent()?.let { target ->
					Bridge.inParent(context, target).execute(RefreshShortcutInParent(pkg, profile.toId()))
				}
			}
		}}

		override fun onCreate() {
			registerReceiver(mPackageObserver, IntentFilter(ACTION_PACKAGE_REMOVED).apply {
				addAction(ACTION_PACKAGE_ADDED); addDataScheme("package") })
		}

		override fun onDestroy() = unregisterReceiver(mPackageObserver)
		override fun onBind(intent: Intent?) = Binder()
	}

	fun isDynamicLabelEnabled(context: Context) = PrismSettings(context).DynamicShortcutLabel().enabled

	class ShortcutLauncher: LifecycleActivity() {

		companion object {

			/** Shortcut taps run with no PrismSpace screen in front: the failure center shows the
			 *  "what happened" sentence as a long toast and keeps the one log record. */
			private fun reportShortcutFailure(context: Context, failure: Failure, pkg: String) =
				FailureCenter.report(context, failure, subject = Apps.of(context).getAppName(pkg).toString())

			/** @return Whether to finish the launchpad activity */
			@OwnerUser private fun prepareAndLaunch(activity: LifecycleActivity, pkg: String, intent: Intent? = null,
													profile: UserHandle = Users.current()): Boolean {
				// The tapped activity itself: it is in front, so a failure the app can help with is handed to the app.
				val context: Context = activity
				if (profile == Users.current()) {    // An app of this user: started here, no clone handling.
					val app = LauncherAppsCompat(context).getApplicationInfoNoThrows(pkg, MATCH_UNINSTALLED_PACKAGES, profile)
						?: return true.also { reportShortcutFailure(context, Failure(FailureReason.AppMissing, SHORTCUT_OPERATION, "pkg=$pkg", profile.toId()), pkg) }
					if (app.hidden) PrismManager.ensureAppFreeToLaunch(context, pkg)
					launch(context, pkg, intent)?.let { reportShortcutFailure(context, it, pkg) }
					return true
				}
				staleShortcutFailure(pkg, profile.toId(), Users.profile?.toId())?.let { failure ->
					return true.also { reportShortcutFailure(context, failure, pkg) } }
				// A dual-space clone opens through the one opener (gate, unfreeze, launch ladder), the same as in
				// the app. A legacy deep-link shortcut opens the clone's main entry: its intent does not cross spaces.
				if (intent != null) Log.i(TAG, "shortcut deep link opens the main entry pkg=$pkg")
				activity.lifecycleScope.launch {    // This foreground activity stays until the open has settled.
					when (val result = AppOpening.open(activity, pkg)) {
						OpenResult.Ignored -> return@launch    // The open already in flight finishes this activity.
						is OpenResult.Failed -> reportShortcutFailure(context, result.failure, pkg)
						is OpenResult.Opened -> Unit
					}
					activity.finish()
				}
				return false
			}

			/** @return the failure, or null when the app was started. */
			private fun launch(context: Context, pkg: String, intent: Intent?): Failure? {
				if (intent == null) return (PrismManager.launchApp(context, pkg, Users.current()) as? RouteResult.Fail)?.failure
				// Entrance activity may not contain CATEGORY_DEFAULT, component must be set in launch intent.
				val resolve = context.packageManager.resolveActivity(intent, 0)
					?: return Failure(FailureReason.AppNoLauncherEntry, SHORTCUT_OPERATION, "pkg=$pkg unresolved shortcut intent", Users.currentId())
				Log.i(TAG, "Launching $pkg in profile ${Users.currentId()}...")
				intent.component = ComponentName(resolve.activityInfo.packageName, resolve.activityInfo.name)
				return try { context.startActivity(intent.addFlags(FLAG_ACTIVITY_NEW_TASK)); null } catch (e: ActivityNotFoundException) {
					Failure(FailureReason.LaunchFailed, SHORTCUT_OPERATION, "pkg=$pkg ${e.failureDetail()}", Users.currentId()) }
			}
		}

		/** @return Whether to finish the launchpad activity */
		private fun launch(uri: Uri): Boolean = when(uri.scheme) {
			// Log the parsed boundary fields, not the full URI (historical deep links can contain
			// user data). This makes shortcut routing failures distinguishable without leaking it.
			// Keep: pinned shortcuts already on users' launchers may still carry the legacy package: / android-app: schemes.
			SCHEME_PACKAGE /* legacy */     -> prepareAndLaunch(this, uri.schemeSpecificPart)
			SCHEME_ANDROID_APP /* legacy */ -> launchForAndroidAppScheme(uri)
			SCHEME_APP -> launchForAndroidAppScheme(uri.buildUpon().scheme(SCHEME_ANDROID_APP).build())
			else -> true.also { showInvalidShortcutToast() }
		}.also { Log.i(TAG, "shortcut parsed scheme=${uri.scheme} host=${uri.host} user=${uri.userInfo ?: "current"}") }

		private fun launchForAndroidAppScheme(uri: Uri): Boolean {
			val parsed = try { parseUri(uri.toString(), URI_ANDROID_APP_SCHEME) }
			catch (e: URISyntaxException) { showInvalidShortcutToast(); return false }
			val intent = if (! uri.encodedPath.isNullOrEmpty() || uri.encodedFragment != null) parsed else null // Null for pure app launch

			// Intent.parseUri() normalizes android-app authorities and may strip user-info from
			// Intent.package. The shortcut URI is the source of truth for the validated user id.
			val pkg = uri.host ?: return false.also { showInvalidShortcutToast() }
			intent?.setPackage(pkg)
			val profileId = uri.userInfo
			if (profileId.isNullOrEmpty()) return prepareAndLaunch(this, pkg, intent)

			val user = try { UserHandles.of(profileId.toInt()) }
			catch (e: NumberFormatException) { showInvalidShortcutToast(); return false }

			return prepareAndLaunch(this, pkg, intent, user)
		}

		private fun showInvalidShortcutToast() =
			FailureCenter.report(this, Failure(FailureReason.ShortcutInvalid, SHORTCUT_OPERATION, "unparseable shortcut"))

		override fun onNewIntent(intent: Intent) {
			var finishNow = true
			try {
				val action = intent.action
				if (ACTION_LAUNCH_APP != action) return
				finishNow = launch(intent.data ?: return)
			} finally { if (finishNow) finish() }
		}

		override fun onCreate(savedInstanceState: Bundle?) = super.onCreate(savedInstanceState).also { onNewIntent(intent) }
	}
}

class ShortcutsUpdater: BroadcastReceiver() {

	override fun onReceive(context: Context, intent: Intent) {
		if (SDK_INT >= O) try { // It's safe to not check the action, as the update is idempotent and does not depends on intent.
			Users.refreshUsers(context)     // Ensure Users.parentProfile is initialized
			val target = BridgeTargets.parent()
				?: return Unit.also { Log.w(TAG, "Failed to resolve parent target for shortcut refresh.") }
			val dynamic = when (val outcome = Bridge.inParent(context, target).execute(QueryDynamicShortcutLabelEnabled)) {
				is com.yzddmr6.prismspace.shuttle.ShuttleOutcome.Value -> outcome.value
					?: return Unit.also { Log.w(TAG, "Dynamic shortcut label query returned no value.") }
				else -> return Unit.also { Log.w(TAG, "Failed to query setting DynamicShortcutLabel across profile.") }
			}
			PrismAppShortcut.updateAll(context, dynamic)
		} catch (e: IllegalStateException) { return }   // User is locked
	}
}

internal object MobileShortcutPort : ShortcutPort {
	override fun updateAll(context: Context, dynamicLabel: Boolean): Boolean {
		if (SDK_INT >= O) PrismAppShortcut.updateAll(context, dynamicLabel)
		return true
	}

	override fun removeInParent(context: Context, packageName: String, profileUserId: Int): Boolean {
		requireNotNull(BridgeTargets.profile(profileUserId)) { "Unmanaged profile $profileUserId" }
		ShortcutManagerCompat.removeLongLivedShortcuts(
			context,
			listOf(PrismAppShortcut.getShortcutId(packageName, profileUserId, isCrossProfile = true)),
		)
		return true
	}

	override fun refreshInParent(context: Context, packageName: String, profileUserId: Int): Boolean {
		if (SDK_INT < O) return true
		requireNotNull(BridgeTargets.profile(profileUserId)) { "Unmanaged profile $profileUserId" }
		val profile = UserHandles.of(profileUserId)
		val app = LauncherAppsCompat(context)
			.getApplicationInfoNoThrows(packageName, MATCH_UNINSTALLED_PACKAGES, profile)
		if (app != null && PrismAppShortcut.isDynamicLabelEnabled(context)) {
			PrismAppShortcut.updateIfNeeded(context, app, true)
		}
		return true
	}

	override fun queryDynamicLabelEnabled(context: Context) = PrismAppShortcut.isDynamicLabelEnabled(context)
}

private const val TAG = "Prism.Shortcut"

private const val SHORTCUT_OPERATION = "shortcut.launch"
