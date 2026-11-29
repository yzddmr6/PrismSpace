package com.yzddmr6.prismspace.prism.compose.space

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Convention guard (tri-state-facts D6, the one source-text test the design allows): in the files
 * that collect space and app facts, a failed read must yield "unknown", so the patterns that turn a
 * failure into a definite answer — `getOrDefault(false / 0 / empty)`, `getOrElse { false / empty }`,
 * `catch (…) { false / 0 / empty }` — may appear only where listed below, each with its reason.
 * It guards a coding convention, not an implementation.
 */
class FactCollectionConventionTest {

    @Test fun factCollectorsNeverTurnAFailedReadIntoADefiniteAnswer() {
        val found = COLLECTORS.flatMap { path ->
            val file = File(ROOT, path)
            assertTrue("collector file moved: $path", file.isFile)
            file.readLines().mapIndexedNotNull { _, line ->
                FAILURE_DEFAULT.find(line)?.let { "${file.name}: ${line.trim()}" }
            }
        }.toSet()
        assertEquals("a failed read turned into a definite answer; return null (unknown) or list it here with a reason",
            emptySet<String>(), found - ALLOWED.keys)
        assertEquals("stale exceptions", emptySet<String>(), ALLOWED.keys - found)
    }

    /** The main-space fact snapshots (capabilities, inventory): every primitive boolean is listed with its reason. */
    @Test fun mainSpaceFactSnapshotsDeclareTheirDefiniteBooleans() {
        val types = listOf(
            com.yzddmr6.prismspace.prism.compose.vm.RuntimeCapabilitySnapshot::class.java,
            InventoryUser::class.java, OwnerEntry::class.java, KnownSpace::class.java,
            com.yzddmr6.prismspace.data.ProfileAppsSnapshot::class.java,
        )
        val booleans = types.flatMap { type ->
            type.declaredFields.filter { it.type == java.lang.Boolean.TYPE && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
                .map { "${type.simpleName}.${it.name}" }
        }.toSet()
        assertEquals(emptySet<String>(), booleans - SNAPSHOT_BOOLEANS.keys)
        assertEquals(emptySet<String>(), SNAPSHOT_BOOLEANS.keys - booleans)
    }

    private companion object {
        val SNAPSHOT_BOOLEANS = mapOf(
            "RuntimeCapabilitySnapshot.shizukuReady" to "local Shizuku binder check; failing means it cannot be used now",
            "InventoryUser.partial" to "token on a UserInfo line that was read",
            "InventoryUser.removing" to "token on a UserInfo line that was read",
            "OwnerEntry.profileOwner" to "token on an owner line that was read (the list itself is Unknown when incomplete)",
            "KnownSpace.partial" to "inventory token, false when the user is not in an inventory (display only, never a deletion input)",
            "KnownSpace.visible" to "membership in the profile list that was read",
            "KnownSpace.entryLaunchable" to "marker == true: only a definite marker enables the inside-space route",
            "ProfileAppsSnapshot.complete" to "the completeness flag itself",
        )

        val ROOT = File("..")

        val COLLECTORS = listOf(
            "shared/src/main/java/com/yzddmr6/prismspace/space/ProfileOwnershipEvidenceCollector.kt",
            "shared/src/main/java/com/yzddmr6/prismspace/space/SpaceIdentity.kt",
            "shared/src/main/java/com/yzddmr6/prismspace/provisioning/SystemAppFactsCollector.kt",
            "shared/src/main/java/com/yzddmr6/prismspace/provisioning/SystemAppPolicyRuntime.kt",
            "shared/src/main/java/com/yzddmr6/prismspace/provisioning/SystemAppStatePort.kt",
            "shared/src/main/java/com/yzddmr6/prismspace/bridge/CoreBridgeOperations.kt",
            "shared/src/main/java/com/yzddmr6/prismspace/util/Users.kt",
            "mobile/src/main/java/com/yzddmr6/prismspace/prism/compose/space/SpaceStateRepository.kt",
            "mobile/src/main/java/com/yzddmr6/prismspace/prism/compose/space/SpaceInventoryParsers.kt",
            "mobile/src/main/java/com/yzddmr6/prismspace/prism/compose/space/SpaceProvisioningParsers.kt",
            "mobile/src/main/java/com/yzddmr6/prismspace/data/PrismAppListProvider.kt",
            "mobile/src/main/java/com/yzddmr6/prismspace/prism/transfer/ApkSuiteFacts.kt",
            "mobile/src/main/java/com/yzddmr6/prismspace/controller/ClonePreparationStore.kt",
        )

        private const val EMPTY = """(false|0|0L|emptyList\(\)|emptySet\(\)|emptyMap\(\))"""
        val FAILURE_DEFAULT = Regex(
            """getOrDefault\($EMPTY\)|getOrElse \{ *$EMPTY *\}|catch \([^)]*\) *\{ *(return )?$EMPTY *\}""",
        )

        /** Exact trimmed line → why a definite answer is right there. */
        val ALLOWED: Map<String, String> = mapOf(
            "SystemAppFactsCollector.kt: }.getOrDefault(false)" to
                "entry-action discovery: a failed probe only skips this candidate, the next one is tried; no package is hidden by it",
            "SystemAppPolicyRuntime.kt: !Users.isParentProfile() && runCatching { policies.isProfileOwner && policies.isManagedProfile }.getOrDefault(false)" to
                "unknown ownership never prunes: the conservative branch (critical-only, nothing hidden)",
            "SystemAppPolicyRuntime.kt: if (!runCatching { policies.isProfileOrDeviceOwnerOnCallingUser }.getOrDefault(false)) return ApplyReport.EMPTY" to
                "unknown ownership does nothing at all",
            "SystemAppStatePort.kt: catch (e: IllegalArgumentException) { false }" to
                "isApplicationHidden / isPackageSuspended reject a package not installed for this user; seeding treats an unreadable state as undecided (safeState)",
            "SystemAppStatePort.kt: catch (e: NameNotFoundException) { false }      // Not installed for this user." to
                "definite: not installed for this user cannot be suspended",
            "Users.kt: sCurrentProfileManagedByPrism = runCatching { DevicePolicies(context).isProfileOwner }.getOrDefault(false)" to
                "an unreadable owner refuses bridge targets (the conservative branch)",
            "Users.kt: val profiles = runCatching { context.getSystemService<UserManager>()!!.userProfiles.orEmpty() }.getOrDefault(emptyList())" to
                "vendor clone notice only (explanatory copy), never classification",
            "Users.kt: }.getOrDefault(false)" to
                "requestQuietModeDisabled: whether the request was delivered, not a fact",
        )
    }
}
