package com.yzddmr6.prismspace.settings.profile

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.failure.record
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import com.yzddmr6.prismspace.prism.failure.openUnknownSourcesSettings
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.PendingIntent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.prism.service.FileTransferPolicy
import com.yzddmr6.prismspace.prism.transfer.TransferLedger
import com.yzddmr6.prismspace.bridge.Bridge
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.CompleteClonePreparation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Foreground PackageInstaller session for a cloned app's copied APK set (base + splits) that the
 * 普通模式 clone left in the dual space's Download/PrismSpace/.
 *
 * Runs inside the work profile FROM A FOREGROUND screen (the 棱镜-双开空间 entry), which is what makes
 * no-privilege install possible on Android 15+:
 *  - foreground → dodges the BAL block that kills launching the installer from the main space;
 *  - the system "confirm install" UI is routed by PackageInstaller to the real system installer, NOT
 *    via an ACTION_VIEW resolve — so a hijacked APK default handler (e.g. Termux) can't intercept it;
 *  - all splits go into one session → split apps (X/Twitter) actually install.
 *
 * The verdict of a session is [installVerdict] over the post-install facts; at most one session per
 * package runs at a time ([busy]); an install that had to send the user to the "install unknown
 * apps" page continues by itself when the entry resumes with the permission granted.
 */
object ProfileApkInstaller {

    private const val TAG = "Prism.PAI"
    private const val ACTION_RESULT = "com.yzddmr6.prismspace.action.PROFILE_INSTALL_RESULT"
    private const val EXTRA_BASE = "base"
    private const val EXTRA_PACKAGE = "package"

    private val sessions = InstallSessions()
    private val unknownSources = UnknownSourcesResume()

    /** Packages whose install session is being written or awaits its result: their install entry is busy. */
    val busy: StateFlow<Set<String>> = sessions.busy

    private val outcomeState = MutableStateFlow<ProfileInstallOutcome?>(null)

    /**
     * Latest install outcome that still needs the user's attention here: the installer's own refusal.
     * Cancels and other failures go to the failure carrier.
     */
    val lastOutcome: StateFlow<ProfileInstallOutcome?> = outcomeState.asStateFlow()

    /** Dismiss the dialog. */
    fun consumeOutcome() { outcomeState.value = null }

    private val installedState = MutableStateFlow<String?>(null)

    /** The label of the app whose install was just verified, shown by the entry until dismissed. */
    val lastInstalled: StateFlow<String?> = installedState.asStateFlow()

    fun consumeInstalled() { installedState.value = null }

    /** The single-file APK set behind [lastOutcome], offered to the system installer by the dialog. */
    @Volatile private var refusedApk: Uri? = null
    @Volatile private var refusedPackage: String? = null

    /** True when the copied base/split APK files for this package still exist in this space. */
    fun hasCopiedApkSet(context: Context, pkg: String, label: String): Boolean =
        copiedApkSet(context.applicationContext, pkg, label).isNotEmpty()

    /**
     * Install the copied APK set for [pkg] cloned under [label]. The clone wrote files named
     * "<safeBase>.apk" + "<safeBase>.splitN.apk" where safeBase is the stable package name.
     * The former label-package namespace remains readable for already prepared transfers.
     * Must be called from a foreground context (the entry screen) so the confirm dialog can launch.
     * A tap while this package's session runs is ignored.
     */
    fun install(context: Context, pkg: String, label: String) {
        val appCtx = context.applicationContext
        DiagnosticLog.i(TAG, "profile apk install requested pkg=$pkg label=$label")
        // A no-privilege session install needs PrismSpace's own "install unknown apps" op.
        // Some ROMs block immediately when it is missing, so the user grants it first; the install
        // continues when the entry resumes with it granted (onEntryResumed).
        if (!canInstallPackages(appCtx)) {
            DiagnosticLog.i(TAG, "profile apk install needs unknown-source permission pkg=$pkg")
            unknownSources.await(pkg, label)
            openUnknownSourcesSettings(context)
            return
        }
        val pending = sessions.begin(pkg, label) ?: run {
            DiagnosticLog.i(TAG, "profile apk install already running pkg=$pkg; tap ignored")
            return
        }
        registerResultReceiver(appCtx)
        Thread {
            val safeBase = safeBases(label, pkg).first()
            try {
                val uris = copiedApkSet(appCtx, pkg, label)
                if (uris.isEmpty()) {
                    sessions.finish(pkg)
                    FailureCenter.report(appCtx, Failure(FailureReason.SourceUnreadable, INSTALL_OPERATION, "pkg=$pkg safeBase=$safeBase no copied apk set"), subject = label)
                    return@Thread
                }
                pending.apks = uris
                pending.expectedVersion = archiveVersion(appCtx, uris)
                DiagnosticLog.i(TAG, "profile apk install session start pkg=$pkg files=${uris.size} expectedVersion=${pending.expectedVersion}")
                val installer = appCtx.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                runCatching { params.setAppPackageName(pkg) }
                val sessionId = installer.createSession(params)
                pending.sessionId = sessionId
                installer.openSession(sessionId).use { session ->
                    uris.forEachIndexed { i, uri ->
                        appCtx.contentResolver.openInputStream(uri)?.use { input ->
                            session.openWrite("split$i.apk", 0, -1).use { out ->
                                input.copyTo(out); session.fsync(out)
                            }
                        } ?: throw IllegalStateException("cannot read $uri")
                    }
                    val callback = Intent(ACTION_RESULT)
                        .setPackage(appCtx.packageName)
                        .putExtra(EXTRA_BASE, safeBase)
                        .putExtra(EXTRA_PACKAGE, pkg)
                    val pi = PendingIntent.getBroadcast(
                        appCtx, sessionId, callback,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    session.commit(pi.intentSender)
                    DiagnosticLog.i(TAG, "profile apk install session committed pkg=$pkg sessionId=$sessionId")
                }
            } catch (e: Exception) {
                sessions.finish(pkg)
                // design D5: the copied set could not be streamed into the session.
                FailureCenter.report(appCtx, Failure(FailureReason.SourceUnreadable, INSTALL_OPERATION, "pkg=$pkg session: " + e.failureDetail()), subject = label)
            }
        }.start()
    }

    /**
     * The entry came to the foreground. Continues the install that waited for the "install unknown
     * apps" permission (explained once when it is still missing), and releases a session the system
     * dropped without a result so its button does not stay busy.
     */
    fun onEntryResumed(context: Context) {
        val appCtx = context.applicationContext
        val installer = appCtx.packageManager.packageInstaller
        sessions.stale { id -> runCatching { installer.getSessionInfo(id) != null }.getOrDefault(true) }.forEach { pkg ->
            DiagnosticLog.w(TAG, "profile apk install session gone without result pkg=$pkg")
            sessions.finish(pkg)
        }
        when (val step = unknownSources.onResume(canInstallPackages(appCtx))) {
            is UnknownSourcesResume.Step.Continue -> {
                DiagnosticLog.i(TAG, "profile apk install continues after unknown-source grant pkg=${step.pkg}")
                install(context, step.pkg, step.label)
            }
            is UnknownSourcesResume.Step.Remind -> FailureCenter.report(
                context, Failure(FailureReason.UnknownSourcesNotAllowed, INSTALL_OPERATION, "pkg=${step.pkg} not granted on return"), subject = step.label,
            )
            null -> Unit
        }
    }

    private fun canInstallPackages(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /**
     * The suite to install: the URIs the ledger recorded when this suite was published (every one must
     * still exist — a partial split set cannot install). Only without a ledger suite (cloned by an
     * older version) does it fall back to the exact canonical file names, read-only.
     */
    private fun copiedApkSet(context: Context, pkg: String, label: String): List<Uri> {
        val recorded = runCatching { TransferLedger.apkSuite(context, pkg)?.apkUris.orEmpty() }.getOrDefault(emptyList())
        if (recorded.isNotEmpty()) {
            val uris = recorded.map(Uri::parse)
            val complete = uris.all { exists(context, it) }
            DiagnosticLog.i(TAG, "profile apk set from ledger pkg=$pkg files=${uris.size} complete=$complete")
            return if (complete) uris else emptyList()
        }
        return queryApkSet(context, safeBases(label, pkg))
    }

    private fun exists(context: Context, uri: Uri): Boolean = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true
    }.getOrDefault(false)

    /** base + splits in Download/PrismSpace named exactly "<base>.apk" / "<base>.splitN.apk" (no MediaStore "(1)" dupes). */
    private fun queryApkSet(context: Context, safeBases: List<String>): List<Uri> {
        safeBases.forEach { safeBase ->
            val found = queryExactApkSet(context, safeBase)
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    private fun queryExactApkSet(context: Context, safeBase: String): List<Uri> {
        val out = ArrayList<Uri>()
        val coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
        val sel = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("%Download/PrismSpace/%", "$safeBase%.apk")
        val exact = Regex("^${Regex.escape(safeBase)}(\\.split\\d+)?\\.apk$")
        runCatching {
            context.contentResolver.query(coll, proj, sel, args, "${MediaStore.MediaColumns.DISPLAY_NAME} ASC")?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (c.moveToNext()) {
                    if (exact.matches(c.getString(nameCol))) out.add(ContentUris.withAppendedId(coll, c.getLong(idCol)))
                }
            }
        }.onFailure { DiagnosticLog.e(TAG, "queryApkSet failed", it) }
        return out
    }

    private fun safeBases(label: String, pkg: String): List<String> = listOf(
        FileTransferPolicy.safeDisplayName(pkg),
        FileTransferPolicy.safeDisplayName("$label-$pkg"),
    ).distinct()

    /** The version the copied set carries, read from its first parseable APK; null when none parses. */
    private fun archiveVersion(context: Context, uris: List<Uri>): Long? = uris.firstNotNullOfOrNull { uri ->
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                @Suppress("DEPRECATION")
                context.packageManager.getPackageArchiveInfo("/proc/self/fd/${pfd.fd}", 0)?.let(::versionOf)
            }
        }.onFailure { DiagnosticLog.w(TAG, "apk version unreadable uri=$uri exception=${it.javaClass.simpleName}") }.getOrNull()
    }

    /** The version of [pkg] installed for this user right now; null = not installed. Package state, not the session's claim. */
    private fun installedVersion(c: Context, pkg: String?): Long? {
        if (pkg.isNullOrBlank()) return null
        return try {
            @Suppress("DEPRECATION")
            val info = c.packageManager.getPackageInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
            val installed = (info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_INSTALLED != 0
            if (installed) versionOf(info) else null
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun versionOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    @Volatile private var receiverRegistered = false
    private fun registerResultReceiver(appCtx: Context) {
        if (receiverRegistered) return
        receiverRegistered = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) return confirm(c, intent)
                // Every terminal status, success included, is settled by the post-install facts, off the main thread.
                val async = goAsync()
                Thread {
                    try {
                        settle(c, intent, status)
                    } catch (error: Throwable) {
                        DiagnosticLog.e(TAG, "profile apk install settle failed", error)
                    } finally {
                        async.finish()
                    }
                }.start()
            }
        }
        val filter = IntentFilter(ACTION_RESULT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            appCtx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") appCtx.registerReceiver(receiver, filter)
    }

    /** Foreground confirm — the user just tapped 安装, so the app is foreground and BAL allows it. */
    private fun confirm(c: Context, intent: Intent) {
        DiagnosticLog.i(TAG, "profile apk install pending user confirm")
        val packageName = intent.getStringExtra(EXTRA_PACKAGE)
        val pending = packageName?.let { sessions[it] }
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, pending?.sessionId ?: -1)
        @Suppress("DEPRECATION") val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { c.startActivity(confirm) }
            .onSuccess {
                // The clock starts only once the confirmation is really on screen:
                // an abort arriving before a human could answer is the installer's own.
                val installer = confirmInstallerLabel(c, confirm)
                pending?.installerLabel = installer
                pending?.pendingAt = SystemClock.elapsedRealtime()
                DiagnosticLog.i(TAG, "profile apk install confirm launched installer=$installer sessionId=$sessionId")
            }
            .onFailure {
                // issue #29: the confirmation page did not open; the user must see it, and the
                // session is given up so the entry is not left busy.
                runCatching { c.packageManager.packageInstaller.abandonSession(sessionId) }
                packageName?.let { sessions.finish(it) }
                FailureCenter.report(c, Failure(FailureReason.InstallerConfirmUnavailable, INSTALL_OPERATION, "pkg=$packageName " + it.failureDetail()),
                    subject = pending?.label)
            }
    }

    private fun settle(c: Context, intent: Intent, status: Int) {
        val packageName = intent.getStringExtra(EXTRA_PACKAGE)
        val pending = packageName?.let { sessions.finish(it) }
        val apks = pending?.apks?.takeIf { it.isNotEmpty() }
            ?: intent.getStringExtra(EXTRA_BASE)?.let { queryExactApkSet(c.applicationContext, it) }
            ?: emptyList()
        val finished = FinishedInstall(
            pkg = packageName,
            status = status,
            message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
            installedVersion = installedVersion(c, packageName),
            expectedVersion = pending?.expectedVersion ?: archiveVersion(c.applicationContext, apks),
            elapsedMs = pending?.pendingAt?.let { SystemClock.elapsedRealtime() - it },
            apkCount = apks.size,
            installerLabel = pending?.installerLabel,
        )
        val verdict = settleInstall(finished, object : InstallSettlement {
            override fun installed(pkg: String) {
                installedState.value = pending?.label ?: pkg
                completeInParent(c, pkg)
            }

            override fun refused(outcome: ProfileInstallOutcome.Refused, detail: String) {
                // Presented by the entry screen's refusal dialog; this is its one record.
                Failure(FailureReason.InstallRejectedBySystem, INSTALL_OPERATION, detail).record()
                refusedApk = apks.singleOrNull()
                refusedPackage = packageName
                outcomeState.value = outcome
            }

            override fun failed(failure: Failure) = FailureCenter.report(c, failure, subject = pending?.label)
        })
        DiagnosticLog.i(TAG, "profile apk install verdict=${verdict.javaClass.simpleName} pkg=$packageName status=$status " +
            "installed=${finished.installedVersion} expected=${finished.expectedVersion} elapsedMs=${finished.elapsedMs}")
    }

    /** A verified install: the parent closes the pending clone preparation of exactly [pkg]. */
    private fun completeInParent(c: Context, pkg: String) {
        try {
            val target = BridgeTargets.parentFresh(c.applicationContext)
            val outcome = target?.let { Bridge.inParent(c.applicationContext, it).execute(CompleteClonePreparation(pkg)) }
            DiagnosticLog.i(TAG, "parent pending clone completion pkg=$pkg outcome=${outcome?.javaClass?.simpleName}")
        } catch (error: Throwable) {
            DiagnosticLog.e(TAG, "parent pending clone completion failed pkg=$pkg", error)
        }
    }

    /** "<package>/<versionName>" of the activity the system routed the confirmation to. */
    private fun confirmInstallerLabel(c: Context, confirm: Intent): String? = runCatching {
        val pm = c.packageManager
        @Suppress("DEPRECATION") val resolved = pm.resolveActivity(confirm, 0)
        val installerPkg = resolved?.activityInfo?.packageName ?: return@runCatching null
        val version = runCatching { pm.getPackageInfo(installerPkg, 0).versionName }.getOrNull()
        if (version.isNullOrBlank()) installerPkg else "$installerPkg/$version"
    }.getOrNull()

    /**
     * Hand the single copied APK to the system installer after the session was refused. Same probe
     * as SystemAppsManager uses for the critical installer activity, so a hijacked APK default
     * handler cannot take this over.
     */
    fun openRefusedWithSystemInstaller(context: Context) {
        val uri = refusedApk
        val installerPkg = systemInstallerPackage(context)
        if (uri == null || installerPkg == null) {
            FailureCenter.report(context, Failure(FailureReason.InstallerConfirmUnavailable, INSTALL_OPERATION, "open with system installer: installer=$installerPkg hasApk=${uri != null}"))
            return
        }
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .setPackage(installerPkg)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(view) }
            .onSuccess { DiagnosticLog.i(TAG, "profile apk install open with system installer pkg=$refusedPackage installer=$installerPkg") }
            .onFailure {
                FailureCenter.report(context, Failure(FailureReason.InstallerConfirmUnavailable, INSTALL_OPERATION, "open with system installer installer=$installerPkg " + it.failureDetail()))
            }
    }

    private fun systemInstallerPackage(context: Context): String? = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.resolveActivity(
            Intent(Intent.ACTION_INSTALL_PACKAGE).setData(Uri.fromParts("file", "dummy.apk", null)),
            PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName
    }.getOrNull()
}
