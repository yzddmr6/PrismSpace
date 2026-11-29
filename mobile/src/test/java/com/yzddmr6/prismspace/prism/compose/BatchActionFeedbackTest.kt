package com.yzddmr6.prismspace.prism.compose

import com.yzddmr6.prismspace.prism.compose.vm.ActionFeedback
import com.yzddmr6.prismspace.prism.compose.vm.BatchAction
import com.yzddmr6.prismspace.prism.compose.vm.batchActionFeedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchActionFeedbackTest {

    @Test fun freezeAllSuccess() {
        assertEquals(ActionFeedback("已冻结 3 个分身", false),
            batchActionFeedback(BatchAction.Freeze, 3, 0))
    }
    @Test fun freezePartial() {
        assertEquals(ActionFeedback("已冻结 2 个分身，1 个失败", true),
            batchActionFeedback(BatchAction.Freeze, 2, 1))
    }
    @Test fun freezeAllFail() {
        assertEquals(ActionFeedback("已冻结 0 个分身，3 个失败", true),
            batchActionFeedback(BatchAction.Freeze, 0, 3))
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
