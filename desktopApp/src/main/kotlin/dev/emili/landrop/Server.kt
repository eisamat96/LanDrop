package dev.emili.landrop

import co.touchlab.kermit.Logger
import dev.emili.landrop.core.AckRequest
import dev.emili.landrop.core.ItemDto
import dev.emili.landrop.core.Kind
import dev.emili.landrop.core.OutboxResponse
import dev.emili.landrop.core.PairRequest
import dev.emili.landrop.core.PairResponse
import dev.emili.landrop.core.PingResponse
import dev.emili.landrop.core.PushTokenRequest
import dev.emili.landrop.core.TransferTracker
import dev.emili.landrop.core.UploadStatus
import dev.emili.landrop.core.WAIT_TIMEOUT_MS
import dev.emili.landrop.core.WaitResponse
import dev.emili.landrop.core.db.Direction
import dev.emili.landrop.core.db.ItemEntity
import dev.emili.landrop.core.db.LanDropDatabase
import dev.emili.landrop.core.db.PeerEntity
import dev.emili.landrop.core.db.toIncoming
import dev.emili.landrop.core.net.IO_BUFFER
import dev.emili.landrop.core.net.LanDropJson
import dev.emili.landrop.core.sanitizeFileName
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.plugins.bodylimit.RequestBodyLimit
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.request.receiveStream
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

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
    val audit: AuditSink = NoAudit,
    /** Uploads that would leave less than this free are refused. */
    val minFreeBytes: Long = 1024L * 1024 * 1024,
    val freeBytes: (File) -> Long = { it.usableSpace },
    /** Null = wake ping off: phones aren't asked for a push token and can't leave one. */
    val wake: () -> WakePing? = { null },
    /** A file transfer that moves no bytes for this long is cut (the phone left, its Wi-Fi dropped). */
    val stallTimeoutMs: Long = 30_000,
) {
    internal val uploads = UploadSlots()

    /** Set by [startServer]; null under `testApplication`, which has no sockets. */
    internal var connections: ConnectionGuard? = null

    internal fun allowed(address: java.net.InetAddress): Boolean =
        allowPeer?.invoke(address) ?: isLocalPeer(address, LocalPrefixes.get())
}

/** Largest request body each route reads. Nothing else takes a body. */
object BodyLimits {
    const val PAIR = 4L * 1024
    const val ACK = 256L * 1024
    const val ITEMS = 1024L * 1024
    const val PUSH_TOKEN = 4L * 1024

    fun forPath(method: HttpMethod, path: String): Long = when {
        method == HttpMethod.Post && path == "/pair" -> PAIR
        method == HttpMethod.Post && path == "/ack" -> ACK
        method == HttpMethod.Post && path == "/items" -> ITEMS
        method == HttpMethod.Post && path == "/push-token" -> PUSH_TOKEN
        method == HttpMethod.Put && path.startsWith("/files/") -> Long.MAX_VALUE // authenticated, checked against free disk space
        else -> 0
    }
}

typealias LanDropServer = EmbeddedServer<*, *>

/** HTTPS-only server: there is no plain HTTP connector at all. */
fun startServer(identity: Identity, port: Int, context: ServerContext): LanDropServer = embeddedServer(
    Netty,
    configure = {
        enableHttp2 = false // not used: less code reachable before authentication
        // Defaults scale with CPU threads (37 event loops on 24 threads) for a server that has one or two phones.
        // Blocking file IO runs on Dispatchers.IO, so few call threads are enough.
        connectionGroupSize = 1
        workerGroupSize = 2
        callGroupSize = 4
        ConnectionGuard(context.audit, context::allowed, context.now).also { context.connections = it }.install(this)
        sslConnector(
            keyStore = identity.keyStore,
            keyAlias = Identity.ALIAS,
            keyStorePassword = { Identity.PASSWORD.toCharArray() },
            privateKeyPassword = { Identity.PASSWORD.toCharArray() },
        ) {
            this.port = port
            host = "0.0.0.0"
            enabledProtocols = listOf("TLSv1.3") // every supported phone (Android 10+) has it
        }
    },
    module = { landropModule(context) },
).start(wait = false)

fun Application.landropModule(ctx: ServerContext) {
    auditRequests(ctx)
    localOnly(ctx::allowed) // second layer: ConnectionGuard already closed these before TLS
    install(RequestBodyLimit) { bodyLimit { call -> BodyLimits.forPath(call.request.httpMethod, call.request.path()) } }
    install(ContentNegotiation) { json(LanDropJson) }
    routing {
        post("/pair") {
            suspend fun reject(reason: PairingManager.Result) {
                log.w { "Rejected pairing attempt" }
                ctx.audit.event("pair.rejected", "ip" to call.clientIp, "reason" to reason.name.lowercase())
                call.refuse(HttpStatusCode.Forbidden, ctx)
            }
            // Nobody asked to pair: refuse before reading anything from a stranger
            if (!ctx.pairing.isOpen()) return@post reject(PairingManager.Result.NO_WINDOW)
            val request = call.receive<PairRequest>()
            val result = ctx.pairing.consume(request.code)
            if (result != PairingManager.Result.OK) return@post reject(result)
            val token = randomToken()
            val name = request.deviceName.take(64).ifBlank { "Phone" }
            // Same install pairing again: replace its entry (new token) instead of adding a duplicate
            val id = request.deviceId?.takeIf { runCatching { UUID.fromString(it) }.isSuccess } ?: UUID.randomUUID().toString()
            ctx.db.peers().upsert(PeerEntity(id = id, name = name, token = sha256Hex(token), pairedAt = ctx.now()))
            log.i { "Paired with $name" }
            ctx.audit.event("pair.ok", "ip" to call.clientIp, "peer" to name, "peerId" to id)
            ctx.pairing.notifyPaired(name)
            call.respond(PairResponse(token, ctx.desktopName()))
        }
        post("/unpair") {
            call.withPeer(ctx) { peer ->
                ctx.db.peers().delete(peer)
                log.i { "${peer.name} unpaired itself" }
                ctx.audit.event("unpair", "by" to "phone", "ip" to call.clientIp, "peer" to peer.name, "peerId" to peer.id)
                call.respond(HttpStatusCode.NoContent)
            }
        }
        get("/ping") {
            call.withPeer(ctx) { peer ->
                val needsToken = ctx.wake()?.let { peer.pushToken == null }
                call.respond(PingResponse(ctx.desktopName(), needsPushToken = needsToken))
            }
        }
        post("/push-token") {
            call.withPeer(ctx) { peer ->
                if (ctx.wake() == null) return@withPeer call.refuse(HttpStatusCode.NotFound, ctx)
                val token = call.receive<PushTokenRequest>().token
                if (!WakePing.isToken(token)) return@withPeer call.respond(HttpStatusCode.BadRequest)
                ctx.db.peers().setPushToken(peer.id, token)
                ctx.audit.event("push.registered", "ip" to call.clientIp, "peer" to peer.name, "peerId" to peer.id)
                call.respond(HttpStatusCode.NoContent)
            }
        }
        get("/outbox") {
            call.withPeer(ctx) { peer ->
                ctx.wake()?.collected(peer.id)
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
            call.withPeer(ctx) { peer ->
                val wake = ctx.wake()
                wake?.waitOpened(peer.id)
                val pending = try {
                    withTimeoutOrNull(ctx.waitTimeoutMs) {
                        ctx.db.items().observeDeliverableOut().first { it > 0 }
                    } ?: 0
                } finally {
                    wake?.waitClosed(peer.id)
                }
                call.respond(WaitResponse(pending))
            }
        }
        get("/files/{id}") {
            call.withPeer(ctx) { peer ->
                val item = ctx.db.items().get(call.parameters["id"].orEmpty())
                val file = item?.takeIf { it.direction == Direction.OUT && it.kind == Kind.FILE }?.localPath?.let(::File)
                if (file == null || !file.isFile) return@withPeer call.respond(HttpStatusCode.NotFound)
                val total = file.length()
                // Resume: only the simple open-ended form the phone sends ("bytes=N-"); anything else gets the whole file
                val from = call.request.headers[HttpHeaders.Range]?.let { RANGE.matchEntire(it.trim()) }?.groupValues?.get(1)?.toLongOrNull()
                if (from != null && from >= total) {
                    call.response.header(HttpHeaders.ContentRange, "bytes */$total")
                    return@withPeer call.respond(HttpStatusCode.RequestedRangeNotSatisfiable)
                }
                val start = from ?: 0L
                val digest = sha256()
                var sentBytes = 0L
                var done = false
                try {
                    call.response.header(HttpHeaders.AcceptRanges, "bytes")
                    if (start > 0) call.response.header(HttpHeaders.ContentRange, "bytes $start-${total - 1}/$total")
                    val status = if (start > 0) HttpStatusCode.PartialContent else HttpStatusCode.OK
                    call.stallGuard(ctx, "item" to item.id, "direction" to "out") { moved ->
                    call.respondOutputStream(ContentType.Application.OctetStream, status, contentLength = total - start) {
                        file.inputStream().use { input ->
                            val buffer = ByteArray(IO_BUFFER)
                            // The audit log keeps the whole file's hash, also when resuming: hash the part the phone has
                            digestPrefix(input, digest, start, buffer)
                            var sent = start
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                write(buffer, 0, n)
                                digest.update(buffer, 0, n)
                                sent += n
                                sentBytes = sent
                                moved()
                                ctx.transfers.progress(item.id, file.name, sent, total, incoming = false)
                            }
                        }
                    }
                    }
                    done = true
                } finally {
                    ctx.transfers.finished(item.id)
                    if (done) {
                        ctx.audit.event(
                            "file.sent", "ip" to call.clientIp, "peer" to peer.name, "item" to item.id, "name" to item.fileName,
                            "path" to file.path, "size" to sentBytes, "from" to start.takeIf { it > 0 }, "sha256" to digest.hex(),
                        )
                    } else {
                        ctx.audit.event(
                            "file.failed", "ip" to call.clientIp, "peer" to peer.name, "item" to item.id, "name" to item.fileName,
                            "direction" to "out", "bytes" to sentBytes,
                        )
                    }
                }
            }
        }
        post("/ack") {
            call.withPeer(ctx) { peer ->
                val ids = call.receive<AckRequest>().ids
                val acked = ids.distinct().mapNotNull { ctx.db.items().get(it) }.filter { it.direction == Direction.OUT && !it.delivered }
                ctx.db.items().markDelivered(ids, ctx.now())
                acked.forEach {
                    val event = if (it.kind == Kind.FILE) "file.acked" else "text.acked"
                    ctx.audit.event(event, "ip" to call.clientIp, "peer" to peer.name, "item" to it.id, "name" to it.fileName)
                }
                call.respond(HttpStatusCode.NoContent)
            }
        }
        post("/items") {
            call.withPeer(ctx) { peer ->
                val dto = call.receive<ItemDto>()
                if (dto.kind == Kind.FILE || dto.text.isNullOrEmpty()) return@withPeer call.respond(HttpStatusCode.BadRequest)
                val item = dto.toIncoming(peer.name, null, ctx.now())
                if (ctx.db.items().insert(item) != -1L) {
                    ctx.audit.event(
                        "text.received", "ip" to call.clientIp, "peer" to peer.name, "item" to item.id,
                        "kind" to item.kind.name, "length" to item.text?.length,
                    )
                    ctx.onReceived(item)
                }
                call.respond(HttpStatusCode.NoContent)
            }
        }
        get("/files/{id}/upload") {
            call.withPeer(ctx) { _ ->
                val id = call.parameters["id"].orEmpty()
                runCatching { UUID.fromString(id) }.getOrNull() ?: return@withPeer call.respond(HttpStatusCode.BadRequest)
                call.respond(UploadStatus(partFile(ctx.inbox, id).takeIf { it.isFile }?.length() ?: 0))
            }
        }
        put("/files/{id}") {
            call.withPeer(ctx) { peer ->
                val id = call.parameters["id"].orEmpty()
                runCatching { UUID.fromString(id) }.getOrNull() ?: return@withPeer call.respond(HttpStatusCode.BadRequest)
                val name = sanitizeFileName(call.request.queryParameters["name"])
                val mime = call.request.queryParameters["mime"]
                val createdAt = call.request.queryParameters["createdAt"]?.toLongOrNull() ?: ctx.now()
                val offset = call.request.queryParameters["offset"]?.toLongOrNull()?.takeIf { it >= 0 } ?: 0
                // Sent with resumed uploads: the whole file's hash, checked before the file is kept
                val expected = call.request.queryParameters["sha256"]?.lowercase()?.takeIf { SHA256_HEX.matches(it) }
                val remaining = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                val total = remaining?.let { it + offset }
                val connection = ctx.connections?.find(call.clientIp, call.request.local.remotePort)
                // Set when we end this upload ourselves: the body then just stops, which must not pass for a finished file
                val cut = AtomicBoolean(false)
                val failed = { e: Throwable ->
                    ctx.audit.event(
                        "file.failed", "ip" to call.clientIp, "peer" to peer.name, "item" to id, "name" to name,
                        "direction" to "in", "size" to total, "error" to e::class.simpleName,
                    )
                }
                // A resumed upload joins bytes from two attempts: never keep one without the whole file's hash to check it
                if (offset > 0 && expected == null) {
                    failed(MissingHashException())
                    return@withPeer call.refuse(HttpStatusCode.BadRequest, ctx)
                }
                // One upload per item: a retry ends the attempt before it (often a dead connection) and waits for it to let go of the part
                val result = try {
                    ctx.uploads.exclusive(id, stop = { cut.set(true); connection?.close() }) {
                        if (ctx.db.items().get(id) != null) return@exclusive null // already have it
                        try {
                            call.stallGuard(ctx, "item" to id, "direction" to "in", onStall = { cut.set(true) }) { moved ->
                                withContext(Dispatchers.IO) {
                                    receiveToInbox(call, ctx, id, name, offset, remaining, expected, cut::get) { moved(); ctx.transfers.progress(id, name, it, total, incoming = true) }
                                }
                            }
                        } finally {
                            ctx.transfers.finished(id)
                        }
                    }
                } catch (e: UploadBusyException) {
                    failed(e)
                    return@withPeer call.refuse(HttpStatusCode.ServiceUnavailable, ctx)
                } catch (e: Exception) {
                    failed(e)
                    when (e) {
                        is DiskFullException -> return@withPeer call.refuse(HttpStatusCode.InsufficientStorage, ctx)
                        is OffsetMismatchException -> return@withPeer call.refuse(HttpStatusCode.Conflict, ctx)
                        is HashMismatchException -> return@withPeer call.refuse(HttpStatusCode.UnprocessableEntity, ctx)
                        else -> throw e
                    }
                } ?: return@withPeer call.respond(HttpStatusCode.NoContent)
                val target = result.file
                val item = ItemDto(id, createdAt, Kind.FILE, fileName = target.name, mime = mime, size = target.length())
                    .toIncoming(peer.name, target.absolutePath, ctx.now())
                ctx.audit.event(
                    "file.received", "ip" to call.clientIp, "peer" to peer.name, "item" to id, "name" to target.name,
                    "path" to target.absolutePath, "size" to item.size, "from" to offset.takeIf { it > 0 }, "sha256" to result.sha256,
                )
                if (ctx.db.items().insert(item) != -1L) ctx.onReceived(item)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

/** One `request` event per call. Successful `/ping` and `/wait` are only counted: the phone polls them. */
private fun Application.auditRequests(ctx: ServerContext) {
    intercept(ApplicationCallPipeline.Monitoring) {
        val started = ctx.now()
        val conn = ctx.connections?.find(call.clientIp, call.request.local.remotePort)
        conn?.requests?.incrementAndGet()
        var error: Throwable? = null
        try {
            proceed()
        } catch (e: Throwable) {
            error = e
            if (generateSequence(e) { it.cause }.none { it is PayloadTooLargeException }) throw e
            // Ours to answer: content negotiation may have wrapped it in something that maps to another status
            if (!call.response.isCommitted) call.refuse(HttpStatusCode.PayloadTooLarge, ctx)
        } finally {
            val path = call.request.path() // no query string
            val status = call.response.status()?.value
            if (status == HttpStatusCode.PayloadTooLarge.value) {
                ctx.audit.event("limit.exceeded", "ip" to call.clientIp, "path" to path, "limit" to BodyLimits.forPath(call.request.httpMethod, path))
            }
            val poll = path == "/ping" || path == "/wait"
            if (!(poll && status == HttpStatusCode.OK.value)) {
                val peer = call.attributes.getOrNull(PEER)
                ctx.audit.event(
                    "request", "conn" to conn?.id, "ip" to call.clientIp, "method" to call.request.httpMethod.value, "path" to path,
                    "status" to status, "peer" to peer?.name, "peerId" to peer?.id,
                    "bytes" to call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull(), "ms" to ctx.now() - started,
                    "error" to error?.let { it::class.simpleName },
                )
            }
        }
    }
}

/** Refuses without reading the body, so the connection must end: otherwise the sender blocks on a full socket. */
private suspend fun ApplicationCall.refuse(status: HttpStatusCode, ctx: ServerContext) {
    response.header(HttpHeaders.Connection, "close")
    respond(status)
    if (request.httpMethod != HttpMethod.Get) ctx.connections?.find(clientIp, request.local.remotePort)?.closeSoon()
}

private val PEER = AttributeKey<PeerEntity>("landrop.peer")
private val ApplicationCall.clientIp: String get() = ConnectionGuard.canonical(request.local.remoteAddress)

private fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")
private fun MessageDigest.hex(): String = digest().joinToString("") { "%02x".format(it) }

private class DiskFullException : Exception("Not enough free space")
private class IncompleteUploadException(received: Long, remaining: Long?) :
    IllegalStateException("Incomplete upload: $received of ${remaining ?: "?"} bytes")
private class HashMismatchException : Exception("The upload doesn't match the phone's hash")
private class UploadBusyException : Exception("An earlier upload of this item didn't stop")
private class MissingHashException : Exception("Resumed upload without a valid sha256")
private class OffsetMismatchException : Exception("Resume offset doesn't match the kept part")
private class Received(val file: File, val sha256: String)

/**
 * Streams the body to a `.part` file, then renames it to a free name. [offset] > 0 appends to the part an
 * interrupted upload left (resume), which must be exactly that long. A network cut keeps the part for the
 * phone's next try; anything else (full disk, bad request) leaves nothing behind.
 */
private suspend fun receiveToInbox(
    call: RoutingCall, ctx: ServerContext, id: String, name: String, offset: Long, remaining: Long?, expected: String?,
    wasCut: () -> Boolean, onProgress: (Long) -> Unit,
): Received {
    val inbox = ctx.inbox
    inbox.mkdirs()
    sweepStaleParts(inbox, ctx.now())
    val part = partFile(inbox, id)
    if (offset > 0 && (!part.isFile || part.length() != offset)) throw OffsetMismatchException()
    if (ctx.freeBytes(inbox) - (remaining ?: 0).coerceAtLeast(0) < ctx.minFreeBytes) {
        part.delete()
        throw DiskFullException()
    }
    val digest = sha256()
    var keep = false
    try {
        val buffer = ByteArray(IO_BUFFER)
        if (offset > 0) part.inputStream().use { digestPrefix(it, digest, offset, buffer) }
        else part.delete() // a stale part the phone chose not to resume
        call.receiveStream().use { input ->
            FileOutputStream(part, offset > 0).use { out ->
                var received = 0L
                var nextCheck = DISK_CHECK_BYTES
                while (true) {
                    val n = try {
                        input.read(buffer)
                    } catch (e: Throwable) {
                        keep = true // the connection dropped (however the engine reports it): the phone resumes from what's on disk
                        throw e
                    }
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    received += n
                    if (received >= nextCheck) { // the declared size can be missing or wrong
                        nextCheck += DISK_CHECK_BYTES
                        if (ctx.freeBytes(inbox) < ctx.minFreeBytes) throw DiskFullException()
                    }
                    onProgress(offset + received)
                }
                if (wasCut() || (remaining != null && received != remaining)) {
                    keep = true
                    throw IncompleteUploadException(received, remaining)
                }
            }
        }
        val hash = digest.hex()
        if (expected != null && hash != expected) throw HashMismatchException() // the part is deleted: the phone sends it all again
        val target = synchronized(inbox) {
            freeName(inbox, name).also { if (!part.renameTo(it)) error("Could not move upload into $inbox") }
        }
        return Received(target, hash)
    } finally {
        if (!keep) part.delete()
    }
}

/** Where an upload in progress (or interrupted) for item [id] is kept. Hidden, inside the inbox. */
internal fun partFile(inbox: File, id: String) = File(inbox, ".landrop-$id.part")

/** Interrupted uploads the phone never came back for. */
private fun sweepStaleParts(inbox: File, now: Long) {
    inbox.listFiles { f -> f.name.startsWith(".landrop-") && f.name.endsWith(".part") }
        ?.filter { now - it.lastModified() > STALE_PART_MS }
        ?.forEach { it.delete() }
}

private const val STALE_PART_MS = 3L * 24 * 60 * 60 * 1000

/** Reads the first [count] bytes of [input] into [digest] (resumed transfers still log the whole file's hash). */
private fun digestPrefix(input: java.io.InputStream, digest: MessageDigest, count: Long, buffer: ByteArray) {
    var left = count
    while (left > 0) {
        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
        if (n < 0) throw IOException("File shorter than $count bytes")
        digest.update(buffer, 0, n)
        left -= n
    }
}

private val SHA256_HEX = Regex("[0-9a-f]{64}")

/**
 * One upload per item at a time. A new attempt for the same item calls the running one's `stop` (closes its
 * connection) and waits for it to finish, so two never write the same `.part` file.
 */
internal class UploadSlots(private val takeoverMs: Long = 10_000) {
    private class Slot(val stop: () -> Unit) {
        val done = CompletableDeferred<Unit>()
    }

    private val active = ConcurrentHashMap<String, Slot>()

    suspend fun <T> exclusive(id: String, stop: () -> Unit, block: suspend () -> T): T {
        val mine = Slot(stop)
        while (true) {
            val running = active.putIfAbsent(id, mine) ?: break
            running.stop()
            withTimeoutOrNull(takeoverMs) { running.done.await() } ?: throw UploadBusyException()
        }
        try {
            return block()
        } finally {
            active.remove(id, mine)
            mine.done.complete(Unit)
        }
    }
}

/**
 * Cuts the connection when [block] stops calling `moved` for [ServerContext.stallTimeoutMs]: a phone that
 * walked away or lost Wi-Fi otherwise keeps the transfer (and its file) open for many minutes.
 */
private suspend fun <T> ApplicationCall.stallGuard(
    ctx: ServerContext, vararg fields: Pair<String, Any?>, onStall: () -> Unit = {}, block: suspend (moved: () -> Unit) -> T,
): T =
    coroutineScope {
        val last = AtomicLong(System.nanoTime())
        val connection = ctx.connections?.find(clientIp, request.local.remotePort)
        val ip = clientIp
        val watchdog = launch {
            while (true) {
                delay((ctx.stallTimeoutMs / 4).coerceIn(50, 5_000))
                if ((System.nanoTime() - last.get()) / 1_000_000 >= ctx.stallTimeoutMs) {
                    ctx.audit.event("transfer.stalled", "ip" to ip, "conn" to connection?.id, "ms" to ctx.stallTimeoutMs, *fields)
                    onStall()
                    connection?.close()
                    break
                }
            }
        }
        try {
            block { last.set(System.nanoTime()) }
        } finally {
            watchdog.cancel()
        }
    }

private val RANGE = Regex("""bytes=(\d+)-""")

private const val DISK_CHECK_BYTES = 16L * 1024 * 1024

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
    if (peer == null) {
        ctx.audit.event("auth.failed", "ip" to clientIp, "path" to request.path(), "reason" to if (token.isNullOrEmpty()) "no token" else "unknown token")
        return refuse(HttpStatusCode.Unauthorized, ctx)
    }
    attributes.put(PEER, peer)
    ctx.db.peers().seen(peer.id, request.local.remoteAddress, ctx.now())
    block(peer)
}
