package com.yzddmr6.prismspace.prism.compose

import com.yzddmr6.prismspace.clone.CLONE_OPERATION
import com.yzddmr6.prismspace.clone.CloneFallback
import com.yzddmr6.prismspace.clone.cloneFallbackNote
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.vm.testZhResolver
import com.yzddmr6.prismspace.clone.CloneProgress
import com.yzddmr6.prismspace.clone.CloneResult
import com.yzddmr6.prismspace.clone.CloneSource
import com.yzddmr6.prismspace.clone.FakeChannel
import com.yzddmr6.prismspace.clone.FakeClonePorts
import com.yzddmr6.prismspace.clone.ResolveOnce
import com.yzddmr6.prismspace.clone.executor
import com.yzddmr6.prismspace.clone.source
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.vm.BatchCloneCounts
import com.yzddmr6.prismspace.prism.compose.vm.batchCloneFeedback
import com.yzddmr6.prismspace.prism.compose.vm.runBatchClone
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchCloneTest {

    private fun results(vararg outcomes: Pair<String, CloneResult>): (CloneSource) -> Flow<CloneProgress> {
        val map = outcomes.toMap()
        return { s -> flowOf(CloneProgress.Checking, map.getValue(s.pkg)) }
    }

    private fun failed(reason: FailureReason) = CloneResult.Failed(Failure(reason, CLONE_OPERATION))

    // Equivalence with the single add -----------------------------------------------------------

    @Test fun batchRootAddIsTheSingleAddForEveryApp() = runBlocking {
        // 批量 Root 添加：每个应用与单个添加经历完全相同的步骤（含安装后解除挂起与刷新），通道整批只解析一次。
        val ports = FakeClonePorts()
        val channel = FakeChannel.ready(PrivilegedTransport.SU)
        val batch = executor(ports, ResolveOnce(channel))

        val summary = runBatchClone(listOf(source("a"), source("b"), source("c")), batch::add)

        assertEquals(BatchCloneCounts(prepared = 0, installed = 3, failed = 0), summary.counts)
        assertEquals(
            listOf("a", "b", "c").flatMap { listOf("gate", "install:$it:SU", "after:$it:SU") },
            ports.events,
        )
        assertEquals(1, channel.resolves)

        val single = FakeClonePorts()
        executor(single, FakeChannel.ready(PrivilegedTransport.SU)).add(source("a")).collect {}
        assertEquals(ports.events.take(3), single.events)
    }

    @Test fun batchNormalAddPreparesEveryAppLikeTheSingleAdd() = runBlocking {
        val ports = FakeClonePorts()
        val summary = runBatchClone(listOf(source("a"), source("b")), executor(ports, FakeChannel.normal())::add)

        assertEquals(BatchCloneCounts(prepared = 2, installed = 0, failed = 0), summary.counts)
        assertEquals(2, ports.count("record"))
    }

    @Test fun aBatchThatCouldNotUseShizukuSaysSoAndWhy() = runBlocking {
        val ports = FakeClonePorts()
        val batch = executor(ports, ResolveOnce(FakeChannel.unavailable(PrivilegedResolution.Unavailable.Reason.ShizukuNotRunning)))

        val summary = runBatchClone(listOf(source("a"), source("b")), batch::add)

        assertEquals(BatchCloneCounts(prepared = 2, installed = 0, failed = 0), summary.counts)
        val fallback = CloneFallback(PrivilegedTransport.SHIZUKU, FailureReason.ShizukuNotRunning)
        assertEquals(fallback, summary.fallback)
        assertEquals("未使用 Shizuku 模式：Shizuku 没有运行", cloneFallbackNote(fallback, testZhResolver))
    }

    // Space becomes unusable mid-batch ---------------------------------------------------------

    @Test fun spaceUnusableMidBatchStopsAndCountsTheRestWithThatReason() = runBlocking {
        val ports = FakeClonePorts()
        val batch = executor(ports, FakeChannel.normal())
        val add: (CloneSource) -> Flow<CloneProgress> = { s ->
            if (s.pkg == "b") ports.usability = SpaceUsability.Suspended
            batch.add(s)
        }

        val summary = runBatchClone(listOf(source("a"), source("b"), source("c"), source("d")), add)

        assertEquals(BatchCloneCounts(prepared = 1, installed = 0, failed = 3), summary.counts)
        assertEquals(listOf("b", "c", "d"), summary.failures.map { it.first.pkg })
        assertTrue(summary.failures.all { it.second.reason == FailureReason.SpacePaused })
        assertEquals("c and d are never attempted", 2, ports.count("gate"))
        assertEquals(0, ports.events.count { it.contains(":c:") || it.contains(":d:") })
        assertEquals(listOf(FailureReason.SpacePaused), summary.failuresByReason.keys.toList())
    }

    @Test fun otherFailuresDoNotStopTheBatch() = runBlocking {
        val summary = runBatchClone(
            listOf(source("a"), source("bad"), source("c")),
            results("a" to CloneResult.Prepared(), "bad" to failed(FailureReason.SourceUnreadable), "c" to CloneResult.Installed(PrivilegedTransport.SU)),
        )
        assertEquals(BatchCloneCounts(prepared = 1, installed = 1, failed = 1), summary.counts)
    }

    // Summary --------------------------------------------------------------------------------

    @Test fun normalModeStagingCountsAsPreparedNeverCloned() = runBlocking {
        val summary = runBatchClone(
            listOf("a", "b", "c", "d").map(::source),
            results(*listOf("a", "b", "c", "d").map { it to CloneResult.Prepared() }.toTypedArray()),
        )

        assertEquals(BatchCloneCounts(prepared = 4, installed = 0, failed = 0), summary.counts)
        val fb = batchCloneFeedback(summary.counts)
        assertEquals("已为 4 个应用准备安装包，还需在双开空间确认安装", fb.message)
        assertFalse(fb.isError)
    }

    @Test fun mixedOutcomesKeepAllThreeCountersHonest() = runBlocking {
        val summary = runBatchClone(
            listOf(source("rooted"), source("staged"), source("broken")),
            results("rooted" to CloneResult.Installed(PrivilegedTransport.SU), "staged" to CloneResult.Prepared(), "broken" to failed(FailureReason.Unexpected)),
        )

        assertEquals(BatchCloneCounts(prepared = 1, installed = 1, failed = 1), summary.counts)
        val fb = batchCloneFeedback(summary.counts)
        assertEquals("已添加 1 个分身，已准备 1 个（需在双开空间确认安装），1 个失败", fb.message)
        assertTrue(fb.isError)
    }

    @Test fun failuresAreGroupedByReasonForOnePresentationEach() = runBlocking {
        val summary = runBatchClone(
            listOf(source("a"), source("b"), source("c")),
            results("a" to failed(FailureReason.ShizukuNoResponse), "b" to CloneResult.Prepared(), "c" to failed(FailureReason.ShizukuNoResponse)),
        )
        assertEquals(listOf("a", "c"), summary.failuresByReason.getValue(FailureReason.ShizukuNoResponse).map { it.first.pkg })
    }

    @Test fun partialStagingFailureCopy() {
        val fb = batchCloneFeedback(BatchCloneCounts(prepared = 3, installed = 0, failed = 1))
        assertEquals("已为 3 个应用准备安装包，1 个失败；还需在双开空间确认安装", fb.message)
        assertTrue(fb.isError)
    }

    // clone-add: the result must be visible; a run that ends in under a second must not take it away.
    @Test fun theBatchSummaryStaysUntilClosed() {
        assertTrue(batchCloneFeedback(BatchCloneCounts(prepared = 0, installed = 2, failed = 0)).persistent)
        assertTrue(batchCloneFeedback(BatchCloneCounts(prepared = 3, installed = 0, failed = 1)).persistent)
    }

    @Test fun installedCopies() {
        assertEquals("已为 2 个应用添加分身", batchCloneFeedback(BatchCloneCounts(0, 2, 0)).message)
        assertEquals("已为 2 个应用添加分身，1 个失败", batchCloneFeedback(BatchCloneCounts(0, 2, 1)).message)
    }

    @Test fun allFailedCopyClaimsNoSuccess() {
        val fb = batchCloneFeedback(BatchCloneCounts(prepared = 0, installed = 0, failed = 2))
        assertEquals("2 个应用没能添加分身", fb.message)
        assertTrue(fb.isError)
    }

    // Driver ---------------------------------------------------------------------------------

    @Test fun throwingAddCountsAsFailedNotSuccess() = runBlocking {
        val add: (CloneSource) -> Flow<CloneProgress> = { s ->
            flow { if (s.pkg == "boom") error("simulated staging crash") else emit(CloneResult.Prepared()) }
        }

        val summary = runBatchClone(listOf(source("a"), source("boom"), source("c")), add)

        assertEquals(BatchCloneCounts(prepared = 2, installed = 0, failed = 1), summary.counts)
        assertEquals(FailureReason.Unexpected, summary.failures.single().second.reason)
    }

    @Test fun progressNamesTheAppBeingAddedBeforeItsResult() = runBlocking {
        val seen = mutableListOf<Triple<Int, Int, String>>()
        runBatchClone(listOf(source("a"), source("b"), source("c")), results(*arrayOf("a", "b", "c").map { it to CloneResult.Prepared() }.toTypedArray())) { done, total, current ->
            seen += Triple(done, total, current.pkg)
        }

        assertEquals(listOf(Triple(0, 3, "a"), Triple(1, 3, "b"), Triple(2, 3, "c")), seen)
    }
}
