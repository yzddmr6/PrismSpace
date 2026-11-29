package com.yzddmr6.prismspace.prism.compose

import com.yzddmr6.prismspace.prism.compose.vm.ActionFeedback
import com.yzddmr6.prismspace.prism.compose.vm.BatchAction
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.vm.BatchFreezeCounts
import com.yzddmr6.prismspace.prism.compose.vm.batchActionFeedback
import com.yzddmr6.prismspace.prism.compose.vm.batchFreezeCounts
import com.yzddmr6.prismspace.prism.compose.vm.batchFreezeFeedback
import com.yzddmr6.prismspace.prism.compose.vm.testZhResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchActionFeedbackTest {

    @Test fun freezeAllSuccess() {
        assertEquals(ActionFeedback("已冻结 3 个分身", false, persistent = true),
            batchFreezeFeedback(frozen = true, BatchFreezeCounts(3, 0, 0), testZhResolver))
    }
    @Test fun freezePartial() {
        assertEquals(ActionFeedback("已冻结 2 个分身，1 个失败", true, persistent = true),
            batchFreezeFeedback(frozen = true, BatchFreezeCounts(2, 0, 1), testZhResolver))
    }
    @Test fun freezeAllFail() {
        assertEquals(ActionFeedback("已冻结 0 个分身，3 个失败", true, persistent = true),
            batchFreezeFeedback(frozen = true, BatchFreezeCounts(0, 0, 3), testZhResolver))
    }
    @Test fun unfreezeAllSuccess() {
        assertEquals(ActionFeedback("已解冻 2 个分身", false, persistent = true),
            batchFreezeFeedback(frozen = false, BatchFreezeCounts(2, 0, 0), testZhResolver))
    }
    @Test fun policyRefusalsAreCountedApartWithTheirReason() {
        val feedback = batchFreezeFeedback(frozen = true, BatchFreezeCounts(2, 1, 1), testZhResolver)
        assertEquals("已冻结 2 个分身，1 个失败\n1 个是设备管理器应用或必须保持可用的系统组件，系统不允许冻结。", feedback.message)
        assertTrue(feedback.isError)
    }
    @Test fun countsSeparatePolicyFromOtherFailures() {
        val policy = Failure(FailureReason.PolicyRestricted, "app.set_frozen")
        val other = Failure(FailureReason.SpaceDisconnected, "app.set_frozen")
        assertEquals(BatchFreezeCounts(done = 1, policyRefused = 2, failed = 1), batchFreezeCounts(listOf(null, policy, other, policy)))
    }
    @Test fun freezeIsNotCountedByTheGenericFeedback() {
        assertTrue(runCatching { batchActionFeedback(BatchAction.Freeze, 1, 0) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { batchActionFeedback(BatchAction.Unfreeze, 1, 0) }.exceptionOrNull() is IllegalStateException)
    }
    @Test fun uninstallAllSuccess() {
        assertEquals(ActionFeedback("正在卸载 4 个分身", false),
            batchActionFeedback(BatchAction.Uninstall, 4, 0))
    }
    @Test fun uninstallPartial() {
        assertEquals(ActionFeedback("已发起卸载 3 个分身，2 个失败", true),
            batchActionFeedback(BatchAction.Uninstall, 3, 2))
    }
    @Test fun uninstallAllFail() {
        assertEquals(ActionFeedback("已发起卸载 0 个分身，1 个失败", true),
            batchActionFeedback(BatchAction.Uninstall, 0, 1))
    }
    @Test fun copyToDualIsNotCountableHere() {
        // Batch clone reports real per-package results through batchCloneFeedback; the generic
        // "request started" copy is unreachable by construction.
        assertTrue(
            runCatching { batchActionFeedback(BatchAction.CopyToDual, 5, 0) }
                .exceptionOrNull() is IllegalStateException,
        )
    }
}
