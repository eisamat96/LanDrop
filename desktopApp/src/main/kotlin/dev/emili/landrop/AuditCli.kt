package dev.emili.landrop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.time.Duration
import java.time.OffsetDateTime

/** `landrop --audit`: reads the log files directly, so it works with the app closed. */
class AuditQuery(val since: Duration?, val ip: String?, val event: String?, val json: Boolean) {
    companion object {
        /** Null when the arguments don't make sense. */
        fun parse(args: List<String>): AuditQuery? {
            var since: Duration? = Duration.ofDays(7)
            var ip: String? = null
            var event: String? = null
            var json = false
            var i = 0
            while (i < args.size) {
                when (args[i]) {
                    "--json" -> json = true
                    "--since" -> {
                        val v = args.getOrNull(++i) ?: return null
                        since = if (v == "all") null else duration(v) ?: return null
                    }
                    "--ip" -> ip = args.getOrNull(++i) ?: return null
                    "--event" -> event = args.getOrNull(++i) ?: return null
                    else -> return null
                }
                i++
            }
            return AuditQuery(since, ip, event, json)
        }

        private fun duration(s: String): Duration? {
            val n = s.dropLast(1).toLongOrNull()?.takeIf { it in 1..100_000 } ?: return null
            return when (s.last()) { 'm' -> Duration.ofMinutes(n); 'h' -> Duration.ofHours(n); 'd' -> Duration.ofDays(n); else -> null }
        }
    }

    /** [event] matches exactly or as a prefix group: `file` matches `file.received`. */
    fun lines(dir: File, now: OffsetDateTime = OffsetDateTime.now()): Sequence<String> = sequence {
        val from = since?.let { now.minus(it) }
        for ((_, file) in AuditLog.files(dir)) {
            file.bufferedReader().useLines { all ->
                for (raw in all) {
                    val o = runCatching { Json.parseToJsonElement(raw) as JsonObject }.getOrNull() ?: continue
                    val time = o.text("time")?.let { runCatching { OffsetDateTime.parse(it) }.getOrNull() } ?: continue
                    if (from != null && time.isBefore(from)) continue
                    if (ip != null && o.text("ip") != ip) continue
                    val name = o.text("event").orEmpty()
                    if (event != null && name != event && !name.startsWith("$event.")) continue
                    yield(if (json) raw else format(o))
                }
            }
        }
    }

    private fun format(o: JsonObject): String {
        val rest = o.filterKeys { it != "time" && it != "event" }
            .entries.joinToString("  ") { (k, v) -> "$k=${(v as? JsonPrimitive)?.contentOrNull ?: v}" }
        return printable("${o.text("time").orEmpty().take(19).replace('T', ' ')}  ${o.text("event").orEmpty().padEnd(16)} $rest")
    }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
}

/** File and device names come from the network: no terminal escapes or text-direction tricks when printing. */
fun printable(s: String): String = buildString {
    s.forEach { c ->
        val bad = c.isISOControl() || c.category == CharCategory.FORMAT ||
            c.category == CharCategory.LINE_SEPARATOR || c.category == CharCategory.PARAGRAPH_SEPARATOR
        append(if (bad) '�' else c)
    }
}
