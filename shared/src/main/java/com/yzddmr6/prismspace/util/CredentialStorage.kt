package com.yzddmr6.prismspace.util

import android.content.Context
import android.os.UserManager
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import java.util.concurrent.ConcurrentHashMap

/**
 * Availability of credential-encrypted (CE) storage for the calling user.
 *
 * Components declared `directBootAware` can run before the user enters the lock-screen credential;
 * CE SharedPreferences then throw and CE files are unreadable. Paths that need CE and are
 * meaningless while locked take the explicit skip branch of [skipWhenLocked] instead of crashing.
 *
 * The decision equals the platform's own gate. `UserManager.isUserUnlocked()` is true only in
 * RUNNING_UNLOCKED, but `ContextImpl.getSharedPreferences` admits CE preferences as soon as the
 * hidden `isUserUnlockingOrUnlocked` holds (RUNNING_UNLOCKING too). So a false `isUserUnlocked()`
 * is confirmed by probing that gate directly, and the unlocking window is never skipped.
 */
object CredentialStorage {

    /** Once observed unlocked, CE stays available for the life of this process (eviction stops the user). */
    @Volatile private var unlockedObserved = false
    private val loggedSites: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @JvmStatic fun isUnlocked(context: Context): Boolean {
        if (unlockedObserved) return true
        val appContext = context.applicationContext ?: context
        val userUnlocked = runCatching { appContext.getSystemService(UserManager::class.java)?.isUserUnlocked }.getOrNull()
        return resolveUnlocked(userUnlocked) { probeCredentialGate(appContext) }
            .also { if (it) unlockedObserved = true }
    }

    /**
     * True when CE storage is unavailable and the caller must skip; the skip is recorded once per
     * [site] per process. [site] is a route name, never a payload.
     */
    @JvmStatic fun skipWhenLocked(context: Context, site: String): Boolean {
        if (isUnlocked(context)) return false
        if (loggedSites.add(site)) DiagnosticLog.w(TAG, "locked_storage_skip site=$site user=${Users.currentId()}")
        return true
    }

    /**
     * Pure decision. [userUnlocked]: `isUserUnlocked()`, null when UserManager is unreadable.
     * [probeGate] throws [IllegalStateException] exactly when the platform refuses CE preferences.
     * - unlocked → available, no probe;
     * - UserManager unreadable → available (an unreadable state never blocks; pre-existing behaviour);
     * - not unlocked → the platform gate decides: probe passes (unlocking window) → available,
     *   probe throws ISE → locked; any other probe failure is unreadable → available.
     */
    internal fun resolveUnlocked(userUnlocked: Boolean?, probeGate: () -> Unit): Boolean {
        if (userUnlocked != false) return true
        return try {
            probeGate()
            true
        } catch (e: IllegalStateException) {
            false
        } catch (e: RuntimeException) {
            true
        }
    }

    /**
     * Opens (never writes) a handle on a fixed, otherwise unused CE preference name on the CE
     * application context. ContextImpl runs its CE check before creating the handle; opening one
     * creates no preference file (SharedPreferencesImpl only loads, and the file does not exist).
     */
    private fun probeCredentialGate(appContext: Context) {
        appContext.getSharedPreferences(PROBE_PREFS, Context.MODE_PRIVATE)
    }

    /** Fixed probe name: must never be used for real data, so no write ever reaches it. */
    private const val PROBE_PREFS = "prism_ce_gate_probe"
    private const val TAG = "Prism.DirectBoot"
}
