package com.yzddmr6.prismspace.failure

/** What one route of a [runLadder] reports. */
sealed interface RouteResult<out R> {
    /** The route ran; its value ends the ladder. */
    data class Done<R>(val value: R) : RouteResult<R>

    /** This route does not apply right now (a precondition is unmet); not a failure, try the next. */
    data class Skip(val why: String) : RouteResult<Nothing>

    /** Tried and failed. [next] = true lets the ladder fall through to the next route; false ends it
     *  with this failure (for example after a side effect that must not be repeated elsewhere). */
    data class Fail(val failure: Failure, val next: Boolean) : RouteResult<Nothing>
}

class Route<R>(val name: String, val run: suspend () -> RouteResult<R>)

sealed interface LadderOutcome<out R> {
    data class Value<R>(val value: R, val route: String) : LadderOutcome<R>
    data class Failed(val failure: Failure) : LadderOutcome<Nothing>
}

/**
 * Tries [routes] in order. The first [RouteResult.Done] wins; a non-continuable [RouteResult.Fail]
 * ends the ladder with that failure. When nothing is done, the ladder ends with the last
 * continuable failure, or with [exhausted] when every route was skipped. Exactly one line is
 * logged: `op=<operation> route=<final|none> tried=[name:skip(why)|fail(code)|ok,...]`.
 * Not a framework: no registry, no configuration.
 */
suspend fun <R> runLadder(
    operation: String,
    routes: List<Route<R>>,
    exhausted: Failure,
    log: (String) -> Unit,
): LadderOutcome<R> {
    val tried = ArrayList<String>(routes.size)
    var lastFailure: Failure? = null
    fun finish(route: String?, outcome: LadderOutcome<R>): LadderOutcome<R> {
        log("op=$operation route=${route ?: "none"} tried=[${tried.joinToString(",")}]")
        return outcome
    }
    for (route in routes) {
        when (val result = route.run()) {
            is RouteResult.Done -> {
                tried += "${route.name}:ok"
                return finish(route.name, LadderOutcome.Value(result.value, route.name))
            }
            is RouteResult.Skip -> tried += "${route.name}:skip(${result.why})"
            is RouteResult.Fail -> {
                tried += "${route.name}:fail(${result.failure.reason.code})"
                if (!result.next) return finish(route.name, LadderOutcome.Failed(result.failure))
                lastFailure = result.failure
            }
        }
    }
    return finish(null, LadderOutcome.Failed(lastFailure ?: exhausted))
}
