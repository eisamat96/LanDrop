package dev.emili.landrop

import com.sun.net.httpserver.HttpServer
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.db.PeerEntity
import dev.emili.landrop.core.db.createInMemoryDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WakePingTest {
    private val db = createInMemoryDatabase()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sent = CopyOnWriteArrayList<String>()
    private val events = CopyOnWriteArrayList<String>()
    @Volatile private var result: () -> PushResult = { PushResult.Sent }
    private val wake = WakePing(db, { sent += it; result() }, { n, _ -> events += n }, settleMs = 100, connectedMs = 400)
    private val token = "t".repeat(40)

    @AfterTest fun stop() { scope.cancel() }

    private suspend fun start(pushToken: String? = token) {
        db.peers().upsert(PeerEntity("p", "Pixel", token = "hash", pairedAt = 1, pushToken = pushToken))
        wake.start(scope)
        delay(150)
    }

    private suspend fun queue(): String {
        val id = UUID.randomUUID().toString()
        db.items().insert(ItemEntity(id, 1, Direction.OUT, Kind.TEXT, "Pixel", text = "x"))
        return id
    }

    @Test fun pingsOnceUntilCollected() = runBlocking {
        start()
        queue(); delay(400)
        assertEquals(listOf(token), sent.toList())
        queue(); delay(400)
        assertEquals(1, sent.size, "still asleep: no second ping")
        wake.collected("p")
        queue(); delay(400)
        assertEquals(2, sent.size, "collected since, so the next item pings")
    }

    @Test fun aBurstIsOnePing() = runBlocking {
        start()
        repeat(5) { queue(); delay(20) }
        delay(400)
        assertEquals(1, sent.size)
    }

    @Test fun nothingWithoutToken() = runBlocking {
        start(pushToken = null)
        queue(); delay(400)
        assertTrue(sent.isEmpty())
    }

    @Test fun connectedPhoneThatCollectsIsNotPinged() = runBlocking {
        start()
        wake.waitOpened("p")
        val id = queue()
        delay(50); wake.waitClosed("p"); wake.collected("p")
        db.items().markDelivered(listOf(id), 1)
        delay(800)
        assertTrue(sent.isEmpty())
    }

    @Test fun slowDownloadIsNotPinged() = runBlocking {
        start()
        queue()
        delay(50); wake.collected("p") // asked for the outbox, still downloading
        delay(800)
        assertTrue(sent.isEmpty())
    }

    @Test fun staleWaitIsPingedLater() = runBlocking {
        start()
        wake.waitOpened("p") // the app was closed but the desktop hasn't noticed
        queue()
        delay(250)
        assertTrue(sent.isEmpty())
        delay(500)
        assertEquals(1, sent.size)
    }

    @Test fun failureLetsTheNextItemTryAgain() = runBlocking {
        result = { throw IOException("offline, with a secret") }
        start()
        queue(); delay(400)
        result = { PushResult.Sent }
        queue(); delay(400)
        assertEquals(2, sent.size)
        assertEquals(listOf("push.failed", "push.sent"), events.toList())
    }

    @Test fun unregisteredTokenIsDropped() = runBlocking {
        result = { PushResult.Unregistered }
        start()
        queue(); delay(400)
        assertNull(db.peers().all().single().pushToken)
    }

    @Test fun tokenShape() {
        assertTrue(WakePing.isToken("cXyz-_:" + "A1".repeat(60)))
        assertFalse(WakePing.isToken("short"))
        assertFalse(WakePing.isToken("a".repeat(40) + "\n"))
        assertFalse(WakePing.isToken("a".repeat(2000)))
    }

    // --- FCM

    private val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private fun keyFile(project: String = "my-project") = buildJsonObject {
        put("project_id", project)
        put("client_email", "x@y.iam.gserviceaccount.com")
        put("token_uri", "https://evil.example/token")
        put("private_key", "-----BEGIN PRIVATE KEY-----\n${Base64.getMimeEncoder().encodeToString(keys.private.encoded)}\n-----END PRIVATE KEY-----\n")
    }.toString()

    @Test fun assertionIsSignedAndFixed() {
        val (h, c, s) = ServiceAccount.parse(keyFile()).assertion(1000).split('.')
        val ok = Signature.getInstance("SHA256withRSA").run { initVerify(keys.public); update("$h.$c".toByteArray()); verify(Base64.getUrlDecoder().decode(s)) }
        assertTrue(ok)
        val claims = Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(c))).jsonObject
        assertEquals("https://oauth2.googleapis.com/token", claims["aud"]!!.jsonPrimitive.content, "never the key file's URL")
        assertEquals("https://www.googleapis.com/auth/firebase.messaging", claims["scope"]!!.jsonPrimitive.content)
    }

    @Test fun badKeyFilesTurnItOff() {
        val f = kotlin.io.path.createTempFile().toFile()
        assertNull(ServiceAccount.load(java.io.File("/nonexistent")))
        f.writeText("{}"); assertNull(ServiceAccount.load(f))
        f.writeText(keyFile("../../x")); assertNull(ServiceAccount.load(f))
        f.delete()
    }

    @Test fun senderTalksFcm() = runBlocking {
        val bodies = CopyOnWriteArrayList<String>()
        var tokenCalls = 0
        var status = 200
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/token") { x ->
            tokenCalls++
            val b = """{"access_token":"abc","expires_in":3600}""".toByteArray()
            x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) }
        }
        server.createContext("/v1/projects/my-project/messages:send") { x ->
            assertEquals("Bearer abc", x.requestHeaders.getFirst("Authorization"))
            bodies += x.requestBody.readBytes().decodeToString()
            x.sendResponseHeaders(status, -1); x.close()
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val sender = FcmSender(ServiceAccount.parse(keyFile()), "$base/token", base)
            assertEquals(PushResult.Sent, sender.send(token))
            status = 404
            assertEquals(PushResult.Unregistered, sender.send(token))
            status = 429
            assertEquals(PushResult.Failed("http 429"), sender.send(token))
            assertEquals(1, tokenCalls, "access token is cached")
            val message = Json.parseToJsonElement(bodies.first()).jsonObject["message"]!!.jsonObject
            assertEquals("""{"t":"sync"}""", message["data"].toString(), "nothing about the item")
            assertEquals(setOf("token", "data", "android"), message.keys)
        } finally {
            server.stop(0)
        }
        val dead = FcmSender(ServiceAccount.parse(keyFile()), "http://127.0.0.1:1/token", "http://127.0.0.1:1")
        assertIs<IOException>(runCatching { dead.send(token) }.exceptionOrNull())
        Unit
    }
}
