package com.yzddmr6.prismspace.failure

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class LadderTest {

    private val exhausted = Failure(FailureReason.DeleteNeedsSystemSettings, "op", "exhausted")
    private fun fail(reason: FailureReason) = Failure(reason, "op")

    private fun run(vararg routes: Route<String>): Pair<LadderOutcome<String>, List<String>> {
        val logs = ArrayList<String>()
        val outcome = runBlocking { runLadder("op", routes.toList(), exhausted) { logs += it } }
        return outcome to logs
    }

    @Test fun firstDoneWinsAndLaterRoutesNeverRun() {
        var laterRan = false
        val (outcome, logs) = run(
            Route("a") { RouteResult.Done("A") },
            Route("b") { laterRan = true; RouteResult.Done("B") },
        )
        assertEquals(LadderOutcome.Value("A", "a"), outcome)
        assertEquals(false, laterRan)
        assertEquals(listOf("op=op route=a tried=[a:ok]"), logs)
    }

    @Test fun allSkippedEndsWithTheExhaustedFailure() {
        val (outcome, logs) = run(Route("a") { RouteResult.Skip("x") }, Route("b") { RouteResult.Skip("y") })
        assertEquals(LadderOutcome.Failed(exhausted), outcome)
        assertEquals(listOf("op=op route=none tried=[a:skip(x),b:skip(y)]"), logs)
    }

    @Test fun continuableFailFallsThroughAndALaterDoneWins() {
        val (outcome, logs) = run(
            Route("a") { RouteResult.Fail(fail(FailureReason.RootDenied), next = true) },
            Route("b") { RouteResult.Done("B") },
        )
        assertEquals(LadderOutcome.Value("B", "b"), outcome)
        assertEquals(listOf("op=op route=b tried=[a:fail(root_denied),b:ok]"), logs)
    }

    @Test fun lastContinuableFailBeatsExhaustion() {
        val (outcome, _) = run(
            Route("a") { RouteResult.Fail(fail(FailureReason.RootDenied), next = true) },
            Route("b") { RouteResult.Skip("down") },
        )
        assertEquals(LadderOutcome.Failed(fail(FailureReason.RootDenied)), outcome)
    }

    @Test fun terminalFailStopsTheLadder() {
        var laterRan = false
        val (outcome, logs) = run(
            Route("a") { RouteResult.Fail(fail(FailureReason.InstallRejectedBySystem), next = false) },
            Route("b") { laterRan = true; RouteResult.Done("B") },
        )
        assertEquals(LadderOutcome.Failed(fail(FailureReason.InstallRejectedBySystem)), outcome)
        assertEquals(false, laterRan)
        assertEquals(listOf("op=op route=a tried=[a:fail(install_rejected_by_system)]"), logs)
    }
}
