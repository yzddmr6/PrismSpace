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
 */
object CredentialStorage {

    /** Once observed unlocked, CE stays available for the life of this process (eviction stops the user). */
    @Volatile private var unlockedObserved = false
    private val loggedSites: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @JvmStatic fun isUnlocked(context: Context): Boolean {
        if (unlockedObserved) return true
        val queried = runCatching { context.getSystemService(UserManager::class.java)?.isUserUnlocked }.getOrNull()
        return resolveUnlocked(queried).also { if (it) unlockedObserved = true }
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

    /** An unreadable state never blocks: it keeps the pre-existing (unguarded) behaviour. */
    internal fun resolveUnlocked(queried: Boolean?): Boolean = queried ?: true

    private const val TAG = "Prism.DirectBoot"
}
