package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.PRISM
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceFacts
import com.yzddmr6.prismspace.space.SpaceProfileFacts
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.space.SpaceStateClassifier
import com.yzddmr6.prismspace.space.VendorProfileType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The primary action never promises a deletion the plan cannot perform: "delete and create again"
 * only when a delete route exists, and a space owned by another app is presented as a held slot.
 */
class PrimaryActionDeletionConsistencyTest {

    private val otherOwner = "com.example.mdm"

    private fun owners(vararg lines: String) = parseDpmOwners(listOf("${lines.size} owners:") + lines.toList())

    private fun inventoryFor(userId: Int, owner: String?, installed: Boolean?): SpaceInventory = SpaceInventory(
        users = parseDumpsysUsers(listOf(
            "  UserInfo{$userId:x:1030} serialNo=1 isPrimary=false parentId=0",
            "    Type: android.os.usertype.profile.MANAGED",
            "    Flags: 4144 (INITIALIZED|MANAGED_PROFILE|PROFILE)",
        )),
        owners = if (owner == null) parseDpmOwners(listOf("no owners"))
            else owners("User $userId: admin=$owner/.Admin,ProfileOwner"),
        prismInstalled = installed?.let { mapOf(userId to it) }.orEmpty(),
    )

    /** Every combination of the facts that feed the classifier, the catalogue and the plan. */
    private fun combinations(): Sequence<Pair<SpaceFacts, SpaceInventory?>> = sequence {
        val bools = listOf(true, false)
        val tri = listOf(true, false, null)
        for (pkg in tri) for (marker in tri) for (bridge in tri) for (complete in tri)
            for (owner in tri) for (ownerPackage in listOf(null, PRISM, otherOwner))
                for (type in VendorProfileType.entries) for (running in bools) for (unlocked in bools) {
                    val profile = SpaceProfileFacts(
                        userId = 25, prismPackagePresent = pkg, ownershipMarkerPresent = marker,
                        provisioningActive = false, running = running, unlocked = unlocked, quietMode = false,
                        bridgeReady = bridge, bridgeCause = SpaceBridgeCause.NotChecked,
                        profileOwner = owner, provisionComplete = complete,
                        profileOwnerPackage = ownerPackage, vendorProfileType = type,
                    )
                    val facts = SpaceFacts(listOf(profile))
                    yield(facts to null)
                    for (inventoryOwner in listOf(null, PRISM, otherOwner)) for (installed in listOf(true, false, null))
                        yield(facts to inventoryFor(25, inventoryOwner, installed))
                }
    }

    @Test fun `delete-and-recreate always has a delete route, and a held slot never does`() {
        var recreate = 0
        var held = 0
        var undetermined = 0
        for ((facts, inventory) in combinations()) {
            // An undetermined state has no state action at all (presentation: retry).
            val state = SpaceStateClassifier.classify(facts, PRISM) ?: run { undetermined++; null } ?: continue
            val catalog = spaceCatalog(facts, SpaceStateClassifier.ownership(facts, PRISM), state, inventory, 0, PRISM)
            val primary = catalog.firstOrNull { it.category == SpaceCategory.Mine }
            when (primaryAction(state, primary)) {
                SpaceAction.DeleteAndRecreate -> {
                    recreate++
                    for (mode in PrismMode.entries) assertNotEquals(
                        "delete-and-recreate without a route: $state $primary $mode",
                        DeletionPlan.NotOffered, planDeletion(primary!!, mode),
                    )
                }
                SpaceAction.SlotHeldByOther -> {
                    held++
                    for (mode in PrismMode.entries) assertEquals(DeletionPlan.NotOffered, planDeletion(primary!!, mode))
                }
                else -> Unit
            }
        }
        assertTrue("the combinations reach delete-and-recreate", recreate > 0)
        assertTrue("the combinations reach a held slot", held > 0)
        assertTrue("the combinations reach an undetermined state", undetermined > 0)
    }

    @Test fun `a half-created space owned by another app is a held slot, not a deletion`() {
        val half = SpaceState.HalfProvisioned(25, resumable = false, prismIsOwner = false)
        val facts = SpaceFacts(listOf(halfCreatedNotOurs()))
        val other = spaceCatalog(facts, SpaceStateClassifier.ownership(facts, PRISM), half, inventoryFor(25, otherOwner, true), 0, PRISM)
            .single { it.category == SpaceCategory.Mine }
        assertEquals(SpaceAction.SlotHeldByOther, primaryAction(half, other))
        // Ownerless with PrismSpace installed is ours to clean: delete-and-recreate stays.
        val ownerless = spaceCatalog(facts, SpaceStateClassifier.ownership(facts, PRISM), half, inventoryFor(25, null, true), 0, PRISM)
            .single { it.category == SpaceCategory.Mine }
        assertEquals(SpaceAction.DeleteAndRecreate, primaryAction(half, ownerless))
        // Owner unknown keeps continuing creation.
        assertEquals(SpaceAction.ContinueSetup, primaryAction(SpaceState.HalfProvisioned(25, false, null), other))
    }

    @Test fun `the executor reports a held slot as work_profile_slot_occupied and performs nothing destructive`() {
        val half = SpaceState.HalfProvisioned(25, resumable = false, prismIsOwner = false)
        val facts = SpaceFacts(listOf(halfCreatedNotOurs()))
        val primary = spaceCatalog(facts, SpaceStateClassifier.ownership(facts, PRISM), half, inventoryFor(25, otherOwner, true), 0, PRISM)
            .single { it.category == SpaceCategory.Mine }
        val performed = ArrayList<SpaceAction>()
        val outcome = runBlocking {
            runSpaceAction(
                SpaceAction.SlotHeldByOther,
                SpaceActionSteps(
                    classify = { half },
                    perform = { action, _ ->
                        performed += action
                        ActionStep.Failed(com.yzddmr6.prismspace.failure.Failure(FailureReason.WorkProfileSlotOccupied, SPACE_ACTION_OPERATION))
                    },
                    clock = ManualClock(),
                    primary = { primary },
                ),
            )
        }
        assertEquals(listOf(SpaceAction.SlotHeldByOther), performed)
        assertEquals(FailureReason.WorkProfileSlotOccupied, (outcome as SpaceActionOutcome.Failed).failure.reason)
        assertEquals(com.yzddmr6.prismspace.failure.FailureAction.OpenSystemProfileSettings, FailureReason.WorkProfileSlotOccupied.defaultAction)
    }

    private fun halfCreatedNotOurs() = SpaceProfileFacts(
        25, prismPackagePresent = true, ownershipMarkerPresent = false, provisioningActive = false,
        running = true, unlocked = true, quietMode = false, bridgeReady = null, bridgeCause = SpaceBridgeCause.NotChecked,
        profileOwner = false, provisionComplete = null, profileOwnerPackage = null, vendorProfileType = VendorProfileType.Unknown,
    )
}
