package com.yzddmr6.prismspace.analytics

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** design D9: the dual-space report is built and served from memory, never from a temp file. */
class DiagnosticSnapshotMemoryTest {

    private val tail = listOf("t1 I/Prism.Bridge u=10: served op=x\n", "t2 W/Prism.Failure u=10: op=y reason=unexpected\n")

    @Test fun unwritableAndUnreadableStorageStillYieldsAReportThatOpensAndReads() {
        // The rolling file cannot be read (creating the directory failed): the export keeps the
        // in-memory lines and the profile_storage_unwritable record.
        val sections = logSections({ throw IOException("mkdirs failed") }, tail, storageFailure = null)
        val text = sections.joinToString("\n") { it.title + "\n" + it.body }
        val sessions = DiagnosticSnapshotSessions(maxActive = 2, ttlMs = 1_000, tokens = { "token" })

        val session = sessions.open(nowMs = 0) { text.toByteArray() }
        val chunk = sessions.read("token", 0, 1 shl 20, nowMs = 1)!!

        assertEquals(text.toByteArray().size.toLong(), session.totalLength)
        assertTrue(chunk.eof)
        val served = String(chunk.bytes)
        assertTrue(served.contains("reason=profile_storage_unwritable"))
        assertTrue(served.contains("op=y reason=unexpected"))
    }

    @Test fun appendFailureAlsoIncludesTheMemoryTail() {
        val sections = logSections({ "rolling" }, tail, storageFailure = "append: java.io.IOException: ENOSPC")
        assertEquals(2, sections.size)
        assertTrue(sections[1].body.contains("detail=append: java.io.IOException: ENOSPC"))
    }

    @Test fun healthyStorageHasOnlyTheRollingSection() {
        val sections = logSections({ "rolling" }, tail, storageFailure = null)
        assertEquals(listOf("rolling"), sections.map { it.body })
    }

    @Test fun sessionsExpireAreCappedAndClose() {
        var next = 0
        val sessions = DiagnosticSnapshotSessions(maxActive = 1, ttlMs = 100, tokens = { "t${next++}" })
        sessions.open(0) { ByteArray(3) }
        assertTrue(runCatching { sessions.open(1) { ByteArray(3) } }.isFailure)
        assertNull(sessions.read("t0", 0, 10, nowMs = 200))
        sessions.open(201) { ByteArray(3) }
        sessions.close("t1")
        assertNull(sessions.read("t1", 0, 10, nowMs = 202))
        assertNull(sessions.read("nope", -1, 10, nowMs = 202))
    }

    @Test fun memoryTailKeepsTheNewestLinesWithinBudget() {
        val memory = MemoryTail(maxBytes = 10)
        listOf("aaaa", "bbbb", "cccc").forEach(memory::add)
        assertEquals(listOf("bbbb", "cccc"), memory.snapshot())
    }
}
