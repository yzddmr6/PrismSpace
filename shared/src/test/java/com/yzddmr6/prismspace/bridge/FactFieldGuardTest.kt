package com.yzddmr6.prismspace.bridge

import android.os.Bundle
import com.yzddmr6.prismspace.provisioning.SystemAppFacts
import com.yzddmr6.prismspace.space.ProfileOwnershipEvidence
import com.yzddmr6.prismspace.space.SpaceProfileFacts
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guard for tri-state-facts (class 1, "unknown collapsed into a definite value"). Enumerates by
 * reflection every result type the cross-space protocol can return (the decodeResult types of
 * [BridgeCommandCatalog.all], recursively through their fields and list elements) and the fact
 * snapshot types, and asserts:
 *  - no answer field is a primitive boolean (it could not say "unknown"), unless it is listed in
 *    [DEFINITE_BOOLEANS] with the reason it is not a fact read from the system;
 *  - no such type declares constructor default values (Kotlin's DefaultConstructorMarker
 *    constructor), unless listed in [DEFAULTS_ALLOWED] with the reason.
 * Adding a field or a type therefore forces a decision here, in review.
 */
class FactFieldGuardTest {

    @Test fun everyProtocolAndSnapshotFactCanBeUnknownAndHasNoDefault() {
        val types = reachableTypes(resultTypes() + FACT_SNAPSHOT_TYPES)
        assertTrue("enumeration reached the protocol DTOs: $types", ProfileProvisioningFactsDto::class.java in types &&
            ProfileAppEntry::class.java in types)

        val primitiveBooleans = types.flatMap { type -> instanceFields(type).filter { it.type == java.lang.Boolean.TYPE }
            .map { "${type.simpleName}.${it.name}" } }.toSet()
        assertEquals("primitive booleans must be Boolean? facts or be listed with a reason",
            emptySet<String>(), primitiveBooleans - DEFINITE_BOOLEANS.keys)
        assertEquals("stale allow-list entries", emptySet<String>(), DEFINITE_BOOLEANS.keys - primitiveBooleans)

        val withDefaults = types.filter { type -> type.declaredConstructors.any { c ->
            c.parameterTypes.any { it.name == "kotlin.jvm.internal.DefaultConstructorMarker" } } }
            .map { it.simpleName }.toSet()
        assertEquals("fact types must not declare default values", emptySet<String>(), withDefaults - DEFAULTS_ALLOWED.keys)
        assertEquals("stale allow-list entries", emptySet<String>(), DEFAULTS_ALLOWED.keys - withDefaults)
    }

    @Test fun theNamedFactsCarriedByTheProtocolAreNullable() {
        listOf(
            ProfileProvisioningFactsDto::class.java to listOf("profileOwner", "provisionComplete"),
            ProfileAppEntry::class.java to listOf("hidden", "launcherEntry", "policyHidden", "policyEnabled"),
            SpaceProfileFacts::class.java to listOf("prismPackagePresent", "ownershipMarkerPresent", "running",
                "unlocked", "quietMode", "bridgeReady", "profileOwner", "provisionComplete"),
            ProfileOwnershipEvidence::class.java to listOf("prismPackagePresent", "ownershipMarkerPresent"),
        ).forEach { (type, names) ->
            names.forEach { name ->
                // A Kotlin Boolean? compiles to the boxed type; a non-null Boolean to the primitive.
                val field = type.getDeclaredField(name)
                assertEquals("${type.simpleName}.$name must be Boolean?", java.lang.Boolean::class.java, field.type)
            }
        }
    }

    private fun resultTypes(): List<Class<*>> = BridgeCommandCatalog.all.flatMap { command ->
        command.javaClass.declaredMethods
            .filter { it.name == "decodeResult" && it.parameterTypes.contentEquals(arrayOf(Bundle::class.java)) }
            .map { it.returnType }
            .filter { it != Any::class.java }
    }

    private fun reachableTypes(roots: List<Class<*>>): Set<Class<*>> {
        val seen = LinkedHashSet<Class<*>>()
        val queue = ArrayDeque(roots)
        while (queue.isNotEmpty()) {
            val type = queue.removeFirst()
            if (!type.name.startsWith("com.yzddmr6.prismspace.") || type.isEnum || !seen.add(type)) continue
            instanceFields(type).forEach { field ->
                queue += field.type
                (field.genericType as? ParameterizedType)?.actualTypeArguments?.filterIsInstance<Class<*>>()?.forEach(queue::add)
            }
            // Sealed results: their subclasses are results too.
            type.declaredClasses.filter { type.isAssignableFrom(it) }.forEach(queue::add)
        }
        return seen
    }

    private fun instanceFields(type: Class<*>): List<Field> =
        type.declaredFields.filterNot { Modifier.isStatic(it.modifiers) || it.isSynthetic }

    private companion object {
        val FACT_SNAPSHOT_TYPES: List<Class<*>> = listOf(
            SpaceProfileFacts::class.java,
            ProfileOwnershipEvidence::class.java,
            SystemAppFacts::class.java,
        )

        /** Booleans that are not facts read from the system, or whose read cannot fail; with the reason. */
        val DEFINITE_BOOLEANS: Map<String, String> = mapOf(
            "SpaceProfileFacts.provisioningActive" to "this process's own hand-off tracker, always known",
            "ProfileAppPage.hasMore" to "pagination control, not a fact",
            "SystemAppSelectionPage.hasMore" to "pagination control, not a fact",
            "ProfileAppEntry.enabled" to "a field of the ApplicationInfo that was read; no separate read can fail",
            "PackageFact.isSystem" to "flag of the ApplicationInfo that was read",
            "PackageFact.hasLauncherEntry" to "membership in the launcher query of the same pass; the query failing fails the pass",
            "PackageFact.installed" to "flag of the ApplicationInfo that was read",
            "SystemAppSelectionEntry.critical" to "computed policy membership, not a system read",
            "SystemAppSelectionEntry.inDefault" to "computed policy membership, not a system read",
            "SystemAppSelectionEntry.installed" to "absent from the system package query = not on this device (a failing query fails the page)",
            "SystemAppSelectionEntry.hasLauncherEntry" to "same source as PackageFact.hasLauncherEntry",
        )

        /** Types that may declare defaults; with the reason. */
        val DEFAULTS_ALLOWED: Map<String, String> = mapOf(
            "UninstallLaunchDto" to "reason / confirmation are absent-or-present payloads of the outcome kind, not facts",
        )
    }
}
