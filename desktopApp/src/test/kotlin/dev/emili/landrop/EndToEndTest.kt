package dev.emili.landrop

import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.PingResponse
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.db.createInMemoryDatabase
import dev.emili.landrop.core.net.pinnedHttpClient
import dev.emili.landrop.core.sync.FileStore
import dev.emili.landrop.core.sync.IncomingFile
import dev.emili.landrop.core.sync.PairingException
import dev.emili.landrop.core.sync.SyncEngine
import dev.emili.landrop.core.sync.SyncResult
import io.ktor.client.call.body
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileOutputStream
import java.net.ServerSocket
import java.nio.file.Files
import java.util.UUID
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Real Netty HTTPS server + the phone's SyncEngine over pinned TLS on loopback. */
class EndToEndTest {
    private val tmp = Files.createTempDirectory("landrop-e2e").toFile()
    private val identity = Identity.loadOrCreate(File(tmp, "desktop"))
    private val port = ServerSocket(0).use { it.localPort }
    private val desktopDb = createInMemoryDatabase()
    private val pairing = PairingManager()
    private val inbox = File(tmp, "inbox")
    private val received = mutableListOf<ItemEntity>()
    @Volatile private var wake: WakePing? = null
    @Volatile private var deskName = "desk"
    private val audit = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Map<String, Any?>>>()
    private val server = startServer(
        identity, port,
        ServerContext({ deskName }, desktopDb, pairing, inbox, onReceived = { received += it }, waitTimeoutMs = 600, wake = { wake }, audit = { n, f -> audit += n to f.toMap() }),
    )

    private val phoneDb = createInMemoryDatabase()
    private val phoneFiles = TempFileStore(File(tmp, "phone"))
    private var pushToken: String? = "a".repeat(40)
    private var tokenAsked = 0
    private val phone = SyncEngine(phoneDb, phoneFiles, pushToken = { tokenAsked++; pushToken })

    private val desktopApp get() = TestDesktop(desktopDb)

    @AfterTest fun stop() {
        server.stop(0, 0)
        tmp.deleteRecursively()
    }

    private fun link(code: String = pairing.start(), hosts: List<String> = listOf("127.0.0.1")) =
        dev.emili.landrop.core.PairingLink(hosts, port, identity.fingerprint, code, "desk")

    private fun paired() = runBlocking { phone.pair(link(), "Pixel") }

    @Test fun identityIsStable() = assertEquals(identity.fingerprint, Identity.loadOrCreate(File(tmp, "desktop")).fingerprint)

    @Test fun wrongPinIsRejected() = runBlocking {
        pinnedHttpClient("00".repeat(32)).use { client ->
            val e = assertFails { client.get("https://127.0.0.1:$port/ping") }
            assertTrue(generateSequence(e) { it.cause }.any { "pin mismatch" in (it.message ?: "") }, "got $e")
        }
    }

    @Test fun pingNeedsToken() = runBlocking {
        pinnedHttpClient(identity.fingerprint).use { client ->
            val e = assertFails { client.get("https://127.0.0.1:$port/ping") }
            assertEquals(HttpStatusCode.Unauthorized, (e as ClientRequestException).response.status)
        }
    }

    @Test fun pairingCodeIsSingleUse() = runBlocking {
        val code = pairing.start()
        assertEquals("desk", phone.pair(link(code), "Pixel"))
        val e = assertFails { SyncEngine(createInMemoryDatabase(), phoneFiles).pair(link(code), "Thief") }
        assertIs<PairingException>(e)
        assertEquals(1, desktopDb.peers().all().size)
        // The token is stored hashed on the desktop
        assertTrue(desktopDb.peers().all().single().token != phone.desktop()!!.token)
    }

    @Test fun rePairingSameInstallReplacesIt() = runBlocking {
        val id = UUID.randomUUID().toString()
        phone.pair(link(), "Pixel", id)
        phone.pair(link(), "Pixel", id)
        assertEquals(1, desktopDb.peers().all().size)
        assertIs<SyncResult.Done>(phone.syncNow(), "the newest token works")
        Unit
    }

    private val noSend = WakePing(desktopDb, { PushResult.Sent })

    @Test fun pushTokenIsOnlyGivenWhenAsked() = runBlocking {
        paired()
        assertIs<SyncResult.Done>(phone.syncNow())
        assertEquals(0, tokenAsked, "wake ping off: the phone doesn't even ask Google for a token")
        wake = noSend
        assertIs<SyncResult.Done>(phone.syncNow())
        assertEquals(pushToken, desktopDb.peers().all().single().pushToken)
        assertEquals(pushToken, phone.desktop()!!.pushToken)
    }

    @Test fun changedOrLostPushTokenIsRegisteredAgain() = runBlocking {
        paired()
        wake = noSend
        phone.syncNow()
        pushToken = "b".repeat(40)
        phone.syncNow()
        assertEquals(pushToken, desktopDb.peers().all().single().pushToken, "changed on the phone")
        desktopDb.peers().clearPushTokens()
        phone.syncNow()
        assertEquals(pushToken, desktopDb.peers().all().single().pushToken, "lost on the desktop")
    }

    @Test fun rePairingForgetsThePushToken() = runBlocking {
        val id = UUID.randomUUID().toString()
        wake = noSend
        phone.pair(link(), "Pixel", id)
        phone.syncNow()
        phone.pair(link(), "Pixel", id)
        assertEquals(null, desktopDb.peers().all().single().pushToken)
        assertEquals(null, phone.desktop()!!.pushToken)
    }

    @Test fun brokenPushTokenDoesNotBreakSync() = runBlocking {
        paired()
        wake = noSend
        pushToken = "not valid" // the desktop answers 400
        assertIs<SyncResult.Done>(phone.syncNow())
        assertEquals(null, desktopDb.peers().all().single().pushToken)
        pushToken = null // no Play services
        assertIs<SyncResult.Done>(phone.syncNow())
        Unit
    }

    @Test fun unpairRemovesPhoneOnDesktop() = runBlocking {
        phone.pair(link(), "Pixel", UUID.randomUUID().toString())
        phone.unpair()
        assertTrue(desktopDb.peers().all().isEmpty())
        assertEquals(null, phone.desktop())
    }

    @Test fun unpairWorksOffline() = runBlocking {
        paired()
        server.stop(0, 0)
        phone.unpair()
        assertEquals(null, phone.desktop())
    }

    @Test fun skipsUnreachableHostsWhenPairing() = runBlocking {
        assertEquals("desk", phone.pair(link(hosts = listOf("192.0.2.1", "127.0.0.1")), "Pixel"))
    }

    @Test fun unpairedAndUnreachable() = runBlocking {
        assertEquals(SyncResult.NotPaired, phone.syncNow())
        paired()
        server.stop(0, 0)
        assertEquals(SyncResult.Unreachable, phone.syncNow())
    }

    @Test fun revokedTokenIsUnauthorized() = runBlocking {
        paired()
        desktopDb.peers().delete(desktopDb.peers().all().single())
        assertEquals(SyncResult.Unauthorized, phone.syncNow())
    }

    @Test fun textBothWaysAndIdempotent() = runBlocking {
        paired()
        val id = UUID.randomUUID().toString()
        phoneDb.items().insert(ItemEntity(id, 1, Direction.OUT, Kind.LINK, "desk", text = "https://example.com"))
        desktopApp.queueText("hello phone")

        val r = assertIs<SyncResult.Done>(phone.syncNow())
        assertEquals(1, r.sent)
        assertEquals(listOf("hello phone"), r.received.map { it.text })
        assertEquals("https://example.com", desktopDb.items().get(id)!!.text)
        assertEquals(1, received.size)
        assertTrue(phoneDb.items().get(id)!!.delivered)
        assertTrue(desktopDb.items().pendingOut().isEmpty(), "acked items leave the outbox")

        // Re-sending the same id (lost response) doesn't duplicate on the desktop
        phoneDb.items().update(phoneDb.items().get(id)!!.copy(delivered = false))
        assertIs<SyncResult.Done>(phone.syncNow())
        assertEquals(1, received.size)
        assertEquals(2, desktopDb.items().observeAllOnce().size)
    }

    @Test fun filesBothWaysStream() = runBlocking {
        paired()
        val big = Random(1).nextBytes(5 * 1024 * 1024 + 123)
        val phoneOut = File(tmp, "phone-out.bin").apply { writeBytes(big) }
        val id = UUID.randomUUID().toString()
        phoneDb.items().insert(
            ItemEntity(id, 1, Direction.OUT, Kind.FILE, "desk", fileName = "../evil name.bin", mime = "application/octet-stream", size = big.size.toLong(), localPath = phoneOut.absolutePath),
        )
        val deskFile = File(tmp, "photo.jpg").apply { writeBytes(Random(2).nextBytes(300_000)) }
        desktopApp.queueFile(deskFile)

        val r = assertIs<SyncResult.Done>(phone.syncNow())
        assertEquals(1, r.sent)
        val stored = File(desktopDb.items().get(id)!!.localPath!!)
        assertEquals(inbox, stored.parentFile)
        assertEquals("evil name.bin", stored.name)
        assertContentEquals(big, stored.readBytes())
        assertTrue(!phoneOut.exists(), "outgoing cache copy is removed after upload")
        assertTrue(inbox.listFiles()!!.none { it.name.endsWith(".part") })

        val got = r.received.single()
        assertContentEquals(deskFile.readBytes(), File(got.localPath!!).readBytes())
        assertTrue(desktopDb.items().pendingOut().isEmpty())
    }

    @Test fun downloadResumesFromWhatThePhoneKept() = runBlocking {
        paired()
        val deskBytes = Random(3).nextBytes(9 * 1024 * 1024 + 7)
        val deskFile = File(tmp, "big.zip").apply { writeBytes(deskBytes) }
        desktopApp.queueFile(deskFile)
        val id = desktopDb.items().pendingOut().single().id
        // An earlier attempt got 1 MB + 3 bytes. Marker bytes, so the result shows the desktop really sent only the rest
        val kept = ByteArray(1024 * 1024 + 3) { 0x5a }
        phoneFiles.partOf(id).writeBytes(kept)
        val large = mutableListOf<String>()

        val r = assertIs<SyncResult.Done>(phone.syncNow(onLargeTransfer = { large += it }))
        assertContentEquals(kept + deskBytes.copyOfRange(kept.size, deskBytes.size), File(r.received.single().localPath!!).readBytes())
        assertEquals(listOf("big.zip"), large)
        assertTrue(!phoneFiles.partOf(id).exists())
    }

    private suspend fun queuePhoneFile(bytes: ByteArray): String {
        val phoneOut = File(tmp, "phone-${UUID.randomUUID()}.bin").apply { writeBytes(bytes) }
        val id = UUID.randomUUID().toString()
        phoneDb.items().insert(
            ItemEntity(id, 1, Direction.OUT, Kind.FILE, "desk", fileName = "big.bin", mime = "application/octet-stream", size = bytes.size.toLong(), localPath = phoneOut.absolutePath),
        )
        return id
    }

    @Test fun uploadResumesFromWhatTheDesktopKept() = runBlocking {
        paired()
        val big = Random(4).nextBytes(9 * 1024 * 1024 + 11)
        val id = queuePhoneFile(big)
        inbox.mkdirs()
        val kept = 2 * 1024 * 1024
        partFile(inbox, id).writeBytes(big.copyOfRange(0, kept))

        val r = assertIs<SyncResult.Done>(phone.syncNow())
        assertEquals(1, r.sent)
        assertContentEquals(big, File(desktopDb.items().get(id)!!.localPath!!).readBytes())
        val got = audit.single { it.first == "file.received" }.second
        assertEquals(kept.toLong(), got["from"], "only the rest was sent")
        assertTrue(inbox.listFiles()!!.none { it.name.endsWith(".part") })
    }

    @Test fun resumeOntoBadBytesIsCaughtAndSentAgain() = runBlocking {
        paired()
        val big = Random(5).nextBytes(9 * 1024 * 1024 + 11)
        val id = queuePhoneFile(big)
        inbox.mkdirs()
        // Right length, wrong content: what two attempts writing one part used to leave
        partFile(inbox, id).writeBytes(ByteArray(2 * 1024 * 1024) { 0x5a })

        val r = assertIs<SyncResult.Done>(phone.syncNow())
        assertEquals(1, r.sent)
        assertContentEquals(big, File(desktopDb.items().get(id)!!.localPath!!).readBytes())
        assertEquals("HashMismatchException", audit.single { it.first == "file.failed" }.second["error"])
        assertEquals(null, audit.single { it.first == "file.received" }.second["from"], "sent again from the start")
        assertEquals(1, inbox.listFiles()!!.count { !it.name.startsWith(".") })
    }

    @Test fun missingDesktopFileIsSkipped() = runBlocking {
        paired()
        val f = File(tmp, "gone.txt").apply { writeText("x") }
        desktopApp.queueFile(f)
        f.delete()
        val r = assertIs<SyncResult.Done>(phone.syncNow())
        assertTrue(r.received.isEmpty())
        assertEquals("File no longer exists", desktopDb.items().pendingOut().single().error)
    }

    @Test fun duplicateNamesGetSuffixes() {
        inbox.mkdirs()
        File(inbox, "a.txt").writeText("1")
        assertEquals("a (1).txt", freeName(inbox, "a.txt").name)
    }

    @Test fun renamedDesktopReachesPhone() = runBlocking {
        paired()
        deskName = "workstation"
        phone.syncNow()
        assertEquals("workstation", phone.desktop()!!.name)
    }

    @Test fun waitAnswersWhenSomethingIsQueued() = runBlocking {
        paired()
        val token = phone.desktop()!!.token
        pinnedHttpClient(identity.fingerprint).use { client ->
            val api = dev.emili.landrop.core.net.LanDropApi(client, token)
            assertEquals(0, api.waitForItems("https://127.0.0.1:$port")) // nothing: times out with 0
            val waiting = async { api.waitForItems("https://127.0.0.1:$port") }
            kotlinx.coroutines.delay(150)
            desktopApp.queueText("ping me")
            assertEquals(1, waiting.await())
        }
    }

    @Test fun watchTriggersSync() = runBlocking {
        paired()
        desktopApp.queueText("arrives by itself")
        val synced = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = launch(kotlinx.coroutines.Dispatchers.IO) { phone.watch(retryMs = 100) { phone.syncNow(); synced.complete(Unit) } }
        kotlinx.coroutines.withTimeout(5_000) { synced.await() }
        job.cancel()
        assertTrue(phoneDb.items().observeAllOnce().any { it.text == "arrives by itself" })
    }

    @Test fun renewedIdentityIsReportedNotTrusted() = runBlocking {
        paired()
        server.stop(0, 0)
        val fresh = Identity.rotate(File(tmp, "desktop"), "test")
        val again = startServer(fresh, port, ServerContext({ deskName }, desktopDb, pairing, inbox))
        try {
            assertEquals(SyncResult.IdentityChanged, phone.syncNow())
            assertEquals(identity.fingerprint, phone.desktop()!!.fingerprint, "the pin never changes by itself")
        } finally {
            again.stop(0, 0)
        }
    }

    @Test fun pingReportsName() = runBlocking {
        paired()
        val token = phone.desktop()!!.token
        pinnedHttpClient(identity.fingerprint).use {
            val ping: PingResponse = it.get("https://127.0.0.1:$port/ping") { headers.append("Authorization", "Bearer $token") }.body()
            assertEquals("desk", ping.name)
        }
    }
}

private suspend fun dev.emili.landrop.core.db.ItemDao.observeAllOnce() = observeAll().first()

private class TestDesktop(private val db: dev.emili.landrop.core.db.LanDropDatabase) {
    suspend fun queueText(text: String) =
        db.items().insert(ItemEntity(UUID.randomUUID().toString(), 2, Direction.OUT, Kind.TEXT, "Pixel", text = text))

    suspend fun queueFile(f: File) = db.items().insert(
        ItemEntity(UUID.randomUUID().toString(), 3, Direction.OUT, Kind.FILE, "Pixel", fileName = f.name, mime = "image/jpeg", size = f.length(), localPath = f.absolutePath),
    )
}

private class TempFileStore(private val dir: File) : FileStore {
    init { dir.mkdirs() }
    override fun openOutgoing(localPath: String, offset: Long) = File(localPath).inputStream().also { it.channel.position(offset) }
    override fun deleteOutgoing(localPath: String) { File(localPath).delete() }
    /** Like the MediaStore one: an interrupted download of the same item is picked up again. */
    fun partOf(itemId: String) = File(dir, "$itemId.part")
    override fun createIncoming(itemId: String, fileName: String, mime: String?): IncomingFile {
        val part = partOf(itemId)
        return object : IncomingFile {
            override val existing = if (part.isFile) part.length() else 0
            override fun open(offset: Long) = FileOutputStream(part, offset > 0)
            override fun commit(): String = File(dir, fileName).also { part.renameTo(it) }.absolutePath
            override fun abort() { part.delete() }
        }
    }
}
