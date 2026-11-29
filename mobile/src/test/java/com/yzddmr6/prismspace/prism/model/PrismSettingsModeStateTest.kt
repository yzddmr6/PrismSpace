package com.yzddmr6.prismspace.prism.model

import com.yzddmr6.prismspace.prism.compose.vm.testZhResolver
import org.junit.Assert.assertEquals
import org.junit.Test

class PrismSettingsModeStateTest {

    private fun state(shizuku: PrismShizukuAdbStatus, root: PrismRootStatus) =
        PrismSettingsModeState.from(shizuku, root, testZhResolver)

    @Test fun normalModeIsAlwaysAvailableForCoreDualOpen() {
        val state = PrismSettingsModeState.from(
            shizuku = PrismShizukuAdbStatus.NotInstalled,
            root = PrismRootStatus.NotDetected,
            res = testZhResolver,
        )

        assertEquals("普通模式", state.normal.title)
        assertEquals("可用", state.normal.status)
        assertEquals("随时可用，不需要授权。", state.normal.summary)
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

    @Test fun rootModeCopySaysItIsFallbackOnly() {
        val state = PrismSettingsModeState.from(
            shizuku = PrismShizukuAdbStatus.Ready,
            root = PrismRootStatus.AvailableButDisabled,
            res = testZhResolver,
        )

        assertEquals("Root 模式", state.root.title)
        assertEquals("可用，未选用", state.root.status)
        assertEquals("点这里向 Root 管理器申请授权。", state.root.summary)
    }
}
