package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DPM_NO_OWNERS
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DPM_OTHER_OWNER
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DPM_OWNERS_ANDROID16
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DUMPSYS_USER_ANDROID16
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DUMPSYS_USER_MANAGED_WITHOUT_PARENT
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DUMPSYS_USER_WITH_DISABLED_LEFTOVER
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DUMPSYS_USER_WITH_REMOVING
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.PRISM
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.packagePresence
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceFacts
import com.yzddmr6.prismspace.space.SpaceProfileFacts
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.space.SpaceStateClassifier
import com.yzddmr6.prismspace.space.VendorProfileType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The deletable scope, the three categories and the deletion plan (space-lifecycle spec, design D2/D4/D6). */
class SpaceCatalogTest {

    // ── deletable scope ──────────────────────────────────────────────────────

    @Test fun `scope is managed AND child of the current user AND (ours OR (no owner AND ours installed))`() {
        fun scope(kind: UserKind = UserKind.Managed, parent: Boolean? = true, owner: OwnerFact = OwnerFact.Package(PRISM), installed: Boolean? = true) =
            deletionScope(kind, parent, owner, installed, PRISM)
        assertEquals(DeletionScope.InScope, scope())
        assertEquals(DeletionScope.InScope, scope(owner = OwnerFact.None, installed = true))
        // Vendor clone, private space and other user kinds never get a delete affordance.
        assertEquals(DeletionScope.OutOfScope, scope(kind = UserKind.Clone))
        assertEquals(DeletionScope.OutOfScope, scope(kind = UserKind.Private))
        assertEquals(DeletionScope.OutOfScope, scope(kind = UserKind.OtherProfile))
        assertEquals(DeletionScope.OutOfScope, scope(kind = UserKind.FullUser))
        // Another app's work profile, and a user that is not the current user's child.
        assertEquals(DeletionScope.OutOfScope, scope(owner = OwnerFact.Package("com.example.mdm")))
        assertEquals(DeletionScope.OutOfScope, scope(parent = false))
        // No owner and PrismSpace not installed: not ours to delete, but no fact rules it out either.
        assertEquals(DeletionScope.Unverified, scope(owner = OwnerFact.None, installed = false))
        // Unknown facts are never in scope.
        assertEquals(DeletionScope.Unverified, scope(owner = OwnerFact.Unknown))
        assertEquals(DeletionScope.Unverified, scope(parent = null))
        assertEquals(DeletionScope.Unverified, scope(kind = UserKind.Unknown))
        assertEquals(DeletionScope.Unverified, scope(owner = OwnerFact.None, installed = null))
    }

    // ── the three categories ─────────────────────────────────────────────────

    private fun profile(
        userId: Int,
        pkg: Boolean? = true,
        marker: Boolean? = true,
        type: VendorProfileType = VendorProfileType.Managed,
        owner: Boolean? = null,
    ) = SpaceProfileFacts(userId, pkg, marker, provisioningActive = false, running = true, unlocked = true, quietMode = false,
        bridgeReady = true, bridgeCause = SpaceBridgeCause.NotChecked, profileOwner = owner, provisionComplete = true,
        profileOwnerPackage = null, vendorProfileType = type)

    private fun catalog(facts: SpaceFacts, inventory: SpaceInventory? = null) = spaceCatalog(
        facts,
        SpaceStateClassifier.ownership(facts, PRISM),
        SpaceStateClassifier.classify(facts, PRISM),
        inventory,
        currentUserId = 0,
        prismPackage = PRISM,
    )

    private fun inventory(dumpsys: List<String>, owners: List<String>, vararg installed: Pair<Int, Boolean>) = SpaceInventory(
        parseDumpsysUsers(dumpsys), parseDpmOwners(owners), parsePackagePresence(packagePresence(*installed), PRISM),
    )

    @Test fun `public facts alone - the primary is mine and a vendor clone is other without a delete`() {
        val facts = SpaceFacts(listOf(profile(25), profile(999, pkg = false, marker = false, type = VendorProfileType.Clone)))
        val spaces = catalog(facts)
        assertEquals(listOf(25 to SpaceCategory.Mine, 999 to SpaceCategory.Other), spaces.map { it.userId to it.category })
        assertEquals(DeletionScope.InScope, spaces[0].scope)
        assertEquals(DeletionPlan.NotOffered, planDeletion(spaces[1], PrismMode.Root))
    }

    @Test fun `the device inventory lists 25 as mine and 999 as other, and never the current user`() {
        val facts = SpaceFacts(listOf(profile(25)))   // XSpace is not in the public profile group there
        val spaces = catalog(facts, inventory(DUMPSYS_USER_ANDROID16, DPM_OWNERS_ANDROID16, 25 to true, 999 to false))
        assertEquals(listOf(25 to SpaceCategory.Mine, 999 to SpaceCategory.Other), spaces.map { it.userId to it.category })
        val xspace = spaces[1]
        assertEquals(UserKind.Clone, xspace.kind)
        assertEquals(DeletionScope.OutOfScope, xspace.scope)
        assertEquals(DeletionPlan.NotOffered, planDeletion(xspace, PrismMode.Shizuku))
        assertEquals(OwnerFact.Package(PRISM), spaces[0].owner)
    }

    @Test fun `an invisible disabled profile without owner but with PrismSpace is a cleanable leftover`() {
        val facts = SpaceFacts(emptyList())   // the public API shows nothing: "no space"
        val spaces = catalog(facts, inventory(DUMPSYS_USER_WITH_DISABLED_LEFTOVER, DPM_NO_OWNERS, 25 to true, 26 to true, 999 to false))
        val leftover = spaces.single { it.userId == 26 }
        assertEquals(SpaceCategory.Leftover, leftover.category)
        assertEquals(true, leftover.disabled)
        assertTrue(!leftover.visible)
        assertEquals(DeletionScope.InScope, leftover.scope)
        assertEquals(DeletionPlan.Use(DeletionRoute.Privileged), planDeletion(leftover, PrismMode.Shizuku))
        // Route 1 never applies to a leftover, and route 3 needs a launchable entry it does not have.
        assertEquals(DeletionPlan.Use(DeletionRoute.SystemSettings), planDeletion(leftover, PrismMode.Normal))
    }

    @Test fun `a user the system is removing is never a leftover and gets no clean-up`() {
        val users = parseDumpsysUsers(DUMPSYS_USER_WITH_REMOVING)
        listOf(20, 21).forEach { id ->
            val removing = users.single { it.userId == id }
            assertTrue(removing.removing && removing.partial && removing.disabled == true)
        }
        assertTrue(users.filter { it.userId != 20 && it.userId != 21 }.none { it.removing })
        // Invisible to the public list (the deletion is done there) and owner-less while it goes away.
        val invisible = catalog(SpaceFacts(emptyList()), inventory(DUMPSYS_USER_WITH_REMOVING, DPM_NO_OWNERS, 20 to true, 21 to false, 999 to false))
        assertTrue(invisible.none { it.userId == 20 || it.userId == 21 })
        // Should the public list still show it (a removing user is DISABLED, so it normally does not):
        // never a leftover either.
        val visible = catalog(SpaceFacts(listOf(profile(25), profile(21, marker = false))), inventory(DUMPSYS_USER_WITH_REMOVING, DPM_OWNERS_ANDROID16, 25 to true, 21 to true))
        assertTrue(visible.none { it.userId == 21 })
        assertEquals(SpaceCategory.Mine, visible.single { it.userId == 25 }.category)
    }

    @Test fun `a disabled half-created profile that is not being removed stays a cleanable leftover`() {
        val spaces = catalog(SpaceFacts(emptyList()), inventory(DUMPSYS_USER_WITH_DISABLED_LEFTOVER, DPM_NO_OWNERS, 26 to true))
        assertEquals(SpaceCategory.Leftover, spaces.single { it.userId == 26 }.category)
        assertTrue(parseDumpsysUsers(DUMPSYS_USER_WITH_DISABLED_LEFTOVER).none { it.removing })
    }

    @Test fun `a user confirmed deleted leaves the inventory, so the stale read cannot list it`() {
        val before = inventory(DUMPSYS_USER_WITH_DISABLED_LEFTOVER, DPM_NO_OWNERS, 26 to true)
        val after = before.withoutUser(26)
        assertTrue(catalog(SpaceFacts(emptyList()), after).none { it.userId == 26 })
        assertNull(after.prismInstalled[26])
    }

    @Test fun `an invisible managed profile without owner and without PrismSpace is other, never deletable`() {
        val spaces = catalog(SpaceFacts(emptyList()), inventory(DUMPSYS_USER_WITH_DISABLED_LEFTOVER, DPM_NO_OWNERS, 26 to false))
        val stranger = spaces.single { it.userId == 26 }
        assertEquals(SpaceCategory.Other, stranger.category)
        assertEquals(DeletionScope.Unverified, stranger.scope)
    }

    @Test fun `another app's work profile is other with its owner named and no delete`() {
        val facts = SpaceFacts(listOf(profile(25, pkg = false, marker = false)))
        val spaces = catalog(facts, inventory(DUMPSYS_USER_ANDROID16, DPM_OTHER_OWNER, 25 to false, 999 to false))
        val work = spaces.single { it.userId == 25 }
        assertEquals(SpaceCategory.Other, work.category)
        assertEquals(OwnerFact.Package("com.example.mdm"), work.owner)
        assertEquals(DeletionPlan.NotOffered, planDeletion(work, PrismMode.Root))
    }

    @Test fun `a public leftover owned by another app moves to other`() {
        val facts = SpaceFacts(listOf(profile(25), profile(30, marker = false)))
        val owners = listOf("2 owners:", "User 25: admin=$PRISM/.PrismDeviceAdminReceiver,ProfileOwner", "User 30: admin=com.example.mdm/.A,ProfileOwner")
        val spaces = catalog(facts, inventory(DUMPSYS_USER_ANDROID16 + listOf(
            "  UserInfo{30:w:1030} serialNo=1 isPrimary=false parentId=0",
            "    Type: android.os.usertype.profile.MANAGED",
        ), owners, 25 to true, 30 to true))
        assertEquals(SpaceCategory.Other, spaces.single { it.userId == 30 }.category)
        assertEquals(SpaceCategory.Mine, spaces.single { it.userId == 25 }.category)
    }

    @Test fun `a managed user that is nobody's child is out of scope`() {
        val spaces = catalog(SpaceFacts(emptyList()), inventory(DUMPSYS_USER_MANAGED_WITHOUT_PARENT, DPM_NO_OWNERS, 31 to true))
        val orphan = spaces.single { it.userId == 31 }
        assertNull(orphan.parentIsCurrent)
        assertEquals(SpaceCategory.Other, orphan.category)
        assertTrue(orphan.scope != DeletionScope.InScope)
    }

    @Test fun `the slot holder is our leftover first, then another managed profile, then a vendor clone`() {
        val leftoverFirst = catalog(SpaceFacts(emptyList()), inventory(DUMPSYS_USER_WITH_DISABLED_LEFTOVER, DPM_NO_OWNERS, 26 to true))
        assertEquals(26, slotHolder(leftoverFirst)?.userId)
        val cloneOnly = catalog(SpaceFacts(listOf(profile(999, pkg = false, marker = false, type = VendorProfileType.Clone))))
        assertEquals(999, slotHolder(cloneOnly)?.userId)
        assertNull(slotHolder(emptyList()))
    }

    // ── the deletion plan: target kind × state × mode × entry reachable ──────

    private fun target(
        category: SpaceCategory,
        state: SpaceState?,
        entry: Boolean,
        scope: DeletionScope = DeletionScope.InScope,
    ) = KnownSpace(
        userId = 25, category = category, kind = UserKind.Managed, owner = OwnerFact.Package(PRISM), prismInstalled = true,
        parentIsCurrent = true, disabled = false, partial = false, visible = true, entryLaunchable = entry, state = state, scope = scope,
    )

    @Test fun `plan table covers every combination and picks the first applicable route`() {
        val states = listOf(
            SpaceState.Healthy(25), SpaceState.Inactive(25), SpaceState.Locked(25),
            SpaceState.BridgeDown(25, SpaceBridgeCause.Failed), SpaceState.HalfProvisioned(25, false, false), null,
        )
        for (category in listOf(SpaceCategory.Mine, SpaceCategory.Leftover)) for (state in states) for (mode in PrismMode.entries) for (entry in listOf(true, false)) {
            val t = target(category, state.takeIf { category == SpaceCategory.Mine }, entry)
            val expected = when {
                category == SpaceCategory.Mine && state is SpaceState.Healthy -> DeletionRoute.BridgeSelf
                mode != PrismMode.Normal -> DeletionRoute.Privileged
                entry -> DeletionRoute.InsideSpace
                else -> DeletionRoute.SystemSettings
            }
            assertEquals("$category $state $mode entry=$entry", DeletionPlan.Use(expected), planDeletion(t, mode))
        }
    }

    @Test fun `only bridge-self and privileged plans delete on confirmation`() {
        assertTrue(DeletionPlan.Use(DeletionRoute.BridgeSelf).deletesOnConfirm)
        assertTrue(DeletionPlan.Use(DeletionRoute.Privileged).deletesOnConfirm)
        assertTrue(!DeletionPlan.Use(DeletionRoute.InsideSpace).deletesOnConfirm)
        assertTrue(!DeletionPlan.Use(DeletionRoute.SystemSettings).deletesOnConfirm)
        assertTrue(!DeletionPlan.NotOffered.deletesOnConfirm)
    }

    @Test fun `normal mode, disconnected primary with a launchable entry is deleted inside the space`() {
        val plan = planDeletion(target(SpaceCategory.Mine, SpaceState.BridgeDown(25, SpaceBridgeCause.TimedOut), entry = true), PrismMode.Normal)
        assertEquals(DeletionPlan.Use(DeletionRoute.InsideSpace), plan)
    }

    @Test fun `unverified scope never gets routes that need ownership, only privileged or system settings`() {
        val unverified = target(SpaceCategory.Mine, SpaceState.Healthy(25), entry = true, scope = DeletionScope.Unverified)
        assertEquals(DeletionPlan.Use(DeletionRoute.Privileged), planDeletion(unverified, PrismMode.Root))
        assertEquals(DeletionPlan.Use(DeletionRoute.SystemSettings), planDeletion(unverified, PrismMode.Normal))
        assertEquals(DeletionPlan.NotOffered, planDeletion(target(SpaceCategory.Mine, SpaceState.Healthy(25), true, DeletionScope.OutOfScope), PrismMode.Root))
    }

    @Test fun `a re-plan excluding a route picks the next applicable one`() {
        val t = target(SpaceCategory.Mine, SpaceState.Inactive(25), entry = true)
        assertEquals(DeletionPlan.Use(DeletionRoute.InsideSpace), planDeletion(t, PrismMode.Shizuku, excluded = setOf(DeletionRoute.Privileged)))
    }

    /** F16: a company work profile with PrismSpace installed and a known other owner (the privileged
     *  inventory named it) is listed under other spaces; its state action creates, never deletes. */
    @Test fun `a company work profile with a known other owner is another space, never deleted`() {
        val work = profile(25, pkg = true, marker = false).copy(profileOwner = null, profileOwnerPackage = "com.example.mdm")
        val facts = SpaceFacts(listOf(work))
        val state = SpaceStateClassifier.classify(facts, PRISM)
        assertEquals(SpaceState.ForeignProfile(25, "com.example.mdm"), state)
        assertEquals(SpaceAction.Create, primaryAction(state!!))
        val entry = catalog(facts, inventory(DUMPSYS_USER_ANDROID16, DPM_OTHER_OWNER, 25 to true)).single { it.userId == 25 }
        assertEquals(SpaceCategory.Other, entry.category)
        assertEquals(DeletionScope.OutOfScope, entry.scope)
        assertEquals(DeletionPlan.NotOffered, planDeletion(entry, PrismMode.Root))

        // The same profile with its owner unknown keeps today's behaviour: ours, half-created.
        val unknownOwner = SpaceFacts(listOf(work.copy(profileOwnerPackage = null)))
        assertEquals(SpaceCategory.Mine, catalog(unknownOwner).single().category)
        assertTrue(SpaceStateClassifier.classify(unknownOwner, PRISM) is SpaceState.HalfProvisioned)
    }
}
