package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DPM_NO_OWNERS
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DPM_OTHER_OWNER
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DPM_OWNERS_ANDROID16
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DUMPSYS_USER_ANDROID16
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DUMPSYS_USER_MANAGED_WITHOUT_PARENT
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DUMPSYS_USER_SPOOFING_NAME
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.DUMPSYS_USER_WITH_DISABLED_LEFTOVER
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryFixtures.PRISM
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The inventory parsers against the device's real output and derived variants (design D4). */
class SpaceInventoryParsersTest {

    @Test fun `android 16 dumpsys user yields every user block with type flags parent and state`() {
        val users = parseDumpsysUsers(DUMPSYS_USER_ANDROID16)
        assertEquals(listOf(0, 25, 999), users.map { it.userId })
        val main = users[0]
        assertEquals("android.os.usertype.full.SYSTEM", main.type)
        assertNull("the main user is nobody's child", main.parentId)
        val space = users[1]
        assertEquals("android.os.usertype.profile.MANAGED", space.type)
        assertEquals(setOf("INITIALIZED", "MANAGED_PROFILE", "PROFILE"), space.flags)
        assertEquals(0, space.parentId)
        assertEquals("RUNNING_UNLOCKED", space.state)
        assertEquals(false, space.disabled)
        assertFalse(space.partial)
        val xspace = users[2]
        assertEquals("android.os.usertype.profile.CLONE", xspace.type)
        assertTrue("an unknown vendor flag token is kept as printed", xspace.flags!!.contains("800000"))
        assertEquals(0, xspace.parentId)
    }

    @Test fun `a disabled half-created profile is captured as a fact`() {
        val leftover = parseDumpsysUsers(DUMPSYS_USER_WITH_DISABLED_LEFTOVER).single { it.userId == 26 }
        assertEquals(true, leftover.disabled)
        assertTrue(leftover.partial)
        assertEquals("android.os.usertype.profile.MANAGED", leftover.type)
        assertEquals(0, leftover.parentId)
    }

    @Test fun `a managed user without parentId has no parent fact`() {
        val user = parseDumpsysUsers(DUMPSYS_USER_MANAGED_WITHOUT_PARENT).single { it.userId == 31 }
        assertEquals("android.os.usertype.profile.MANAGED", user.type)
        assertNull(user.parentId)
    }

    @Test fun `the user name is never read as a fact`() {
        val user = parseDumpsysUsers(DUMPSYS_USER_SPOOFING_NAME).single { it.userId == 40 }
        assertNull("parentId inside the name braces is not a parent", user.parentId)
        assertEquals("android.os.usertype.full.SECONDARY", user.type)
    }

    @Test fun `unparseable dumpsys output yields no users`() {
        assertTrue(parseDumpsysUsers(null).isEmpty())
        assertTrue(parseDumpsysUsers(listOf("Permission Denial: can't dump UserManager")).isEmpty())
    }

    @Test fun `android 16 owners merge both lines of the same admin`() {
        val owners = parseDpmOwners(DPM_OWNERS_ANDROID16)
        assertTrue(owners is OwnersFact.Known)
        assertEquals(OwnerFact.Package(PRISM), owners.ownerOf(25))
        assertEquals(OwnerFact.None, owners.ownerOf(999))
        assertTrue((owners as OwnersFact.Known).owners.getValue(25).any { it.profileOwner })
    }

    @Test fun `no owners and an empty or absent owners list are told apart`() {
        assertEquals(OwnersFact.Known(emptyMap()), parseDpmOwners(DPM_NO_OWNERS))
        assertEquals(OwnerFact.None, parseDpmOwners(DPM_NO_OWNERS).ownerOf(25))
        assertEquals(OwnersFact.Unknown, parseDpmOwners(emptyList()))
        assertEquals(OwnersFact.Unknown, parseDpmOwners(null))
        assertEquals(OwnersFact.Unknown, parseDpmOwners(listOf("cmd: Can't find service: device_policy")))
        assertEquals(OwnerFact.Unknown, parseDpmOwners(null).ownerOf(25))
    }

    /** F10: a header whose declared count the readable lines do not reach is not "known empty". */
    @Test fun `an owners list that does not match its declared count is unknown`() {
        assertEquals(OwnersFact.Unknown, parseDpmOwners(listOf("1 owner:")))
        assertEquals(OwnersFact.Unknown, parseDpmOwners(listOf("2 owners:", "User 25: admin=com.example.mdm (new format)")))
        assertEquals(OwnersFact.Unknown, parseDpmOwners(DPM_OWNERS_ANDROID16.take(2)))
        assertEquals(OwnerFact.Unknown, parseDpmOwners(listOf("1 owner:")).ownerOf(26))
    }

    @Test fun `an owner that is another package is reported as that package`() {
        assertEquals(OwnerFact.Package("com.example.mdm"), parseDpmOwners(DPM_OTHER_OWNER).ownerOf(25))
    }

    @Test fun `package presence counts only an exact package line and an error is unknown`() {
        val lines = listOf(
            "$INVENTORY_PACKAGE_MARKER 25", "package:$PRISM",
            "$INVENTORY_PACKAGE_MARKER 999", "package:$PRISM.probe",
            "$INVENTORY_PACKAGE_MARKER 26",
            "$INVENTORY_PACKAGE_MARKER 31", "Error: java.lang.SecurityException: Shell does not have permission to access user 31",
        )
        assertEquals(mapOf(25 to true, 999 to false, 26 to false), parsePackagePresence(lines, PRISM))
        assertTrue(parsePackagePresence(null, PRISM).isEmpty())
    }

    @Test fun `the presence command asks each user by id with an exact marker`() {
        val command = buildPackagePresenceCommand(listOf(25, 999), PRISM)
        assertTrue(command.contains("echo '$INVENTORY_PACKAGE_MARKER 25'; pm list packages --user 25 '$PRISM'"))
        assertTrue(command.contains("pm list packages --user 999 '$PRISM'"))
    }

    @Test fun `listed user ids come from pm list users`() {
        assertEquals(setOf(0, 25), parseListedUserIds(listOf("Users:", "\tUserInfo{0:Owner:4c13} running", "\tUserInfo{25:双开空间:1030} running")))
        assertEquals(emptySet<Int>(), parseListedUserIds(listOf("Users:")))
        assertNull(parseListedUserIds(null))
        assertNull(parseListedUserIds(listOf("Error: something")))
    }

    @Test fun `user kinds come from the platform type only`() {
        assertEquals(UserKind.Managed, userKindOf("android.os.usertype.profile.MANAGED"))
        assertEquals(UserKind.Clone, userKindOf("android.os.usertype.profile.CLONE"))
        assertEquals(UserKind.Private, userKindOf("android.os.usertype.profile.PRIVATE"))
        assertEquals(UserKind.OtherProfile, userKindOf("android.os.usertype.profile.COMMUNAL"))
        assertEquals(UserKind.FullUser, userKindOf("android.os.usertype.full.SYSTEM"))
        assertEquals(UserKind.Unknown, userKindOf("com.vendor.usertype.twin"))
        assertEquals(UserKind.Unknown, userKindOf(null))
    }
}
