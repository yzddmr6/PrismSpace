package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.space.KnownProfileOwners
import com.yzddmr6.prismspace.space.ProfileOwnership
import com.yzddmr6.prismspace.space.SpaceStateClassifier
import com.yzddmr6.prismspace.util.Modules
import com.yzddmr6.prismspace.util.Users
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * The latest inventory, in memory only: supplementary space facts (T1) that exist from the moment
 * the user asked for them until the process ends. Nothing reads them from disk and nothing renders
 * or refreshes its way into a new inventory.
 */
object SpaceInventoryStore {
    private val latest = MutableStateFlow<SpaceInventory?>(null)
    val inventory: StateFlow<SpaceInventory?> = latest

    internal fun publish(inventory: SpaceInventory) {
        latest.value = inventory
        // Definite owners feed the ownership evidence (another owner = foreign); unknown changes nothing.
        KnownProfileOwners.publish(inventory.users.mapNotNull { user ->
            (inventory.owners.ownerOf(user.userId) as? OwnerFact.Package)?.let { user.userId to it.packageName }
        }.toMap())
    }

    /** A user this app confirmed deleted: its inventory facts are history, not a leftover. */
    fun forget(userId: Int) {
        latest.update { inventory -> inventory?.withoutUser(userId) }
        KnownProfileOwners.forget(userId)
    }

    /** The owner fact of [userId] from the latest inventory; [OwnerFact.Unknown] without one. */
    fun ownerOf(userId: Int): OwnerFact = latest.value?.owners?.ownerOf(userId) ?: OwnerFact.Unknown
}

/**
 * The space catalogue from the facts at hand: the last public classification plus the latest
 * inventory, if the user ran one. Reads memory only (no IO, no privilege). Main space only.
 */
fun currentSpaceCatalog(context: Context): List<KnownSpace> {
    val repository = SpaceStateRepository(context)
    val facts = repository.lastFacts()
    val ownership = facts?.let { SpaceStateClassifier.ownership(it, Modules.MODULE_ENGINE) } ?: ProfileOwnership.EMPTY
    return spaceCatalog(facts, ownership, repository.currentState(), SpaceInventoryStore.inventory.value, Users.currentId(), Modules.MODULE_ENGINE)
}

sealed interface InventoryResult {
    data class Read(val inventory: SpaceInventory) : InventoryResult
    data class Failed(val failure: Failure) : InventoryResult
}

/**
 * 「检查全部空间」: one privileged session (the selected mode's channel, resolved now, on the user's
 * tap) running `dumpsys user`, `dpm list-owners` and, per listed user, whether PrismSpace is
 * installed there. Never called from rendering or refresh.
 */
object SpaceInventoryReader {
    const val OPERATION = "space.inventory"

    suspend fun read(context: Context, executor: PrivilegedExecutor = PrivilegedExecutorProvider.get(context)): InventoryResult =
        withContext(Dispatchers.IO) {
            val shell = when (val resolution = executor.resolve(ChannelSource.SelectedMode)) {
                is PrivilegedResolution.Ready -> resolution.shell
                is PrivilegedResolution.Unavailable ->
                    return@withContext InventoryResult.Failed(Failure(resolution.reason.failure, OPERATION, "resolution=${resolution.reason}"))
                PrivilegedResolution.NotApplicable ->
                    return@withContext InventoryResult.Failed(Failure(FailureReason.InvalidRequest, OPERATION, "normal mode has no inventory"))
            }
            val inventory = readWith(shell, Users.currentId(), Modules.MODULE_ENGINE)
                ?: return@withContext InventoryResult.Failed(Failure(FailureReason.SpaceInventoryUnreadable, OPERATION, "transport=${shell.name} no user block parsed"))
            SpaceInventoryStore.publish(inventory)
            DiagnosticLog.i(TAG, "inventory transport=${shell.name} ${inventory.diagnosticLine()}")
            InventoryResult.Read(inventory)
        }

    /** The session itself; null when `dumpsys user` yields no user block. */
    internal fun readWith(shell: PrivilegedShell, currentUserId: Int, prismPackage: String): SpaceInventory? {
        val users = parseDumpsysUsers(shell.run("dumpsys user"))
        if (users.isEmpty()) return null
        val owners = parseDpmOwners(shell.run("dpm list-owners"))
        val others = users.map { it.userId }.filter { it != currentUserId }
        val installed = if (others.isEmpty()) emptyMap()
            else parsePackagePresence(shell.run(buildPackagePresenceCommand(others, prismPackage)), prismPackage)
        return SpaceInventory(users, owners, installed)
    }

    private fun SpaceInventory.diagnosticLine(): String = users.joinToString(prefix = "users=[", postfix = "]") { u ->
        "${u.userId}:type=${u.type ?: "-"},parent=${u.parentId ?: "-"},disabled=${u.disabled},partial=${u.partial},removing=${u.removing}," +
            "owner=${owners.ownerOf(u.userId)},prism=${prismInstalled[u.userId]}"
    }

    private const val TAG = "Prism.SpaceInventory"
}
