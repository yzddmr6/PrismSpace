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
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * Runs the privileged removal command in a real POSIX shell against fake `dumpsys` / `dpm` / `pm`
 * that print the device fixtures, and checks the one thing that matters: whether `pm remove-user`
 * was reached. The deletable scope is enforced by the shell itself, in the same command.
 */
class VerifiedRemovalCommandTest {

    private class FakeDevice(dumpsys: List<String>, owners: List<String>?, installedIn: Set<Int>) {
        val dir: File = Files.createTempDirectory("prism-removal").toFile()

        init {
            File(dir, "dumpsys.txt").writeText(dumpsys.joinToString("\n") + "\n")
            File(dir, "owners.txt").writeText(owners?.joinToString("\n")?.plus("\n").orEmpty())
            tool("dumpsys", "cat '${dir}/dumpsys.txt'")
            tool("dpm", "cat '${dir}/owners.txt'")
            val installedCases = installedIn.joinToString("\n") { "    $it) echo 'package:$PRISM'; echo 'package:$PRISM.probe' ;;" }
            tool("pm", """
                |case "${'$'}1 ${'$'}2" in
                |  "list packages")
                |    case "${'$'}4" in
                |$installedCases
                |      *) echo 'package:$PRISM.probe' ;;
                |    esac ;;
                |  "remove-user "*) echo "REMOVED ${'$'}2" > '${dir}/removed'; echo "Success: removed user" ;;
                |esac
            """.trimMargin())
        }

        private fun tool(name: String, body: String) {
            File(dir, name).apply { writeText("#!/bin/sh\n$body\n"); setExecutable(true) }
        }

        fun run(command: String): List<String> {
            val process = ProcessBuilder("/bin/sh", "-c", command).redirectErrorStream(true).apply {
                environment()["PATH"] = "${dir.absolutePath}:/usr/bin:/bin"
            }.start()
            val out = process.inputStream.bufferedReader().readLines()
            process.waitFor(20, TimeUnit.SECONDS)
            return out
        }

        val removed: String? get() = File(dir, "removed").takeIf { it.exists() }?.readText()?.trim()
    }

    private fun assumeShell() = assumeTrue(File("/bin/sh").canExecute() && (File("/usr/bin/grep").exists() || File("/bin/grep").exists()))

    private fun attempt(userId: Int, dumpsys: List<String>, owners: List<String>?, installedIn: Set<Int> = emptySet()): Pair<String?, String?> {
        assumeShell()
        val device = FakeDevice(dumpsys, owners, installedIn)
        val out = device.run(buildVerifiedRootRemovalCommand(userId, parentUserId = 0, ownerPackage = PRISM))
        return rootRemovalRefusal(out) to device.removed
    }

    @Test fun `our managed child profile on the device is removed`() {
        val (refusal, removed) = attempt(25, DUMPSYS_USER_ANDROID16, DPM_OWNERS_ANDROID16)
        assertNull(refusal)
        assertEquals("REMOVED 25", removed)
    }

    @Test fun `the vendor clone XSpace is refused by type`() {
        val (refusal, removed) = attempt(999, DUMPSYS_USER_ANDROID16, DPM_OWNERS_ANDROID16, installedIn = setOf(999))
        assertEquals("type", refusal)
        assertNull(removed)
    }

    @Test fun `another app's work profile is refused by owner`() {
        val (refusal, removed) = attempt(25, DUMPSYS_USER_ANDROID16, DPM_OTHER_OWNER, installedIn = setOf(25))
        assertEquals("owner_mismatch", refusal)
        assertNull(removed)
    }

    @Test fun `a disabled leftover without owner is removed only when PrismSpace is installed in it`() {
        val (refusal, removed) = attempt(26, DUMPSYS_USER_WITH_DISABLED_LEFTOVER, DPM_NO_OWNERS, installedIn = setOf(26))
        assertNull(refusal)
        assertEquals("REMOVED 26", removed)

        val (notOurs, untouched) = attempt(26, DUMPSYS_USER_WITH_DISABLED_LEFTOVER, DPM_NO_OWNERS, installedIn = emptySet())
        assertEquals("not_installed", notOurs)
        assertNull(untouched)
    }

    @Test fun `a managed user that is nobody's child is refused by parent`() {
        val (refusal, removed) = attempt(31, DUMPSYS_USER_MANAGED_WITHOUT_PARENT, DPM_NO_OWNERS, installedIn = setOf(31))
        assertEquals("parent", refusal)
        assertNull(removed)
    }

    @Test fun `an unreadable owners list refuses instead of guessing no owner`() {
        val (absent, notRemoved) = attempt(25, DUMPSYS_USER_ANDROID16, owners = null, installedIn = setOf(25))
        assertEquals("owners_unreadable", absent)
        assertNull(notRemoved)
        val (garbage, stillNotRemoved) = attempt(25, DUMPSYS_USER_ANDROID16, listOf("cmd: Can't find service: device_policy"), setOf(25))
        assertEquals("owners_unreadable", garbage)
        assertNull(stillNotRemoved)
    }

    /** F10: the header declares an owner whose line this check cannot read — the user must not pass as ownerless. */
    @Test fun `an owners list whose lines do not match its declared count refuses`() {
        val unreadableLine = listOf("1 owner:", "User 25: admin=com.example.mdm (unexpected format)")
        val (refusal, removed) = attempt(25, DUMPSYS_USER_ANDROID16, unreadableLine, installedIn = setOf(25))
        assertEquals("owners_unreadable", refusal)
        assertNull(removed)
        val headerOnly = listOf("1 owner:")
        val (again, stillNotRemoved) = attempt(25, DUMPSYS_USER_ANDROID16, headerOnly, installedIn = setOf(25))
        assertEquals("owners_unreadable", again)
        assertNull(stillNotRemoved)
    }

    @Test fun `a user name imitating the facts is never evidence`() {
        val (refusal, removed) = attempt(40, DUMPSYS_USER_SPOOFING_NAME, DPM_NO_OWNERS, installedIn = setOf(40))
        assertEquals("type", refusal)
        assertNull(removed)
    }

    @Test fun `the calling user itself can never be the target`() {
        val thrown = runCatching { buildVerifiedRootRemovalCommand(0, 0, PRISM) }.exceptionOrNull()
        assertEquals(IllegalArgumentException::class.java, thrown?.javaClass)
    }
}
