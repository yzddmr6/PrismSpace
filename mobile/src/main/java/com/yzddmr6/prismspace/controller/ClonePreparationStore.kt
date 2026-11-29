package com.yzddmr6.prismspace.controller

import android.content.Context
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.space.SpaceIdentity
import com.yzddmr6.prismspace.util.Users

internal interface ClonePreparationPersistence {
    fun read(): Set<String>
    fun write(packages: Set<String>)
}

internal class ClonePreparationStateStore(
    private val persistence: ClonePreparationPersistence,
) {
    private val lock = Any()

    fun add(packageName: String) = synchronized(lock) {
        require(packageName.isNotBlank())
        val current = persistence.read()
        if (packageName !in current) persistence.write(current + packageName)
    }

    fun remove(packageName: String) = synchronized(lock) {
        val current = persistence.read()
        if (packageName in current) persistence.write(current - packageName)
    }

    fun contains(packageName: String): Boolean = synchronized(lock) {
        packageName in persistence.read()
    }

    fun reconcileInstalled(installedPackages: Set<String>): Set<String> = synchronized(lock) {
        val current = persistence.read()
        val pending = current - installedPackages
        if (pending != current) persistence.write(pending)
        pending
    }

    /** Drops every pending marker (space deletion — the tasks target a space that no longer exists). */
    fun clear() = synchronized(lock) { persistence.write(emptySet()) }
}

/**
 * Pending-install entries are keyed by (space identity, package): "<serial>:<package>". Reading for a
 * space returns its packages only; an entry of another space (deleted and created again) or without
 * an identity (written by an older version under the previous key) never counts as pending.
 */
internal object PreparationEntries {
    fun key(space: Long, pkg: String) = "$space:$pkg"

    fun packagesOf(entries: Set<String>, space: Long): Set<String> =
        entries.mapNotNullTo(LinkedHashSet()) { entry ->
            entry.substringBefore(':', "").toLongOrNull()?.takeIf { it == space }?.let { entry.substringAfter(':') }
        }

    fun entriesOf(packages: Set<String>, space: Long): Set<String> = packages.mapTo(LinkedHashSet()) { key(space, it) }
}

/** Main-space workflow state only; copied APKs are not treated as proof that installation succeeded. */
object ClonePreparationStore {
    /** Entries carry the target space's identity; the identity-less key of older versions is not read. */
    private const val KEY = "prism_pending_clone_install_entries"
    private const val FILE = "clone_preparation"
    private const val TAG = "Prism.ClonePrep"
    private val lock = Any()

    /** The current dual space's packages. Writing keeps only that space's entries (others are stale).
     *  Without a known current space identity nothing is pending and nothing is written. */
    private fun persistence(context: Context) = object : ClonePreparationPersistence {
        private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        private val space: Long? = Users.profile?.let { SpaceIdentity.serialOf(context, it) }

        override fun read(): Set<String> = space?.let { id ->
            PreparationEntries.packagesOf(preferences.getStringSet(KEY, emptySet()).orEmpty(), id)
        }.orEmpty()

        override fun write(packages: Set<String>) {
            val id = space ?: return DiagnosticLog.w(TAG, "pending installs not written: dual space identity unknown")
            preferences.edit().putStringSet(KEY, PreparationEntries.entriesOf(packages, id)).apply()
        }
    }

    fun add(context: Context, packageName: String) = synchronized(lock) {
        ClonePreparationStateStore(persistence(context)).add(packageName)
    }

    fun remove(context: Context, packageName: String) = synchronized(lock) {
        ClonePreparationStateStore(persistence(context)).remove(packageName)
    }

    /** Drops every entry of every space (space deletion). */
    fun clear(context: Context) = synchronized(lock) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    fun contains(context: Context, packageName: String): Boolean = synchronized(lock) {
        ClonePreparationStateStore(persistence(context)).contains(packageName)
    }

    fun pendingPackages(context: Context): Set<String> = synchronized(lock) {
        persistence(context).read()
    }

    fun reconcileInstalled(context: Context, installedPackages: Set<String>): Set<String> = synchronized(lock) {
        ClonePreparationStateStore(persistence(context)).reconcileInstalled(installedPackages)
    }
}
