package com.yzddmr6.prismspace.space

/**
 * Profile owners known from a privileged inventory (`dpm list-owners`), for profiles whose owner the
 * public API cannot name (Android 10+). Process memory only, published by the main space's inventory.
 * It feeds the one ownership-evidence collector, so the parent's primary ([com.yzddmr6.prismspace.util.Users])
 * and the space state classifier read the same owner fact.
 */
object KnownProfileOwners {
    @Volatile private var owners: Map<Int, String> = emptyMap()

    /** Replaces the known owners with the latest inventory's definite answers (user id → owner package). */
    fun publish(known: Map<Int, String>) { owners = known.toMap() }

    fun forget(userId: Int) { owners = owners - userId }

    /** The owner package of [userId]; null when no inventory named one (unknown, or no owner). */
    fun ownerPackageOf(userId: Int): String? = owners[userId]
}
