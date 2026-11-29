package com.yzddmr6.prismspace.prism.transfer

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferSheetReducerTest {

    private fun item(id: String, size: Long? = 100L, mime: String = "application/pdf") = TransferItem(
        id,
        SourceResolution.Resolved(0, SourceUserRule.CurrentUser, "content://p/$id", "$id.pdf", mime, size),
    )

    private fun request(count: Int, skipped: Int = 0) = TransferRequest(
        batchId = "b",
        entry = TransferEntry.ShareSheet,
        destination = TransferDestination.OtherSpace(0, 23, SpaceRole.Dual),
        items = (1..count).map { item("i$it") },
        skipped = (1..skipped).map { SourceRef("content://p/skip$it", listOf("content://p/skip$it"), null) },
    )

    private fun reduce(vararg events: SheetEvent): TransferSheetState? =
        events.fold(null as TransferSheetState?) { state, event -> TransferSheetReducer.reduce(state, event) }

    @Test fun externalEntryStopsAtConfirm() {
        val state = reduce(SheetEvent.Started, SheetEvent.Planned(BatchPlan.Ready(request(2, skipped = 1)), external = true))

        val confirm = state as TransferSheetState.Confirm
        assertEquals(SpaceRole.Dual, confirm.target)
        assertEquals(2, confirm.items.size)
        assertEquals(1, confirm.skipped)
        assertTrue(confirm.hasFiles)
    }

    @Test fun inAppEntryGoesStraightToProgress() {
        val state = reduce(SheetEvent.Started, SheetEvent.Planned(BatchPlan.Ready(request(3)), external = false))

        val progress = state as TransferSheetState.Progress
        assertEquals(1, progress.index)
        assertEquals(3, progress.total)
        assertNull(progress.percent)
    }

    @Test fun cancellingConfirmClosesWithoutAnyProgress() {
        val state = reduce(
            SheetEvent.Started,
            SheetEvent.Planned(BatchPlan.Ready(request(2)), external = true),
            SheetEvent.Closed,
        )

        assertNull(state)
    }

    @Test fun blockedGateKeepsConfirmOnSend() {
        val blocked = reduce(
            SheetEvent.Planned(BatchPlan.Ready(request(1)), external = true, gateFailure = Failure(FailureReason.SpacePaused, "xfer.send")),
            SheetEvent.SendConfirmed,
        )

        assertTrue(blocked is TransferSheetState.Confirm)
    }

    @Test fun progressPercentFollowsWrittenBytesAndStaysIndeterminateWithoutSize() {
        val sized = reduce(
            SheetEvent.Planned(BatchPlan.Ready(request(1)), external = false),
            SheetEvent.ItemStarted(0, 1, "i1.pdf", 200L),
            SheetEvent.ItemProgress(0, 50L),
        ) as TransferSheetState.Progress
        val unsized = reduce(
            SheetEvent.Planned(BatchPlan.Ready(request(1)), external = false),
            SheetEvent.ItemStarted(0, 1, "i1.pdf", 0L),
            SheetEvent.ItemProgress(0, 50L),
        ) as TransferSheetState.Progress

        assertEquals(25, sized.percent)
        assertNull(unsized.percent)
    }

    @Test fun cancelledBatchReportsSentCountInsteadOfASingleCancelled() {
        val req = request(5)
        val outcomes = listOf(
            TransferOutcome.Sent("i1", "u1", 1),
            TransferOutcome.Sent("i2", "u2", 1),
            TransferOutcome.Cancelled("i3", started = true),
            TransferOutcome.Cancelled("i4", started = false),
            TransferOutcome.Cancelled("i5", started = false),
        )

        val result = TransferSheetReducer.finished(req, outcomes)

        assertEquals(2, result.sent)
        assertEquals(5, result.total)
        assertEquals(ResultHeadline.CancelledRest, result.headline)
        assertEquals(listOf(ItemStatus.Sent, ItemStatus.Sent, ItemStatus.Cancelled, ItemStatus.Cancelled, ItemStatus.Cancelled), result.rows.map { it.status })
    }

    @Test fun headlinesCoverAllPartialAndNone() {
        val req = request(2)
        assertEquals(
            ResultHeadline.AllSent,
            TransferSheetReducer.finished(req, listOf(TransferOutcome.Sent("i1", "u", 1), TransferOutcome.Sent("i2", "u", 1))).headline,
        )
        val partial = TransferSheetReducer.finished(
            req,
            listOf(
                TransferOutcome.Sent("i1", "u", 1),
                TransferOutcome.Failed("i2", Failure(FailureReason.FileWriteFailed, "xfer.item"), SpaceRole.Dual),
            ),
        )
        assertEquals(ResultHeadline.Partial, partial.headline)
        assertEquals(SpaceRole.Dual, partial.rows[1].failedSpace)
        assertEquals(
            ResultHeadline.NoneSent,
            TransferSheetReducer.finished(req, listOf(TransferOutcome.Cancelled("i1", true), TransferOutcome.Cancelled("i2", false))).headline,
        )
    }

    @Test fun skippedItemsAreReportedAsUnreadableFromTheSourceSpace() {
        val result = TransferSheetReducer.finished(request(1, skipped = 1), listOf(TransferOutcome.Sent("i1", "u", 1)))

        assertEquals(1, result.sent)
        assertEquals(2, result.total)
        assertEquals(ResultHeadline.Partial, result.headline)
        assertEquals(FailureReason.SourceUnreadable, result.rows.last().failure?.reason)
        assertEquals(SpaceRole.Main, result.rows.last().failedSpace)
    }

    @Test fun resultRowShowsThePublishedName() {
        val result = TransferSheetReducer.finished(request(1), listOf(TransferOutcome.Sent("i1", "u", 1, "i1 (1).pdf", "Download/PrismSpace")))

        assertEquals("i1 (1).pdf", result.rows.single().name)
    }

    @Test fun itemsWithoutOutcomeAreNeverShownAsSent() {
        val result = TransferSheetReducer.finished(request(2), listOf(TransferOutcome.Sent("i1", "u", 1)))

        assertEquals(ItemStatus.Cancelled, result.rows[1].status)
    }

    @Test fun everyRejectionReachesTheSheet() {
        BatchRejection.entries.forEach { reason ->
            assertEquals(TransferSheetState.Rejected(reason), reduce(SheetEvent.Started, SheetEvent.Planned(BatchPlan.Rejected(reason), external = true)))
        }
    }

    // ── Continue sharing in the other space ──

    private fun sent(id: String) = TransferOutcome.Sent(id, "content://media/external/file/$id", 100L)

    @Test fun allSentBatchSharesEveryPublishedUriInRequestOrder() {
        val req = request(3)
        val result = TransferSheetReducer.finished(req, listOf(sent("i3"), sent("i1"), sent("i2")))

        assertEquals(
            listOf("i1", "i2", "i3").map { ShareItem("content://media/external/file/$it", "application/pdf") },
            result.shareItems,
        )
    }

    @Test fun cancelledRestSharesOnlyTheSentItems() {
        val result = TransferSheetReducer.finished(
            request(5),
            listOf(
                sent("i1"),
                sent("i2"),
                sent("i3"),
                TransferOutcome.Cancelled("i4", started = true),
                TransferOutcome.Cancelled("i5", started = false),
            ),
        )

        assertEquals(ResultHeadline.CancelledRest, result.headline)
        assertEquals(3, result.shareItems.size)
        assertEquals(listOf("i1", "i2", "i3").map { "content://media/external/file/$it" }, result.shareItems.map { it.contentUri })
    }

    @Test fun failedAndSkippedItemsAreNeverShared() {
        val result = TransferSheetReducer.finished(
            request(2, skipped = 1),
            listOf(sent("i1"), TransferOutcome.Failed("i2", Failure(FailureReason.FileWriteFailed, "xfer.item"), SpaceRole.Dual)),
        )

        assertEquals(listOf(ShareItem("content://media/external/file/i1", "application/pdf")), result.shareItems)
    }

    @Test fun noneSentHasNoShareAction() {
        val result = TransferSheetReducer.finished(
            request(2),
            listOf(TransferOutcome.Cancelled("i1", true), TransferOutcome.Cancelled("i2", false)),
        )

        assertEquals(ResultHeadline.NoneSent, result.headline)
        assertTrue(result.shareItems.isEmpty())
    }

    @Test fun targetUserIdIsPassedThrough() {
        assertEquals(23, TransferSheetReducer.finished(request(1), listOf(sent("i1"))).targetUserId)
    }

    @Test fun apkSuitesAreNeverShared() {
        val result = TransferSheetReducer.finished(request(1).copy(kind = TransferKind.ApkSuite), listOf(sent("i1")))

        assertEquals(1, result.sent)
        assertTrue(result.shareItems.isEmpty())
    }

    // U8: the gate follows the space state while Confirm shows.
    @Test fun gateFollowsTheSpaceWhileConfirmShows() {
        val paused = Failure(FailureReason.SpacePaused, "xfer.send")
        val blocked = reduce(SheetEvent.Started, SheetEvent.Planned(BatchPlan.Ready(request(1)), external = true, gateFailure = paused))
        assertEquals(paused, (blocked as TransferSheetState.Confirm).gateFailure)
        val resumed = TransferSheetReducer.reduce(blocked, SheetEvent.GateChanged(null)) as TransferSheetState.Confirm
        assertNull(resumed.gateFailure)
        // Send is accepted now.
        assertTrue(TransferSheetReducer.reduce(resumed, SheetEvent.SendConfirmed) is TransferSheetState.Progress)
    }

    @Test fun gateChangesOutsideConfirmChangeNothing() {
        val progress = reduce(SheetEvent.Started, SheetEvent.Planned(BatchPlan.Ready(request(2)), external = false))
        assertEquals(progress, TransferSheetReducer.reduce(progress, SheetEvent.GateChanged(null)))
        assertNull(TransferSheetReducer.reduce(null, SheetEvent.GateChanged(null)))
    }
}
