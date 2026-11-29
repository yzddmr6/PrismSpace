package com.yzddmr6.prismspace.prism.service

import com.yzddmr6.prismspace.failure.Attribution
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.vm.testZhResolver
import com.yzddmr6.prismspace.prism.failure.presentFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * spec profile-bridge: a served handler failure and an unavailable bridge stay two kinds, and
 * neither shows a class name.
 */
class ProfileBridgeOperationTest {

    private val served = Failure(FailureReason.Unexpected, "app.set_frozen", "java.lang.IllegalStateException: boom | at x(Y.kt:1)")
    private val disconnected = Failure(FailureReason.SpaceDisconnected, "app.set_frozen", "cause=PermissionDenied")

    @Test fun handlerFailureIsUnexpectedAndShowsNoClassName() {
        val shown = presentFailure(served, res = testZhResolver)
        assertEquals("unexpected", shown.code)
        assertEquals(Attribution.AppDefect, served.reason.attribution)
        assertFalse(listOf(shown.title, shown.body).any { it.contains("IllegalStateException") })
    }

    @Test fun handlerFailureNeverAsksToReconnect() {
        val shown = presentFailure(served, res = testZhResolver)
        assertEquals(FailureAction.ExportDiagnostics, shown.action)
        assertFalse(shown.body.contains("恢复连接") || shown.body.contains("重新连接"))
    }

    @Test fun unavailableBridgeLeadsToTheRecoveryFlow() {
        val shown = presentFailure(disconnected, res = testZhResolver)
        assertEquals(FailureAction.ReconnectSpace, shown.action)
        assertNotEquals(presentFailure(served, res = testZhResolver).body, shown.body)
    }
}
