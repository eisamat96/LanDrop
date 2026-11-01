package dev.emili.landrop

import co.touchlab.kermit.Logger
import dev.emili.landrop.core.AckRequest
import dev.emili.landrop.core.ItemDto
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.OutboxResponse
import dev.emili.landrop.core.PairRequest
import dev.emili.landrop.core.PairResponse
import dev.emili.landrop.core.PingResponse
import dev.emili.landrop.core.TransferTracker
import dev.emili.landrop.core.WAIT_TIMEOUT_MS
import dev.emili.landrop.core.WaitResponse
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.db.LanDropDatabase
import dev.emili.landrop.core.db.PeerEntity
import dev.emili.landrop.core.db.toIncoming
import dev.emili.landrop.core.net.LanDropJson
import dev.emili.landrop.core.sanitizeFileName
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.receive
import io.ktor.server.request.receiveStream
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

private val log = Logger.withTag("Server")

/** Everything the HTTP routes need; implemented by the desktop app and by tests. */
class ServerContext(
    /** Read on every request so a rename applies at once. */
    val desktopName: () -> String,
    val db: LanDropDatabase,
    val pairing: PairingManager,
    /** Received files go here (`~/Downloads/LanDrop`). */
    val inbox: File,
    val onReceived: (ItemEntity) -> Unit = {},
    /** Files being received from / pulled by the phone, for progress bars. */
    val transfers: TransferTracker = TransferTracker(),
    val now: () -> Long = System::currentTimeMillis,
    val waitTimeoutMs: Long = WAIT_TIMEOUT_MS,
    /** Which client addresses may connect; tests override it. Null = the real local-network check. */
    val allowPeer: ((java.net.InetAddress) -> Boolean)? = null,
)

typealias LanDropServer = EmbeddedServer<*, *>

/** HTTPS-only server: there is no plain HTTP connector at all. */
fun startServer(identity: Identity, port: Int, context: ServerContext): LanDropServer = embeddedServer(
    Netty,
    configure = {
        sslConnector(
            keyStore = identity.keyStore,
            keyAlias = Identity.ALIAS,
            keyStorePassword = { Identity.PASSWORD.toCharArray() },
            privateKeyPassword = { Identity.PASSWORD.toCharArray() },
        ) {
            this.port = port
            host = "0.0.0.0"
        }
    },
    module = { landropModule(context) },
).start(wait = false)

fun Application.landropModule(ctx: ServerContext) {
    if (ctx.allowPeer != null) localOnly(ctx.allowPeer) else localOnly()
    install(ContentNegotiation) { json(LanDropJson) }
    routing {
        post("/pair") {
            val request = call.receive<PairRequest>()
            if (!ctx.pairing.consume(request.code)) {
                log.w { "Rejected pairing attempt" }
                return@post call.respond(HttpStatusCode.Forbidden)
            }
            val token = randomToken()
            val name = request.deviceName.take(64).ifBlank { "Phone" }
            // Same install pairing again: replace its entry (new token) instead of adding a duplicate
            val id = request.deviceId?.takeIf { runCatching { UUID.fromString(it) }.isSuccess } ?: UUID.randomUUID().toString()
            ctx.db.peers().upsert(PeerEntity(id = id, name = name, token = sha256Hex(token), pairedAt = ctx.now()))
            log.i { "Paired with $name" }
            ctx.pairing.notifyPaired(name)
            call.respond(PairResponse(token, ctx.desktopName()))
        }
        post("/unpair") {
            call.withPeer(ctx) { peer ->
                ctx.db.peers().delete(peer)
                log.i { "${peer.name} unpaired itself" }
                call.respond(HttpStatusCode.NoContent)
            }
        }
        get("/ping") {
            call.withPeer(ctx) { call.respond(PingResponse(ctx.desktopName())) }
        }
        get("/outbox") {
            call.withPeer(ctx) {
                val items = ctx.db.items().pendingOut().filter { item ->
                    if (item.kind != Kind.FILE) return@filter true
                    val exists = item.localPath?.let { File(it).isFile } == true
                    if (!exists && item.error == null) ctx.db.items().setError(item.id, "File no longer exists")
                    exists
                }
                call.respond(OutboxResponse(items.map { it.toDto() }))
            }
        }
        // Long-poll: answers as soon as something is queued for the phone, or after WAIT_TIMEOUT_MS with 0.
        // The phone holds one of these open while LanDrop is on screen, so items show up without a refresh.
        get("/wait") {
            call.withPeer(ctx) {
                val pending = withTimeoutOrNull(ctx.waitTimeoutMs) {
                    ctx.db.items().observeDeliverableOut().first { it > 0 }
                } ?: 0
                call.respond(WaitResponse(pending))
            }
        }
        get("/files/{id}") {
            call.withPeer(ctx) {
                val item = ctx.db.items().get(call.parameters["id"].orEmpty())
                val file = item?.takeIf { it.direction == Direction.OUT && it.kind == Kind.FILE }?.localPath?.let(::File)
                if (file == null || !file.isFile) return@withPeer call.respond(HttpStatusCode.NotFound)
                val total = file.length()
                try {
                    call.respondOutputStream(ContentType.Application.OctetStream, contentLength = total) {
                        file.inputStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            var sent = 0L
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                write(buffer, 0, n)
                                sent += n
                                ctx.transfers.progress(item.id, file.name, sent, total, incoming = false)
                            }
                        }
                    }
                } finally {
                    ctx.transfers.finished(item.id)
                }
            }
        }
        post("/ack") {
            call.withPeer(ctx) {
                val ids = call.receive<AckRequest>().ids
                ctx.db.items().markDelivered(ids, ctx.now())
                call.respond(HttpStatusCode.NoContent)
            }
        }
        post("/items") {
            call.withPeer(ctx) { peer ->
                val dto = call.receive<ItemDto>()
                if (dto.kind == Kind.FILE || dto.text.isNullOrEmpty()) return@withPeer call.respond(HttpStatusCode.BadRequest)
                val item = dto.toIncoming(peer.name, null, ctx.now())
                if (ctx.db.items().insert(item) != -1L) ctx.onReceived(item)
                call.respond(HttpStatusCode.NoContent)
            }
        }
        put("/files/{id}") {
            call.withPeer(ctx) { peer ->
                val id = call.parameters["id"].orEmpty()
                runCatching { UUID.fromString(id) }.getOrNull() ?: return@withPeer call.respond(HttpStatusCode.BadRequest)
                if (ctx.db.items().get(id) != null) return@withPeer call.respond(HttpStatusCode.NoContent) // already have it
                val name = sanitizeFileName(call.request.queryParameters["name"])
                val mime = call.request.queryParameters["mime"]
                val createdAt = call.request.queryParameters["createdAt"]?.toLongOrNull() ?: ctx.now()
                val total = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                val target = try {
                    withContext(Dispatchers.IO) {
                        receiveToInbox(call, ctx.inbox, id, name) { ctx.transfers.progress(id, name, it, total, incoming = true) }
                    }
                } finally {
                    ctx.transfers.finished(id)
                }
                val item = ItemDto(id, createdAt, Kind.FILE, fileName = target.name, mime = mime, size = target.length())
                    .toIncoming(peer.name, target.absolutePath, ctx.now())
                if (ctx.db.items().insert(item) != -1L) ctx.onReceived(item)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

/** Streams the body to a `.part` file, then renames it to a free name. A broken upload leaves nothing behind. */
private suspend fun receiveToInbox(call: RoutingCall, inbox: File, id: String, name: String, onProgress: (Long) -> Unit): File {
    inbox.mkdirs()
    val part = File(inbox, ".landrop-$id.part")
    try {
        call.receiveStream().use { input ->
            part.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var received = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    received += n
                    onProgress(received)
                }
            }
        }
        synchronized(inbox) {
            val target = freeName(inbox, name)
            if (!part.renameTo(target)) error("Could not move upload into $inbox")
            return target
        }
    } finally {
        part.delete()
    }
}

/** `photo.jpg`, then `photo (1).jpg`, `photo (2).jpg`… */
fun freeName(dir: File, name: String): File {
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    val stem = name.substring(0, dot)
    val ext = name.substring(dot)
    return generateSequence(0) { it + 1 }
        .map { n -> File(dir, if (n == 0) name else "$stem ($n)$ext") }
        .first { !it.exists() }
}

private suspend fun RoutingCall.withPeer(ctx: ServerContext, block: suspend (PeerEntity) -> Unit) {
    val token = request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")?.trim()
    val peer = token?.takeIf { it.isNotEmpty() }?.let { ctx.db.peers().byToken(sha256Hex(it)) }
    if (peer == null) return respond(HttpStatusCode.Unauthorized)
    ctx.db.peers().seen(peer.id, request.local.remoteAddress, ctx.now())
    block(peer)
}
