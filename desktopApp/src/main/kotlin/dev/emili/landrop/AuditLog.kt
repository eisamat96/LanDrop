package dev.emili.landrop

import co.touchlab.kermit.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Where security-relevant events go. Never pass tokens, pairing codes, or the contents of texts and
 * links: only metadata. Implementations must not block or throw.
 */
fun interface AuditSink {
    fun event(name: String, fields: List<Pair<String, Any?>>)
}

fun AuditSink.event(name: String, vararg fields: Pair<String, Any?>) = event(name, fields.toList())

val NoAudit = AuditSink { _, _ -> }

/** Size and rate limits, so nobody can fill the disk (or push real events out) by hammering the port. */
data class AuditLimits(
    /** Past this, only security events are written for the rest of the month. */
    val softBytes: Long = 20L * 1024 * 1024,
    /** Past this, nothing is. */
    val hardBytes: Long = 25L * 1024 * 1024,
    val retentionMonths: Long = 12,
    val queue: Int = 2000,
    val windowMs: Long = 60_000,
    /** Failures logged one by one per IP and window; the rest become a count. */
    val failuresPerWindow: Int = 5,
    /** Same, for connections and requests. */
    val trafficPerWindow: Int = 120,
    val maxKeys: Int = 500,
    val tickMs: Long = 5_000,
)

/**
 * Append-only log, one JSON object per line: `audit-YYYY-MM.jsonl` (dir 700, files 600).
 * It is separate from the history database on purpose: clearing the history doesn't erase it.
 */
class AuditLog(
    val dir: File,
    private val limits: AuditLimits = AuditLimits(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val now: () -> Long = System::currentTimeMillis,
) : AuditSink {
    private class Entry(val at: Long, val name: String, val fields: List<Pair<String, Any?>>, val flushed: CompletableDeferred<Unit>? = null)
    private class Window(var start: Long, var count: Int = 0, var merged: Int = 0)

    private val queue = Channel<Entry>(limits.queue)
    private val dropped = AtomicInteger()
    private val windows = LinkedHashMap<Pair<String, String>, Window>()
    private var markedMonth: YearMonth? = null
    private var markedFull = false
    private val _error = MutableStateFlow<String?>(null)
    /** Set while the log can't be written; shown as a banner. */
    val error: StateFlow<String?> = _error
    private val job: Job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { run() }

    override fun event(name: String, fields: List<Pair<String, Any?>>) {
        if (queue.trySend(Entry(now(), name, fields)).isFailure) dropped.incrementAndGet()
    }

    /** Waits until everything queued so far is on disk. */
    suspend fun flush() {
        val done = CompletableDeferred<Unit>()
        queue.send(Entry(now(), "", emptyList(), done))
        done.await()
    }

    fun close() {
        queue.close()
        runBlocking { withTimeoutOrNull(2.seconds) { job.join() } }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun run() {
        prune()
        while (true) {
            // select (not withTimeout around receive) so a timeout can never lose an entry
            val result = select {
                queue.onReceiveCatching { it }
                onTimeout(limits.tickMs.milliseconds) { null }
            }
            expireWindows(all = false)
            if (result == null) continue
            val entry = result.getOrNull() ?: break
            if (entry.flushed != null) {
                writeDropped()
                entry.flushed.complete(Unit)
            } else {
                handle(entry)
            }
        }
        expireWindows(all = true)
        writeDropped()
    }

    private fun handle(e: Entry) {
        writeDropped()
        val budget = when (e.name) {
            in FAILURES -> limits.failuresPerWindow
            in TRAFFIC -> limits.trafficPerWindow
            else -> Int.MAX_VALUE
        }
        if (budget != Int.MAX_VALUE) {
            val ip = e.fields.firstOrNull { it.first == "ip" }?.second?.toString() ?: "-"
            var key = e.name to ip
            // An attacker can own a whole IPv6 /64: past maxKeys, new addresses share one counter
            if (key !in windows && windows.size >= limits.maxKeys) key = e.name to "(others)"
            val w = windows.getOrPut(key) { Window(e.at) }
            if (++w.count > budget) { w.merged++; return }
        }
        write(e.at, e.name, e.fields)
    }

    private fun expireWindows(all: Boolean) {
        val t = now()
        val it = windows.entries.iterator()
        while (it.hasNext()) {
            val (key, w) = it.next()
            if (!all && t - w.start < limits.windowMs) continue
            it.remove()
            if (w.merged > 0) write(t, key.first, listOf("ip" to key.second, "merged" to w.merged, "since" to stamp(w.start)))
        }
    }

    private fun writeDropped() {
        val n = dropped.getAndSet(0)
        if (n > 0 && !write(now(), "log.dropped", listOf("count" to n))) dropped.addAndGet(n)
    }

    private fun stamp(at: Long): String = STAMP.format(Instant.ofEpochMilli(at).atZone(zone))

    private fun write(at: Long, name: String, fields: List<Pair<String, Any?>>): Boolean = try {
        val month = YearMonth.from(Instant.ofEpochMilli(at).atZone(zone))
        if (month != markedMonth) {
            if (markedMonth != null) prune()
            markedMonth = month
            markedFull = false
        }
        val file = File(dir, "audit-$month.jsonl")
        val size = if (file.isFile) file.length() else 0
        when {
            size >= limits.hardBytes -> Unit
            size >= limits.softBytes && name in TRAFFIC -> {
                if (!markedFull) {
                    markedFull = true
                    append(file, line(at, "log.truncated", listOf("bytes" to size)))
                }
            }
            else -> append(file, line(at, name, fields))
        }
        _error.value = null
        true
    } catch (e: Exception) {
        Logger.w { "Audit log write failed: ${e::class.simpleName}" }
        _error.value = "The audit log can't be written (${e::class.simpleName})"
        if (name != "log.dropped") dropped.incrementAndGet()
        false
    }

    private fun line(at: Long, name: String, fields: List<Pair<String, Any?>>): String {
        val map = LinkedHashMap<String, JsonPrimitive>()
        map["time"] = JsonPrimitive(stamp(at))
        map["event"] = JsonPrimitive(name)
        for ((k, v) in fields) {
            map[k] = when (v) {
                null -> continue
                is Number -> JsonPrimitive(v)
                is Boolean -> JsonPrimitive(v)
                else -> JsonPrimitive(v.toString().take(MAX_STRING)) // the encoder escapes newlines: one event, one line
            }
        }
        return JsonObject(map).toString() + "\n"
    }

    private fun append(file: File, line: String) {
        if (!dir.isDirectory) Files.createDirectories(dir.toPath())
        Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------"))
        val mode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        FileChannel.open(
            file.toPath(),
            setOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND, LinkOption.NOFOLLOW_LINKS),
            mode,
        ).use { ch ->
            val buffer = ByteBuffer.wrap(line.toByteArray())
            while (buffer.hasRemaining()) ch.write(buffer)
        }
    }

    /** Deletes month files older than the retention. Only touches names this class creates. */
    private fun prune() {
        val oldest = YearMonth.from(Instant.ofEpochMilli(now()).atZone(zone)).minusMonths(limits.retentionMonths)
        files(dir).filter { (month, _) -> month < oldest }.forEach { (_, f) -> f.delete() }
    }

    companion object {
        private const val MAX_STRING = 200
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
        private val NAME = Regex("""audit-(\d{4}-\d{2})\.jsonl""")

        val FAILURES = setOf("conn.refused", "conn.error", "tls.failed", "auth.failed", "limit.exceeded", "pair.rejected")
        val TRAFFIC = setOf("conn.open", "conn.close", "request")

        /** Month files in [dir], oldest first. */
        fun files(dir: File): List<Pair<YearMonth, File>> = dir.listFiles().orEmpty().mapNotNull { f ->
            NAME.matchEntire(f.name)?.let { m -> runCatching { YearMonth.parse(m.groupValues[1]) }.getOrNull()?.let { it to f } }
        }.sortedBy { it.first }
    }
}
