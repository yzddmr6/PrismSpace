package com.yzddmr6.prismspace.prism.model

import com.yzddmr6.prismspace.prism.compose.vm.testZhResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrismSettingsModeStateTest {

    private fun state(shizuku: PrismShizukuAdbStatus, root: PrismRootStatus) =
        PrismSettingsModeState.from(shizuku, root, testZhResolver)

    @Test fun normalModeIsAlwaysSelectable() {
        val state = state(PrismShizukuAdbStatus.NotInstalled, PrismRootStatus.NotDetected)

        assertEquals("普通模式", state.normal.title)
        assertEquals("可用", state.normal.status)
        assertNull(state.normal.unavailable)
    }

    @Test fun shizukuAdbDistinguishesSetupStates() {
        assertEquals(
            "未安装",
            state(PrismShizukuAdbStatus.NotInstalled, PrismRootStatus.NotDetected).shizukuAdb.status,
        )
        assertEquals(
            "未运行",
            state(PrismShizukuAdbStatus.NotRunning, PrismRootStatus.NotDetected).shizukuAdb.status,
        )
        assertEquals(
            "等待授权",
            state(PrismShizukuAdbStatus.WaitingAuthorization, PrismRootStatus.NotDetected).shizukuAdb.status,
        )
        assertEquals(
            "可用",
            state(PrismShizukuAdbStatus.Ready, PrismRootStatus.NotDetected).shizukuAdb.status,
        )
    }

    @Test fun anUnselectableShizukuSaysWhyAndHowToGetIt() {
        assertNull(state(PrismShizukuAdbStatus.Ready, PrismRootStatus.NotDetected).shizukuAdb.unavailable)
        val notRunning = state(PrismShizukuAdbStatus.NotRunning, PrismRootStatus.NotDetected).shizukuAdb.unavailable!!
        assertTrue(notRunning, notRunning.contains("没有运行") && notRunning.contains("打开 Shizuku"))
        val waiting = state(PrismShizukuAdbStatus.WaitingAuthorization, PrismRootStatus.NotDetected).shizukuAdb.unavailable!!
        assertTrue(waiting, waiting.contains("授权"))
    }

    @Test fun rootIsUnselectableOnlyAfterARefusedRequest() {
        val available = state(PrismShizukuAdbStatus.Ready, PrismRootStatus.AvailableButDisabled)
        assertEquals("Root 模式", available.root.title)
        assertEquals("可用，未选用", available.root.status)
        assertNull(available.root.unavailable)
        // Never asked: the tap asks the Root manager, so nothing is claimed in advance.
        assertNull(state(PrismShizukuAdbStatus.Ready, PrismRootStatus.NotDetected).root.unavailable)

        val refused = state(PrismShizukuAdbStatus.Ready, PrismRootStatus.Unavailable).root.unavailable!!
        assertTrue(refused, refused.contains("没有获得 Root 授权") && refused.contains("Root 管理器"))
    }
}
