package dev.emili.landrop

import dev.emili.landrop.core.PingResponse
import dev.emili.landrop.core.net.pinnedHttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import kotlinx.coroutines.runBlocking
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class TlsPinningTest {
    private val dir = Files.createTempDirectory("landrop-test").toFile()
    private val identity = Identity.loadOrCreate(dir)
    private val port = ServerSocket(0).use { it.localPort }
    private lateinit var server: LanDropServer

    @BeforeTest fun start() { server = startServer(identity, port, "test-desktop") }
    @AfterTest fun stop() { server.stop(0, 0); dir.deleteRecursively() }

    @Test fun pinnedClientReachesServer() = runBlocking {
        pinnedHttpClient(identity.fingerprint).use { client ->
            val ping: PingResponse = client.get("https://127.0.0.1:$port/ping").body()
            assertEquals("test-desktop", ping.name)
        }
    }

    @Test fun wrongPinIsRejected() = runBlocking {
        pinnedHttpClient("00".repeat(32)).use { client ->
            val e = assertFails { client.get("https://127.0.0.1:$port/ping") }
            assertTrue(generateSequence(e) { it.cause }.any { "pin mismatch" in (it.message ?: "") }, "got $e")
        }
    }

    @Test fun identityIsStableAcrossRestarts() {
        assertEquals(identity.fingerprint, Identity.loadOrCreate(dir).fingerprint)
    }
}
