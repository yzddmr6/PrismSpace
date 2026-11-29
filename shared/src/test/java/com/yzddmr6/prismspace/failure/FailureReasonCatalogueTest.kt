package com.yzddmr6.prismspace.failure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureReasonCatalogueTest {

    @Test fun codesAreUniqueLowerSnakeAscii() {
        val codes = FailureReason.entries.map { it.code }
        assertEquals(codes.size, codes.toSet().size)
        codes.forEach { assertTrue("bad code $it", Regex("^[a-z][a-z0-9_]*$").matches(it)) }
    }

    @Test fun fromCodeRoundTripsEveryReason() {
        FailureReason.entries.forEach { assertEquals(it, FailureReason.fromCode(it.code)) }
    }

    @Test fun unknownOrMissingCodeIsUnexpected() {
        assertEquals(FailureReason.Unexpected, FailureReason.fromCode("no_such_reason"))
        assertEquals(FailureReason.Unexpected, FailureReason.fromCode(null))
    }

    /** design D2 is the floor of the catalogue: nothing in it may be dropped or re-attributed. */
    @Test fun designCatalogueIsPresentWithItsAttributionAndAction() {
        val required = mapOf(
            "unexpected" to (Attribution.AppDefect to FailureAction.ExportDiagnostics),
            "handler_unavailable" to (Attribution.AppDefect to FailureAction.ExportDiagnostics),
            "invalid_request" to (Attribution.AppDefect to FailureAction.ExportDiagnostics),
            "space_missing" to (Attribution.NeedsActionInApp to FailureAction.CreateSpace),
            "space_paused" to (Attribution.NeedsActionInApp to FailureAction.ResumeSpace),
            "space_locked" to (Attribution.NeedsActionInApp to FailureAction.UnlockSpace),
            "space_disconnected" to (Attribution.NeedsActionInApp to FailureAction.ReconnectSpace),
            "space_incomplete" to (Attribution.NeedsActionInApp to FailureAction.RepairSpace),
            "space_not_responding" to (Attribution.Transient to FailureAction.Retry),
            "space_state_unknown" to (Attribution.Transient to FailureAction.Retry),
            "profile_storage_unwritable" to (Attribution.PlatformLimit to FailureAction.ExportDiagnostics),
            "shared_storage_write_denied" to (Attribution.PlatformLimit to FailureAction.ExportDiagnostics),
            "source_unreadable" to (Attribution.NeedsActionInApp to FailureAction.Retry),
            "app_missing" to (Attribution.NeedsActionInApp to FailureAction.None),
            "app_no_launcher_entry" to (Attribution.PlatformLimit to FailureAction.None),
            "app_frozen_by_other" to (Attribution.ThirdPartyInterference to FailureAction.None),
            "launch_denied_by_system" to (Attribution.PlatformLimit to FailureAction.ExportDiagnostics),
            "launch_failed" to (Attribution.AppDefect to FailureAction.ExportDiagnostics),
            "installer_confirm_unavailable" to (Attribution.ThirdPartyInterference to FailureAction.None),
            "unknown_sources_not_allowed" to (Attribution.NeedsActionOutsideApp to FailureAction.AllowUnknownSources),
            "install_rejected_by_system" to (Attribution.PlatformLimit to FailureAction.None),
            "install_cancelled" to (Attribution.NeedsActionInApp to FailureAction.OpenInstallEntry),
            "root_denied" to (Attribution.NeedsActionOutsideApp to FailureAction.OpenRootManagerHint),
            "shizuku_not_running" to (Attribution.NeedsActionOutsideApp to FailureAction.OpenShizuku),
            "shizuku_not_authorized" to (Attribution.NeedsActionOutsideApp to FailureAction.OpenShizuku),
            "shizuku_no_response" to (Attribution.Transient to FailureAction.Retry),
            "work_profile_slot_occupied" to (Attribution.NeedsActionOutsideApp to FailureAction.OpenSystemProfileSettings),
            "user_limit_reached" to (Attribution.PlatformLimit to FailureAction.None),
            "provisioning_cancelled" to (Attribution.NeedsActionInApp to FailureAction.CreateSpace),
            "provisioning_refused_by_system" to (Attribution.PlatformLimit to FailureAction.ExportDiagnostics),
            "space_activation_declined" to (Attribution.NeedsActionInApp to FailureAction.ResumeSpace),
            "space_entry_unreachable" to (Attribution.NeedsActionInApp to FailureAction.None),
            "delete_needs_system_settings" to (Attribution.NeedsActionOutsideApp to FailureAction.OpenSystemProfileSettings),
            "diagnostics_unavailable" to (Attribution.Transient to FailureAction.Retry),
            "policy_restricted" to (Attribution.PlatformLimit to FailureAction.None),
        )
        required.forEach { (code, expected) ->
            val reason = FailureReason.fromCode(code)
            assertEquals("missing $code", code, reason.code)
            assertEquals("attribution of $code", expected.first, reason.attribution)
            assertEquals("action of $code", expected.second, reason.defaultAction)
        }
    }

    @Test fun logLineCarriesOperationReasonUsersAndDetail() {
        val line = failureLogLine(
            Failure(FailureReason.ProfileStorageUnwritable, "system_apps.apply_selection", "IOException: no space\nnext", targetUser = 10),
            fromUser = 0,
        )
        assertEquals(
            "op=system_apps.apply_selection reason=profile_storage_unwritable from=0 target=10 detail=IOException: no space next",
            line,
        )
    }

    @Test fun detailCarriesClassMessageAndBoundedStack() {
        val detail = IllegalStateException("boom").failureDetail(frames = 2)
        assertTrue(detail.startsWith("java.lang.IllegalStateException: boom"))
        assertEquals(2, Regex("\\| at ").findAll(detail).count())
    }
}
