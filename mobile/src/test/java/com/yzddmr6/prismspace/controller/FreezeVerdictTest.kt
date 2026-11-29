package com.yzddmr6.prismspace.controller

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.verify.CloneState
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

/** V13 / V14 / D3: freeze and unfreeze are reported from the flags read back, not from the call's answer. */
class FreezeVerdictTest {

    private val yes: ShuttleOutcome<Boolean> = ShuttleOutcome.Value(true)
    private val no: ShuttleOutcome<Boolean> = ShuttleOutcome.Value(false)
    private val noAnswer = ShuttleOutcome.Failed(Failure(FailureReason.SpaceNotResponding, "app.set_frozen", "timeout"))
    private val refused = ShuttleOutcome.Failed(Failure(FailureReason.PolicyRestricted, "app.set_frozen", "device admin"))

    private fun state(hidden: Boolean, suspended: Boolean) = CloneState(installed = true, hidden = hidden, suspended = suspended)
    private fun check(frozen: Boolean, call: ShuttleOutcome<Boolean>, after: CloneState?) = checkFrozen("p", frozen, 10, call, after)
    private fun FreezeCheck.reason() = (this as FreezeCheck.Failed).failure.reason

    @Test fun aReportedFreezeWhoseFlagsStayClearIsNotFrozen() {
        assertEquals(FailureReason.FreezeRejectedBySystem, check(true, yes, state(hidden = false, suspended = false)).reason())
    }

    @Test fun eitherFreezeMechanismCountsAsFrozen() {
        assertEquals(FreezeCheck.Done, check(true, yes, state(hidden = true, suspended = false)))
        assertEquals(FreezeCheck.Done, check(true, yes, state(hidden = false, suspended = true)))
    }

    @Test fun aReportedUnfreezeWithTheSuspensionStillSetIsNotUnfrozen() {
        // The case the single path already knew (DPM reports success, the flag stays) now also covers "全部解冻".
        assertEquals(FreezeCheck.StillSuspended, check(false, yes, state(hidden = false, suspended = true)))
        assertEquals(FailureReason.FreezeRejectedBySystem, check(false, yes, state(hidden = true, suspended = false)).reason())
        assertEquals(FreezeCheck.Done, check(false, yes, state(hidden = false, suspended = false)))
    }

    @Test fun unreadableFlagsAreNeverDone() {
        assertEquals(FailureReason.SpaceNotResponding, check(false, yes, null).reason())
        assertEquals(FailureReason.SpaceNotResponding, check(true, yes, null).reason())
    }

    @Test fun aFalseAnswerWhoseFlagsShowTheChangeIsDone() {
        assertEquals(FreezeCheck.Done, check(true, no, state(hidden = true, suspended = false)))
    }

    @Test fun anUnansweredCallIsJudgedByTheFlagsReadAfterIt() {
        assertEquals(FreezeCheck.Done, check(false, noAnswer, state(hidden = false, suspended = false)))
        assertEquals(FailureReason.SpaceNotResponding, check(false, noAnswer, state(hidden = true, suspended = false)).reason())
        assertEquals(FailureReason.SpaceNotResponding, check(false, noAnswer, null).reason())
    }

    @Test fun anAnsweredRefusalKeepsItsReasonAndAGoneAppIsMissing() {
        assertEquals(FailureReason.PolicyRestricted, check(true, refused, state(hidden = true, suspended = false)).reason())
        assertEquals(FailureReason.AppMissing, check(false, yes, CloneState.ABSENT).reason())
    }
}
