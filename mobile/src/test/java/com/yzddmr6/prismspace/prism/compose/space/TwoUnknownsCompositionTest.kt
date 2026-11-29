package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.vm.spaceUsabilityReason
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceFacts
import com.yzddmr6.prismspace.space.SpaceProfileFacts
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.space.SpaceStateClassifier
import com.yzddmr6.prismspace.space.VendorProfileType
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The two unknowns compose without merging: "the bridge has not answered yet" (BridgeDown(NotChecked))
 * presents as Checking and gates as Unknown (nothing refused); "a system fact could not be read"
 * (undetermined → the store's Failed snapshot) presents as Unavailable with Retry and also never refuses.
 * Facts → state → presentation → primary action → gate, end to end on the real functions.
 */
class TwoUnknownsCompositionTest {

    private data class Row(val name: String, val facts: SpaceProfileFacts, val state: SpaceState?,
        val kind: SpacePresentationKind, val action: SpaceAction, val usability: SpaceUsability, val gate: FailureReason?)

    private fun facts(running: Boolean? = true, pkg: Boolean? = true, bridge: Boolean? = true, complete: Boolean? = true) =
        SpaceProfileFacts(25, pkg, true, false, running, true, false, bridge, SpaceBridgeCause.NotChecked,
            true, complete, null, VendorProfileType.Managed)

    @Test fun factsTimesBridgeAnswer() {
        val rows = listOf(
            Row("facts definite, bridge answered", facts(), SpaceState.Healthy(25),
                SpacePresentationKind.Ready, SpaceAction.None, SpaceUsability.Usable, null),
            Row("facts definite, bridge never answered", facts(bridge = null, complete = null),
                SpaceState.BridgeDown(25, SpaceBridgeCause.NotChecked),
                SpacePresentationKind.Checking, SpaceAction.None, SpaceUsability.Unknown, FailureReason.SpaceStateUnknown),
            Row("facts unknown, bridge healthy", facts(running = null), null,
                SpacePresentationKind.Unavailable, SpaceAction.Retry, SpaceUsability.Unknown, FailureReason.SpaceStateUnknown),
            Row("ownership fact unknown, bridge healthy", facts(pkg = null), null,
                SpacePresentationKind.Unavailable, SpaceAction.Retry, SpaceUsability.Unknown, FailureReason.SpaceStateUnknown),
            Row("both unknown", facts(running = null, bridge = null, complete = null), null,
                SpacePresentationKind.Unavailable, SpaceAction.Retry, SpaceUsability.Unknown, FailureReason.SpaceStateUnknown),
            Row("bridge answered, provisioning incomplete", facts(complete = false),
                SpaceState.HalfProvisioned(25, resumable = true, prismIsOwner = true),
                SpacePresentationKind.Incomplete, SpaceAction.ContinueSetup, SpaceUsability.Incomplete, FailureReason.SpaceIncomplete),
        )
        rows.forEach { row ->
            val state = SpaceStateClassifier.classify(SpaceFacts(listOf(row.facts)), PRISM)
            assertEquals(row.name, row.state, state)
            // The store turns an undetermined classification into its Failed snapshot (last known: none here).
            val snapshot = state?.let { SpaceSnapshot.Loaded(it) }
                ?: SpaceSnapshot.Failed(SpaceSnapshotFailure("SpaceStateUndetermined", null), lastKnown = null)
            val presentation = presentSpace(snapshot)
            assertEquals(row.name, row.kind, presentation.kind)
            assertEquals(row.name, row.action, primaryAction(presentation))
            val usability = spaceUsabilityFromState(state, 25)
            assertEquals(row.name, row.usability, usability)
            assertEquals(row.name, row.gate, spaceUsabilityReason(usability))
        }
    }

    private companion object { const val PRISM = "com.yzddmr6.prismspace" }
}
