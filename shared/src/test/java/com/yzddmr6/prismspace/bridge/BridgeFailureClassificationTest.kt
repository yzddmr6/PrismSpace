package com.yzddmr6.prismspace.bridge

import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.PrismFailureException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dispatcher's one catch: the handler's reason wins; nothing is guessed from a class name. */
class BridgeFailureClassificationTest {

    @Test fun handlerReasonCrossesTheWireUnchanged() {
        val failure = handlerFailure(
            "system_apps.apply_selection",
            PrismFailureException(FailureReason.ProfileStorageUnwritable, "commit=false"),
        )
        assertEquals(FailureReason.ProfileStorageUnwritable, failure.reason)
        assertEquals("system_apps.apply_selection", failure.operation)
        assertEquals("commit=false", failure.detail)
    }

    @Test fun handlerReasonKeepsTheCauseAsEvidence() {
        val failure = handlerFailure(
            "file.import_apk_set",
            PrismFailureException(FailureReason.SharedStorageWriteDenied, "MediaStore insert", SecurityException("denied")),
        )
        assertEquals(FailureReason.SharedStorageWriteDenied, failure.reason)
        assertTrue(failure.detail!!.contains("MediaStore insert"))
        assertTrue(failure.detail!!.contains("java.lang.SecurityException: denied"))
    }

    @Test fun commandRequireViolationIsAnInvalidRequest() {
        val failure = handlerFailure("file.import_apk_set", IllegalArgumentException("APK set exceeds 64 entries"))
        assertEquals(FailureReason.InvalidRequest, failure.reason)
        assertTrue(failure.detail!!.contains("APK set exceeds 64 entries"))
    }

    @Test fun anythingElseIsUnexpectedWithClassMessageAndStack() {
        val failure = handlerFailure("profile.wipe", IOException("disk"))
        assertEquals(FailureReason.Unexpected, failure.reason)
        val detail = failure.detail!!
        assertTrue(detail.startsWith("java.io.IOException: disk"))
        assertTrue(detail.contains("| at "))
    }

    @Test fun aSecurityExceptionIsNotGuessedIntoASpecificReason() {
        val failure = handlerFailure("app.set_frozen", SecurityException("Calling uid is not profile owner"))
        assertEquals(FailureReason.Unexpected, failure.reason)
        assertFalse(failure.reason == FailureReason.LaunchDeniedBySystem)
    }
}
