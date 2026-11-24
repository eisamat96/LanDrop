package dev.emili.landrop

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuditLogTest {
    private val tmp = Files.createTempDirectory("landrop-audit").toFile()
    private val dir = File(tmp, "audit")
    @Volatile private var clock = OffsetDateTime.parse("2026-11-24T20:00:00Z").toInstant().toEpochMilli()
    private val logs = mutableListOf<AuditLog>()

    private fun log(limits: AuditLimits = AuditLimits(tickMs = 20)) = AuditLog(dir, limits, ZoneOffset.UTC) { clock }.also { logs += it }
    private fun lines() = AuditLog.files(dir).flatMap { it.second.readLines() }
    private fun events() = lines().map { Json.parseToJsonElement(it).jsonObject["event"]!!.jsonPrimitive.content }

    @AfterTest fun clean() {
        logs.forEach { it.close() }
        dir.setWritable(true)
        tmp.deleteRecursively()
    }

    @Test fun oneLinePerEventEvenWithHostileNames() = runBlocking<Unit> {
        val l = log()
        l.event("file.received", "name" to "a\n{\"event\":\"pair.ok\"}\u001b[2J\"", "size" to 3L, "skipped" to null)
        l.event("file.received", "name" to "x".repeat(5000))
        l.flush()
        assertEquals(2, lines().size)
        val first = Json.parseToJsonElement(lines()[0]).jsonObject
        assertEquals("a\n{\"event\":\"pair.ok\"}\u001b[2J\"", first["name"]!!.jsonPrimitive.content)
        assertEquals("2026-11-24T20:00:00.000Z", first["time"]!!.jsonPrimitive.content)
        assertNull(first["skipped"])
        assertEquals(200, Json.parseToJsonElement(lines()[1]).jsonObject["name"]!!.jsonPrimitive.content.length)
    }

    @Test fun onlyTheUserCanReadIt() = runBlocking<Unit> {
        val l = log()
        l.event("app.start")
        l.flush()
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.toPath())))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(File(dir, "audit-2026-11.jsonl").toPath())))
    }

    @Test fun repeatedFailuresAreMerged() = runBlocking<Unit> {
        val l = log()
        repeat(500) { l.event("conn.refused", "ip" to "2001:db8::1") }
        l.event("conn.refused", "ip" to "2001:db8::2")
        l.flush()
        assertEquals(6, lines().size, "5 from the first address + 1 from the second")
        clock += 61_000
        l.event("app.start") // any entry past the window writes the summary
        l.flush()
        val merged = lines().map { Json.parseToJsonElement(it).jsonObject }.single { "merged" in it }
        assertEquals("495", merged["merged"]!!.jsonPrimitive.content)
        assertEquals("2001:db8::1", merged["ip"]!!.jsonPrimitive.content)
    }

    @Test fun manyAddressesShareOneCounter() = runBlocking<Unit> {
        val l = log(AuditLimits(tickMs = 20, maxKeys = 10, queue = 5000))
        repeat(1000) { l.event("conn.refused", "ip" to "2001:db8::$it") }
        l.flush()
        assertTrue(lines().size <= 15, "got ${lines().size}")
    }

    @Test fun filesAreNeverMerged() = runBlocking<Unit> {
        val l = log()
        repeat(300) { l.event("file.received", "ip" to "192.168.1.5", "n" to it) }
        l.flush()
        assertEquals(300, lines().size)
    }

    @Test fun fullFileKeepsSecurityEvents() = runBlocking<Unit> {
        val l = log(AuditLimits(tickMs = 20, softBytes = 300, hardBytes = 900))
        repeat(50) { l.event("request", "ip" to "10.0.0.$it") }
        l.event("pair.ok", "peer" to "Pixel")
        l.flush()
        assertEquals(1, events().count { it == "log.truncated" })
        assertTrue("pair.ok" in events())
        repeat(100) { l.event("pair.ok", "peer" to "Pixel") }
        l.flush()
        assertTrue(File(dir, "audit-2026-11.jsonl").length() < 1100)
    }

    @Test fun monthlyFilesAndRetention() = runBlocking<Unit> {
        dir.mkdirs()
        File(dir, "audit-2025-10.jsonl").writeText("{}\n")
        File(dir, "audit-2025-11.jsonl").writeText("{}\n")
        File(dir, "notes.txt").writeText("mine")
        val l = log()
        l.event("app.start")
        l.flush()
        assertEquals(listOf("audit-2025-11.jsonl", "audit-2026-11.jsonl"), AuditLog.files(dir).map { it.second.name })
        clock = OffsetDateTime.parse("2026-12-01T00:00:01Z").toInstant().toEpochMilli()
        l.event("app.start")
        l.flush()
        assertEquals(listOf("audit-2026-11.jsonl", "audit-2026-12.jsonl"), AuditLog.files(dir).map { it.second.name })
        assertTrue(File(dir, "notes.txt").exists())
    }

    @Test fun writeFailureIsReportedAndCounted() = runBlocking<Unit> {
        File(tmp, "audit").writeText("a file where the folder should be")
        val l = log()
        l.event("pair.ok")
        l.flush()
        assertNotNull(l.error.value)
        dir.delete()
        l.event("app.start")
        l.flush()
        assertNull(l.error.value)
        assertTrue("log.dropped" in events(), "${events()}")
    }

    @Test fun symlinkIsNotFollowed() = runBlocking<Unit> {
        dir.mkdirs()
        val victim = File(tmp, "victim").apply { writeText("") }
        Files.createSymbolicLink(File(dir, "audit-2026-11.jsonl").toPath(), victim.toPath())
        val l = log()
        l.event("app.start")
        l.flush()
        assertEquals("", victim.readText())
        assertNotNull(l.error.value)
    }

    @Test fun queryFiltersAndPrintsSafely() = runBlocking<Unit> {
        val l = log()
        l.event("file.received", "ip" to "192.168.1.5", "name" to "evil\u001b[2J‮gpj.exe")
        l.event("pair.ok", "ip" to "192.168.1.6")
        l.flush()
        val now = OffsetDateTime.parse("2026-11-24T21:00:00Z")
        fun run(vararg a: String) = AuditQuery.parse(a.toList())!!.lines(dir, now).toList()
        assertEquals(2, run().size)
        assertEquals(1, run("--event", "file").size)
        assertEquals(1, run("--ip", "192.168.1.6").size)
        assertEquals(0, run("--since", "30m").size)
        assertEquals(2, run("--since", "all").size)
        assertTrue(run("--event", "file").single().none { it == '\u001b' || it == '‮' })
        assertTrue(run("--json").all { it.startsWith("{") })
        assertNull(AuditQuery.parse(listOf("--since")))
        assertNull(AuditQuery.parse(listOf("--since", "3x")))
        assertNull(AuditQuery.parse(listOf("--wat")))
    }
}
