package com.yzddmr6.prismspace.analytics

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.content.FileProvider
import com.yzddmr6.prismspace.PrismApplication
import com.yzddmr6.prismspace.util.Users
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class DiagnosticSection(
    val title: String,
    val body: String,
)

internal data class DiagnosticSnapshotSession(val token: String, val totalLength: Long)
internal data class DiagnosticSnapshotChunk(val bytes: ByteArray, val eof: Boolean)

internal class DiagnosticSnapshotLeaseRegistry(
    private val maxActive: Int,
    private val ttlMs: Long,
) {
    private val lastAccessByToken = mutableMapOf<String, Long>()

    init {
        require(maxActive > 0)
        require(ttlMs > 0L)
    }

    fun expire(nowMs: Long): Set<String> {
        val expired = lastAccessByToken
            .filterValues { lastAccessMs -> nowMs - lastAccessMs >= ttlMs }
            .keys
            .toSet()
        expired.forEach(lastAccessByToken::remove)
        return expired
    }

    fun hasCapacity(): Boolean = lastAccessByToken.size < maxActive

    fun acquire(token: String, nowMs: Long): Boolean {
        if (token in lastAccessByToken || !hasCapacity()) return false
        lastAccessByToken[token] = nowMs
        return true
    }

    fun touch(token: String, nowMs: Long): Boolean {
        val lastAccessMs = lastAccessByToken[token] ?: return false
        if (nowMs - lastAccessMs >= ttlMs) {
            lastAccessByToken.remove(token)
            return false
        }
        lastAccessByToken[token] = nowMs
        return true
    }

    fun release(token: String) {
        lastAccessByToken.remove(token)
    }

    fun activeTokens(): Set<String> = lastAccessByToken.keys.toSet()
}

/**
 * Low-overhead local diagnostic log.
 *
 * Runtime logging is async and bounded to 2 MiB per user/process data dir. Export builds a text file
 * instead of using Intent.EXTRA_TEXT, because a useful diagnostic payload is larger than Binder's
 * practical extra-size limit.
 */
object DiagnosticLog {
    const val MAX_ROLLING_BYTES: Int = 2 * 1024 * 1024

    internal val TRIM_MARKER: ByteArray =
        "\n--- PrismSpace diagnostic log truncated; newest entries retained within 2 MiB budget ---\n".toByteArray(Charsets.UTF_8)

    private const val DIR = "diagnostics"
    private const val ROLLING_FILE = "prismspace-rolling.log"
    private const val EXPORT_PREFIX = "prismspace-diagnostics-"
    private const val MAX_EXPORT_FILES = 2
    private const val MAX_SNAPSHOT_SESSIONS = 2
    private const val SNAPSHOT_TTL_MS = 10 * 60 * 1_000L
    private const val TRIM_HEADROOM_BYTES = 128 * 1024
    private const val LOGCAT_MAX_BYTES = 1 * 1024 * 1024
    private const val LOGCAT_TIMEOUT_MS = 1_500L
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "PrismDiagnosticLog").apply { isDaemon = true }
    }
    private val snapshotSessions = DiagnosticSnapshotSessions(MAX_SNAPSHOT_SESSIONS, SNAPSHOT_TTL_MS)
    private const val MEMORY_TAIL_BYTES = 256 * 1024
    private val memoryTail = MemoryTail(MEMORY_TAIL_BYTES)
    private val changeGate = ChangeGate()

    /** Set once writing the rolling file failed in this process; the export then carries [memoryTail]. */
    @Volatile private var storageFailure: String? = null

    /** Lines written before any context is obtainable (inside the Application constructor). */
    private const val EARLY_CAPACITY = 64

    private val gate = EarlyLogGate(EARLY_CAPACITY) { context, line -> append(context, line) }

    /**
     * Where a not-yet-initialised log gets its context on first write: the Application once attached,
     * which precedes every ContentProvider.onCreate (the incremental profile convergence runs from one).
     */
    internal var contextSource: () -> Context? = { PrismApplication.attachedOrNull() }

    /** Idempotent; the log may already have initialised itself lazily on an earlier write. */
    fun init(context: Context) {
        val attached = gate.attach(context.applicationContext ?: context) ?: return
        recordInitialized("explicit", attached)
    }

    private fun recordInitialized(source: String, attached: EarlyLogGate.Attached) {
        val context = gate.context ?: return
        record("I", "Prism.Diag", "initialized package=${context.packageName} user=${currentUserId()} " +
            "source=$source buffered=${attached.buffered} dropped=${attached.dropped}")
    }

    fun v(tag: String, message: String) { Log.v(tag, message); record("V", tag, message) }
    fun d(tag: String, message: String) { Log.d(tag, message); record("D", tag, message) }
    fun i(tag: String, message: String) { Log.i(tag, message); record("I", tag, message) }
    fun w(tag: String, message: String, t: Throwable? = null) {
        if (t != null) Log.w(tag, message, t) else Log.w(tag, message)
        record("W", tag, message, t)
    }
    fun e(tag: String, message: String, t: Throwable? = null) {
        if (t != null) Log.e(tag, message, t) else Log.e(tag, message)
        record("E", tag, message, t)
    }

    /**
     * State-snapshot lines (space facts, bridge health, screen state): written only when the line
     * for [key] differs from the last one this process wrote. The first line always passes.
     */
    fun onChange(tag: String, key: String, line: String) {
        if (changeGate.changed(key, line)) i(tag, line)
    }

    fun record(level: String, tag: String, message: String, t: Throwable? = null) {
        val line = buildString {
            append(timestamp())
            append(' ')
            append(level.take(1))
            append('/')
            append(tag)
            append(" u=")
            append(currentUserId())
            append(" pid=")
            append(Process.myPid())
            append(": ")
            append(message.replace('\n', ' '))
            if (t != null) {
                append('\n')
                append(Log.getStackTraceString(t))
            }
            append('\n')
        }
        memoryTail.add(line)
        gate.offer(line) { contextSource() }?.let { recordInitialized("lazy", it) }
    }

    /** Ordered by the single-thread executor; the 2 MiB rolling budget is enforced on every append. */
    private fun append(context: Context, line: String) {
        executor.execute {
            runCatching {
                val file = rollingFile(context)
                file.parentFile?.mkdirs()
                file.appendText(line, Charsets.UTF_8)
                if (file.length() > MAX_ROLLING_BYTES) {
                    file.writeBytes(trimToWindowBytes(file.readBytes(), MAX_ROLLING_BYTES - TRIM_HEADROOM_BYTES))
                }
            }.onFailure {
                // Never recursive: the evidence stays in memory and goes into the next export.
                if (storageFailure == null) storageFailure = "append: ${it.javaClass.name}: ${it.message.orEmpty()}"
                Log.w("Prism.Diag", "failed to append diagnostic log", it)
            }
        }
    }

    fun createExportFile(
        context: Context,
        extraSections: List<DiagnosticSection> = emptyList(),
        includeLogcat: Boolean = true,
    ): File {
        val appContext = context.applicationContext
        flush()
        val dir = exportDir(appContext).apply { mkdirs() }
        cleanupOldExports(dir)
        val file = File(dir, "$EXPORT_PREFIX${fileTimestamp()}.txt")
        file.parentFile?.mkdirs()
        file.writeText(buildSnapshotText(appContext, extraSections, includeLogcat), Charsets.UTF_8)
        return file
    }

    /**
     * The complete profile report — rolling app log (2 MiB budget), filtered logcat (1 MiB budget)
     * and the header — built in memory and served in chunks from there. No temporary file is
     * created, so the report is available exactly when the profile's file storage is failing.
     */
    internal fun openChunkedSnapshot(context: Context): DiagnosticSnapshotSession =
        snapshotSessions.open(System.currentTimeMillis()) {
            buildSnapshotText(context.applicationContext, includeLogcat = true).toByteArray(Charsets.UTF_8)
        }.also { i("Prism.Diag", "profile snapshot open bytes=${it.totalLength}") }

    internal fun readChunkedSnapshot(token: String, offset: Long, maxBytes: Int): DiagnosticSnapshotChunk? =
        snapshotSessions.read(token, offset, maxBytes, System.currentTimeMillis())

    internal fun closeChunkedSnapshot(token: String) = snapshotSessions.close(token)

    fun shareUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", file)

    fun buildSnapshotText(
        context: Context,
        extraSections: List<DiagnosticSection> = emptyList(),
        includeLogcat: Boolean = true,
    ): String {
        flush()
        return buildString {
            appendLine("PrismSpace diagnostic report")
            appendLine("Generated: ${timestamp()}")
            appendLine("Package: ${context.packageName}")
            appendLine("Version: ${versionName(context)}")
            appendLine("Android: ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("User: ${currentUserId()}")
            appendLine("Process: pid=${Process.myPid()} uid=${Process.myUid()}")
            appendLine("Rolling log budget: ${MAX_ROLLING_BYTES} bytes per user")
            appendLine()

            extraSections.forEach { section ->
                appendSection(section.title, section.body)
            }

            logSections({ readRollingLog(context) }, memoryTail.snapshot(), storageFailure)
                .forEach { appendSection(it.title, it.body) }
            if (includeLogcat) appendSection("Current logcat snapshot", collectLogcatSnapshot())
        }
    }

    internal fun trimToWindowBytes(input: ByteArray, maxBytes: Int): ByteArray {
        if (input.size <= maxBytes) return input
        if (maxBytes <= TRIM_MARKER.size) return input.copyOfRange(input.size - maxBytes, input.size)
        val tailSize = maxBytes - TRIM_MARKER.size
        val tail = input.copyOfRange(input.size - tailSize, input.size)
        return TRIM_MARKER + tail
    }

    private fun StringBuilder.appendSection(title: String, body: String) {
        appendLine("===== $title =====")
        if (body.isBlank()) appendLine("(empty)") else appendLine(body.trimEnd())
        appendLine()
    }

    private fun readRollingLog(context: Context): String {
        val file = rollingFile(context)
        return if (!file.exists()) "" else file.readText(Charsets.UTF_8)
    }

    private fun collectLogcatSnapshot(): String {
        val out = StringBuilder()
        var bytes = 0
        return runCatching {
            val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "4000")
                .redirectErrorStream(true)
                .start()
            val reader = Thread {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (shouldKeepLogcatLine(line) && bytes < LOGCAT_MAX_BYTES) {
                            val next = "$line\n"
                            val nextBytes = next.toByteArray(Charsets.UTF_8).size
                            if (bytes + nextBytes <= LOGCAT_MAX_BYTES) {
                                out.append(next)
                                bytes += nextBytes
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            if (!process.waitFor(LOGCAT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.destroy()
                out.appendLine("logcat collection timed out after ${LOGCAT_TIMEOUT_MS}ms")
            }
            reader.join(300)
            out.toString()
        }.getOrElse { "Failed to collect logcat: ${it.message ?: it.javaClass.simpleName}" }
    }

    private fun shouldKeepLogcatLine(line: String): Boolean =
        line.contains("Prism", ignoreCase = true) ||
            line.contains("yzddmr6", ignoreCase = true) ||
            line.contains("Shizuku", ignoreCase = true) ||
            line.contains("PackageInstaller", ignoreCase = true) ||
            line.contains("IntentResolver", ignoreCase = true) ||
            line.contains("DocumentsUI", ignoreCase = true) ||
            line.contains("FileExplorer", ignoreCase = true) ||
            line.contains("AndroidRuntime", ignoreCase = true) ||
            line.contains("Analytics", ignoreCase = true)

    private fun rollingFile(context: Context): File = File(exportDir(context), ROLLING_FILE)
    private fun exportDir(context: Context): File = File(context.filesDir, DIR)

    private fun cleanupOldExports(dir: File) {
        val exports = dir.listFiles { file -> file.name.startsWith(EXPORT_PREFIX) && file.name.endsWith(".txt") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        exports.drop(MAX_EXPORT_FILES - 1).forEach { runCatching { it.delete() } }
    }

    private fun flush(timeoutMs: Long = 1_000L) {
        val latch = CountDownLatch(1)
        executor.execute { latch.countDown() }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun timestamp(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSSZ", Locale.US)
        .apply { timeZone = TimeZone.getDefault() }
        .format(Date())

    private fun fileTimestamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())

    private fun currentUserId(): String =
        runCatching { Users.currentId().toString() }.getOrElse { Process.myUserHandle().hashCode().toString() }

    private fun versionName(context: Context): String =
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
            "${info.versionName ?: "unknown"} ($code)"
        }.getOrDefault("unknown")
}
