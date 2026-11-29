package com.yzddmr6.prismspace.prism.compose

import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.component.PrismLevel
import com.yzddmr6.prismspace.prism.compose.space.SpaceAction
import com.yzddmr6.prismspace.prism.compose.space.SpacePresentation
import com.yzddmr6.prismspace.prism.compose.space.SpacePresentationKind
import com.yzddmr6.prismspace.prism.compose.space.presentSpace
import com.yzddmr6.prismspace.prism.compose.vm.mapHome
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.prism.compose.vm.overviewLabelsLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeMapTest {

    // Fake string resolver — maps the lz_home_ resource IDs to their Chinese
    // values so the existing (Chinese) assertions stay meaningful without a
    // real Android Context. Unknown IDs fall back to "".
    private val resolve: (Int) -> String = { id ->
        when (id) {
            R.string.lz_home_status_normal_title -> "双开空间正常"
            R.string.lz_home_status_normal_body -> "双开空间运行正常，可正常使用。"
            R.string.lz_home_tag_normal -> "正常"
            R.string.lz_home_status_notcreated_title -> "双开空间未创建"
            R.string.lz_home_status_notcreated_body -> "请前往设置创建双开空间。"
            R.string.lz_home_tag_notcreated -> "未创建"
            R.string.lz_home_status_suspended_title -> "双开空间已暂停"
            R.string.lz_home_status_suspended_body -> "双开空间已暂停，分身应用暂不可用。"
            R.string.lz_home_tag_suspended -> "已暂停"
            R.string.lz_home_status_locked_title -> "双开空间已锁定"
            R.string.lz_home_status_locked_body -> "双开空间需先解锁（输入锁屏密码）后才能使用分身。"
            R.string.lz_home_tag_locked -> "未解锁"
            R.string.lz_home_status_checking_title -> "正在检查双开空间"
            R.string.lz_home_status_checking_body -> "正在确认主空间与双开空间的连接状态。"
            R.string.lz_home_tag_checking -> "检查中"
            R.string.lz_home_status_needsrepair_title -> "双开空间需要修复"
            R.string.lz_home_status_needsrepair_body -> "上次检测发现问题，请前往设置修复。"
            R.string.lz_home_tag_needsrepair -> "需要修复"
            R.string.lz_set_create_title -> "创建双开空间"
            R.string.lz_set_resume_title -> "恢复双开空间"
            R.string.lz_set_unlock_title -> "解锁双开空间"
            R.string.lz_set_reconnect_title -> "重新连接双开空间"
            R.string.lz_set_continue_title -> "继续完成创建"
            R.string.lz_set_recreate_title -> "删除并重新创建"
            R.string.lz_set_retry_title -> "重试"
            else -> ""
        }
    }

    private fun home(state: SpaceState, mainCount: Int = 7, cloneCount: Int = 2) = mapHome(presentSpace(state), mainCount, cloneCount, resolve)
    private val checking = SpacePresentation(SpacePresentationKind.Checking, state = null)
    private val unavailable = SpacePresentation(SpacePresentationKind.Unavailable, state = null)

    @Test
    fun `Healthy - level Ok, tag 正常, no primary action`() {
        val model = home(SpaceState.Healthy(22), mainCount = 10, cloneCount = 3)
        assertEquals(PrismLevel.Ok, model.level)
        assertEquals("正常", model.tag)
        assertEquals(SpaceAction.None, model.primaryAction)
        assertEquals(10, model.mainCount)
        assertEquals(3, model.cloneCount)
    }

    @Test
    fun `NoProfile - level Error, tag 未创建, the button creates`() {
        val model = home(SpaceState.NoProfile, mainCount = 5, cloneCount = 0)
        assertEquals(PrismLevel.Error, model.level)
        assertEquals("未创建", model.tag)
        assertEquals("创建双开空间", model.primaryLabel)
        assertEquals(SpaceAction.Create, model.primaryAction)
        assertEquals(5, model.mainCount)
        assertEquals(0, model.cloneCount)
    }

    @Test
    fun `Paused - level Warn, tag 已暂停, the button resumes directly`() {
        val model = home(SpaceState.Inactive(22))
        assertEquals(PrismLevel.Warn, model.level)
        assertEquals("已暂停", model.tag)
        assertEquals("恢复双开空间", model.primaryLabel)
        assertEquals(SpaceAction.Resume, model.primaryAction)
    }

    @Test
    fun `Locked - level Warn, status title locked, tag 未解锁, the button unlocks`() {
        val model = home(SpaceState.Locked(22))
        assertEquals("双开空间已锁定", model.statusTitle)
        assertEquals("未解锁", model.tag)
        assertEquals(PrismLevel.Warn, model.level)
        assertEquals(SpaceAction.Unlock, model.primaryAction)
        assertEquals("解锁双开空间", model.primaryLabel)
    }

    @Test
    fun `Checking - level Neutral, tag 检查中, nothing to run`() {
        val model = mapHome(checking, 7, 2, resolve)
        assertEquals(PrismLevel.Neutral, model.level)
        assertEquals("正在检查双开空间", model.statusTitle)
        assertEquals("检查中", model.tag)
        assertEquals(SpaceAction.None, model.primaryAction)
    }

    @Test
    fun `Unreadable state offers retry`() {
        val model = mapHome(unavailable, 7, 2, resolve)
        assertEquals(PrismLevel.Neutral, model.level)
        assertEquals(SpaceAction.Retry, model.primaryAction)
        assertEquals("重试", model.primaryLabel)
    }

    @Test
    fun `Provisioning - level Neutral (in-progress is not a warning)`() {
        val model = home(SpaceState.Provisioning(22))
        assertEquals(PrismLevel.Neutral, model.level)
        assertEquals(SpaceAction.None, model.primaryAction)
    }

    @Test
    fun `status calm rule - Ok and Neutral render as quiet line, Warn and Error as card`() {
        // 状态安静原则：健康（Ok）与无偏向（Neutral）为一行安静文字；Warn/Error 才上状态卡。
        assertTrue(home(SpaceState.Healthy(22)).calm)
        assertTrue(mapHome(checking, 1, 1, resolve).calm)
        assertTrue(home(SpaceState.Provisioning(22)).calm)
        assertTrue(!home(SpaceState.Inactive(22)).calm)
        assertTrue(!home(SpaceState.NoProfile).calm)
        assertTrue(!home(SpaceState.BridgeDown(22, SpaceBridgeCause.Failed)).calm)
    }

    @Test
    fun `overview label line shares the avatar truncation and only ellipsizes beyond it`() {
        // 标签行与头像组同一截断口径：cloneCount ≤ 展示数时不出现省略号（4–5 个分身的边界）。
        assertEquals("甲、乙、丙、丁", overviewLabelsLine(listOf("甲", "乙", "丙", "丁"), 4, "、"))
        assertEquals("甲、乙、丙、丁、戊", overviewLabelsLine(listOf("甲", "乙", "丙", "丁", "戊"), 5, "、"))
        assertEquals("甲、乙、丙、丁、戊 …", overviewLabelsLine(listOf("甲", "乙", "丙", "丁", "戊"), 12, "、"))
        // English joins with its own separator, not the Chinese one.
        assertEquals("Gmail, Maps …", overviewLabelsLine(listOf("Gmail", "Maps"), 3, ", "))
    }

    @Test
    fun `needs-attention states - level Error, tag 需要修复, each with its own action`() {
        val reconnect = home(SpaceState.BridgeDown(22, SpaceBridgeCause.Failed), mainCount = 0, cloneCount = 0)
        assertEquals(PrismLevel.Error, reconnect.level)
        assertEquals("需要修复", reconnect.tag)
        assertEquals(SpaceAction.Reconnect, reconnect.primaryAction)
        assertEquals("重新连接双开空间", reconnect.primaryLabel)
        assertEquals(SpaceAction.ContinueSetup, home(SpaceState.HalfProvisioned(22, resumable = true, prismIsOwner = true)).primaryAction)
        assertEquals(SpaceAction.DeleteAndRecreate, home(SpaceState.OrphanProfile(22)).primaryAction)
        assertEquals("删除并重新创建", home(SpaceState.OrphanProfile(22)).primaryLabel)
    }

    /** The Home button and the Settings row read the same table: Home never just navigates. */
    @Test fun everyStateHomeButtonIsTheSharedPrimaryAction() {
        listOf(
            SpaceState.NoProfile, SpaceState.ForeignProfile(999), SpaceState.OrphanProfile(22), SpaceState.Provisioning(22),
            SpaceState.HalfProvisioned(22, false, null), SpaceState.HalfProvisioned(22, false, false),
            SpaceState.Inactive(22), SpaceState.Locked(22), SpaceState.BridgeDown(22, SpaceBridgeCause.TimedOut), SpaceState.Healthy(22),
        ).forEach { state ->
            assertEquals("home action of $state", com.yzddmr6.prismspace.prism.compose.space.primaryAction(state), home(state).primaryAction)
        }
    }
}
