package com.yzddmr6.prismspace.prism.verify

import com.yzddmr6.prismspace.util.StringResourceFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Design D4 guard: every user-visible "已 X" string of every module is registered — as a completion
 * claim with the fact read afterwards that backs it, or with the reason it is not one. A new "已 X"
 * string fails here until someone says which fact it rests on. Failure-catalogue copy (`fail_*`) and
 * setup error panes describe what did not happen and are out of scope.
 */
class SuccessClaimRegistryTest {

    private val doneMarker = Regex("已")

    private fun zhStrings(): Map<String, String> = StringResourceFiles.MODULES
        .flatMap { module -> StringResourceFiles.strings(module, "values-zh").entries }
        .associate { it.key to it.value }

    @Test fun everyDoneStringIsRegistered() {
        val candidates = zhStrings().filter { (name, text) ->
            doneMarker.containsMatchIn(text) && !name.startsWith("fail_") && !name.startsWith("setup_error_")
        }
        assertTrue("the scan found the strings it is meant to guard", candidates.containsKey("lz_setvm_space_resumed"))
        val registered = SuccessClaims.verified.keys + SuccessClaims.notClaims.keys + SuccessClaims.unverified.keys
        val missing = candidates.keys - registered
        assertEquals("「已 X」 strings with no registered verifier or reason: $missing", emptySet<String>(), missing)
    }

    @Test fun theRegistryNamesOnlyExistingStringsOnce() {
        val all = zhStrings().keys
        val lists = listOf(SuccessClaims.verified.keys, SuccessClaims.notClaims.keys, SuccessClaims.unverified.keys)
        lists.flatten().forEach { assertTrue("$it is not a string resource", it in all) }
        assertEquals("a string is in one list only", lists.sumOf { it.size }, lists.flatten().toSet().size)
        SuccessClaims.verified.forEach { (name, basis) -> assertTrue("$name names its fact", basis.fact.isNotBlank()) }
    }
}
