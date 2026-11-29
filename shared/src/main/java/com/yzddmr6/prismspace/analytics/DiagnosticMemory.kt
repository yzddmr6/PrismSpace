package com.yzddmr6.prismspace.analytics

import java.util.UUID

/**
 * Open diagnostic snapshots held in process memory: [open] builds the bytes once, chunks are read
 * from them, nothing is written to the profile's file storage — so a snapshot can be served exactly
 * when that storage is failing. Session expiry and the concurrency cap are the lease registry's.
 */
internal class DiagnosticSnapshotSessions(
    maxActive: Int,
    ttlMs: Long,
    private val tokens: () -> String = { UUID.randomUUID().toString() },
) {
    private val leases = DiagnosticSnapshotLeaseRegistry(maxActive, ttlMs)
    private val bytesByToken = HashMap<String, ByteArray>()

    @Synchronized
    fun open(nowMs: Long, build: () -> ByteArray): DiagnosticSnapshotSession {
        leases.expire(nowMs).forEach(bytesByToken::remove)
        check(leases.hasCapacity()) { "Too many active diagnostic snapshot sessions" }
        val bytes = build()
        val token = tokens()
        check(leases.acquire(token, nowMs)) { "Diagnostic snapshot session capacity changed unexpectedly" }
        bytesByToken[token] = bytes
        return DiagnosticSnapshotSession(token, bytes.size.toLong())
    }

    @Synchronized
    fun read(token: String, offset: Long, maxBytes: Int, nowMs: Long): DiagnosticSnapshotChunk? {
        if (offset < 0L || maxBytes <= 0) return null
        if (!leases.touch(token, nowMs)) {
            bytesByToken.remove(token)
            return null
        }
        val bytes = bytesByToken[token] ?: return null.also { leases.release(token) }
        return chunkOf(bytes, offset, maxBytes)
    }

    @Synchronized
    fun close(token: String) {
        leases.release(token)
        bytesByToken.remove(token)
    }
}

internal fun chunkOf(bytes: ByteArray, offset: Long, maxBytes: Int): DiagnosticSnapshotChunk {
    if (offset >= bytes.size) return DiagnosticSnapshotChunk(ByteArray(0), eof = true)
    val end = minOf(bytes.size.toLong(), offset + maxBytes).toInt()
    return DiagnosticSnapshotChunk(bytes.copyOfRange(offset.toInt(), end), eof = end >= bytes.size)
}

/** The newest log lines of this process, bounded by [maxBytes]; kept whether or not the file write works. */
internal class MemoryTail(private val maxBytes: Int) {
    private val lines = ArrayDeque<String>()
    private var bytes = 0

    @Synchronized
    fun add(line: String) {
        lines.addLast(line)
        bytes += line.length
        while (bytes > maxBytes && lines.size > 1) bytes -= lines.removeFirst().length
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()
}

/**
 * The log part of a report. When the rolling file cannot be read, or writing to it has failed in
 * this process, the in-memory lines are included together with the `profile_storage_unwritable`
 * record, so the export still carries evidence exactly when the storage is the problem.
 */
internal fun logSections(readRolling: () -> String, memoryTail: List<String>, storageFailure: String?): List<DiagnosticSection> {
    val rolling = runCatching(readRolling)
    val sections = ArrayList<DiagnosticSection>(2)
    sections += DiagnosticSection(
        "Rolling app log for current user",
        rolling.getOrElse { "reason=profile_storage_unwritable rolling log unreadable: ${it.javaClass.name}: ${it.message.orEmpty()}" },
    )
    val failure = rolling.exceptionOrNull()?.let { "read: ${it.javaClass.name}: ${it.message.orEmpty()}" } ?: storageFailure
    if (failure != null) {
        sections += DiagnosticSection(
            "In-memory log of this process (file storage failing)",
            "op=diagnostics.rolling_log reason=profile_storage_unwritable detail=$failure\n" + memoryTail.joinToString(""),
        )
    }
    return sections
}
