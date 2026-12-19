package dev.emili.landrop

import dev.emili.landrop.core.PairingLink
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.db.createInMemoryDatabase
import dev.emili.landrop.core.net.LanDropApi
import dev.emili.landrop.core.net.pinnedHttpClient
import dev.emili.landrop.core.sync.FileStore
import dev.emili.landrop.core.sync.IncomingFile
import dev.emili.landrop.core.sync.SyncEngine
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.content.OutgoingContent
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import io.ktor.network.tls.certificates.buildKeyStore
import io.ktor.network.tls.certificates.saveToFile

/** Real sockets against the real server: limits, TLS, refusal before TLS, and what ends up in the audit log. */
class ServerSecurityTest {
    private class Event(val name: String, val fields: Map<String, Any?>)

    private val tmp = Files.createTempDirectory("landrop-sec").toFile()
    private val identity = Identity.loadOrCreate(File(tmp, "id"))
    private val events = CopyOnWriteArrayList<Event>()
    private val sink = AuditSink { n, f -> events += Event(n, f.toMap()) }
    private val db = createInMemoryDatabase()
    private val pairing = PairingManager(audit = sink)
    private val inbox = File(tmp, "inbox")
    private val port = ServerSocket(0).use { it.localPort }
    @Volatile private var free = Long.MAX_VALUE / 2
    @Volatile private var allow = true
    @Volatile private var wake: WakePing? = null
    private val server = startServer(
        identity, port,
        ServerContext({ "desk" }, db, pairing, inbox, allowPeer = { allow }, audit = sink, freeBytes = { free }, waitTimeoutMs = 200, wake = { wake }, stallTimeoutMs = 1500),
    )
    private val base = "https://127.0.0.1:$port"
    private val client: HttpClient = pinnedHttpClient(identity.fingerprint).config { expectSuccess = false }
    private val phoneDb = createInMemoryDatabase()
    private val phone = SyncEngine(phoneDb, object : FileStore {
        override fun openOutgoing(localPath: String, offset: Long): InputStream = File(localPath).inputStream().also { it.channel.position(offset) }
        override fun deleteOutgoing(localPath: String) { File(localPath).delete() }
        override fun createIncoming(itemId: String, fileName: String, mime: String?): IncomingFile {
            val f = File(tmp, "got-$fileName")
            return object : IncomingFile {
                override val existing = 0L
                override fun open(offset: Long) = FileOutputStream(f, offset > 0)
                override fun commit() = f.absolutePath
                override fun abort() { f.delete() }
            }
        }
    })

    @AfterTest fun stop() {
        client.close()
        server.stop(0, 0)
        tmp.deleteRecursively()
    }

    private suspend fun await(name: String, where: (Event) -> Boolean = { true }): Event {
        repeat(100) {
            events.firstOrNull { it.name == name && where(it) }?.let { return it }
            delay(30)
        }
        throw AssertionError("no $name in ${events.map { it.name to it.fields }}")
    }

    private suspend fun pair(): String {
        phone.pair(PairingLink(listOf("127.0.0.1"), port, identity.fingerprint, pairing.start(), "desk"), "Pixel", UUID.randomUUID().toString())
        return phone.desktop()!!.token
    }

    /** No Content-Length: the limit has to hold while reading. */
    private class Chunked(private val size: Int) : OutgoingContent.WriteChannelContent() {
        override val contentType = ContentType.Application.Json
        override suspend fun writeTo(channel: ByteWriteChannel) {
            val block = ByteArray(1024) { 'a'.code.toByte() }
            repeat(size / 1024) { channel.writeFully(block, 0, block.size) }
        }
    }

    private suspend fun status(call: suspend () -> HttpResponse) = call().status.value

    @Test fun pairBodyIsLimited() = runBlocking<Unit> {
        pairing.start()
        assertEquals(413, status { client.post("$base/pair") { contentType(ContentType.Application.Json); setBody("{\"code\":\"" + "x".repeat(5000) + "\"}") } })
        assertEquals(413, status { client.post("$base/pair") { setBody(Chunked(64 * 1024)) } })
        assertEquals("/pair", await("limit.exceeded").fields["path"])
        assertTrue(pairing.isOpen(), "an oversized request doesn't use up the code")
    }

    @Test fun pairWithoutWindowIsRefusedUnread() = runBlocking<Unit> {
        // Not JSON and not even a valid body: it can only be 403 if nothing parsed it
        assertEquals(403, status { client.post("$base/pair") { contentType(ContentType.Application.Json); setBody("not json") } })
        assertEquals("no_window", await("pair.rejected").fields["reason"])
        assertEquals("127.0.0.1", await("pair.rejected").fields["ip"])
    }

    @Test fun wrongCodeIsAuditedWithoutTheCode() = runBlocking<Unit> {
        val real = pairing.start()
        assertEquals(403, status { client.post("$base/pair") { contentType(ContentType.Application.Json); setBody("{\"code\":\"guess-1234\",\"deviceName\":\"Thief\"}") } })
        assertEquals("wrong_code", await("pair.rejected").fields["reason"])
        val all = events.joinToString { it.fields.toString() }
        assertFalse(real in all)
        assertFalse("guess-1234" in all)
    }

    @Test fun pushTokenNeedsAuthAndTheFeature() = runBlocking<Unit> {
        val token = pair()
        val body = "{\"token\":\"" + "a".repeat(40) + "\"}"
        suspend fun post(auth: String?, b: Any) = status {
            client.post("$base/push-token") { auth?.let { bearerAuth(it) }; contentType(ContentType.Application.Json); setBody(b) }
        }
        assertEquals(404, post(token, body), "off")
        wake = WakePing(db, { PushResult.Sent })
        assertEquals(401, post(null, body))
        assertEquals(401, post("wrong", body))
        assertEquals(400, post(token, "{\"token\":\"short\"}"))
        assertEquals(413, post(token, "{\"token\":\"" + "a".repeat(8000) + "\"}"))
        assertEquals(null, db.peers().all().single().pushToken)
        assertEquals(204, post(token, body))
        assertEquals("a".repeat(40), db.peers().all().single().pushToken)
        await("push.registered")
        assertFalse("a".repeat(40) in events.joinToString { it.fields.toString() }, "the push token stays out of the audit log")
    }

    @Test fun otherLimits() = runBlocking<Unit> {
        val token = pair()
        suspend fun post(path: String, size: Int) = status { client.post("$base$path") { bearerAuth(token); setBody(Chunked(size)) } }
        assertEquals(413, post("/ack", 300 * 1024))
        assertEquals(413, post("/items", 1200 * 1024))
    }

    @Test fun fullDiskRefusesUploadsAndLeavesNothing() = runBlocking<Unit> {
        val token = pair()
        free = 10
        val id = UUID.randomUUID().toString()
        assertEquals(507, status { client.put("$base/files/$id?name=a.bin") { bearerAuth(token); setBody(ByteArray(1000)) } })
        assertTrue(inbox.listFiles().orEmpty().isEmpty())
        assertEquals("a.bin", await("file.failed").fields["name"])
        free = Long.MAX_VALUE / 2
        assertEquals(204, status { client.put("$base/files/$id?name=a.bin") { bearerAuth(token); setBody(ByteArray(1000)) } })
    }

    @Test fun resumeWithoutHashIsRefused() = runBlocking<Unit> {
        val token = pair()
        val id = UUID.randomUUID().toString()
        assertEquals(400, status { client.put("$base/files/$id?name=a.bin&offset=10") { bearerAuth(token); setBody(ByteArray(1000)) } })
        assertEquals(400, status { client.put("$base/files/$id?name=a.bin&offset=10&sha256=nothex") { bearerAuth(token); setBody(ByteArray(1000)) } })
        assertEquals("MissingHashException", await("file.failed").fields["error"])
        assertTrue(inbox.listFiles().orEmpty().none { it.name == "a.bin" })
    }

    @Test fun longNonLatinNameIsKept() = runBlocking<Unit> {
        val token = pair()
        val id = UUID.randomUUID().toString()
        val name = "文".repeat(150) + ".txt" // 454 bytes: over Linux's 255-byte limit before the cap
        assertEquals(204, status { client.put("$base/files/$id") { url.parameters.append("name", name); bearerAuth(token); setBody(ByteArray(1000)) } })
        val kept = inbox.listFiles().orEmpty().single { it.name.endsWith(".txt") }
        assertTrue(kept.name.encodeToByteArray().size <= 240)
        assertEquals(1000, kept.length())
    }

    @Test fun diskFillingUpMidUploadIsCaught() = runBlocking<Unit> {
        val token = pair()
        val id = UUID.randomUUID().toString()
        val body = object : OutgoingContent.WriteChannelContent() {
            override suspend fun writeTo(channel: ByteWriteChannel) {
                val block = ByteArray(1024 * 1024)
                repeat(40) { if (it == 4) free = 10; channel.writeFully(block, 0, block.size) }
            }
        }
        // The server may answer 507 or cut the connection while we're still sending
        val status = runCatching { status { client.put("$base/files/$id?name=big.bin") { bearerAuth(token); setBody(body) } } }.getOrNull()
        assertTrue(status == null || status == 507, "got $status")
        await("file.failed")
        delay(200)
        assertTrue(inbox.listFiles().orEmpty().isEmpty())
    }

    /** Sends [first] bytes, then nothing: a phone that walked out of Wi-Fi range. */
    private class Hangs(private val first: Int) : OutgoingContent.WriteChannelContent() {
        override suspend fun writeTo(channel: ByteWriteChannel) {
            channel.writeFully(ByteArray(first), 0, first)
            channel.flush()
            delay(60_000)
        }
    }

    private suspend fun partSize(id: String, atLeast: Long): Long {
        repeat(100) {
            val n = partFile(inbox, id).length()
            if (n >= atLeast) return n
            delay(30)
        }
        throw AssertionError("part of $id never reached $atLeast")
    }

    @Test fun stalledUploadIsCutAndKeptForResume() = runBlocking<Unit> {
        val token = pair()
        val id = UUID.randomUUID().toString()
        val upload = launch(Dispatchers.IO) {
            runCatching { client.put("$base/files/$id?name=a.bin") { bearerAuth(token); setBody(Hangs(1024 * 1024)) } }
        }
        assertEquals("in", await("transfer.stalled").fields["direction"])
        await("file.failed")
        assertEquals(1024L * 1024, partFile(inbox, id).length(), "kept for the phone to resume")
        val kept = client.get("$base/files/$id/upload") { bearerAuth(token) }.bodyAsText()
        assertTrue("\"received\":1048576" in kept, kept)
        upload.cancel()
    }

    @Test fun retryReplacesTheUploadBeforeIt() = runBlocking<Unit> {
        val token = pair()
        val id = UUID.randomUUID().toString()
        val stuck = launch(Dispatchers.IO) {
            runCatching { client.put("$base/files/$id?name=a.bin") { bearerAuth(token); setBody(Hangs(512 * 1024)) } }
        }
        partSize(id, 512 * 1024)
        // The phone gave up on that one and sends the file again: it must not share the part with the old attempt
        val body = Random(7).nextBytes(3 * 1024 * 1024)
        assertEquals(204, status { client.put("$base/files/$id?name=a.bin") { bearerAuth(token); setBody(body) } })
        assertContentEquals(body, File(db.items().get(id)!!.localPath!!).readBytes())
        await("file.failed")
        assertTrue(events.none { it.name == "transfer.stalled" }, "replaced, not left to stall")
        stuck.cancel()
    }

    @Test fun newIdentityIsModern() {
        assertTrue(identity.certificate.publicKey is ECPublicKey)
        assertEquals("EC-256 SHA256withECDSA", identity.keyType)
        assertFalse(identity.isWeak)
        assertEquals("CN=LanDrop", identity.certificate.subjectX500Principal.name)
    }

    /** What 0.4.1 and older created. */
    private fun oldIdentity(dir: File): Identity {
        dir.mkdirs()
        val ks: KeyStore = buildKeyStore { certificate(Identity.ALIAS) { password = Identity.PASSWORD; domains = listOf("landrop.local"); daysValid = 36500 } }
        ks.saveToFile(File(dir, "identity.p12"), Identity.PASSWORD)
        return Identity.loadOrCreate(dir)
    }

    @Test fun oldIdentityKeepsWorkingUntilRenewed() = runBlocking<Unit> {
        val dir = File(tmp, "old")
        val old = oldIdentity(dir)
        assertTrue(old.isWeak)
        assertTrue(old.keyType.startsWith("RSA-"), old.keyType)
        assertEquals(old.fingerprint, Identity.loadOrCreate(dir).fingerprint, "loading never replaces it")
        val p = ServerSocket(0).use { it.localPort }
        val s = startServer(old, p, ServerContext({ "old" }, createInMemoryDatabase(), PairingManager(), inbox))
        try {
            pinnedHttpClient(old.fingerprint).config { expectSuccess = false }.use { assertEquals(401, it.get("https://127.0.0.1:$p/ping").status.value) }
        } finally {
            s.stop(0, 0)
        }
        val fresh = Identity.rotate(dir, "t1")
        assertNotEquals(old.fingerprint, fresh.fingerprint)
        assertEquals(fresh.fingerprint, Identity.loadOrCreate(dir).fingerprint)
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(File(dir, "identity.p12").toPath())))
        // The backup is the old identity, and no temp files stay behind
        File(dir, "identity.p12.bak-t1").copyTo(File(tmp, "restored/identity.p12"))
        assertEquals(old.fingerprint, Identity.loadOrCreate(File(tmp, "restored")).fingerprint)
        assertEquals(setOf("identity.p12", "identity.p12.bak-t1"), dir.list()!!.toSet())
    }

    @Test fun failedRenewalKeepsTheOldIdentity() {
        val dir = File(tmp, "ro")
        val old = oldIdentity(dir)
        dir.setWritable(false)
        try {
            assertFails { Identity.rotate(dir, "t") }
        } finally {
            dir.setWritable(true)
        }
        assertEquals(old.fingerprint, Identity.loadOrCreate(dir).fingerprint)
    }

    private fun tls(vararg protocols: String): SSLSocket {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), null) }
        return (ctx.socketFactory.createSocket("127.0.0.1", port) as SSLSocket).apply { enabledProtocols = arrayOf(*protocols); soTimeout = 3000 }
    }

    @Test fun onlyTls13() = runBlocking<Unit> {
        tls("TLSv1.2").use { s -> assertFails { s.startHandshake() } }
        assertEquals("127.0.0.1", await("tls.failed").fields["ip"])
        tls("TLSv1.3").use { s ->
            s.startHandshake()
            assertEquals("TLSv1.3", s.session.protocol)
        }
        tls("TLSv1.3").use { s -> // HTTP/2 isn't offered
            s.sslParameters = s.sslParameters.apply { applicationProtocols = arrayOf("h2", "http/1.1") }
            runCatching { s.startHandshake() }
            assertNotEquals("h2", s.applicationProtocol)
        }
    }

    @Test fun nonLocalIsClosedBeforeTls() = runBlocking<Unit> {
        allow = false
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 3000
            // Nothing is ever sent: end of stream or reset
            assertTrue(runCatching { s.getInputStream().read() }.getOrElse { if (it is java.net.SocketTimeoutException) throw it else -1 } == -1)
        }
        assertEquals("127.0.0.1", await("conn.refused").fields["ip"])
        val code = pairing.start()
        assertFails { SyncEngine(createInMemoryDatabase(), noFiles).pair(PairingLink(listOf("127.0.0.1"), port, identity.fingerprint, code, "d"), "Remote") }
        assertTrue(events.none { it.name == "conn.open" || it.name == "request" })
    }

    @Test fun nonLocalIsAlsoRefusedAtHttpLevel() = testApplication {
        application { landropModule(ServerContext({ "d" }, db, pairing, inbox, allowPeer = { false }, audit = sink)) }
        assertEquals(403, client.get("/ping").status.value)
    }

    @Test fun portScanAndGarbageAreAudited() = runBlocking<Unit> {
        Socket("127.0.0.1", port).close()
        assertEquals("closed before handshake", await("tls.failed").fields["error"])
        Socket("127.0.0.1", port).use { it.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray()); Thread.sleep(200) }
        await("tls.failed") { it.fields["error"] != "closed before handshake" }
        assertTrue(await("conn.close") { (it.fields["in"] as Long) > 0 }.fields["requests"] == 0)
    }

    @Test fun badTokenIsAuditedWithoutTheToken() = runBlocking<Unit> {
        assertEquals(401, status { client.get("$base/outbox?secret=query-value") { bearerAuth("stolen-token-value") } })
        assertEquals("unknown token", await("auth.failed").fields["reason"])
        val request = await("request") { it.fields["path"] == "/outbox" }
        assertEquals(401, request.fields["status"])
        val all = events.joinToString { it.fields.toString() }
        assertFalse("stolen-token-value" in all)
        assertFalse("query-value" in all)
    }

    @Test fun transfersLeaveATrailWithoutContents() = runBlocking<Unit> {
        val token = pair()
        assertEquals("Pixel", await("pair.ok").fields["peer"])
        val bytes = ByteArray(200_000) { it.toByte() }
        val out = File(tmp, "up.bin").apply { writeBytes(bytes) }
        phoneDb.items().insert(ItemEntity(UUID.randomUUID().toString(), 1, Direction.OUT, Kind.FILE, "desk", fileName = "up.bin", size = bytes.size.toLong(), localPath = out.absolutePath))
        phoneDb.items().insert(ItemEntity(UUID.randomUUID().toString(), 2, Direction.OUT, Kind.TEXT, "desk", text = "my private words"))
        val down = File(tmp, "down.bin").apply { writeBytes(bytes) }
        db.items().insert(ItemEntity(UUID.randomUUID().toString(), 3, Direction.OUT, Kind.FILE, "Pixel", fileName = "down.bin", size = bytes.size.toLong(), localPath = down.absolutePath))
        phone.syncNow()

        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        await("file.received").let {
            assertEquals("up.bin", it.fields["name"])
            assertEquals(sha, it.fields["sha256"])
            assertEquals("Pixel", it.fields["peer"])
        }
        assertEquals(sha, await("file.sent").fields["sha256"])
        assertEquals("down.bin", await("file.acked").fields["name"])
        assertEquals("my private words".length, await("text.received").fields["length"])
        val put = await("request") { it.fields["method"] == "PUT" }
        assertEquals("Pixel", put.fields["peer"])
        assertTrue((put.fields["conn"] as Long) > 0, "requests are tied to their connection")
        val all = events.joinToString { it.fields.toString() }
        assertFalse("my private words" in all)
        assertFalse(token in all)
    }

    @Test fun pollingIsNotLogged() = runBlocking<Unit> {
        val token = pair()
        val api = LanDropApi(client, token)
        api.ping(base)
        api.waitForItems(base)
        delay(200)
        assertTrue(events.none { it.name == "request" && (it.fields["path"] == "/ping" || it.fields["path"] == "/wait") })
        phone.unpair()
        assertEquals("phone", await("unpair").fields["by"])
    }

    private val noFiles = object : FileStore {
        override fun openOutgoing(localPath: String, offset: Long) = error("unused")
        override fun deleteOutgoing(localPath: String) = Unit
        override fun createIncoming(itemId: String, fileName: String, mime: String?) = error("unused")
    }
}
